package io.github.orbit.sandbox;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@Profile("runtime")
final class TencentSandboxCloud implements SandboxCloud {
  private static final String CREATION_ID = "ORBIT_CREATION_ID";
  private final TencentCloudApi api;
  private final RestClient http;
  private final JsonMapper mapper;
  private final Clock clock;
  private final boolean enabled;
  private final String toolId;
  private final String roleArn;
  private final String resource;
  private final String wssUrl;
  private final String cancelUrl;

  TencentSandboxCloud(
      RestClient http,
      JsonMapper mapper,
      Clock clock,
      @Value("${orbit.ags.enabled:false}") boolean enabled,
      @Value("${orbit.ags.region:}") String region,
      @Value("${orbit.ags.tool-id:}") String toolId,
      @Value("${orbit.ags.secret-id:}") String secretId,
      @Value("${orbit.ags.secret-key:}") String secretKey,
      @Value("${orbit.ags.role-arn:}") String roleArn,
      @Value("${orbit.ags.instance-resource:}") String resource,
      @Value("${orbit.ags.wss-url:}") String wssUrl,
      @Value("${orbit.ags.cancel-url:}") String cancelUrl) {
    if (enabled) {
      Assert.state(
          List.of(region, toolId, secretId, secretKey, roleArn).stream().noneMatch(String::isBlank),
          "Incomplete AGS configuration");
      Assert.state(
          resource.startsWith("qcs::ags:") && resource.contains("{id}") && !resource.contains("*"),
          "Expected instance-specific AGS resource");
      endpoint(wssUrl, "wss", "instance");
      if (!cancelUrl.isBlank()) endpoint(cancelUrl, "https", "instance");
    }
    this.api = new TencentCloudApi(http, mapper, clock, region, secretId, secretKey);
    this.http = http;
    this.mapper = mapper;
    this.clock = clock;
    this.enabled = enabled;
    this.toolId = toolId;
    this.roleArn = roleArn;
    this.resource = resource;
    this.wssUrl = wssUrl;
    this.cancelUrl = cancelUrl;
  }

  @Override
  public Instance create(String sandboxId, String image, Map<String, String> env) {
    if (!enabled) return new Instance(null, State.STOPPED);
    var bootstrap = new TreeMap<>(env);
    bootstrap.put(CREATION_ID, sandboxId);
    var variables =
        bootstrap.entrySet().stream()
            .map(e -> Map.of("Name", e.getKey(), "Value", e.getValue()))
            .toList();
    try {
      var result =
          ags(
              "StartSandboxInstance",
              Map.of(
                  "ToolId",
                  toolId,
                  "AuthMode",
                  "TOKEN",
                  "ClientToken",
                  sandboxId,
                  "Timeout",
                  "15m",
                  "CustomConfiguration",
                  Map.of("Image", image, "Env", variables)));
      return instance(result.path("Instance"));
    } catch (TencentCloudApi.Rejected error) {
      // Transport errors and uncertain cloud failures must retain the reservation.
      String category = error.code.split("[.]", 2)[0];
      return switch (category) {
        case "AuthFailure",
            "UnauthorizedOperation",
            "InvalidParameter",
            "InvalidParameterValue",
            "LimitExceeded",
            "RequestLimitExceeded",
            "ResourceNotFound",
            "MissingParameter" ->
            new Instance(null, State.STOPPED);
        default -> throw error;
      };
    }
  }

  @Override
  public Instance describe(String sandboxId, String instanceId) {
    if (instanceId == null) return findCreation(sandboxId);
    var result = ags("DescribeSandboxInstanceList", Map.of("InstanceIds", List.of(instanceId)));
    var instances = items(result);
    if (instances.isEmpty()
        && result.path("TotalCount").isIntegralNumber()
        && result.path("TotalCount").asLong(-1) == 0
        && result.path("NextToken").asString("").isBlank())
      return new Instance(instanceId, State.STOPPED);
    Assert.state(instances.size() == 1, "Ambiguous AGS result");
    var found = instance(instances.get(0));
    Assert.state(found.instanceId().equals(instanceId), "Unexpected AGS instance");
    return found;
  }

  // Recover a lost creation response using the original environment, not mutable Metadata.
  private Instance findCreation(String sandboxId) {
    var request = new HashMap<String, Object>();
    request.put("ToolId", toolId);
    request.put("MaxResults", 100);
    var pages = new HashSet<String>();
    Instance match = null;
    while (true) {
      var result = ags("DescribeSandboxInstanceList", request);
      for (var row : items(result)) {
        for (var env : row.path("CustomConfiguration").path("Env")) {
          if (CREATION_ID.equals(env.path("Name").asString(""))
              && sandboxId.equals(env.path("Value").asString(""))) {
            Assert.state(match == null, "Duplicate AGS creation ID");
            match = instance(row);
          }
        }
      }
      var next = result.path("NextToken").asString("");
      if (next.isBlank()) break;
      Assert.state(pages.add(next), "Repeated AGS page");
      request.put("NextToken", next);
    }
    return match == null ? new Instance(null, State.UNKNOWN) : match;
  }

  private static JsonNode items(JsonNode result) {
    var items = result.path("InstanceSet");
    Assert.state(items.isArray(), "Missing AGS instance list");
    return items;
  }

  private static Instance instance(JsonNode row) {
    var state =
        switch (required(row, "Status")) {
          case "RUNNING" -> State.RUNNING;
          case "STARTING" -> State.STARTING;
          case "STOPPED", "FAILED" -> State.STOPPED;
          default -> State.UNKNOWN;
        };
    return new Instance(required(row, "InstanceId"), state);
  }

  @Override
  public void stop(String instanceId) {
    ags("StopSandboxInstance", Map.of("InstanceId", instanceId));
  }

  @Override
  public Connection connect(String instanceId) {
    var result = ags("AcquireSandboxInstanceToken", Map.of("InstanceId", instanceId));
    if (result.has("ExpiresAt")) {
      Assert.state(
          Instant.parse(required(result, "ExpiresAt")).isAfter(clock.instant()),
          "Expired AGS TrafficToken");
    }
    return new Connection(
        endpoint(wssUrl, "wss", instanceId).toString(), required(result, "TrafficToken"));
  }

  @Override
  public Sts issue(String instanceId) {
    checkEnabled();
    checkId(instanceId);
    var statement =
        Map.of(
            "effect",
            "allow",
            "action",
            List.of("ags:UpdateSandboxInstance"),
            "resource",
            List.of(resource.replace("{id}", instanceId)));
    var policy =
        mapper.writeValueAsString(Map.of("version", "2.0", "statement", List.of(statement)));
    var response =
        api.call(
            "sts",
            "2018-08-13",
            "AssumeRole",
            Map.of(
                "RoleArn",
                roleArn,
                "RoleSessionName",
                instanceId,
                "DurationSeconds",
                7200,
                "Policy",
                URLEncoder.encode(policy, StandardCharsets.UTF_8)));
    var credentials = response.path("Credentials");
    long expires = response.path("ExpiredTime").asLong(0);
    long now = clock.instant().getEpochSecond();
    Assert.state(expires > now && expires <= now + 7200, "Invalid STS expiration");
    return new Sts(
        required(credentials, "TmpSecretId"),
        required(credentials, "TmpSecretKey"),
        required(credentials, "Token"),
        expires);
  }

  @Override
  public void cancel(String instanceId, String taskId) {
    checkEnabled();
    var endpoint = endpoint(cancelUrl, "https", instanceId);
    var response =
        TencentCloudApi.send(
            () ->
                http.post()
                    .uri(endpoint)
                    .body(Map.of("taskId", taskId))
                    .retrieve()
                    .toBodilessEntity());
    Assert.state(response.getStatusCode().is2xxSuccessful(), "Gateway cancellation failed");
  }

  private JsonNode ags(String action, Map<String, ?> parameters) {
    checkEnabled();
    return api.call("ags", "2025-09-20", action, parameters);
  }

  private void checkEnabled() {
    Assert.state(enabled, "AGS is disabled");
  }

  private static String required(JsonNode object, String field) {
    var value = object.path(field);
    Assert.state(value.isString() && !value.asString().isBlank(), "Missing cloud field " + field);
    return value.asString();
  }

  private static URI endpoint(String template, String scheme, String id) {
    checkId(id);
    Assert.state(template.contains("{id}"), "Missing instance URL placeholder");
    var uri = URI.create(template.replace("{id}", id));
    Assert.state(
        scheme.equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null,
        "Invalid instance URL");
    return uri;
  }

  private static void checkId(String id) {
    Assert.state(id.matches("[a-zA-Z0-9_-]+"), "Invalid AGS instance ID");
  }
}

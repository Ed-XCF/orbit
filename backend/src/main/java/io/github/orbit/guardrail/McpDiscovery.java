package io.github.orbit.guardrail;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Discovery has no user session. Never forward Orbit credentials or follow redirects. */
@Component
class McpDiscovery {
  record Target(
      @NotBlank @Pattern(regexp = "(?!disabled$)[a-z0-9_-]{1,128}") String audience,
      @NotBlank @Size(max = 512) String endpoint) {}

  private final ObjectMapper json;
  private final List<String> endpoints;
  private static final String VERSION = "2025-06-18";
  private static final int MAX = 1048576;

  McpDiscovery(ObjectMapper json, @Value("${ORBIT_MCP_DISCOVERY_ENDPOINTS:}") String configured) {
    this.json = json;
    endpoints = Arrays.stream(configured.split(",")).map(String::trim).toList();
  }

  List<String> tools(Target target) {
    if (!endpoints.contains(target.endpoint())
        || !ResourceValidation.validEndpoint(target.endpoint()))
      throw new ServiceException(HttpStatus.FORBIDDEN);
    try {
      var uri = URI.create(target.endpoint());
      return fetch(uri);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ServiceException(HttpStatus.BAD_GATEWAY);
    } catch (IOException | RuntimeException e) {
      throw new ServiceException(HttpStatus.BAD_GATEWAY);
    }
  }

  List<String> fetch(URI endpoint) throws IOException, InterruptedException {
    try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build()) {
      var request =
          HttpRequest.newBuilder(endpoint)
              .timeout(Duration.ofSeconds(8))
              .header("Content-Type", "application/json")
              .header("Accept", "application/json, text/event-stream");
      var init =
          post(
              client,
              request,
              Map.of(
                  "id",
                  1,
                  "jsonrpc",
                  "2.0",
                  "method",
                  "initialize",
                  "params",
                  Map.of(
                      "protocolVersion",
                      VERSION,
                      "capabilities",
                      Map.of(),
                      "clientInfo",
                      Map.of("name", "orbit", "version", "1"))));
      if (!VERSION.equals(result(init, 1).path("protocolVersion").asString("")))
        throw new IOException();
      request.header("MCP-Protocol-Version", VERSION);
      init.headers()
          .firstValue("Mcp-Session-Id")
          .ifPresent(id -> request.header("Mcp-Session-Id", id));
      var ready =
          post(client, request, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));
      if (ready.statusCode() != 202) throw new IOException();
      var names = new LinkedHashSet<String>();
      String cursor = "";
      for (int id = 2; id < 18; id++) {
        var page =
            result(
                post(
                    client,
                    request,
                    Map.of(
                        "jsonrpc",
                        "2.0",
                        "id",
                        id,
                        "method",
                        "tools/list",
                        "params",
                        cursor.isEmpty() ? Map.of() : Map.of("cursor", cursor))),
                id);
        if (!page.path("tools").isArray()) throw new IOException();
        for (var tool : page.path("tools")) {
          String name = tool.path("name").asString("");
          if (!name.matches("[A-Za-z0-9_.-]{1,128}") || !names.add(name) || names.size() > 128)
            throw new IOException();
        }
        cursor = page.path("nextCursor").asString("");
        if (cursor.isEmpty() && !names.isEmpty()) return List.copyOf(names);
        if (cursor.isEmpty()) break;
      }
      throw new IOException();
    }
  }

  private HttpResponse<byte[]> post(
      HttpClient client, HttpRequest.Builder request, Map<String, Object> payload)
      throws IOException, InterruptedException {
    return client.send(
        request
            .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload)))
            .build(),
        HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), MAX));
  }

  private JsonNode result(HttpResponse<byte[]> response, int id) throws IOException {
    if (response.statusCode() != 200) throw new IOException();
    var msg = json.readTree(response.body());
    if (!"2.0".equals(msg.path("jsonrpc").asString(""))
        || msg.path("id").asInt(-1) != id
        || !msg.path("result").isObject()) throw new IOException();
    return msg.get("result");
  }
}

package io.github.orbit.sandbox;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Tencent Cloud API 3.0 JSON POST. Sign the same byte array sent on the wire. */
@RequiredArgsConstructor
final class TencentCloudApi {
  private static final String HEADERS = "content-type;host;x-tc-action";
  private final RestClient http;
  private final JsonMapper mapper;
  private final Clock clock;
  private final String region;
  private final String secretId;
  private final String secretKey;

  static <T> T send(Supplier<T> request) {
    if (Thread.currentThread().isInterrupted())
      throw new IllegalStateException("Interrupted outbound request");
    try {
      return request.get();
    } catch (ResourceAccessException failure) {
      if (failure.contains(InterruptedException.class)) Thread.currentThread().interrupt();
      throw failure;
    }
  }

  JsonNode call(String service, String version, String action, Map<String, ?> parameters) {
    String host = service + ".tencentcloudapi.com";
    Instant now = clock.instant();
    byte[] body = mapper.writeValueAsBytes(parameters);
    var result =
        send(
            () ->
                http.post()
                    .uri("https://" + host + "/")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-TC-Action", action)
                    .header("X-TC-Version", version)
                    .header("X-TC-Region", region)
                    .header("X-TC-Timestamp", Long.toString(now.getEpochSecond()))
                    .header("Authorization", authorization(service, host, action, now, body))
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class));
    if (result == null || !result.path("Response").isObject())
      throw new IllegalStateException("Missing Tencent Cloud response");
    var response = result.get("Response");
    if (response.has("Error")) throw new Rejected(response.path("Error").path("Code").asString(""));
    return response;
  }

  static final class Rejected extends IllegalStateException {
    final String code;

    Rejected(String code) {
      super("Tencent Cloud rejected the request");
      this.code = code;
    }
  }

  private String authorization(
      String service, String host, String action, Instant now, byte[] body) {
    String date = now.atZone(ZoneOffset.UTC).toLocalDate().toString();
    String scope = date + "/" + service + "/tc3_request";
    try {
      var sha = MessageDigest.getInstance("SHA-256");
      var hex = HexFormat.of();
      String request =
          "POST\n/\n\ncontent-type:application/json\nhost:"
              + host
              + "\nx-tc-action:"
              + action.toLowerCase(Locale.ROOT)
              + "\n\n"
              + HEADERS
              + "\n"
              + hex.formatHex(sha.digest(body));
      String sign =
          "TC3-HMAC-SHA256\n"
              + now.getEpochSecond()
              + "\n"
              + scope
              + "\n"
              + hex.formatHex(sha.digest(request.getBytes(UTF_8)));
      byte[] key = mac(mac(mac(("TC3" + secretKey).getBytes(UTF_8), date), service), "tc3_request");
      return "TC3-HMAC-SHA256 Credential="
          + secretId
          + "/"
          + scope
          + ", SignedHeaders="
          + HEADERS
          + ", Signature="
          + hex.formatHex(mac(key, sign));
    } catch (GeneralSecurityException unavailable) {
      throw new IllegalStateException("Cannot sign Tencent Cloud request", unavailable);
    }
  }

  private static byte[] mac(byte[] key, String value) throws GeneralSecurityException {
    Mac hmac = Mac.getInstance("HmacSHA256");
    hmac.init(new SecretKeySpec(key, "HmacSHA256"));
    return hmac.doFinal(value.getBytes(UTF_8));
  }
}

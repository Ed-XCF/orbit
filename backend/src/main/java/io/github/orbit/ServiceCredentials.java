package io.github.orbit;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties("orbit")
@Profile({"local", "simulation"})
public class ServiceCredentials {
  public enum Caller {
    BACKEND,
    IDENTITY,
    ADMIN,
    PLATFORM,
    AGENT
  }

  private final Map<Caller, byte[]> expected = new EnumMap<>(Caller.class);

  public void setServiceToken(String token) {
    register(Caller.BACKEND, token);
  }

  public void setIdentityToken(String token) {
    register(Caller.IDENTITY, token);
  }

  public void setAgentToken(String token) {
    register(Caller.AGENT, token);
  }

  public void setPlatformToken(String token) {
    register(Caller.PLATFORM, token);
  }

  public void setAdminToken(String token) {
    if (!token.isEmpty()) register(Caller.ADMIN, token);
  }

  private void register(Caller caller, String token) {
    byte[] value = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
    if (token.isBlank()
        || token.length() < 32
        || expected.values().stream().anyMatch(v -> MessageDigest.isEqual(v, value)))
      throw new IllegalArgumentException("Independent service credentials required");
    expected.put(caller, value);
  }

  public void authenticate(HttpServletRequest request, Caller caller) {
    byte[] value = expected.get(caller);
    var headers = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
    if (value == null
        || headers.size() != 1
        || !MessageDigest.isEqual(value, headers.getFirst().getBytes(StandardCharsets.UTF_8)))
      throw new ServiceException(HttpStatus.UNAUTHORIZED);
  }
}

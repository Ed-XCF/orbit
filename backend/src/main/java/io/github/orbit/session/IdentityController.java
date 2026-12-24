package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("local")
@RequiredArgsConstructor
class IdentityController {
  private final SessionService sessions;

  @Value("${orbit.identity-token}")
  private String identity;

  record Claim(
      @NotBlank String sandboxId,
      @NotBlank String sessionId,
      @NotBlank String runId,
      @NotBlank String userId,
      @NotBlank String audience) {}

  record Verdict(boolean allowed) {}

  @PostMapping("/internal/verify")
  public Verdict verify(
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, defaultValue = "") String auth,
      @Valid @RequestBody Claim claim) {
    if (!MessageDigest.isEqual(
        ("Bearer " + identity).getBytes(StandardCharsets.UTF_8),
        auth.getBytes(StandardCharsets.UTF_8))) throw new ServiceException(HttpStatus.UNAUTHORIZED);
    sessions.verify(claim);
    return new Verdict(true);
  }
}

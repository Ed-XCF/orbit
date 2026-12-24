package io.github.orbit.session;

import io.github.orbit.ServiceCredentials;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("local")
@RequiredArgsConstructor
class IdentityController {
  private final TicketVerifier verifier;

  private final ServiceCredentials access;

  record Claim(
      @NotBlank String sandboxId,
      @NotBlank String sessionId,
      @NotBlank String runId,
      @NotBlank String userId,
      @NotBlank String audience) {}

  record Verdict(boolean allowed) {}

  @PostMapping("/internal/verify")
  public Verdict verify(HttpServletRequest request, @Valid @RequestBody Claim claim) {
    access.authenticate(request, ServiceCredentials.Caller.IDENTITY);
    verifier.verify(claim);
    return new Verdict(true);
  }
}

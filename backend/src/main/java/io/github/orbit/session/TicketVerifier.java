package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.sandbox.Engine;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

@Service
@Profile("local")
@RequiredArgsConstructor
class TicketVerifier {
  private final SessionService sessions;
  private final Engine engine;

  void verify(IdentityController.Claim claim) {
    var run = sessions.claim(claim, false);
    var command =
        new Engine.Command(run.sandboxId(), run.sessionId(), run.runId(), run.inputText());
    try {
      if (!engine.running(command)) throw new ServiceException(HttpStatus.FORBIDDEN);
    } catch (RestClientException | Engine.InvalidResponse unavailable) {
      throw new ServiceException(HttpStatus.FORBIDDEN);
    }
    // Lock and recheck after the network call. A cancellation can win while it is in flight.
    sessions.grant(claim);
  }
}

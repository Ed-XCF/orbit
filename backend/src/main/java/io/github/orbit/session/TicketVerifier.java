package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.sandbox.Engine;
import java.util.Map;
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
  private final RunTransitions transitions;

  private final AuditLog audit;

  private static String identifier(String value) {
    return value.matches("(s|r|box)_[0-9a-f]{32}") ? value : null;
  }

  void verify(IdentityController.Claim claim) {
    // The first tool call may arrive before submit returns. Use the same start
    // receipt and conditional transition as the worker, never submit again.
    sessions.pendingStart(claim).ifPresent(this::confirmStart);
    // Do not attribute unchecked identity claims to any business user.
    var c =
        new AuditLog.Context(
            null,
            null,
            identifier(claim.sessionId()),
            identifier(claim.runId()),
            identifier(claim.sandboxId()),
            null,
            null);
    audit.append(c, "IDENTITY", "TICKET_VERIFY", "REQUESTED", null, Map.of("phase", "REQUEST"));
    try {
      verifyBinding(claim);
    } catch (RuntimeException e) {
      audit.append(
          c,
          "IDENTITY",
          "TICKET_VERIFY",
          e instanceof ServiceException failure
                  && failure.getStatus().is4xxClientError()
                  && e.getCause() == null
              ? "DENIED"
              : "FAILED",
          null,
          Map.of("phase", "DECISION"));
      throw e;
    }
  }

  private void confirmStart(Run run) {
    var command =
        new Engine.Command(run.sandboxId(), run.sessionId(), run.runId(), run.inputText());
    java.util.Optional<Engine.Report> receipt;
    try {
      receipt = engine.query(command, run.internalCursor());
    } catch (RestClientException | Engine.InvalidResponse | Engine.ExecutionUnknown unavailable) {
      // Leave PREPARING untouched. The normal claim check returns a retryable conflict.
      return;
    }
    receipt
        .filter(r -> r.started() && !r.denied() && r.result() == Engine.Result.RUNNING)
        .ifPresent(r -> transitions.acknowledge(run, r));
  }

  private void verifyBinding(IdentityController.Claim claim) {
    var run = sessions.claim(claim, false);
    var command =
        new Engine.Command(run.sandboxId(), run.sessionId(), run.runId(), run.inputText());
    try {
      if (!engine.running(command)) throw new ServiceException(HttpStatus.FORBIDDEN);
    } catch (RestClientException | Engine.InvalidResponse unavailable) {
      var failure = new ServiceException(HttpStatus.FORBIDDEN);
      failure.initCause(unavailable);
      throw failure;
    }
    // Lock and recheck after the network call. A cancellation can win while it is in flight.
    sessions.grant(claim);
  }
}

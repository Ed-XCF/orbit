package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.sandbox.Engine;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.http.HttpStatus;

@Table("orbit_run")
record Run(
    @Id String runId,
    String requestId,
    long policyVersion,
    Delivery delivery,
    String sessionId,
    Status status,
    String inputText,
    String sandboxId,
    boolean dispatched,
    Engine.Result engineResult,
    long internalCursor,
    String snapshotId,
    String archiveId) {
  enum Status {
    QUEUED,
    PREPARING,
    RUNNING,
    CANCELLING,
    SAVING,
    COMPLETED,
    CANCELLED,
    FAILED;

    boolean terminal() {
      return this == COMPLETED || this == FAILED || this == CANCELLED;
    }
  }

  enum Delivery {
    PENDING,
    AVAILABLE,
    REDACTED,
    BLOCKED,
    NONE
  }

  enum Audit {
    INPUT_OBSERVED,
    OUTPUT_OBSERVED,
    INPUT_BLOCKED,
    OUTPUT_REDACTED,
    OUTPUT_BLOCKED
  }

  enum Kind {
    RUN_STARTED,
    MESSAGE_DELTA,
    RUN_COMPLETED,
    RUN_CANCELLED,
    RUN_FAILED;

    String wire() {
      return name().toLowerCase(Locale.ROOT).replace('_', '.');
    }
  }

  record View(String runId, String sessionId, Status status, Delivery delivery) {}

  static String newId() {
    return "r_" + UUID.randomUUID().toString().replace("-", "");
  }

  boolean canDispatch() {
    return status == Status.PREPARING && dispatched;
  }

  boolean matches(SessionService.Session session) {
    return sessionId.equals(session.sessionId())
        && Objects.equals(sandboxId, session.sandboxId())
        && session.blockedReason() == null;
  }

  View view() {
    return new View(runId, sessionId, status, delivery);
  }

  View replay(String input) {
    if (!inputText.equals(input)) throw new ServiceException(HttpStatus.CONFLICT);
    return view();
  }

  Status cancelTarget() {
    if (status.terminal() || status == Status.SAVING) return status;
    return dispatched ? Status.CANCELLING : Status.CANCELLED;
  }

  Kind finalEvent() {
    return switch (engineResult) {
      case COMPLETED -> Kind.RUN_COMPLETED;
      case CANCELLED -> Kind.RUN_CANCELLED;
      case FAILED -> Kind.RUN_FAILED;
      default -> throw new IllegalStateException("Still running");
    };
  }
}

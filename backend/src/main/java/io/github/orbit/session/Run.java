package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.sandbox.Engine;
import java.util.Locale;
import java.util.Objects;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.http.HttpStatus;

@Table("orbit_run")
record Run(
    @Id String runId,
    String requestId,
    long policyVersion,
    long guardVersion,
    Delivery delivery,
    String sessionId,
    Status status,
    String inputText,
    String sandboxId,
    boolean dispatched,
    Engine.Result engineResult,
    long internalCursor,
    String snapshotId,
    String archiveId,
    Long expectedLast,
    Issue issue,
    Long missingFrom) {
  enum Issue {
    EVENT_GAP,
    EXECUTION_UNKNOWN,
    SANDBOX_UNAVAILABLE,
    STORAGE_FAILURE,
    GUARD_UNAVAILABLE,
    COMMIT_FAILED
  }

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

  enum Rule {
    CREDENTIAL,
    TOPIC,
    GLOBAL,
    INTERRUPTED,
    ACCESS,
    ACCOUNT,
    BINDING,
    ISOLATION,
    CONNECT,
    MCP,
    READ,
    WRITE,
    CPU,
    MEMORY,
    PROCESSES,
    FILES,
    STORAGE,
    FILE_TYPE,
    LEGACY
  }

  enum Actor {
    SANDBOX,
    ORBIT
  }

  enum Stage {
    INPUT,
    EXECUTION,
    OUTPUT,
    TICKET
  }

  enum Audit {
    OUTPUT_RECHECK_BLOCKED,
    OUTPUT_RECHECK_REDACTED,
    TICKET_ALLOWED,
    EXECUTION_DENIED,
    EXECUTION_STOPPED,
    EXECUTION_DENY_OBSERVED,
    EXECUTION_STOP_OBSERVED,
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

  record View(String runId, String sessionId, Status status, Delivery delivery, Issue issue) {}

  boolean canDispatch() {
    return status == Status.PREPARING && dispatched && issue != Issue.EXECUTION_UNKNOWN;
  }

  boolean matches(SessionService.Session session) {
    return sessionId.equals(session.sessionId())
        && Objects.equals(sandboxId, session.sandboxId())
        && session.blockedReason() == null;
  }

  View view() {
    return new View(runId, sessionId, status, delivery, issue);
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

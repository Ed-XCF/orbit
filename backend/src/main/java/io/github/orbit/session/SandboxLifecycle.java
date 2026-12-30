package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.sandbox.SandboxCloud;
import io.github.orbit.sandbox.SandboxCloud.Instance;
import io.github.orbit.sandbox.SandboxCloud.State;
import io.github.orbit.session.SandboxBindings.Sandbox;
import io.github.orbit.session.SandboxBindings.Status;
import io.github.orbit.topic.TopicAccess;
import java.io.IOException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Profile("runtime")
@RequiredArgsConstructor
@Slf4j
class SandboxLifecycle {
  private final SandboxBindings bindings;
  private final SessionAccess access;
  private final TopicAccess topics;
  private final SandboxCloud cloud;
  private final SandboxBootstrap bootstrap;
  private final AuditLog audit;
  private final TransactionTemplate tx;
  private final Clock clock;

  private record Launch(Sandbox box, TopicAccess.Policy policy) {}

  Sandbox apply(String sessionId, String userId, boolean retry) {
    var session = access.require(sessionId, userId);
    var current = bindings.current(sessionId).map(this::reconcile);
    if (current.isPresent() && current.get().stoppedAt() == null) return reuse(current.get());
    for (int attempt = 0; attempt < 2; attempt++) {
      var launch = tx.execute(status -> reserve(session, retry));
      if (launch.isPresent()) return launch(launch.get());
      // Another application may have obtained this session's one reservation.
      var winner = bindings.current(sessionId);
      if (winner.isPresent()) return reuse(reconcile(winner.get()));
      if (attempt == 0) {
        var policy = topics.require(session.topicId(), false);
        reconcileBatch(bindings.blocked(userId, session.topicId(), policy.maxActive()));
      }
    }
    throw new ServiceException(HttpStatus.TOO_MANY_REQUESTS);
  }

  private Sandbox reuse(Sandbox box) {
    if (box.historyRestoreFailed()) throw new SandboxBindings.HistoryRestoreFailed();
    if (box.status() == Status.RUNNING)
      audit.append(
          box.context(),
          "BACKEND",
          "SANDBOX_REUSE",
          "SUCCESS",
          null,
          Map.of("generation", box.generation()));
    return box;
  }

  private Optional<Launch> reserve(SessionAccess.Session session, boolean retry) {
    String topic = session.topicId();
    var policy = topics.require(topic, true);
    access.require(session.sessionId(), session.userId());
    long memory = topics.memoryVersion(topic, session.userId());
    return bindings
        .reserve(
            session.sessionId(),
            session.userId(),
            topic,
            policy.policyVersion(),
            memory,
            policy.maxActive(),
            retry)
        .map(box -> new Launch(box, policy));
  }

  private Sandbox launch(Launch launch) {
    var box = launch.box();
    Map<String, String> env;
    try {
      env = bootstrap.prepare(box, launch.policy());
    } catch (IOException | RuntimeException failed) {
      // No create request went out. Capacity may safely be returned.
      bindings.terminate(box);
      launchFailure(box, "ORBIT", "BOOTSTRAP_FAILED");
      throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
    }
    // Do not dispatch a launch that an administrator has already resolved while
    // configuration storage was stalled.
    var current = bindings.current(box.sessionId());
    if (current.isEmpty() || !box.sandboxId().equals(current.get().sandboxId()))
      throw new ServiceException(HttpStatus.CONFLICT);
    if (current.get().stopRequested()) {
      bindings.terminate(box);
      throw new ServiceException(HttpStatus.CONFLICT);
    }
    Instance instance;
    try {
      instance = cloud.create(box.sandboxId(), launch.policy().image(), env);
    } catch (RuntimeException uncertain) {
      // Never repeat an ambiguous creation. Recover by Orbit's unique creation id.
      instance = describe(box);
    }
    var result = observe(box, instance, true);
    String outcome =
        switch (result.status()) {
          case UNKNOWN -> "UNKNOWN";
          case STOPPED, FAILED -> "FAILED";
          default -> "SUCCESS";
        };
    audit.append(
        box.context(),
        "ORBIT",
        launchAction(box),
        outcome,
        null,
        Map.of("status", result.status(), "generation", box.generation()));
    if (result.stopRequested() && result.stoppedAt() == null) return reconcile(result);
    return result;
  }

  private static String launchAction(Sandbox box) {
    return box.generation() == 1 ? "SANDBOX_CREATE" : "SANDBOX_RESTORE";
  }

  private void launchFailure(Sandbox box, String actor, String reason) {
    audit.append(
        box.context(),
        actor,
        launchAction(box),
        "FAILED",
        null,
        Map.of("generation", box.generation(), "reason", reason));
  }

  private record StopTransition(Sandbox before, Sandbox after) {}

  Sandbox stop(String id, Long failedGeneration, boolean historyFailed) {
    var change =
        tx.execute(
            status -> {
              var box = bindings.lock(id);
              if (failedGeneration != null
                  && (box.generation() != failedGeneration || box.readyAt() != null))
                throw new ServiceException(HttpStatus.CONFLICT);
              Sandbox after;
              if (box.stoppedAt() != null) {
                after =
                    failedGeneration == null ? box : bindings.recordLateFailure(id, historyFailed);
              } else {
                after = bindings.requestStop(id, failedGeneration != null, historyFailed);
              }
              return new StopTransition(box, after);
            });
    var stopped = change.after();
    if (stopped.historyRestoreFailed() && !change.before().historyRestoreFailed())
      launchFailure(stopped, "AGENT", "HISTORY_RESTORE_FAILED");
    if (stopped.stoppedAt() != null) return stopped;
    if (!change.before().stopRequested())
      audit.append(
          stopped.context(),
          failedGeneration == null ? "ADMIN" : "AGENT",
          "SANDBOX_STOP_REQUEST",
          "PENDING",
          null,
          Map.of("generation", stopped.generation()));
    return reconcile(stopped);
  }

  void confirmAbsent(String id, String reference) {
    tx.executeWithoutResult(
        status -> {
          var box = bindings.lock(id);
          if (reference.equals(box.absenceReference())) return;
          if (box.status() != Status.UNKNOWN
              || box.instanceId() != null
              || box.createdAt().plusHours(3).isAfter(OffsetDateTime.now(clock)))
            throw new ServiceException(HttpStatus.CONFLICT);
          Instance result;
          try {
            // Unlike routine reconciliation, a failed API call must never be
            // treated as a successful search that found no instance.
            result = cloud.describe(id, null);
          } catch (RuntimeException unavailable) {
            throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
          }
          if (result.instanceId() != null || result.state() != State.UNKNOWN)
            throw new ServiceException(HttpStatus.CONFLICT);
          bindings.confirmAbsent(id, reference);
          audit.append(
              box.context(),
              "ADMIN",
              "SANDBOX_CONFIRM_ABSENT",
              "SUCCESS",
              null,
              Map.of("generation", box.generation(), "reason", reference));
        });
  }

  @Scheduled(fixedDelayString = "PT15M", initialDelayString = "PT15M")
  void sweep() {
    reconcileBatch(bindings.active());
  }

  private void reconcileBatch(List<Sandbox> boxes) {
    for (var box : boxes) {
      try {
        reconcile(box);
      } catch (RuntimeException failure) {
        log.warn("Sandbox reconciliation deferred for {}", box.sandboxId());
      }
    }
  }

  private Sandbox reconcile(Sandbox box) {
    // Do not treat an in-flight start as missing just because AGS has not indexed it.
    boolean initializing =
        box.readyAt() == null
            && !box.stopRequested()
            && box.createdAt().plusMinutes(1).isAfter(OffsetDateTime.now(clock));
    if (initializing && box.instanceId() == null && box.status() == Status.STARTING) return box;
    if (box.stopRequested() && box.instanceId() == null) {
      box = observe(box, describe(box), false);
      if (box.stoppedAt() != null || box.instanceId() == null) return box;
    }
    if (box.stopRequested()) {
      try {
        cloud.stop(box.instanceId());
      } catch (RuntimeException uncertain) {
        // A timeout is not proof of termination. Confirm via describe below.
      }
    }
    var result = describe(box);
    if (initializing && result.state() == State.STOPPED) return box;
    return observe(box, result, false);
  }

  private Instance describe(Sandbox box) {
    try {
      return cloud.describe(box.sandboxId(), box.instanceId());
    } catch (RuntimeException uncertain) {
      return new Instance(box.instanceId(), State.UNKNOWN);
    }
  }

  // A delayed cloud result must not undo a newer ready/stop/reconciliation.
  private Sandbox observe(Sandbox before, Instance result, boolean creating) {
    return tx.execute(
        status -> {
          var box = bindings.lock(before.sandboxId());
          if (box.stoppedAt() != null || (!creating && !box.equals(before))) return box;
          if (box.instanceId() != null && !box.instanceId().equals(result.instanceId())) return box;
          if (result.state() == State.STOPPED) {
            bindings.terminate(box);
            audit.append(
                box.context(),
                "ORBIT",
                "SANDBOX_RECYCLE",
                "SUCCESS",
                null,
                Map.of("generation", box.generation()));
            return bindings.lock(box.sandboxId());
          }
          Status next;
          if (result.state() == State.UNKNOWN || result.instanceId() == null) next = Status.UNKNOWN;
          else if (box.stopRequested()) next = Status.STOPPING;
          else if (box.readyAt() == null) next = Status.STARTING;
          else next = result.state() == State.RUNNING ? Status.RUNNING : Status.UNKNOWN;
          if (next == box.status() && box.instanceId() != null) return box;
          return bindings.observe(box.sandboxId(), result.instanceId(), next);
        });
  }
}

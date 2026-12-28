package io.github.orbit.session;

import io.github.orbit.EngineName;
import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.sandbox.Engine;
import io.github.orbit.sandbox.SnapshotStore;
import io.github.orbit.topic.TopicAccess;
import io.github.orbit.topic.TopicAccess.Policy;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Profile({"local", "simulation"})
@Service
@RequiredArgsConstructor
class RunTransitions {
  private final SessionService sessions;
  private final RunRepository runs;
  private final SessionRepository bindings;
  private final Guardrails guards;
  private final TopicAccess topics;
  private final Engine engine;
  private final ArtifactService artifacts;
  private final MemoryHistory memory;
  private final ApplicationEventPublisher events;

  @Transactional(rollbackFor = Exception.class)
  public void checkpoint(Run run, String key) {
    var s = sessions.session(run.sessionId(), true);
    if (run.matches(s) && sessions.find(run.runId(), true).equals(run)) {
      runs.checkpoint(run.runId(), key);
      sessions.record(run, "SNAPSHOT_SAVE", "SUCCESS", Map.of("phase", "CHECKPOINT"));
    }
  }

  private final ExecutionAccess execution;
  private final ExecutionAudit executionAudit;
  private final io.github.orbit.audit.AuditLog audit;

  private void revoked(Run run) {
    sessions.check(
        run,
        run.policyVersion(),
        run.guardVersion(),
        "EXECUTION_CHECK",
        "DENIED",
        Run.Rule.ACCESS,
        Map.of("phase", "REVALIDATE", "mode", "ENFORCE"));
  }

  private ExecutionAccess.Decision permitted(SessionService.Session session, Run run) {
    var result = execution.evaluate(session, run, true);
    if (result.isPresent()) return result.get();
    revoked(run);
    runs.transition(run.runId(), Run.Status.FAILED, Run.Delivery.NONE);
    sessions.event(run.runId(), 1, Run.Kind.RUN_FAILED, null);
    return null;
  }

  @Transactional(rollbackFor = Exception.class)
  public boolean allowSubmission(Run run) {
    var session = sessions.session(run.sessionId(), true);
    if (!run.canDispatch()
        || !run.matches(session)
        || !sessions.find(run.runId(), true).equals(run)) return false;
    if (execution.evaluate(session, run, true).isPresent()) return true;
    revoked(run);
    runs.transition(run.runId(), Run.Status.CANCELLING, Run.Delivery.PENDING);
    return false;
  }

  @Transactional(rollbackFor = Exception.class)
  public void prepare(Run run) {
    var session = sessions.session(run.sessionId(), true);
    if (!sessions.find(run.runId(), true).equals(run) || session.blockedReason() != null) return;
    var decision = permitted(session, run);
    if (decision == null) return;
    if (engine.name() != session.engine()) throw new IllegalStateException("Unsupported engine");
    String box = session.sandboxId();
    if (box != null
        && session.bindingVersion() != null
        && (session.bindingVersion() != run.policyVersion()
            || !Objects.equals(session.guardVersion(), run.guardVersion()))
        && session.engine() != EngineName.SIMULATOR) {
      bindings.block(session.sessionId());
      bindings.releasing(box);
      return;
    }
    if (box == null) {
      box = session.binding();
      long memoryVersion = topics.memoryVersion(session.topicId(), session.userId());
      bindings.bind(run.sessionId(), box, run.policyVersion(), run.guardVersion(), memoryVersion);
      bindings.createBinding(
          run.sessionId(), box, run.policyVersion(), run.guardVersion(), decision.pinned().image());
    }
    recovered(run);
    runs.prepare(run.runId(), box);
  }

  @Transactional(rollbackFor = Exception.class)
  public void uncertain(Run run, Run.Issue issue, Long missing) {
    var s = sessions.session(run.sessionId(), true);
    if (run.status() != Run.Status.QUEUED && !run.matches(s)
        || !sessions.find(run.runId(), true).equals(run)) return;
    if (run.issue() == Run.Issue.EXECUTION_UNKNOWN) return;
    if (issue != run.issue() || !Objects.equals(missing, run.missingFrom())) {
      runs.problem(run.runId(), issue, missing);
      sessions.record(
          run, "RUN_RECOVER", "UNKNOWN", Map.of("reason", issue, "phase", run.status()));
    }
    if (run.sandboxId() != null
        && (issue == Run.Issue.SANDBOX_UNAVAILABLE
            || issue == Run.Issue.EXECUTION_UNKNOWN
            || issue == Run.Issue.EVENT_GAP)) bindings.unknown(run.sandboxId());
  }

  private void recovered(Run run) {
    if (run.issue() != null) {
      runs.recovered(run.runId());
      sessions.record(run, "RUN_RECOVER", "SUCCESS", Map.of("reason", run.issue()));
    }
  }

  @Transactional(rollbackFor = Exception.class)
  public Engine.Setup setup(Run run, Map<String, String> files) {
    var s = sessions.session(run.sessionId(), true);
    if (!run.matches(s) || !sessions.find(run.runId(), true).equals(run)) return null;
    var decision = permitted(s, run);
    if (decision == null) return null;
    var p = decision.pinned();
    return new Engine.Setup(
        s.sessionId(),
        s.userId(),
        s.topicId(),
        s.bindingVersion(),
        s.guardVersion(),
        s.memoryVersion(),
        decision.maxBytes(),
        decision.execution(),
        s.agentSessionId() != null,
        s.snapshotId() != null,
        p.image(),
        p.skills(),
        p.audience(),
        p.resourcesId(),
        memory.available(s, decision.current(), decision.rules()),
        files);
  }

  @Transactional(rollbackFor = Exception.class)
  public void dispatchIntent(Run run, boolean ready, boolean loadedMemory) {
    var session = sessions.session(run.sessionId(), true);
    if (!sessions.find(run.runId(), true).equals(run)
        || session.blockedReason() != null
        || !run.sandboxId().equals(session.sandboxId())) return;
    if (permitted(session, run) == null) return;
    if (!ready) {
      sessions.record(run, "SANDBOX_INIT", "FAILED", Map.of());
      bindings.block(session.sessionId());
      bindings.releasing(run.sandboxId());
      runs.transition(run.runId(), Run.Status.FAILED, Run.Delivery.NONE);
      sessions.event(run.runId(), 1, Run.Kind.RUN_FAILED, null);
      return;
    }
    recovered(run);
    bindings.ready(run.sandboxId());
    if (session.agentSessionId() != null)
      sessions.record(run, "SANDBOX_REUSE", "SUCCESS", Map.of());
    else {
      sessions.record(run, "SANDBOX_CREATE", "SUCCESS", Map.of());
      if (session.snapshotId() != null) {
        sessions.record(run, "SNAPSHOT_RESTORE", "SUCCESS", Map.of());
        sessions.record(run, "SANDBOX_RESUME", "SUCCESS", Map.of());
        sessions.record(run, "SESSION_RESUME", "SUCCESS", Map.of());
      }
      sessions.record(run, "SANDBOX_INIT", "SUCCESS", Map.of());
      if (loadedMemory)
        sessions.record(run, "MEMORY_LOAD", "SUCCESS", Map.of("version", session.memoryVersion()));
    }
    bindings.initialized(run.sandboxId());
    runs.markDispatched(run.runId());
  }

  @Transactional(rollbackFor = Exception.class)
  public void acknowledge(Run run, Engine.Report report) {
    var session = sessions.session(run.sessionId(), true);
    if (!run.matches(session) || !sessions.find(run.runId(), true).equals(run)) return;
    recovered(run);
    bindings.ready(run.sandboxId());
    if (report.denied() && !executionAudit.denialRecorded(run)) executionAudit.denial(run, report);
    if (run.status() == Run.Status.CANCELLING && report.result() == Engine.Result.CANCELLED)
      sessions.record(run, "SANDBOX_STOP", "SUCCESS", Map.of("phase", "RUN"));
    if (!report.started() && report.result() == Engine.Result.CANCELLED) {
      runs.transition(run.runId(), Run.Status.CANCELLED, Run.Delivery.NONE);
      sessions.event(run.runId(), 1, Run.Kind.RUN_CANCELLED, null);
      return;
    }
    if (run.status() == Run.Status.PREPARING)
      sessions.event(run.runId(), 1, Run.Kind.RUN_STARTED, null);
    if (report.result() == Engine.Result.RUNNING) {
      if (run.status() != Run.Status.CANCELLING
          && (report.denied() || execution.evaluate(session, run, true).isEmpty())) {
        if (!report.denied()) revoked(run);
        sessions.record(
            run,
            "RUN_CANCEL",
            "SUCCESS",
            Map.of("reason", report.denied() ? "VIOLATION" : "ACCESS"));
        runs.transition(run.runId(), Run.Status.CANCELLING, Run.Delivery.PENDING);
      } else if (run.status() == Run.Status.PREPARING) {
        runs.progress(run.runId(), report.lastEventId());
        runs.transition(run.runId(), Run.Status.RUNNING, Run.Delivery.PENDING);
      }
      return;
    }
    runs.saving(run.runId(), report.result(), report.lastEventId());
  }

  record Review(
      Guardrails.Rules rules,
      Optional<Policy> policy,
      boolean observedTopic,
      boolean observedGlobal,
      Run.Rule reason,
      Run.Delivery delivery,
      String visible,
      String metadata) {}

  Review inspect(Run run, SessionService.Session session, SnapshotStore.Snapshot snapshot) {
    var rules = guards.current(false);
    var policy = topics.lookup(session.topicId(), false);
    String output = snapshot.output();
    Run.Rule reason = null;
    if (run.engineResult() != Engine.Result.COMPLETED) reason = Run.Rule.INTERRUPTED;
    else if (policy.isEmpty()) reason = Run.Rule.ACCESS;
    else if (guards.reject(output)) reason = Run.Rule.CREDENTIAL;
    else if (policy.get().blocked(output)) reason = Run.Rule.TOPIC;
    else if (rules.deniesOutput(output)) reason = Run.Rule.GLOBAL;
    boolean blocked = reason != null;
    String visible = guards.display(output, blocked);
    var delivery =
        output.isEmpty()
            ? Run.Delivery.NONE
            : blocked
                ? Run.Delivery.BLOCKED
                : visible.equals(output) ? Run.Delivery.AVAILABLE : Run.Delivery.REDACTED;
    String metadata =
        run.engineResult() == Engine.Result.COMPLETED && policy.isPresent()
            ? artifacts.describe(snapshot.files(), policy.get(), rules, blocked)
            : null;
    return new Review(
        rules,
        policy,
        policy.filter(p -> p.observesOutput(output)).isPresent(),
        rules.observesOutput(output),
        reason,
        delivery,
        visible,
        metadata);
  }

  @Transactional(rollbackFor = Exception.class)
  public void finish(Run run, SnapshotStore.Upload upload, Review review) {
    var session = sessions.session(run.sessionId(), true);
    if (!run.matches(session) || !sessions.find(run.runId(), true).equals(run)) return;
    var policy = topics.lookup(session.topicId(), true);
    var rules = guards.current(true);
    // Recheck the exact policy snapshot under lock. On change the next poll
    // evaluates the uploaded manifest again without re-running the instruction.
    if (!review.rules().equals(rules) || !review.policy().equals(policy)) return;
    long version = policy.map(Policy::policyVersion).orElse(run.policyVersion());
    policy.ifPresent(
        current ->
            executionAudit.observe(
                run, session.topicId(), current, rules, upload.snapshot().probes()));
    if (review.observedTopic()) {
      long candidate = policy.orElseThrow().observeVersion();
      sessions.check(
          run,
          candidate,
          rules.version(),
          "OUTPUT_CHECK",
          "OBSERVED",
          Run.Rule.TOPIC,
          SessionService.observation("TOPIC", candidate, review.delivery()));
    }
    if (review.observedGlobal())
      sessions.check(
          run,
          version,
          rules.observeVersion(),
          "OUTPUT_CHECK",
          "OBSERVED",
          Run.Rule.GLOBAL,
          SessionService.observation("GLOBAL", rules.observeVersion(), review.delivery()));
    int next = runs.cursor(run.runId()) + 1;
    if (review.delivery() != Run.Delivery.NONE) {
      sessions.event(run.runId(), next++, Run.Kind.MESSAGE_DELTA, review.visible());
      String result =
          switch (review.delivery()) {
            case BLOCKED -> "DENIED";
            case REDACTED -> "REDACTED";
            default -> "ALLOWED";
          };
      sessions.check(
          run,
          version,
          rules.version(),
          "OUTPUT_CHECK",
          result,
          review.delivery() == Run.Delivery.REDACTED ? Run.Rule.ACCOUNT : review.reason(),
          Map.of("mode", "ENFORCE"));
    }
    bindings.ready(run.sandboxId());
    if (review.metadata() != null) {
      runs.register(run.runId(), review.metadata());
      var c = sessions.context(session, run).versions(version, rules.version());
      for (var entry : runs.artifacts(run.runId()))
        audit.append(
            c,
            "ORBIT",
            "ARTIFACT_CREATE",
            "SUCCESS",
            null,
            Map.of("artifact_id", entry.artifactId(), "delivery", entry.delivery()));
    }
    sessions.record(run, "SNAPSHOT_SAVE", "SUCCESS", Map.of("phase", "FINAL"));
    if (run.issue() != null) recovered(run);
    bindings.commitSnapshot(run.sessionId(), upload.key());
    runs.finish(run.runId(), review.delivery(), upload.snapshot().lastEventId(), upload.key());
    sessions.event(run.runId(), next, run.finalEvent(), null);
    if (review.reason() == null) events.publishEvent(new MemoryHistory.Completed(run.runId()));
  }
}

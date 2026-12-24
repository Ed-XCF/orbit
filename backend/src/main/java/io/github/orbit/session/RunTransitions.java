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
    if (run.matches(s) && sessions.find(run.runId(), true).equals(run))
      runs.checkpoint(run.runId(), key);
  }

  private final ExecutionAccess execution;
  private final ExecutionAudit executionAudit;

  private ExecutionAccess.Decision permitted(SessionService.Session session, Run run) {
    var result = execution.evaluate(session, run, true);
    if (result.isPresent()) return result.get();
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
    if (issue != run.issue() || !Objects.equals(missing, run.missingFrom()))
      runs.problem(run.runId(), issue, missing);
    if (run.sandboxId() != null
        && (issue == Run.Issue.SANDBOX_UNAVAILABLE
            || issue == Run.Issue.EXECUTION_UNKNOWN
            || issue == Run.Issue.EVENT_GAP)) bindings.unknown(run.sandboxId());
  }

  private void recovered(Run run) {
    if (run.issue() != null) runs.recovered(run.runId());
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
  public void dispatchIntent(Run run, boolean ready) {
    var session = sessions.session(run.sessionId(), true);
    if (!sessions.find(run.runId(), true).equals(run)
        || session.blockedReason() != null
        || !run.sandboxId().equals(session.sandboxId())) return;
    if (permitted(session, run) == null) return;
    if (!ready) {
      bindings.block(session.sessionId());
      bindings.releasing(run.sandboxId());
      runs.transition(run.runId(), Run.Status.FAILED, Run.Delivery.NONE);
      sessions.event(run.runId(), 1, Run.Kind.RUN_FAILED, null);
      return;
    }
    recovered(run);
    bindings.ready(run.sandboxId());
    bindings.initialized(run.sandboxId());
    runs.markDispatched(run.runId());
  }

  @Transactional(rollbackFor = Exception.class)
  public void acknowledge(Run run, Engine.Report report) {
    var session = sessions.session(run.sessionId(), true);
    if (!run.matches(session) || !sessions.find(run.runId(), true).equals(run)) return;
    recovered(run);
    bindings.ready(run.sandboxId());
    if (report.result() != Engine.Result.RUNNING && report.denied())
      executionAudit.denial(run, report);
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
    if (review.observedTopic())
      sessions.audit(
          session.sessionId(),
          run.runId(),
          policy.orElseThrow().observeVersion(),
          rules.version(),
          Run.Audit.OUTPUT_OBSERVED,
          Run.Rule.TOPIC);
    if (review.observedGlobal())
      sessions.audit(
          session.sessionId(),
          run.runId(),
          version,
          rules.observeVersion(),
          Run.Audit.OUTPUT_OBSERVED,
          Run.Rule.GLOBAL);
    int next = runs.cursor(run.runId()) + 1;
    if (review.delivery() != Run.Delivery.NONE) {
      sessions.event(run.runId(), next++, Run.Kind.MESSAGE_DELTA, review.visible());
      if (review.delivery() == Run.Delivery.BLOCKED)
        sessions.audit(
            session.sessionId(),
            run.runId(),
            version,
            rules.version(),
            Run.Audit.OUTPUT_BLOCKED,
            review.reason());
      if (review.delivery() == Run.Delivery.REDACTED)
        sessions.audit(
            session.sessionId(),
            run.runId(),
            version,
            rules.version(),
            Run.Audit.OUTPUT_REDACTED,
            Run.Rule.ACCOUNT);
    }
    bindings.ready(run.sandboxId());
    if (review.metadata() != null) runs.register(run.runId(), review.metadata());
    bindings.commitSnapshot(run.sessionId(), upload.key());
    runs.finish(run.runId(), review.delivery(), upload.snapshot().lastEventId(), upload.key());
    sessions.event(run.runId(), next, run.finalEvent(), null);
    if (review.reason() == null) events.publishEvent(new MemoryHistory.Completed(run.runId()));
  }
}

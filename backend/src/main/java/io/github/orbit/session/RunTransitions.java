package io.github.orbit.session;

import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.sandbox.Engine;
import io.github.orbit.topic.TopicAccess;
import io.github.orbit.topic.TopicAccess.Policy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@org.springframework.context.annotation.Profile({"local", "simulation"})
@Service
@RequiredArgsConstructor
class RunTransitions {
  private final SessionService sessions;
  private final RunRepository runs;
  private final SessionRepository bindings;
  private final Guardrails guards;
  private final TopicAccess topics;
  private final Engine engine;

  @Transactional(rollbackFor = Exception.class)
  public void checkpoint(Run run, String key) {
    var s = sessions.session(run.sessionId(), true);
    if (run.matches(s) && sessions.find(run.runId(), true).equals(run))
      runs.checkpoint(run.runId(), key);
  }

  private boolean authorized(SessionService.Session session, Run run) {
    return topics
        .lookup(session.topicId(), session.userId(), true)
        .filter(p -> p.policyVersion() == run.policyVersion())
        .isPresent();
  }

  private boolean permitted(SessionService.Session session, Run run) {
    if (authorized(session, run)) return true;
    runs.transition(run.runId(), Run.Status.FAILED, Run.Delivery.NONE);
    sessions.event(run.runId(), 1, Run.Kind.RUN_FAILED, null);
    return false;
  }

  @Transactional(rollbackFor = Exception.class)
  public boolean allowSubmission(Run run) {
    var session = sessions.session(run.sessionId(), true);
    if (!run.canDispatch()
        || !run.matches(session)
        || !sessions.find(run.runId(), true).equals(run)) return false;
    if (authorized(session, run)) return true;
    runs.transition(run.runId(), Run.Status.CANCELLING, Run.Delivery.PENDING);
    return false;
  }

  @Transactional(rollbackFor = Exception.class)
  public void prepare(Run run) {
    var session = sessions.session(run.sessionId(), true);
    if (!sessions.find(run.runId(), true).equals(run) || session.blockedReason() != null) return;
    if (!permitted(session, run)) return;
    if (!session.engine().equals(engine.name()))
      throw new IllegalStateException("Unsupported engine");
    String box = session.sandboxId();
    if (box != null
        && session.bindingVersion() != null
        && session.bindingVersion() != run.policyVersion()
        && !"simulator".equals(session.engine())) {
      bindings.block(session.sessionId());
      bindings.releasing(box);
      return;
    }
    if (box == null) {
      box = session.binding();
      var policy = topics.require(session.topicId(), session.userId(), true);
      bindings.bind(run.sessionId(), box, policy.policyVersion(), policy.memoryVersion());
      bindings.createBinding(run.sessionId(), box);
    }
    runs.prepare(run.runId(), box);
  }

  @Transactional(rollbackFor = Exception.class)
  public void uncertain(Run run) {
    var s = sessions.session(run.sessionId(), true);
    if (run.sandboxId() != null && run.matches(s) && sessions.find(run.runId(), true).equals(run))
      bindings.unknown(run.sandboxId());
  }

  @Transactional(rollbackFor = Exception.class)
  public Engine.Setup setup(Run run, java.util.Map<String, String> files) {
    var s = sessions.session(run.sessionId(), true);
    if (!run.matches(s) || !sessions.find(run.runId(), true).equals(run) || !permitted(s, run))
      return null;
    var p = topics.require(s.topicId(), s.userId(), true);
    return new Engine.Setup(
        s.sessionId(),
        s.userId(),
        s.topicId(),
        s.bindingVersion(),
        p.image(),
        p.skills(),
        p.audience(),
        topics.memory(s.topicId(), s.userId(), s.memoryVersion()),
        files);
  }

  @Transactional(rollbackFor = Exception.class)
  public void dispatchIntent(Run run, boolean ready) {
    var session = sessions.session(run.sessionId(), true);
    if (!sessions.find(run.runId(), true).equals(run)
        || session.blockedReason() != null
        || !run.sandboxId().equals(session.sandboxId())) return;
    if (!permitted(session, run)) return;
    if (!ready) {
      bindings.block(session.sessionId());
      bindings.releasing(run.sandboxId());
      runs.transition(run.runId(), Run.Status.FAILED, Run.Delivery.NONE);
      sessions.event(run.runId(), 1, Run.Kind.RUN_FAILED, null);
      return;
    }
    bindings.ready(run.sandboxId());
    bindings.initialized(run.sandboxId());
    runs.markDispatched(run.runId());
  }

  @Transactional(rollbackFor = Exception.class)
  public void acknowledge(Run run, Engine.Report report) {
    var session = sessions.session(run.sessionId(), true);
    if (!run.matches(session) || !sessions.find(run.runId(), true).equals(run)) return;
    bindings.ready(run.sandboxId());
    if (!report.started() && report.result() == Engine.Result.CANCELLED) {
      runs.transition(run.runId(), Run.Status.CANCELLED, Run.Delivery.NONE);
      sessions.event(run.runId(), 1, Run.Kind.RUN_CANCELLED, null);
      return;
    }
    if (run.status() == Run.Status.PREPARING)
      sessions.event(run.runId(), 1, Run.Kind.RUN_STARTED, null);
    if (report.result() == Engine.Result.RUNNING) {
      if (run.status() == Run.Status.PREPARING) {
        runs.progress(run.runId(), report.lastEventId());
        runs.transition(run.runId(), Run.Status.RUNNING, Run.Delivery.PENDING);
      }
      return;
    }
    runs.saving(run.runId(), report.result());
  }

  @Transactional(rollbackFor = Exception.class)
  public void finish(Run run, String snapshot, String output, long last) {
    var session = sessions.session(run.sessionId(), true);
    if (!sessions.find(run.runId(), true).equals(run)
        || !run.sandboxId().equals(session.sandboxId())) return;
    Policy policy =
        topics
            .lookup(session.topicId(), session.userId(), true)
            .orElse(
                new Policy(
                    session.engine(),
                    run.policyVersion(),
                    true,
                    null,
                    null,
                    null,
                    null,
                    null,
                    false,
                    0));
    boolean blocked = policy.blocked(output) || guards.reject(output);
    if (policy.observesOutput(output))
      sessions.audit(session.sessionId(), run.runId(), policy, Run.Audit.OUTPUT_OBSERVED);
    String visible = guards.display(output, blocked);
    var delivery =
        output.isEmpty()
            ? Run.Delivery.NONE
            : blocked
                ? Run.Delivery.BLOCKED
                : visible.equals(output) ? Run.Delivery.AVAILABLE : Run.Delivery.REDACTED;
    int next = runs.cursor(run.runId()) + 1;
    if (!output.isEmpty()) {
      sessions.event(run.runId(), next++, Run.Kind.MESSAGE_DELTA, visible);
      if (!visible.equals(output))
        sessions.audit(
            session.sessionId(),
            run.runId(),
            policy,
            blocked ? Run.Audit.OUTPUT_BLOCKED : Run.Audit.OUTPUT_REDACTED);
    }
    bindings.ready(run.sandboxId());
    bindings.commitSnapshot(run.sessionId(), snapshot);
    runs.finish(run.runId(), delivery, last, snapshot);
    sessions.event(run.runId(), next, run.finalEvent(), null);
  }
}

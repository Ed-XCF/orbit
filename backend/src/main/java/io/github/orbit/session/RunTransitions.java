package io.github.orbit.session;

import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.sandbox.Engine;
import io.github.orbit.topic.TopicAccess;
import io.github.orbit.topic.TopicAccess.Policy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class RunTransitions {
  private final SessionService sessions;
  private final RunRepository runs;
  private final SessionRepository bindings;
  private final Guardrails guards;
  private final TopicAccess topics;

  private boolean permitted(SessionService.Session session, Run run) {
    if (topics.lookup(session.topicId(), session.userId(), true).isPresent()) return true;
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
    if (topics.lookup(session.topicId(), session.userId(), true).isPresent()) return true;
    runs.transition(run.runId(), Run.Status.CANCELLING, Run.Delivery.PENDING);
    return false;
  }

  @Transactional(rollbackFor = Exception.class)
  public void prepare(Run run) {
    var session = sessions.session(run.sessionId(), true);
    if (!sessions.find(run.runId(), true).equals(run) || session.blockedReason() != null) return;
    if (!permitted(session, run)) return;
    if (!session.engine().equals("simulator"))
      throw new IllegalStateException("Unsupported engine");
    String box = session.sandboxId();
    if (box == null) {
      box = session.binding();
      bindings.bind(run.sessionId(), box);
    }
    runs.prepare(run.runId(), box);
  }

  @Transactional(rollbackFor = Exception.class)
  public void dispatchIntent(Run run) {
    var session = sessions.session(run.sessionId(), true);
    if (!sessions.find(run.runId(), true).equals(run)
        || session.blockedReason() != null
        || !run.sandboxId().equals(session.sandboxId())) return;
    if (!permitted(session, run)) return;
    runs.markDispatched(run.runId());
  }

  @Transactional(rollbackFor = Exception.class)
  public void acknowledge(Run run, Engine.Report report) {
    var session = sessions.session(run.sessionId(), true);
    if (!run.matches(session) || !sessions.find(run.runId(), true).equals(run)) return;
    if (!report.started() && report.result() == Engine.Result.CANCELLED) {
      runs.transition(run.runId(), Run.Status.CANCELLED, Run.Delivery.NONE);
      sessions.event(run.runId(), 1, Run.Kind.RUN_CANCELLED, null);
      return;
    }
    if (run.status() == Run.Status.PREPARING)
      sessions.event(run.runId(), 1, Run.Kind.RUN_STARTED, null);
    if (report.result() == Engine.Result.RUNNING) {
      if (run.status() == Run.Status.PREPARING)
        runs.transition(run.runId(), Run.Status.RUNNING, Run.Delivery.PENDING);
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
            .orElse(new Policy(session.engine(), run.policyVersion(), true));
    boolean blocked = policy.blockOutput() || guards.reject(output);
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
    bindings.commitSnapshot(run.sessionId(), snapshot);
    runs.finish(run.runId(), delivery, last, snapshot);
    sessions.event(run.runId(), next, run.finalEvent(), null);
  }
}

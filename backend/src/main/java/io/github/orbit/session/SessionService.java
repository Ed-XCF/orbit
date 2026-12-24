package io.github.orbit.session;

import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.topic.TopicAccess;
import io.github.orbit.topic.TopicAccess.Policy;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class SessionService {
  private final RunRepository runs;
  private final SessionRepository sessions;
  private final TopicAccess topics;
  private final Guardrails guards;

  @org.springframework.beans.factory.annotation.Value("${orbit.max-active:32}")
  private int maximum;

  @org.springframework.beans.factory.annotation.Value("${orbit.max-per-user:4}")
  private int perUser;

  @Table("orbit_session")
  record Session(
      @Id String sessionId,
      String topicId,
      String userId,
      String engine,
      String sandboxId,
      String snapshotId,
      Block blockedReason,
      Long bindingVersion,
      Long memoryVersion,
      String agentSessionId) {
    static String newId() {
      return id("s");
    }

    String binding() {
      return sandboxId == null ? id("box") : sandboxId;
    }
  }

  enum Block {
    RELEASING
  }

  void verify(IdentityController.Claim claim) {
    var state =
        sessions
            .verify(
                claim.sessionId(),
                claim.runId(),
                claim.userId(),
                claim.sandboxId(),
                claim.audience())
            .orElseThrow(() -> new ServiceException(NOT_FOUND));
    if (state == Run.Status.PREPARING) throw new ServiceException(CONFLICT);
    if (state != Run.Status.RUNNING)
      throw new ServiceException(org.springframework.http.HttpStatus.FORBIDDEN);
  }

  record Created(String sessionId) {}

  record Admission(Run.View view, boolean fresh, boolean rejected) {}

  static String id(String prefix) {
    return prefix + "_" + UUID.randomUUID().toString().replace("-", "");
  }

  @Transactional(rollbackFor = Exception.class)
  public Created create(String user, String topic) {
    var policy = topics.require(topic, user, true);
    String session = Session.newId();
    sessions.create(session, user, topic, policy.engine());
    return new Created(session);
  }

  Session session(String id, boolean lock) {
    return (lock ? sessions.lock(id) : sessions.read(id))
        .orElseThrow(() -> new ServiceException(NOT_FOUND));
  }

  Policy authorize(Session session, String user, boolean lock) {
    if (!session.userId().equals(user)) throw new ServiceException(NOT_FOUND);
    return topics.require(session.topicId(), user, lock);
  }

  @Transactional(rollbackFor = Exception.class)
  public Admission submit(String user, String id, String key, String input) {
    var session = session(id, true);
    var policy = authorize(session, user, true);
    var previous = runs.previous(id, key);
    if (previous.isPresent()) return new Admission(previous.get().replay(input), false, false);
    if (guards.reject(input) || policy.deniesInput(input)) {
      audit(id, null, policy, Run.Audit.INPUT_BLOCKED);
      return new Admission(null, false, true);
    }
    if (session.blockedReason() != null
        || runs.busy(id)
        || (session.sandboxId() != null && sessions.isUnknown(session.sandboxId())))
      throw new ServiceException(CONFLICT);
    runs.quotaLock();
    if (runs.exhausted(user, maximum, perUser))
      throw new ServiceException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS);
    String run = Run.newId();
    runs.admit(run, id, MDC.get("requestId"), key, input, policy.policyVersion());
    if (policy.observesInput(input)) audit(id, run, policy, Run.Audit.INPUT_OBSERVED);
    return new Admission(
        new Run.View(run, id, Run.Status.QUEUED, Run.Delivery.PENDING), true, false);
  }

  void audit(String id, String run, Policy policy, Run.Audit action) {
    runs.audit(MDC.get("requestId"), id, run, policy.policyVersion(), action);
  }

  Run find(String run, boolean lock) {
    return (lock ? runs.lock(run) : runs.read(run))
        .orElseThrow(() -> new ServiceException(NOT_FOUND));
  }

  Policy currentPolicy(Run run, String user) {
    return authorize(session(run.sessionId(), false), user, false);
  }

  Run read(String user, String run) {
    var current = find(run, false);
    authorize(session(current.sessionId(), false), user, false);
    return current;
  }

  @Transactional(rollbackFor = Exception.class)
  public Run.View cancel(String user, String run) {
    var session = session(find(run, false).sessionId(), true);
    authorize(session, user, true);
    var current = find(run, true);
    var target = current.cancelTarget();
    if (current.status() != target) {
      runs.transition(run, target, target.terminal() ? Run.Delivery.NONE : Run.Delivery.PENDING);
      if (target == Run.Status.CANCELLED) event(run, 1, Run.Kind.RUN_CANCELLED, null);
    }
    return find(run, false).view();
  }

  void event(String run, int sequence, Run.Kind kind, String content) {
    runs.append(run, sequence, kind, content);
  }
}

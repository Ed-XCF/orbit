package io.github.orbit.session;

import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import io.github.orbit.EngineName;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.topic.TopicAccess;
import io.github.orbit.topic.TopicAccess.Policy;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@EnableConfigurationProperties(SessionSettings.class)
@RequiredArgsConstructor
class SessionService {
  private final RunRepository runs;
  private final SessionRepository sessions;
  private final TopicAccess topics;
  private final Guardrails guards;

  private final SessionSettings settings;

  @Table("orbit_session")
  record Session(
      @Id String sessionId,
      String topicId,
      String userId,
      EngineName engine,
      String sandboxId,
      String snapshotId,
      Block blockedReason,
      Long bindingVersion,
      Long guardVersion,
      Long memoryVersion,
      String agentSessionId) {
    static String newId() {
      return id("s");
    }

    void requireOwner(String user) {
      if (!userId.equals(user)) throw new ServiceException(NOT_FOUND);
    }

    String binding() {
      return sandboxId == null ? id("box") : sandboxId;
    }
  }

  enum Block {
    RELEASING
  }

  private final ExecutionAccess execution;

  Run claim(IdentityController.Claim claim, boolean lock) {
    var session = session(claim.sessionId(), lock);
    session.requireOwner(claim.userId());
    if (!claim.sandboxId().equals(session.sandboxId()) || session.blockedReason() != null)
      throw new ServiceException(HttpStatus.FORBIDDEN);
    var run =
        (lock ? runs.lock(claim.runId()) : runs.read(claim.runId()))
            .filter(r -> r.matches(session) && r.dispatched())
            .orElseThrow(() -> new ServiceException(HttpStatus.FORBIDDEN));
    if (execution
        .evaluate(session, run, lock)
        .filter(d -> d.pinned().includes(claim.audience()))
        .isEmpty()) throw new ServiceException(HttpStatus.FORBIDDEN);
    if (run.status() == Run.Status.PREPARING && run.canDispatch())
      throw new ServiceException(CONFLICT);
    if (run.status() != Run.Status.RUNNING
        || !sessions.readyFor(
            claim.sandboxId(), session.sessionId(), run.policyVersion(), run.guardVersion()))
      throw new ServiceException(HttpStatus.FORBIDDEN);
    return run;
  }

  @Transactional(rollbackFor = Exception.class)
  public void grant(IdentityController.Claim claim) {
    var run = claim(claim, true);
    audit(
        run.sessionId(),
        run.runId(),
        run.policyVersion(),
        run.guardVersion(),
        Run.Audit.TICKET_ALLOWED,
        Run.Rule.BINDING);
  }

  record Created(String sessionId) {}

  record Admission(Run.View view, boolean fresh, boolean rejected) {}

  static String id(String prefix) {
    return prefix + "_" + UUID.randomUUID().toString().replace("-", "");
  }

  @Transactional(rollbackFor = Exception.class)
  public Created create(String user, String topic) {
    var policy = topics.require(topic, true);
    String session = Session.newId();
    sessions.create(session, user, topic, policy.engine());
    return new Created(session);
  }

  Session session(String id, boolean lock) {
    return (lock ? sessions.lock(id) : sessions.read(id))
        .orElseThrow(() -> new ServiceException(NOT_FOUND));
  }

  Policy authorize(Session session, String user, boolean lock) {
    session.requireOwner(user);
    return topics.require(session.topicId(), lock);
  }

  @Transactional(rollbackFor = Exception.class)
  public Admission submit(String user, String id, String key, String input) {
    var session = session(id, true);
    var policy = authorize(session, user, true);
    var previous = runs.previous(id, key);
    if (previous.isPresent()) return new Admission(previous.get().replay(input), false, false);
    var rules = guards.current(true);
    if (policy.engine() != EngineName.SIMULATOR
        && !policy.audience().isEmpty()
        && rules.allowedTargets(policy.audience()).isEmpty())
      throw new ServiceException(HttpStatus.FORBIDDEN);
    if (guards.reject(input) || policy.deniesInput(input) || rules.deniesInput(input)) {
      audit(
          id,
          null,
          policy.policyVersion(),
          rules.version(),
          Run.Audit.INPUT_BLOCKED,
          guards.reject(input)
              ? Run.Rule.CREDENTIAL
              : policy.deniesInput(input) ? Run.Rule.TOPIC : Run.Rule.GLOBAL);
      return new Admission(null, false, true);
    }
    if (session.blockedReason() != null
        || runs.busy(id)
        || (session.sandboxId() != null && sessions.isUnknown(session.sandboxId())))
      throw new ServiceException(CONFLICT);
    runs.quotaLock();
    if (runs.exhausted(
        user,
        session.topicId(),
        Math.min(settings.maxActive(), rules.maxActive()),
        Math.min(settings.maxPerUser(), rules.maxPerUser()),
        Math.min(policy.maxActive(), rules.maxPerTopic())))
      throw new ServiceException(HttpStatus.TOO_MANY_REQUESTS);
    String run = id("r");
    runs.admit(run, id, MDC.get("requestId"), key, input, policy.policyVersion(), rules.version());
    if (policy.observesInput(input))
      audit(
          id,
          run,
          policy.observeVersion(),
          rules.version(),
          Run.Audit.INPUT_OBSERVED,
          Run.Rule.TOPIC);
    if (rules.observesInput(input))
      audit(
          id,
          run,
          policy.policyVersion(),
          rules.observeVersion(),
          Run.Audit.INPUT_OBSERVED,
          Run.Rule.GLOBAL);
    return new Admission(
        new Run.View(run, id, Run.Status.QUEUED, Run.Delivery.PENDING, null), true, false);
  }

  void audit(String id, String run, long version, long guard, Run.Audit action, Run.Rule rule) {
    runs.audit(MDC.get("requestId"), id, run, version, guard, action, rule);
  }

  @Transactional(rollbackFor = Exception.class)
  public void reevaluated(Run run, Policy policy, Guardrails.Rules rules, Run.Rule rule) {
    var action =
        rule == Run.Rule.ACCOUNT
            ? Run.Audit.OUTPUT_RECHECK_REDACTED
            : Run.Audit.OUTPUT_RECHECK_BLOCKED;
    audit(run.sessionId(), run.runId(), policy.policyVersion(), rules.version(), action, rule);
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

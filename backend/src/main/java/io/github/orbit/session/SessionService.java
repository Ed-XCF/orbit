package io.github.orbit.session;

import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import io.github.orbit.EngineName;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.topic.TopicAccess;
import io.github.orbit.topic.TopicAccess.Policy;
import java.util.Map;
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
  private final AuditLog audit;
  private final RunRepository runs;

  void requireTopics(java.util.List<String> ids) {
    topics.requireAll(ids);
  }

  AuditLog.Context context(Session s, Run run) {
    return new AuditLog.Context(
        s.topicId(),
        s.userId(),
        s.sessionId(),
        run.runId(),
        run.sandboxId(),
        run.policyVersion(),
        run.guardVersion(),
        run.requestId());
  }

  void record(Run run, String action, String outcome, Map<String, ?> detail) {
    audit.append(
        context(session(run.sessionId(), false), run), "ORBIT", action, outcome, null, detail);
  }

  void delivery(Run run, String channel, String outcome, EventStream.CheckedDelivery delivery) {
    if (delivery != null)
      check(
          run,
          delivery.policyVersion(),
          delivery.guardVersion(),
          "OUTPUT_DELIVER",
          outcome,
          null,
          Map.of("channel", channel, "delivery", delivery.decision()));
  }

  void check(
      Run run,
      long policy,
      long guard,
      String action,
      String outcome,
      Run.Rule rule,
      Map<String, ?> detail) {
    audit.append(
        context(session(run.sessionId(), false), run).versions(policy, guard),
        "ORBIT",
        action,
        outcome,
        rule,
        detail);
  }

  void submissionFailed(String user, String id, HttpStatus status) {
    // The admission transaction has already rolled back. Never attach a foreign session to the
    // caller.
    var owned = sessions.read(id).filter(s -> s.userId().equals(user));
    var c =
        owned
            .map(s -> new AuditLog.Context(s.topicId(), user, id, null, null, null, null, null))
            .orElseGet(() -> new AuditLog.Context(null, null, null, null, null, null, null, null));
    audit.append(
        c,
        "BACKEND",
        "RUN_SUBMIT",
        status.is4xxClientError() ? "DENIED" : "FAILED",
        null,
        Map.of("reason", status.name()));
  }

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
    audit.append(
        context(session(run.sessionId(), false), run),
        "IDENTITY",
        "TICKET_VERIFY",
        "ALLOWED",
        null,
        Map.of("phase", "DECISION", "audience", claim.audience()));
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
    audit.append(
        new AuditLog.Context(topic, user, session, null, null, policy.policyVersion(), null, null),
        "BACKEND",
        "SESSION_CREATE",
        "SUCCESS",
        null,
        Map.of());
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
      var rejected =
          new AuditLog.Context(
              session.topicId(),
              user,
              id,
              null,
              null,
              policy.policyVersion(),
              rules.version(),
              null);
      audit.append(
          rejected,
          "ORBIT",
          "INPUT_CHECK",
          "DENIED",
          guards.reject(input)
              ? Run.Rule.CREDENTIAL
              : policy.deniesInput(input) ? Run.Rule.TOPIC : Run.Rule.GLOBAL,
          Map.of("mode", "ENFORCE"));
      audit.append(rejected, "BACKEND", "RUN_SUBMIT", "DENIED", null, Map.of());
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
    var accepted =
        new AuditLog.Context(
            session.topicId(), user, id, run, null, policy.policyVersion(), rules.version(), null);
    audit.append(accepted, "BACKEND", "RUN_SUBMIT", "SUCCESS", null, Map.of());
    audit.append(accepted, "ORBIT", "INPUT_CHECK", "ALLOWED", null, Map.of("mode", "ENFORCE"));
    if (policy.observesInput(input))
      audit.append(
          accepted.versions(policy.observeVersion(), rules.version()),
          "ORBIT",
          "INPUT_CHECK",
          "OBSERVED",
          Run.Rule.TOPIC,
          observation("TOPIC", policy.observeVersion(), "ALLOW"));
    if (rules.observesInput(input))
      audit.append(
          accepted.versions(policy.policyVersion(), rules.observeVersion()),
          "ORBIT",
          "INPUT_CHECK",
          "OBSERVED",
          Run.Rule.GLOBAL,
          observation("GLOBAL", rules.observeVersion(), "ALLOW"));
    audit.append(accepted, "ORBIT", "RUN_QUEUE", "SUCCESS", null, Map.of());
    return new Admission(
        new Run.View(run, id, Run.Status.QUEUED, Run.Delivery.PENDING, null), true, false);
  }

  void observeRecheck(
      Run run,
      Policy policy,
      Guardrails.Rules rules,
      boolean topic,
      boolean global,
      Run.Delivery delivery) {
    if (topic)
      check(
          run,
          policy.observeVersion(),
          rules.version(),
          "OUTPUT_RECHECK",
          "OBSERVED",
          Run.Rule.TOPIC,
          observation("TOPIC", policy.observeVersion(), delivery));
    if (global)
      check(
          run,
          policy.policyVersion(),
          rules.observeVersion(),
          "OUTPUT_RECHECK",
          "OBSERVED",
          Run.Rule.GLOBAL,
          observation("GLOBAL", rules.observeVersion(), delivery));
  }

  static Map<String, Object> observation(String scope, long candidate, Object delivery) {
    return Map.of(
        "scope",
        scope,
        "candidate",
        candidate,
        "mode",
        "OBSERVE",
        "expected",
        "DENY",
        "actual",
        delivery);
  }

  void reevaluated(Run run, Policy policy, Guardrails.Rules rules, Run.Rule rule) {
    check(
        run,
        policy.policyVersion(),
        rules.version(),
        "OUTPUT_RECHECK",
        rule == null ? "ALLOWED" : rule == Run.Rule.ACCOUNT ? "REDACTED" : "DENIED",
        rule,
        Map.of("mode", "ENFORCE"));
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
      audit.append(
          context(session, current),
          "BACKEND",
          "RUN_CANCEL",
          "SUCCESS",
          null,
          Map.of("status", target));
      runs.transition(run, target, target.terminal() ? Run.Delivery.NONE : Run.Delivery.PENDING);
      if (target == Run.Status.CANCELLED) event(run, 1, Run.Kind.RUN_CANCELLED, null);
    }
    return find(run, false).view();
  }

  void event(String run, int sequence, Run.Kind kind, String content) {
    runs.append(run, sequence, kind, content);
    if (kind != Run.Kind.MESSAGE_DELTA) {
      var state = find(run, false);
      record(
          state,
          kind == Run.Kind.RUN_STARTED ? "RUN_START" : "RUN_FINISH",
          kind == Run.Kind.RUN_FAILED ? "FAILED" : "SUCCESS",
          Map.of("status", kind.name().substring(4), "delivery", state.delivery()));
    }
  }
}

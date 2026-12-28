package io.github.orbit.session;

import io.github.orbit.ExecutionPolicy;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.sandbox.Engine;
import io.github.orbit.topic.TopicAccess;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class ExecutionAudit {
  private final SessionService sessions;
  private final AuditLog audit;
  private final ExecutionPolicy.Codec policies;

  record Summary(List<AuditLog.Hit> hits) {}

  Summary summary(String topicId, long version) {
    return new Summary(audit.hits(topicId, version));
  }

  boolean denialRecorded(Run run) {
    return audit.hasExecutionDenial(run.runId());
  }

  void denial(Run run, Engine.Report report) {
    var action =
        report.result() == Engine.Result.RUNNING
            ? "STOP_REQUESTED"
            : report.result() == Engine.Result.CANCELLED ? "STOP" : "DENY";
    var s = sessions.session(run.sessionId(), false);
    audit.append(
        sessions.context(s, run),
        "AGENT",
        "EXECUTION_CHECK",
        "DENIED",
        report.violation() == null
            ? Run.Rule.ISOLATION
            : Run.Rule.valueOf(report.violation().name()),
        Map.of("mode", "ENFORCE", "actual", action, "scope", "EFFECTIVE"));
  }

  private record Candidate(
      long topicVersion,
      long guardVersion,
      ExecutionPolicy policy,
      long bytes,
      BiPredicate<String, String> permitsTool) {
    boolean rejects(ExecutionPolicy.Probe probe) {
      return !policy.allows(probe, bytes, permitsTool);
    }
  }

  // Use the same locked versions as output review, after the terminal snapshot has been staged.
  void observe(
      Run run,
      String topicId,
      TopicAccess.Policy topic,
      Guardrails.Rules global,
      List<ExecutionPolicy.Probe> probes) {
    if (probes.isEmpty()) return;
    var c = sessions.context(sessions.session(run.sessionId(), false), run);
    probes.stream()
        .map(ExecutionPolicy.Probe::operation)
        .distinct()
        .forEach(
            op ->
                audit.append(
                    c,
                    "AGENT",
                    "EXECUTION_CHECK",
                    "ALLOWED",
                    null,
                    Map.of(
                        "mode", "ENFORCE", "actual", "ALLOW", "phase", op, "scope", "EFFECTIVE")));
    if (topic.observeVersion() != null)
      record(
          c,
          probes,
          topicId,
          new Candidate(
              topic.observeVersion(),
              global.version(),
              policies.effective(global.executionJson(), topic.observeExecutionJson()),
              Math.min(global.maxBytes(), topic.observeMaxBytes()),
              (target, tool) -> global.allows(target) && topic.candidateAllows(target, tool)));
    if (global.observeVersion() != null)
      record(
          c,
          probes,
          null,
          new Candidate(
              topic.policyVersion(),
              global.observeVersion(),
              policies.effective(global.observeExecutionJson(), topic.executionJson()),
              Math.min(global.observeMaxBytes(), topic.maxBytes()),
              (target, tool) -> global.candidateAllows(target) && topic.permits(target, tool)));
  }

  private void record(
      AuditLog.Context context,
      List<ExecutionPolicy.Probe> probes,
      String topicId,
      Candidate candidate) {
    var action = candidate.policy().violationAction();
    probes.stream()
        .filter(candidate::rejects)
        .map(ExecutionPolicy.Probe::operation)
        .distinct()
        .sorted()
        .forEach(
            operation -> {
              var rule = Run.Rule.valueOf(operation.name());
              boolean global = topicId == null;
              audit.append(
                  context.versions(candidate.topicVersion(), candidate.guardVersion()),
                  "ORBIT",
                  "EXECUTION_CHECK",
                  "OBSERVED",
                  rule,
                  Map.of(
                      "mode",
                      "OBSERVE",
                      "scope",
                      global ? "GLOBAL" : "TOPIC",
                      "candidate",
                      global ? candidate.guardVersion() : candidate.topicVersion(),
                      "expected",
                      action,
                      "actual",
                      "ALLOW"));
            });
  }
}

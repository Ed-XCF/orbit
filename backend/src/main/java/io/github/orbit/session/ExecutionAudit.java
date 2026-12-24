package io.github.orbit.session;

import io.github.orbit.ExecutionPolicy;
import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.sandbox.Engine;
import io.github.orbit.topic.TopicAccess;
import java.util.List;
import java.util.function.BiPredicate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class ExecutionAudit {
  private final SessionService sessions;
  private final RunRepository runs;
  private final ExecutionPolicy.Codec policies;

  record Hit(Run.Rule rule, ExecutionPolicy.Action action, long hits) {}

  record Summary(List<Hit> hits) {}

  Summary summary(String topicId, long version) {
    return new Summary(runs.observations(topicId, version));
  }

  void denial(Run run, Engine.Report report) {
    sessions.audit(
        run.sessionId(),
        run.runId(),
        run.policyVersion(),
        run.guardVersion(),
        report.result() == Engine.Result.CANCELLED
            ? Run.Audit.EXECUTION_STOPPED
            : Run.Audit.EXECUTION_DENIED,
        report.violation() == null
            ? Run.Rule.ISOLATION
            : Run.Rule.valueOf(report.violation().name()));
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
    if (topic.observeVersion() != null)
      record(
          run,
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
          run,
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
      Run run, List<ExecutionPolicy.Probe> probes, String topicId, Candidate candidate) {
    var action = candidate.policy().violationAction();
    var audit =
        action == ExecutionPolicy.Action.STOP
            ? Run.Audit.EXECUTION_STOP_OBSERVED
            : Run.Audit.EXECUTION_DENY_OBSERVED;
    probes.stream()
        .filter(candidate::rejects)
        .map(ExecutionPolicy.Probe::operation)
        .distinct()
        .sorted()
        .forEach(
            operation -> {
              var rule = Run.Rule.valueOf(operation.name());
              sessions.audit(
                  run.sessionId(),
                  run.runId(),
                  candidate.topicVersion(),
                  candidate.guardVersion(),
                  audit,
                  rule);
              runs.observed(
                  topicId,
                  topicId == null ? candidate.guardVersion() : candidate.topicVersion(),
                  rule,
                  action);
            });
  }
}

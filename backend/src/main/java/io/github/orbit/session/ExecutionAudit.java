package io.github.orbit.session;

import io.github.orbit.ExecutionPolicy;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.sandbox.Engine;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class ExecutionAudit {
  private final SessionService sessions;
  private final AuditLog audit;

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
        Map.of("actual", action));
  }

  void record(Run run, List<ExecutionPolicy.Probe> probes) {
    if (probes.isEmpty()) return;
    var c = sessions.context(sessions.session(run.sessionId(), false), run);
    probes.stream()
        .map(ExecutionAudit::evidence)
        .distinct()
        .forEach(detail -> audit.append(c, "AGENT", "EXECUTION_CHECK", "ALLOWED", null, detail));
  }

  private static Map<String, Object> evidence(ExecutionPolicy.Probe probe) {
    var detail = new java.util.HashMap<String, Object>();
    detail.put("phase", probe.operation());
    detail.put("actual", "ALLOW");
    if (probe.operation() == ExecutionPolicy.Operation.MCP) {
      detail.put("audience", probe.target());
      detail.put("tool", probe.tool());
    }
    return detail;
  }
}

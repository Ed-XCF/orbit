package io.github.orbit.sandbox;

import io.github.orbit.EngineName;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("simulation")
@RequiredArgsConstructor
class SimulatedEngine implements Engine, SimulationClock {
  private final ExecutionRepository executions;

  public EngineName name() {
    return EngineName.DSH_AGENT;
  }

  public boolean prepare(String box, Setup setup) {
    return true;
  }

  public void terminate(String box) {
    /* No live process in deterministic tests. */
  }

  public Map<String, String> files(String box, Map<String, String> previous, String output) {
    return Map.of("worktree/report.txt", output, "history/messages.json", "[]");
  }

  @Override
  public Report submit(Command command) {
    executions.start(command.runId(), command.sandboxId(), command.input());
    return report(command, 0).orElseThrow();
  }

  @Override
  public Report cancel(Command command) {
    executions.cancel(command.runId(), command.sandboxId());
    return report(command, 0).orElseThrow();
  }

  @Override
  public void advance(Command command) {
    executions.complete(command.runId(), command.sandboxId());
  }

  @Override
  public Optional<Report> query(Command command, long cursor) {
    advance(command);
    return report(command, cursor);
  }

  private Optional<Report> report(Command command, long cursor) {
    return executions
        .lookup(command.runId())
        .map(
            execution -> {
              if (!execution.sandboxId().equals(command.sandboxId())
                  || (execution.inputText() != null
                      && !command.input().equals(execution.inputText())))
                throw new IllegalStateException("Conflicting execution");
              Result result = execution.result();
              var fragments =
                  result == Result.COMPLETED
                      ? List.of(new Fragment(1, "模拟核对完成，账号 62220200"), new Fragment(2, "00001234"))
                      : List.<Fragment>of();
              return new Report(
                  result,
                  execution.inputText() != null,
                  fragments.stream().filter(f -> f.sequence() > cursor).toList(),
                  result == Result.RUNNING ? 0 : fragments.size() + 1);
            });
  }
}

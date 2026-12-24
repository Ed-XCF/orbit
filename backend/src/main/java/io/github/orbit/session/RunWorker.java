package io.github.orbit.session;

import io.github.orbit.sandbox.Engine;
import io.github.orbit.sandbox.SimulationClock;
import io.github.orbit.sandbox.SnapshotStore;
import io.github.orbit.sandbox.SnapshotStore.Snapshot;
import java.io.IOException;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile("blackbox")
@RequiredArgsConstructor
class RunWorker implements Runnable {
  @Component
  @Profile("blackbox")
  @EnableScheduling
  @RequiredArgsConstructor
  @ConditionalOnProperty(name = "orbit.worker-enabled", matchIfMissing = true)
  static class Schedule {
    private final RunWorker worker;

    @Scheduled(fixedDelayString = "${orbit.poll-ms:250}")
    public void poll() {
      worker.run();
    }
  }

  private final RunTransitions transitions;
  private final RunRepository runs;
  private final SessionRepository bindings;
  private final SimulationClock simulation;
  private final Engine engine;
  private final SnapshotStore storage;

  @Override
  public void run() {

    String cursor = "";
    while (true) {
      var active = runs.active(cursor);
      if (active.isEmpty()) return;
      var byId =
          bindings.batch(active.stream().map(Run::sessionId).toList()).stream()
              .collect(Collectors.toMap(SessionService.Session::sessionId, Function.identity()));
      cursor = active.getLast().runId();
      for (var run : active) {
        try (var request = MDC.putCloseable("requestId", run.requestId());
            var trace = MDC.putCloseable("runId", run.runId())) {
          try {
            advance(run, byId.get(run.sessionId()));
          } catch (IOException | RuntimeException failure) {
            log.error(
                "Run remains occupied phase={} failure={}",
                run.status(),
                failure.getClass().getSimpleName());
          }
        }
      }
      if (active.size() < 64) return;
    }
  }

  private void advance(Run run, SessionService.Session session) throws IOException {
    if (session.blockedReason() != null) return;
    if (run.status() != Run.Status.QUEUED && !run.sandboxId().equals(session.sandboxId())) return;
    var command =
        new Engine.Command(run.sandboxId(), run.sessionId(), run.runId(), run.inputText());
    switch (run.status()) {
      case QUEUED -> transitions.prepare(run);
      case PREPARING -> {
        if (!run.dispatched()) {
          if (session.snapshotId() != null) storage.read(session.snapshotId(), session.sessionId());
          transitions.dispatchIntent(run);
        } else {
          var prior = engine.query(command, run.internalCursor());
          if (prior.isPresent()) transitions.acknowledge(run, prior.get());
          else if (transitions.allowSubmission(run))
            transitions.acknowledge(run, engine.submit(command));
        }
      }
      case RUNNING -> {
        simulation.advance(command);
        transitions.acknowledge(run, engine.query(command, run.internalCursor()).orElseThrow());
      }
      case CANCELLING -> transitions.acknowledge(run, engine.cancel(command));
      case SAVING -> {
        var report = engine.query(command, run.internalCursor()).orElseThrow();
        String output = report.checkedOutput(run.engineResult(), run.internalCursor());
        var snapshot =
            new Snapshot(
                run.sessionId(),
                run.runId(),
                session.snapshotId(),
                run.inputText(),
                output,
                run.engineResult());
        String key = storage.save(snapshot);
        transitions.finish(run, key, output, report.lastEventId());
      }
      default -> throw new IllegalStateException("Unexpected terminal run");
    }
  }
}

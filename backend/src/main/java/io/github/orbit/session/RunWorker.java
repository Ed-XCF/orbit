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
@Profile({"local", "simulation"})
@RequiredArgsConstructor
class RunWorker implements Runnable {
  @Component
  @Profile({"local", "simulation"})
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
  private final java.util.Optional<SimulationClock> simulation;
  private final Engine engine;
  private final SnapshotStore storage;
  private final org.springframework.core.task.TaskDecorator context;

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
      try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
        for (var run : active)
          pool.execute(
              context.decorate(
                  () -> {
                    try (var request = MDC.putCloseable("requestId", run.requestId());
                        var trace = MDC.putCloseable("runId", run.runId())) {
                      try {
                        advance(run, byId.get(run.sessionId()));
                      } catch (IOException | RuntimeException failure) {
                        transitions.uncertain(run);
                        log.error(
                            "Run remains occupied phase={} failure={}",
                            run.status(),
                            failure.getClass().getSimpleName());
                      }
                    }
                  }));
      }
      if (active.size() < 64) return;
    }
  }

  private java.util.Map<String, String> restore(SessionService.Session session) throws IOException {
    var snapshot = storage.read(session.snapshotId(), session.sessionId());
    if (!session.engine().equals(snapshot.engine())
        || snapshot.result() == Engine.Result.RUNNING
        || (simulation.isEmpty() && !snapshot.files().containsKey("history/messages.json")))
      throw new IOException("Incompatible history");
    return snapshot.files();
  }

  private Snapshot snapshot(
      Run run, SessionService.Session session, String output, Engine.Result result) {
    var files =
        simulation.isPresent()
            ? java.util.Map.of("worktree/report.txt", output)
            : engine.files(run.sandboxId());
    return new Snapshot(
        run.sessionId(),
        run.runId(),
        session.snapshotId(),
        run.inputText(),
        output,
        session.engine(),
        session.bindingVersion(),
        result,
        files);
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
          var files =
              session.snapshotId() == null
                  ? java.util.Map.of("history/messages.json", "[]")
                  : restore(session);
          var setup = transitions.setup(run, files);
          if (setup == null) return;
          transitions.dispatchIntent(run, engine.prepare(run.sandboxId(), setup));
        } else {
          var prior = engine.query(command, run.internalCursor());
          if (prior.isPresent()) transitions.acknowledge(run, prior.get());
          else if (transitions.allowSubmission(run))
            transitions.acknowledge(run, engine.submit(command));
        }
      }
      case RUNNING -> {
        simulation.ifPresent(clock -> clock.advance(command));
        var status = engine.query(command, run.internalCursor()).orElseThrow();
        transitions.acknowledge(run, status);
        if (status.result() == Engine.Result.RUNNING
            && simulation.isEmpty()
            && runs.due(run.runId())) {
          var checkpoint = snapshot(run, session, "", Engine.Result.RUNNING);
          transitions.checkpoint(run, storage.save(checkpoint));
        }
      }
      case CANCELLING -> transitions.acknowledge(run, engine.cancel(command));
      case SAVING -> {
        var report = engine.query(command, run.internalCursor()).orElseThrow();
        String output = report.checkedOutput(run.engineResult(), run.internalCursor());
        var snapshot = snapshot(run, session, output, run.engineResult());
        String key = storage.save(snapshot);
        transitions.finish(run, key, output, report.lastEventId());
      }
      default -> throw new IllegalStateException("Unexpected terminal run");
    }
  }
}

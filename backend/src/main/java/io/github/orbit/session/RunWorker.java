package io.github.orbit.session;

import io.github.orbit.ExecutionPolicy;
import io.github.orbit.ServiceExceptionControllerAdvice;
import io.github.orbit.sandbox.Engine;
import io.github.orbit.sandbox.SimulationClock;
import io.github.orbit.sandbox.SnapshotStore;
import io.github.orbit.sandbox.SnapshotStore.Snapshot;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.task.TaskDecorator;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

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
    private final ExecutorService runExecutor;
    private final TaskDecorator context;

    // Only coalesce duplicate polls on this node. An in-flight submit must never
    // prevent another phase (especially cancellation) or another node from running.
    private record Attempt(String runId, Run.Status phase) {}

    private final Set<Attempt> pending = ConcurrentHashMap.newKeySet();

    @Scheduled(fixedDelayString = "${orbit.poll-ms:250}")
    public void poll() {
      worker.scan(
          (run, session) -> {
            var attempt = new Attempt(run.runId(), run.status());
            if (!pending.add(attempt)) return;
            runExecutor.execute(
                context.decorate(
                    () -> {
                      try {
                        worker.process(run, session);
                      } finally {
                        pending.remove(attempt);
                      }
                    }));
          });
    }
  }

  private final RunTransitions transitions;
  private final RunRepository runs;
  private final SessionRepository bindings;
  private final Optional<SimulationClock> simulation;
  private final Engine engine;
  private final SnapshotStore storage;

  @Override
  public void run() {
    scan(this::process);
  }

  private void scan(BiConsumer<Run, SessionService.Session> action) {

    String cursor = "";
    while (true) {
      var active = runs.active(cursor);
      if (active.isEmpty()) return;
      var byId =
          bindings.batch(active.stream().map(Run::sessionId).toList()).stream()
              .collect(Collectors.toMap(SessionService.Session::sessionId, Function.identity()));
      cursor = active.getLast().runId();
      for (var run : active) action.accept(run, byId.get(run.sessionId()));
      if (active.size() < 64) return;
    }
  }

  private void process(Run run, SessionService.Session session) {
    try (var request = MDC.putCloseable("requestId", run.requestId());
        var trace = MDC.putCloseable("runId", run.runId())) {
      try {
        advance(run, session);
      } catch (IOException
          | DataAccessException
          | RestClientException
          | Engine.EventGap
          | Engine.ExecutionUnknown
          | Engine.InvalidResponse
          | ServiceExceptionControllerAdvice.ServiceException failure) {
        var issue =
            switch (failure) {
              case Engine.EventGap gap -> Run.Issue.EVENT_GAP;
              case Engine.ExecutionUnknown unknown -> Run.Issue.EXECUTION_UNKNOWN;
              case IOException io -> Run.Issue.STORAGE_FAILURE;
              case DataAccessException db -> Run.Issue.COMMIT_FAILED;
              case ServiceExceptionControllerAdvice.ServiceException refused ->
                  Run.Issue.GUARD_UNAVAILABLE;
              default -> Run.Issue.SANDBOX_UNAVAILABLE;
            };
        transitions.uncertain(
            run, issue, failure instanceof Engine.EventGap gap ? gap.from() : null);
        log.error(
            "Run remains occupied phase={} failure={}",
            run.status(),
            failure.getClass().getSimpleName());
      }
    }
  }

  private Map<String, String> restore(SessionService.Session session) throws IOException {
    var snapshot = storage.read(session.snapshotId(), session.sessionId());
    if (!session.engine().manifestId().equals(snapshot.engine())
        || snapshot.result() == Engine.Result.RUNNING
        || (simulation.isEmpty() && !snapshot.files().containsKey("history/messages.json")))
      throw new IOException("Incompatible history");
    return snapshot.files();
  }

  private Map<String, String> previous(Run run, SessionService.Session session) {
    String key = runs.checkpointOf(run.runId()).orElse(session.snapshotId());
    if (key == null) return Map.of();
    try {
      return storage.read(key, session.sessionId()).files();
    } catch (IOException unreadable) {
      // The live instance can still provide the complete set of files.
      return Map.of();
    }
  }

  private Snapshot snapshot(
      Run run,
      SessionService.Session session,
      String output,
      Engine.Result result,
      long lastEventId,
      List<ExecutionPolicy.Probe> probes)
      throws IOException {
    var files = engine.files(run.sandboxId(), previous(run, session), output);
    return new Snapshot(
        run.sessionId(),
        run.runId(),
        session.snapshotId(),
        run.inputText(),
        output,
        session.engine().manifestId(),
        session.bindingVersion(),
        result,
        files,
        lastEventId,
        probes);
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
              session.agentSessionId() != null
                  ? Map.<String, String>of()
                  : session.snapshotId() == null
                      ? Map.of("history/messages.json", "[]")
                      : restore(session);
          var setup = transitions.setup(run, files);
          if (setup == null) return;
          transitions.dispatchIntent(
              run, engine.prepare(run.sandboxId(), setup), !setup.memory().isEmpty());
        } else {
          var prior = engine.query(command, run.internalCursor());
          if (prior.isPresent()) transitions.acknowledge(run, prior.get());
          else if (transitions.allowSubmission(run))
            transitions.acknowledge(run, engine.submit(command));
        }
      }
      case RUNNING -> {
        simulation.ifPresent(clock -> clock.advance(command));
        var status =
            engine.query(command, run.internalCursor()).orElseThrow(Engine.ExecutionUnknown::new);
        transitions.acknowledge(run, status);
        if (status.result() == Engine.Result.RUNNING
            && simulation.isEmpty()
            && runs.due(run.runId())) {
          var checkpoint =
              snapshot(run, session, "", Engine.Result.RUNNING, run.internalCursor(), List.of());
          transitions.checkpoint(run, storage.save(checkpoint));
        }
      }
      case CANCELLING -> transitions.acknowledge(run, engine.cancel(command));
      case SAVING -> {
        var prior = storage.uploaded(run.runId(), run.sessionId());
        final SnapshotStore.Upload upload;
        if (prior.isPresent()) upload = prior.get();
        else {
          var report = engine.collect(command, run.internalCursor());
          String output = report.checkedOutput(run.engineResult(), run.internalCursor());
          upload =
              storage.stage(
                  snapshot(
                      run,
                      session,
                      output,
                      run.engineResult(),
                      report.lastEventId(),
                      report.probes()));
        }
        var saved = upload.snapshot();
        if (saved.result() != run.engineResult()
            || !session.engine().manifestId().equals(saved.engine())
            || saved.version() != session.bindingVersion()
            || !Objects.equals(saved.parent(), session.snapshotId())
            || saved.lastEventId() <= run.internalCursor()
            || (run.expectedLast() != null && saved.lastEventId() != run.expectedLast()))
          throw new IOException("Invalid staged snapshot");
        transitions.finish(run, upload, transitions.inspect(run, session, saved));
      }
      default -> throw new IllegalStateException("Unexpected terminal run");
    }
  }
}

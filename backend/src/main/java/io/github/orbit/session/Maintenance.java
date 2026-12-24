package io.github.orbit.session;

import io.github.orbit.sandbox.Engine;
import io.github.orbit.sandbox.SnapshotStore;
import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientException;

@Component
@Profile("local")
@RequiredArgsConstructor
@Slf4j
class Maintenance {
  private final Engine engine;
  private final RunRepository runs;
  private final SnapshotStore storage;
  private final Changes changes;

  private final SessionSettings settings;

  @Scheduled(fixedDelayString = "${orbit.poll-ms}")
  public void recycle() {
    for (var session : changes.reserve(settings.idleSeconds())) {
      try {
        engine.terminate(session.sandboxId());
        changes.release(session.sessionId(), session.sandboxId());
      } catch (RestClientException | DataAccessException | IllegalStateException failure) {
        log.warn(
            "Termination pending session={} failure={}",
            session.sessionId(),
            failure.getClass().getSimpleName());
      }
    }
  }

  @Scheduled(fixedDelayString = "${orbit.poll-ms}")
  public void archive() {
    for (var entry : runs.standalone(settings.archiveSeconds())) {
      try {
        var key = storage.saveObject(entry);
        changes.publishStandalone(entry.auditId(), key);
      } catch (IOException | DataAccessException | tools.jackson.core.JacksonException failure) {
        log.warn(
            "Audit archive pending id={} failure={}",
            entry.auditId(),
            failure.getClass().getSimpleName());
      }
    }
    var cold = runs.cold(settings.archiveSeconds());
    if (cold.isEmpty()) return;
    var ids = cold.stream().map(Run::runId).toList();
    var batches =
        runs.archiveEvents(ids).stream().collect(Collectors.groupingBy(EventStream.Event::runId));
    var audits =
        runs.audits(ids).stream().collect(Collectors.groupingBy(RunRepository.AuditEntry::runId));
    for (var run : cold) {
      try {
        var id = run.runId();
        var events = batches.getOrDefault(id, List.of());
        if (events.isEmpty()
            || events.getLast().kind() == Run.Kind.RUN_STARTED
            || events.getLast().kind() == Run.Kind.MESSAGE_DELTA) continue;
        var key =
            storage.saveObject(
                new EventStream.Archive(id, events, audits.getOrDefault(id, List.of())));
        changes.publish(run, key);
      } catch (IOException | DataAccessException | tools.jackson.core.JacksonException failure) {
        log.warn(
            "Archive pending run={} failure={}", run.runId(), failure.getClass().getSimpleName());
      }
    }
  }

  @Component
  @Profile("local")
  @RequiredArgsConstructor
  static class Changes {
    private final SessionRepository bindings;
    private final RunRepository runs;

    @Transactional(rollbackFor = Exception.class)
    public List<SessionService.Session> reserve(long idle) {
      var candidates = bindings.idle(idle);
      if (candidates.isEmpty()) return candidates;
      var busy =
          runs.busySessions(candidates.stream().map(SessionService.Session::sessionId).toList());
      var list =
          candidates.stream()
              .filter(
                  s ->
                      s.blockedReason() == SessionService.Block.RELEASING
                          || !busy.contains(s.sessionId()))
              .toList();
      for (var s : list) {
        bindings.block(s.sessionId());
        bindings.releasing(s.sandboxId());
      }
      return list;
    }

    @Transactional(rollbackFor = Exception.class)
    public void release(String session, String box) {
      var s = bindings.lock(session).orElseThrow();
      if (box.equals(s.sandboxId()) && s.blockedReason() == SessionService.Block.RELEASING) {
        bindings.terminated(box);
        bindings.clear(box);
      }
    }

    @Transactional(rollbackFor = Exception.class)
    public void publishStandalone(long auditId, String key) {
      runs.archiveStandalone(auditId, key);
    }

    @Transactional(rollbackFor = Exception.class)
    public void publish(Run run, String key) {
      if (!runs.lock(run.runId()).orElseThrow().equals(run)) return;
      runs.archived(run.runId(), key);
      runs.evictEvents(run.runId());
      runs.evictAudits(run.runId());
    }
  }
}

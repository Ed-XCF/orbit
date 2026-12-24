package io.github.orbit.session;

import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.sandbox.Engine;
import io.github.orbit.sandbox.SnapshotStore;
import io.github.orbit.topic.TopicAccess;
import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("local")
@RequiredArgsConstructor
@Slf4j
class Maintenance {
  private final Engine engine;
  private final RunRepository runs;
  private final SnapshotStore storage;
  private final Changes changes;

  @Value("${orbit.idle-seconds}")
  private long idle;

  @Value("${orbit.archive-seconds}")
  private long age;

  @Scheduled(fixedDelayString = "${orbit.poll-ms}")
  public void maintain() {
    changes.extract();
  }

  @Scheduled(fixedDelayString = "${orbit.poll-ms}")
  public void recycle() {
    for (var session : changes.reserve(idle)) {
      try {
        engine.terminate(session.sandboxId());
        changes.release(session.sessionId(), session.sandboxId());
      } catch (RuntimeException failure) {
        log.warn("Termination pending session={}", session.sessionId());
      }
    }
  }

  @Scheduled(fixedDelayString = "${orbit.poll-ms}")
  public void archive() {
    var cold = runs.cold(age);
    if (cold.isEmpty()) return;
    var ids = cold.stream().map(Run::runId).toList();
    var batches =
        runs.archiveEvents(ids).stream()
            .collect(java.util.stream.Collectors.groupingBy(EventStream.Event::runId));
    var audits =
        runs.audits(ids).stream()
            .collect(java.util.stream.Collectors.groupingBy(RunRepository.AuditEntry::runId));
    for (var run : cold) {
      try {
        var id = run.runId();
        var events = batches.getOrDefault(id, List.of());
        if (events.isEmpty()
            || events.getLast().kind() == Run.Kind.RUN_STARTED
            || events.getLast().kind() == Run.Kind.MESSAGE_DELTA) continue;
        var key =
            storage.save(new EventStream.Archive(id, events, audits.getOrDefault(id, List.of())));
        changes.publish(run, key);
      } catch (IOException | RuntimeException failure) {
        log.warn("Archive pending run={}", run.runId());
      }
    }
  }

  @Component
  @Profile("local")
  @RequiredArgsConstructor
  static class Changes {
    private final SessionRepository bindings;
    private final RunRepository runs;
    private final TopicAccess topics;
    private final Guardrails guards;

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
    public void publish(Run run, String key) {
      if (!runs.lock(run.runId()).orElseThrow().equals(run)) return;
      runs.archived(run.runId(), key);
      runs.evictEvents(run.runId());
      runs.evictAudits(run.runId());
    }

    @Transactional(rollbackFor = Exception.class)
    public void extract() {
      var pending = runs.pendingMemory();
      if (pending.isEmpty()) return;
      var sessions = bindings.batch(pending.stream().map(Run::sessionId).toList());
      for (var run : pending) {
        if (run.delivery() != Run.Delivery.BLOCKED
            && run.inputText().matches("^(记住：|我偏好|我的工作习惯是|我的业务背景是).+")) {
          var s =
              sessions.stream()
                  .filter(v -> v.sessionId().equals(run.sessionId()))
                  .findFirst()
                  .orElseThrow();
          var text = run.inputText().replaceFirst("^记住：", "").strip();
          if (!text.isEmpty() && text.length() <= 128 && guards.display(text, false).equals(text))
            topics.publish(s.topicId(), s.userId(), run.runId(), text);
        }
        runs.processed(run.runId());
      }
    }
  }
}

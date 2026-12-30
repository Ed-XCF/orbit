package io.github.orbit.session;

import io.github.orbit.audit.AuditLog;
import io.github.orbit.sandbox.ObjectKeys;
import io.github.orbit.topic.MemoryPublisher;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@Profile("runtime")
@Slf4j
@RequiredArgsConstructor
class MemoryHistory {
  private final TaskRecords records;
  private final MemoryPublisher publisher;
  private final JdbcClient db;
  private String afterSession = "";

  // Revisit sessions in bounded batches so late completions are observed. A source key
  // includes the entire generation and task path; publishing it more than once is harmless.
  @Scheduled(
      initialDelayString = "${orbit.memory-poll-ms:60000}",
      fixedDelayString = "${orbit.memory-poll-ms:60000}")
  void refresh() {
    var sessions =
        db.sql(
                """
                select session_id,topic_id,user_id,engine from orbit_session s
                where session_id>? and exists(select 1 from orbit_sandbox b where b.session_id=s.session_id)
                order by session_id limit 32
                """)
            .param(afterSession)
            .query(SessionAccess.Session.class)
            .list();
    for (var s : sessions) {
      try {
        extract(s.directory());
      } catch (IOException | RuntimeException failure) {
        log.warn("Could not process memory for session {}", s.sessionId());
      }
    }
    afterSession = sessions.size() < 32 ? "" : sessions.getLast().sessionId();
  }

  void extract(ObjectKeys.Session directory) throws IOException {
    String cursor = "";
    do {
      var page = records.messages(directory, cursor, 100);
      for (var message : page.messages()) {
        var source = records.preferenceSource(directory, message);
        if (source.isEmpty()) continue;
        var start = source.get();
        var context =
            new AuditLog.Context(
                start.topicId(),
                start.userId(),
                start.sessionId(),
                start.taskId(),
                start.sandboxId(),
                null,
                null);
        publisher.remember(
            context, start.directory(), message.content().replaceFirst("^记住：", "").strip());
      }
      cursor = page.nextCursor();
    } while (cursor != null);
  }
}

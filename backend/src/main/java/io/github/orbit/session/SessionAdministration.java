package io.github.orbit.session;

import io.github.orbit.Constants;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.sandbox.PublishedObjects;
import io.github.orbit.topic.TopicAccess;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("runtime")
@RequestMapping("/admin")
@RequiredArgsConstructor
class SessionAdministration {
  private final JdbcClient db;
  private final AuditLog audit;
  private final TopicAccess topics;
  private final PublishedObjects objects;
  private final TaskRecords records;

  record Permission(
      @NotNull @Pattern(regexp = Constants.TOPIC_ID_PATTERN) String topicId,
      @NotBlank String userId,
      @NotNull Boolean enabled) {}

  record Row(String sessionId, String userId, String topicId, boolean enabled) {}

  @GetMapping("/sessions")
  List<Row> sessions(
      @RequestParam(defaultValue = "") String userId,
      @RequestParam(defaultValue = "") String after) {
    return db.sql(
            """
            select s.session_id,s.user_id,s.topic_id,coalesce(a.enabled,true) enabled
            from orbit_session s left join orbit_user_access a using(topic_id,user_id)
            where (?='' or s.user_id=?) and s.session_id>? order by s.session_id limit 100
            """)
        .params(userId, userId, after)
        .query(Row.class)
        .list();
  }

  @PostMapping("/access")
  void change(@Valid @RequestBody Permission permission) {
    SessionAccess.validateUser(permission.userId());
    if (db.sql(
                """
                insert into orbit_user_access(topic_id,user_id,enabled)
                select topic_id,?,? from orbit_topic where topic_id=?
                on conflict(topic_id,user_id) do update set enabled=excluded.enabled
                """)
            .params(permission.userId(), permission.enabled(), permission.topicId())
            .update()
        != 1) throw new ServiceException(HttpStatus.NOT_FOUND);
    var context =
        new AuditLog.Context(
            permission.topicId(), permission.userId(), null, null, null, null, null);
    audit.append(
        context, "ADMIN", "USER_ACCESS", "SUCCESS", null, Map.of("enabled", permission.enabled()));
  }

  @GetMapping("/sessions/{id}/tasks")
  TaskRecords.Tasks tasks(@PathVariable String id, @RequestParam(defaultValue = "") String cursor)
      throws IOException {
    var session =
        db.sql("select session_id,user_id,topic_id,engine from orbit_session where session_id=?")
            .param(id)
            .query(SessionAccess.Session.class)
            .optional()
            .orElseThrow(() -> new ServiceException(HttpStatus.NOT_FOUND));
    return records.tasks(session.directory(), cursor, 50);
  }

  @GetMapping("/memory/versions")
  List<Long> memoryVersions(
      @RequestParam String topicId,
      @RequestParam String userId,
      @RequestParam(required = false) @Positive Long before) {
    return topics.memoryVersions(topicId, userId, before);
  }

  @GetMapping("/memory")
  List<String> memory(
      @RequestParam String topicId,
      @RequestParam String userId,
      @RequestParam(required = false) @Positive Long version)
      throws IOException {
    long selected = version == null ? topics.memoryVersion(topicId, userId) : version;
    return selected == 0
        ? List.of()
        : objects.memory(topics.publishedMemory(topicId, userId, selected));
  }
}

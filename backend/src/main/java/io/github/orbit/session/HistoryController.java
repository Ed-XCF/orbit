package io.github.orbit.session;

import io.github.orbit.Constants.Headers;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.sandbox.ObjectKeys;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("runtime")
@RequiredArgsConstructor
class HistoryController {
  private final SessionAccess sessions;
  private final TaskRecords records;
  private final AuditLog audit;

  private ObjectKeys.Session directory(String id, String user) {
    return sessions.require(id, user).directory();
  }

  @GetMapping("/sessions/{id}/messages")
  ResponseEntity<TaskRecords.Messages> messages(
      @PathVariable String id,
      @RequestHeader(Headers.X_USER_ID) String user,
      @RequestParam(defaultValue = "") String cursor,
      @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit)
      throws IOException {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(records.messages(directory(id, user), cursor, limit));
  }

  @GetMapping("/sessions/{id}/tasks")
  ResponseEntity<TaskRecords.Tasks> tasks(
      @PathVariable String id,
      @RequestHeader(Headers.X_USER_ID) String user,
      @RequestParam(defaultValue = "") String cursor,
      @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit)
      throws IOException {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(records.tasks(directory(id, user), cursor, limit));
  }

  @GetMapping("/tasks/{id}")
  ResponseEntity<TaskRecords.Task> task(
      @PathVariable String id,
      @RequestHeader(Headers.X_USER_ID) String user,
      @RequestParam String sessionId,
      @RequestParam long generation)
      throws IOException {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(records.task(TaskRecords.taskPrefix(directory(sessionId, user), generation, id)));
  }

  @GetMapping("/tasks/{id}/audit")
  ResponseEntity<AuditLog.Page> audit(
      @PathVariable String id,
      @RequestHeader(Headers.X_USER_ID) String user,
      @RequestParam String sessionId,
      @RequestParam long generation,
      @RequestParam(defaultValue = "") String cursor)
      throws IOException {
    var path = TaskRecords.taskPrefix(directory(sessionId, user), generation, id);
    var start = records.task(path).started();
    var context =
        new AuditLog.Context(start.topicId(), user, sessionId, id, start.sandboxId(), null, null);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(audit.forTask(context, path, cursor));
  }
}

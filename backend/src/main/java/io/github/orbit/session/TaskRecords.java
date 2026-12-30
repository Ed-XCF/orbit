package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.sandbox.ObjectKeys;
import io.github.orbit.sandbox.ObjectStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
@Profile("runtime")
@RequiredArgsConstructor
class TaskRecords {
  private final ObjectStore store;
  // The S3 wire format is shared with Hook and independent of the HTTP naming strategy.
  private final JsonMapper json = new JsonMapper();
  private static final Pattern START =
      Pattern.compile("[1-9][0-9]*/tasks/[A-Za-z0-9_-]{1,128}/started\\.json");
  private static final Pattern POSITION = Pattern.compile("([0-9]{1,20}\\.jsonl):([0-9]{1,9})");

  record Started(
      String taskId,
      String topicId,
      String userId,
      String sessionId,
      String sandboxId,
      long generation,
      Instant startedAt) {
    String directory() {
      return taskPrefix(new ObjectKeys.Session(topicId, userId, sessionId), generation, taskId);
    }
  }

  record Finished(String taskId, String status, String deliveryStatus, Instant finishedAt) {}

  record Task(Started started, Finished finished) {}

  record Tasks(List<Task> tasks, String nextCursor) {}

  record Message(String taskId, long generation, String role, String content, String messageId) {}

  record Messages(List<Message> messages, String nextCursor) {}

  static String taskPrefix(ObjectKeys.Session session, long generation, String taskId) {
    if (generation < 1 || taskId == null || !taskId.matches("[A-Za-z0-9_-]{1,128}"))
      throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
    return session.tasks(generation) + taskId + "/";
  }

  boolean active(SessionAccess.Session session, SandboxBindings.Binding box, String taskId)
      throws IOException {
    var dir = taskPrefix(session.directory(), box.generation(), taskId);
    var start = started(dir);
    return start != null
        && box.sandboxId().equals(start.sandboxId())
        && store.get(dir + "finished.json") == null;
  }

  private Started started(String dir) throws IOException {
    var bytes = store.get(dir + "started.json");
    if (bytes == null) return null;
    Started start;
    try {
      start = json.readValue(bytes, Started.class);
    } catch (JacksonException malformed) {
      throw new IOException("Invalid task start record", malformed);
    }
    return start != null
            && start.startedAt() != null
            && start.sandboxId() != null
            && start.topicId() != null
            && start.userId() != null
            && start.sessionId() != null
            && dir.equals(start.directory())
        ? start
        : null;
  }

  Optional<Started> preferenceSource(ObjectKeys.Session session, Message message)
      throws IOException {
    if (!"user".equals(message.role())
        || message.content() == null
        || !message.content().matches("^(记住：|我偏好|我的工作习惯是|我的业务背景是).+")) return Optional.empty();
    var dir = taskPrefix(session, message.generation(), message.taskId());
    var start = started(dir);
    if (start == null) return Optional.empty();
    var finish = finished(dir, start);
    if (finish == null
        || !"COMPLETED".equals(finish.status())
        || !"DELIVERED".equals(finish.deliveryStatus())) return Optional.empty();
    return Optional.of(start);
  }

  Task task(String dir) throws IOException {
    var start = started(dir);
    if (start == null) throw new ServiceException(HttpStatus.NOT_FOUND);
    return new Task(start, finished(dir, start));
  }

  private Finished finished(String dir, Started start) throws IOException {
    var bytes = store.get(dir + "finished.json");
    var finished = bytes == null ? null : json.readValue(bytes, Finished.class);
    if (bytes != null
        && (finished == null
            || !start.taskId().equals(finished.taskId())
            || finished.finishedAt() == null)) throw new IOException("Invalid finish record");
    return finished;
  }

  Tasks tasks(ObjectKeys.Session session, String cursor, int limit) throws IOException {
    String prefix = session.generations();
    if (!cursor.isEmpty() && !START.matcher(cursor).matches())
      throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
    var tasks = new ArrayList<Task>();
    String after = cursor.isEmpty() ? null : prefix + cursor;
    String last = null;
    while (true) {
      var keys = store.keys(prefix, after, 256);
      for (var key : keys) {
        String relative = key.substring(prefix.length());
        if (!START.matcher(relative).matches()) continue;
        if (tasks.size() == limit) return new Tasks(tasks, last);
        tasks.add(task(key.substring(0, key.length() - "started.json".length())));
        last = relative;
      }
      if (keys.size() < 256) return new Tasks(tasks, null);
      after = keys.getLast();
    }
  }

  Messages messages(ObjectKeys.Session session, String cursor, int limit) throws IOException {
    String dir = session.messages();
    var messages = new ArrayList<Message>();
    String after = null;
    int offset = 0;
    if (!cursor.isEmpty()) {
      var position = POSITION.matcher(cursor);
      if (!position.matches()) throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
      // Start immediately before this segment, including for a partially consumed file.
      after = dir + position.group(1).replace(".jsonl", ".");
      offset = Integer.parseInt(position.group(2));
    }
    while (true) {
      var keys = store.keys(dir, after, Math.min(limit + 1, 100));
      for (String key : keys) {
        String name = key.substring(dir.length());
        if (!name.matches("[0-9]{1,20}\\.jsonl")) continue;
        if (messages.size() == limit) return new Messages(messages, name + ":0");
        byte[] data = store.get(key);
        if (data == null) throw new IOException("Missing message segment");
        var lines = new String(data, StandardCharsets.UTF_8).lines().iterator();
        int index = 0;
        while (lines.hasNext()) {
          String line = lines.next();
          if (index++ < offset || line.isBlank()) continue;
          if (messages.size() == limit) return new Messages(messages, name + ":" + (index - 1));
          messages.add(json.readValue(line, Message.class));
        }
        offset = 0;
      }
      if (keys.size() < Math.min(limit + 1, 100)) return new Messages(messages, null);
      after = keys.getLast();
    }
  }
}

package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.sandbox.SnapshotStore;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
class EventStream {
  private final SessionService sessions;
  private final RunRepository runs;
  private final ObjectMapper json;
  private final Optional<SnapshotStore> store;

  @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
  record Archive(String runId, List<Event> events) {
    String range() {
      return events.getFirst().sequence() + "-" + events.getLast().sequence() + "/";
    }
  }

  private List<Event> history(String id, long cursor) {
    var online = runs.events(id, cursor);
    if (!online.isEmpty()) return online;
    var run = sessions.find(id, false);
    if (run.archiveId() == null) return online;
    try {
      String base = sessions.session(run.sessionId(), false).scope().events(id);
      String key = run.archiveId();
      if (!key.startsWith(base)
          || !key.substring(base.length()).matches("[0-9]+-[0-9]+/[a-f0-9]{64}"))
        throw new IOException("Invalid archive");
      int split = key.lastIndexOf('/') + 1;
      var archive =
          store.orElseThrow().load(key.substring(0, split), key.substring(split), Archive.class);
      if (!id.equals(archive.runId())
          || archive.events().isEmpty()
          || !key.startsWith(base + archive.range())) throw new IOException("Archive mismatch");
      return archive.events().stream().filter(e -> e.sequence() > cursor).toList();
    } catch (IOException e) {
      throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
    }
  }

  String answer(String id) {
    return history(id, 0).stream()
        .filter(e -> e.kind() == Run.Kind.MESSAGE_DELTA)
        .map(Event::content)
        .collect(java.util.stream.Collectors.joining());
  }

  record Event(String runId, long sequence, Run.Kind kind, String content) {}

  record CheckedDelivery(long policyVersion, Run.Delivery decision) {}

  record Item(
      long id,
      String kind,
      String text,
      @com.fasterxml.jackson.annotation.JsonIgnore CheckedDelivery delivery) {}

  record Page(long firstId, long lastId, boolean archived, boolean hasMore, List<Item> events) {}

  Page page(String user, String id, String after, int limit) {
    long start = validate(user, id, after);
    var events = history(id, 0);
    var run = sessions.read(user, id);
    var items =
        visible(
            run,
            user,
            events.stream().filter(event -> event.sequence() > start).limit(limit).toList());
    long end = events.isEmpty() ? 0 : events.getLast().sequence();
    sessions.delivery(run, "HISTORY", "SUCCESS", delivery(items));
    return new Page(
        events.isEmpty() ? 0 : events.getFirst().sequence(),
        end,
        run.archiveId() != null,
        end > start + items.size(),
        items);
  }

  private CheckedDelivery delivery(List<Item> items) {
    return items.stream()
        .filter(i -> i.kind().equals(Run.Kind.MESSAGE_DELTA.wire()))
        .map(i -> i.delivery())
        .findFirst()
        .orElse(null);
  }

  private List<Item> visible(Run run, String user, List<Event> events) {
    sessions.currentPolicy(run, user);
    var delivery = new CheckedDelivery(run.policyVersion(), run.delivery());
    return events.stream()
        .map(e -> new Item(e.sequence(), e.kind().wire(), e.content(), delivery))
        .toList();
  }

  record Payload(String runId, String text) {}

  long validate(String user, String id, String cursor) {
    sessions.read(user, id);
    if (!cursor.matches("[0-9]{1,18}"))
      throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
    long start = Long.parseLong(cursor);
    long end = history(id, 0).stream().mapToLong(Event::sequence).max().orElse(0);
    if (start > end) throw new ServiceException(HttpStatus.CONFLICT);
    return start;
  }

  void send(String user, String id, long cursor, OutputStream output) throws IOException {
    long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (System.nanoTime() - deadline < 0) {
      var run = sessions.find(id, false);
      var batch = history(id, cursor);
      // The final transaction may have committed between the two reads.
      if (!run.status().terminal()
          && batch.stream().anyMatch(e -> e.kind() == Run.Kind.MESSAGE_DELTA))
        run = sessions.find(id, false);
      CheckedDelivery delivered = null;
      try {
        for (var event : visible(run, user, batch)) {
          if (event.kind().equals(Run.Kind.MESSAGE_DELTA.wire())) delivered = event.delivery();
          String data = json.writeValueAsString(new Payload(id, event.text()));
          String frame =
              "id: " + event.id() + "\nevent: " + event.kind() + "\ndata: " + data + "\n\n";
          output.write(frame.getBytes(StandardCharsets.UTF_8));
          cursor = event.id();
        }
        if (batch.isEmpty() && !run.status().terminal())
          output.write(": waiting\n\n".getBytes(StandardCharsets.UTF_8));
        output.flush();
        sessions.delivery(run, "SSE", "SUCCESS", delivered);
        if (run.status().terminal() && batch.size() < 64) return;
        if (batch.isEmpty()) Thread.sleep(250);
      } catch (IOException failure) {
        sessions.delivery(run, "SSE", "FAILED", delivered);
        throw failure;
      } catch (ServiceException revoked) {
        return;
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }
}

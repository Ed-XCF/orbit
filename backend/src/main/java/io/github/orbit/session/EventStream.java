package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.guardrail.Guardrails;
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
  private final Guardrails guards;
  private final ObjectMapper json;
  private final Optional<SnapshotStore> store;

  record Archive(String runId, List<Event> events, List<RunRepository.AuditEntry> audits) {}

  private List<Event> history(String id, long cursor) {
    var online = runs.events(id, cursor);
    if (!online.isEmpty()) return online;
    var run = sessions.find(id, false);
    if (run.archiveId() == null) return online;
    try {
      var archive = store.orElseThrow().load(run.archiveId(), Archive.class);
      if (!id.equals(archive.runId())) throw new IOException("Archive mismatch");
      return archive.events().stream().filter(e -> e.sequence() > cursor).toList();
    } catch (IOException e) {
      throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
    }
  }

  record Event(String runId, long sequence, Run.Kind kind, String content) {}

  record Item(long id, String kind, String text) {}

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
    return new Page(
        events.isEmpty() ? 0 : events.getFirst().sequence(),
        end,
        run.archiveId() != null,
        end > start + items.size(),
        items);
  }

  private List<Item> visible(Run run, String user, List<Event> events) {
    var policy = sessions.currentPolicy(run, user);
    var rules = guards.current(false);
    return events.stream()
        .map(
            e -> {
              String text = e.content();
              if (text != null) {
                boolean interrupted =
                    e.kind() == Run.Kind.MESSAGE_DELTA
                        && (run.status() == Run.Status.CANCELLED
                            || run.status() == Run.Status.FAILED);
                boolean global = rules.deniesOutput(text);
                String safe = guards.display(text, interrupted || global || policy.blocked(text));
                if (!safe.equals(text)) {
                  Run.Rule reason =
                      interrupted
                          ? Run.Rule.INTERRUPTED
                          : global
                              ? Run.Rule.GLOBAL
                              : policy.blocked(text)
                                  ? Run.Rule.TOPIC
                                  : guards.reject(text) ? Run.Rule.CREDENTIAL : Run.Rule.ACCOUNT;
                  sessions.reevaluated(run, policy, rules, reason);
                }
                text = safe;
              }
              return new Item(e.sequence(), e.kind().wire(), text);
            })
        .toList();
  }

  record Payload(String runId, String text) {}

  long validate(String user, String id, String cursor) {
    sessions.read(user, id);
    guards.current(false);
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
      try {
        for (var event : visible(run, user, batch)) {
          String data = json.writeValueAsString(new Payload(id, event.text()));
          String frame =
              "id: " + event.id() + "\nevent: " + event.kind() + "\ndata: " + data + "\n\n";
          output.write(frame.getBytes(StandardCharsets.UTF_8));
          cursor = event.id();
        }
        if (batch.isEmpty() && !run.status().terminal())
          output.write(": waiting\n\n".getBytes(StandardCharsets.UTF_8));
        output.flush();
        if (run.status().terminal() && batch.size() < 64) return;
        if (batch.isEmpty()) Thread.sleep(250);
      } catch (ServiceException revoked) {
        return;
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }
}

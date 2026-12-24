package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.guardrail.Guardrails;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
  private final java.util.Optional<io.github.orbit.sandbox.SnapshotStore> store;

  record Archive(
      String runId,
      java.util.List<Event> events,
      java.util.List<RunRepository.AuditEntry> audits) {}

  private java.util.List<Event> history(String id, long cursor) {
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
      try {
        var policy = sessions.currentPolicy(run, user);
        for (var event : batch) {
          String text =
              event.content() == null
                  ? null
                  : guards.display(event.content(), policy.blocked(event.content()));
          String data = json.writeValueAsString(new Payload(id, text));
          String frame =
              "id: "
                  + event.sequence()
                  + "\nevent: "
                  + event.kind().wire()
                  + "\ndata: "
                  + data
                  + "\n\n";
          output.write(frame.getBytes(StandardCharsets.UTF_8));
          cursor = event.sequence();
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

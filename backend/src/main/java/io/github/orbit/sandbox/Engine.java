package io.github.orbit.sandbox;

import io.github.orbit.EngineName;
import io.github.orbit.ExecutionPolicy;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface Engine {
  EngineName name();

  record Setup(
      String sessionId,
      String userId,
      String topicId,
      long version,
      long memoryVersion,
      ExecutionPolicy execution,
      boolean warm,
      boolean resume,
      String image,
      String skills,
      String audience,
      String resourcesId,
      String memory,
      Map<String, String> files) {}

  boolean prepare(String box, Setup setup) throws IOException;

  void terminate(String box);

  Map<String, String> files(String box, Map<String, String> previous);

  default boolean running(Command command) {
    return query(command, 0)
        .filter(report -> report.started() && report.result() == Result.RUNNING)
        .isPresent();
  }

  final class EventGap extends IllegalStateException {
    private final long from;

    EventGap(long from) {
      super("Event gap");
      this.from = from;
    }

    public long from() {
      return from;
    }
  }

  final class InvalidResponse extends IllegalStateException {
    InvalidResponse(String message) {
      super(message);
    }
  }

  final class RebuildRequired extends IllegalStateException {}

  final class ExecutionUnknown extends IllegalStateException {}

  record Command(String sandboxId, String sessionId, String runId, String input) {}

  enum Result {
    RUNNING,
    COMPLETED,
    CANCELLED,
    FAILED
  }

  record Fragment(long sequence, String text) {}

  record Report(
      Result result,
      boolean started,
      List<Fragment> fragments,
      long lastEventId,
      boolean denied,
      ExecutionPolicy.Operation violation,
      List<ExecutionPolicy.Probe> probes) {
    public Report(Result result, boolean started, List<Fragment> fragments, long lastEventId) {
      this(result, started, fragments, lastEventId, false, null, List.of());
    }

    public String checkedOutput(Result expected, long cursor) {
      if (result != expected) throw new InvalidResponse("Result mismatch");
      long next = cursor + 1;
      StringBuilder text = new StringBuilder();
      for (var part : fragments) {
        if (part.sequence() != next++) throw new InvalidResponse("Missing event");
        text.append(part.text());
      }
      if (lastEventId != next) throw new InvalidResponse("Missing final event");
      return text.toString();
    }
  }

  Report submit(Command command);

  Report cancel(Command command);

  Optional<Report> query(Command command, long cursor);

  default Report collect(Command command, long cursor) {
    return query(command, cursor).orElseThrow();
  }
}

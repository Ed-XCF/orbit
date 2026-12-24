package io.github.orbit.sandbox;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface Engine {
  default String name() {
    return "simulator";
  }

  record Setup(
      String sessionId,
      String userId,
      String topicId,
      long version,
      String image,
      String skills,
      String audience,
      String memory,
      Map<String, String> files) {}

  default boolean prepare(String box, Setup setup) {
    return true;
  }

  default void terminate(String box) {
    throw new UnsupportedOperationException();
  }

  default Map<String, String> files(String box) {
    return Map.of();
  }

  record Command(String sandboxId, String sessionId, String runId, String input) {}

  enum Result {
    RUNNING,
    COMPLETED,
    CANCELLED,
    FAILED
  }

  record Fragment(long sequence, String text) {}

  record Report(Result result, boolean started, List<Fragment> fragments, long lastEventId) {
    public String checkedOutput(Result expected, long cursor) {
      if (result != expected) throw new IllegalStateException("Result mismatch");
      long next = cursor + 1;
      StringBuilder text = new StringBuilder();
      for (var part : fragments) {
        if (part.sequence() != next++) throw new IllegalStateException("Missing event");
        text.append(part.text());
      }
      if (lastEventId != next) throw new IllegalStateException("Missing final event");
      return text.toString();
    }
  }

  Report submit(Command command);

  Report cancel(Command command);

  Optional<Report> query(Command command, long cursor);
}

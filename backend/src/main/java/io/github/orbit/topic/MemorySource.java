package io.github.orbit.topic;

import java.util.Optional;

// Topic reads only the eligible preference from a committed history entry.
public interface MemorySource {
  interface Completed {
    String runId();
  }

  record Preference(
      String topicId, String userId, String text, io.github.orbit.audit.AuditLog.Context context) {}

  Optional<Preference> extract(String runId);
}

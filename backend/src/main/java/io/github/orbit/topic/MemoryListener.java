package io.github.orbit.topic;

import io.github.orbit.audit.AuditLog;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

@Component
@Profile("local")
@RequiredArgsConstructor
class MemoryListener {
  private final MemorySource history;
  private final AuditLog audit;
  private final TopicRepository topics;

  @ApplicationModuleListener
  void remember(MemorySource.Completed event) {
    history
        .extract(event.runId())
        .ifPresent(
            preference -> {
              if (topics.publish(
                      preference.topicId(), preference.userId(), event.runId(), preference.text())
                  == 1)
                audit.append(
                    preference.context(), "ORBIT", "MEMORY_SAVE", "SUCCESS", null, Map.of());
            });
  }
}

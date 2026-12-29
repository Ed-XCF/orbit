package io.github.orbit.topic;

import io.github.orbit.audit.AuditLog;
import io.github.orbit.sandbox.PublishedObjects;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

@Component
@Profile("local")
@RequiredArgsConstructor
class MemoryListener {
  private final PublishedObjects objects;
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
                  == 1) {
                String topic = preference.topicId();
                String user = preference.userId();
                long version = topics.memoryVersion(topic, user);
                try {
                  objects.saveMemory(topics.publishedMemory(topic, user, version));
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                }
                audit.append(
                    preference.context(), "ORBIT", "MEMORY_SAVE", "SUCCESS", null, Map.of());
              }
            });
  }
}

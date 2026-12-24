package io.github.orbit.topic;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

@Component
@Profile("local")
@RequiredArgsConstructor
class MemoryListener {
  private final MemorySource history;
  private final TopicRepository topics;

  @ApplicationModuleListener
  void remember(MemorySource.Completed event) {
    history
        .extract(event.runId())
        .ifPresent(
            preference -> {
              if (topics.lockMemoryOwner(preference.topicId(), preference.userId()).isPresent())
                topics.publish(
                    preference.topicId(), preference.userId(), event.runId(), preference.text());
            });
  }
}

package io.github.orbit.topic;

import io.github.orbit.audit.AuditLog;
import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.sandbox.PublishedObjects;
import io.github.orbit.topic.TopicAccess.Policy;
import java.io.IOException;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("runtime")
@RequiredArgsConstructor
public class MemoryPublisher {
  private final PublishedObjects objects;
  private final AuditLog audit;
  private final TopicRepository topics;
  private final TopicAccess access;
  private final Guardrails guards;

  @Transactional(rollbackFor = Exception.class)
  public void remember(AuditLog.Context context, String source, String text) throws IOException {
    String topic = context.topic(), user = context.user();
    var policy = access.lookup(topic, true);
    if (policy.isEmpty() || !safe(policy.get(), text)) return;
    if (topics.publish(topic, user, source, text) == 1) {
      long version = topics.memoryVersion(topic, user);
      objects.saveMemory(topics.publishedMemory(topic, user, version));
      audit.append(context, "ORBIT", "MEMORY_SAVE", "SUCCESS", null, Map.of("version", version));
    }
  }

  public String available(String topic, String user, long version, Policy policy)
      throws IOException {
    if (version == 0) return "";
    return objects.memory(topics.publishedMemory(topic, user, version)).stream()
        .filter(text -> safe(policy, text))
        .collect(Collectors.joining("\n"));
  }

  private boolean safe(Policy policy, String text) {
    return !text.isBlank()
        && text.length() <= 128
        && !policy.blocked(text)
        && !policy.deniesInput(text)
        && !Guardrails.embedsCredential(text)
        && text.equals(guards.display(text, false));
  }
}

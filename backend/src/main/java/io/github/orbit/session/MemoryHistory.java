package io.github.orbit.session;

import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.sandbox.PublishedObjects;
import io.github.orbit.topic.MemorySource;
import io.github.orbit.topic.TopicAccess;
import io.github.orbit.topic.TopicAccess.Policy;
import java.io.IOException;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class MemoryHistory implements MemorySource {
  private final Optional<PublishedObjects> objects;
  private final SessionService sessions;
  private final TopicAccess topics;
  private final Guardrails guards;

  // Only this identifier goes into the event publication log.
  public record Completed(String runId) implements MemorySource.Completed {}

  @Override
  public Optional<Preference> extract(String runId) {
    var run = sessions.find(runId, false);
    if (run.status() != Run.Status.COMPLETED
        || run.delivery() == Run.Delivery.BLOCKED
        || !run.inputText().matches("^(记住：|我偏好|我的工作习惯是|我的业务背景是).+")) return Optional.empty();
    var s = sessions.session(run.sessionId(), false);
    // Hold the topic rules through publication in the listener transaction.
    var current = topics.lookup(s.topicId(), true);
    String text = run.inputText().replaceFirst("^记住：", "").strip();
    return current
        .filter(policy -> safe(policy, text))
        .map(policy -> new Preference(s.topicId(), s.userId(), text, sessions.context(s, run)));
  }

  String available(SessionService.Session session, Policy policy) throws IOException {
    if (session.agentSessionId() != null || session.memoryVersion() == 0) return "";
    String topic = session.topicId();
    String user = session.userId();
    long version = session.memoryVersion();
    return objects.orElseThrow().memory(topics.publishedMemory(topic, user, version)).stream()
        .filter(text -> safe(policy, text))
        .collect(Collectors.joining("\n"));
  }

  private boolean safe(Policy policy, String text) {
    return !text.isBlank()
        && text.length() <= 128
        && !policy.blocked(text)
        && !policy.deniesInput(text)
        && text.equals(guards.display(text, false));
  }
}

package io.github.orbit.session;

import io.github.orbit.sandbox.ObjectKeys;
import io.github.orbit.sandbox.PublishedObjects;
import io.github.orbit.sandbox.ResourceStore;
import io.github.orbit.session.SandboxBindings.Sandbox;
import io.github.orbit.topic.MemoryPublisher;
import io.github.orbit.topic.TopicAccess;
import java.io.IOException;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("runtime")
@RequiredArgsConstructor
class SandboxBootstrap {
  private final ResourceStore resources;
  private final PublishedObjects published;
  private final MemoryPublisher memory;

  @Value("${orbit.internal-url:http://orbit:8080}")
  private String internalUrl;

  private final SessionAccess sessions;

  private record Configuration(
      TopicAccess.Policy policy,
      String resourcesPrefix,
      PublishedObjects.Manifest manifest,
      long memoryVersion,
      String memory,
      String model) {}

  Map<String, String> prepare(Sandbox box, TopicAccess.Policy policy) throws IOException {
    var keys = new ObjectKeys.Session(box.topicId(), box.userId(), box.sessionId());
    var config =
        new Configuration(
            policy,
            ObjectKeys.resources(box.topicId(), box.configVersion()),
            policy.resourcesId() == null
                ? null
                : published.manifest(box.topicId(), box.configVersion(), policy.resourcesId()),
            box.memoryVersion(),
            memory.available(box.topicId(), box.userId(), box.memoryVersion(), policy),
            sessions.model(box.sessionId()));
    var directory = keys.generations() + box.generation() + "/bootstrap/";
    String key = directory + resources.saveObject(directory, config);
    // Gateway receives a reference to immutable configuration. Its storage role
    // is supplied by the platform, not by copying Orbit's own S3 credentials.
    return Map.of(
        "ORBIT_SESSION_ID",
        box.sessionId(),
        "ORBIT_USER_ID",
        box.userId(),
        "ORBIT_TOPIC_ID",
        box.topicId(),
        "ORBIT_SANDBOX_ID",
        box.sandboxId(),
        "ORBIT_GENERATION",
        Long.toString(box.generation()),
        "ORBIT_INTERNAL_URL",
        internalUrl,
        "ORBIT_SESSION_PREFIX",
        keys.base(),
        "ORBIT_BOOTSTRAP_KEY",
        key);
  }
}

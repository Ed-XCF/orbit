package io.github.orbit.topic;

import io.github.orbit.EngineName;
import io.github.orbit.ExecutionPolicy;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.TopicResources;
import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.sandbox.SnapshotStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@Profile("local")
@RequiredArgsConstructor
class TopicCatalog {
  private final TopicRepository topics;
  private final SnapshotStore objects;
  private final TopicAdministration administration;
  private final Guardrails guards;
  private final ExecutionPolicy.Codec policies;

  record Draft(@PositiveOrZero Long revision, @NotNull @Valid Configuration configuration) {}

  record Revision(@Positive long revision) {}

  record Publication(@Positive long revision, @NotNull Boolean enabled, @NotNull Boolean observe) {}

  void save(String topic, Draft change) {
    change.configuration().selfCheck();
    var before = change.revision() == null ? null : read(topic).configuration();
    administration.save(topic, change, store(change.configuration()), before);
  }

  void publish(String topic, Publication publication) {
    var config = draft(topic, publication.revision());
    var resources = config.resources();
    var rules = guards.current(false);
    if (!publication.observe()
        && resources.servers().stream().anyMatch(s -> !rules.allows(s.audience())))
      throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
    var mcp = McpGrants.describe(resources, objects);
    administration.publish(topic, publication, config, store(resources), mcp);
  }

  private String store(Object value) {
    try {
      return objects.saveObject(value);
    } catch (IOException failure) {
      throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
    }
  }

  record Summary(
      String topicId,
      String name,
      String description,
      EngineName engine,
      boolean enabled,
      Long activeVersion,
      Long observeVersion,
      boolean hasDraft,
      long revision) {}

  record Listing(List<Summary> topics) {}

  record Version(long version, String name, String image, boolean observe, Instant createdAt) {}

  record View(Summary topic, Configuration configuration, List<Version> versions) {}

  record Configuration(
      @NotBlank @Size(max = 96) String name,
      @NotNull @Size(max = 512) String description,
      @NotBlank @Size(max = 256) String image,
      @NotNull @Valid TopicResources resources,
      @NotNull @Size(max = 256) String denyInput,
      @NotNull @Size(max = 256) String denyOutput,
      @Positive int maxActive,
      @Positive @Max(8388608) long maxBytes,
      @Valid ExecutionPolicy execution) {
    void selfCheck() {
      ResourceValidation.check(this);
    }
  }

  record Stored(
      String name,
      String description,
      String image,
      String resourcesId,
      String skills,
      String audience,
      String denyInput,
      String denyOutput,
      int maxActive,
      long maxBytes,
      String executionJson) {
    // Releases created through the original single-skill API have no resource manifest.
    TopicResources legacy() {
      var skill =
          new TopicResources.Skill(
              "default", skills.length() <= 96 ? skills : "默认技能", Map.of("SKILL.md", skills));
      var server =
          new TopicResources.Server(audience, audience, "mock://" + audience, List.of("query"), "");
      return new TopicResources(List.of(skill), List.of(server), List.of());
    }
  }

  Listing list() {
    return new Listing(topics.catalog());
  }

  View read(String topic) {
    var summary = summary(topic);
    if (!summary.hasDraft() && summary.activeVersion() == null)
      throw new ServiceException(HttpStatus.CONFLICT);
    var config =
        summary.hasDraft()
            ? draft(topic, summary.revision())
            : release(topic, summary.activeVersion());
    return new View(summary, config, topics.versions(topic));
  }

  private Summary summary(String topic) {
    return topics.summary(topic).orElseThrow(() -> new ServiceException(HttpStatus.NOT_FOUND));
  }

  private Configuration draft(String topic, long revision) {
    var key =
        topics.draft(topic, revision).orElseThrow(() -> new ServiceException(HttpStatus.CONFLICT));
    return load(key, Configuration.class);
  }

  Configuration release(String topic, long version) {
    var r =
        topics
            .release(topic, version)
            .orElseThrow(() -> new ServiceException(HttpStatus.NOT_FOUND));
    var resources =
        r.resourcesId() == null ? r.legacy() : load(r.resourcesId(), TopicResources.class);
    return new Configuration(
        r.name(),
        r.description(),
        r.image(),
        resources,
        r.denyInput(),
        r.denyOutput(),
        r.maxActive(),
        r.maxBytes(),
        policies.read(r.executionJson()));
  }

  private <T> T load(String key, Class<T> type) {
    try {
      return objects.load(key, type);
    } catch (IOException failure) {
      throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
    }
  }
}

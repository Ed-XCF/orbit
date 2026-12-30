package io.github.orbit.topic;

import io.github.orbit.EngineName;
import io.github.orbit.ExecutionPolicy;
import io.github.orbit.Relevance;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.TopicResources;
import io.github.orbit.sandbox.ObjectKeys;
import io.github.orbit.sandbox.PublishedObjects;
import io.github.orbit.sandbox.ResourceStore;
import jakarta.validation.Valid;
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
@Profile("runtime")
@RequiredArgsConstructor
class TopicCatalog {
  private final TopicRepository topics;
  private final tools.jackson.databind.ObjectMapper json;
  private final io.github.orbit.guardrail.McpRegistry registry;

  @org.springframework.beans.factory.annotation.Value("${ORBIT_SANDBOX_IMAGES}")
  private List<String> images;

  private void requireImage(String image) {
    if (image.isBlank() || !images.contains(image))
      throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
  }

  void create(String topic, TopicAdministration.Release release) {
    release.selfCheck();
    requireImage(release.image());
    var resources = registry.bind(skill(release.skills()), release.audience(), release.tools());
    administration.create(
        topic,
        release,
        resources,
        access(() -> published.publish(topic, release.version(), resources)),
        McpGrants.describe(resources, objects));
  }

  private static TopicResources.Skill skill(String skills) {
    return new TopicResources.Skill(
        "default", skills.length() <= 96 ? skills : "默认技能", Map.of("SKILL.md", skills));
  }

  private final ResourceStore objects;
  private final PublishedObjects published;
  private final TopicAdministration administration;
  private final ExecutionPolicy.Codec policies;

  record Draft(@PositiveOrZero Long revision, @NotNull @Valid Configuration configuration) {}

  record Revision(@Positive long revision) {}

  record Publication(@Positive long revision, @NotNull Boolean enabled) {
    @com.fasterxml.jackson.annotation.JsonSetter("observe")
    void rejectRetiredMode(Boolean value) {
      if (Boolean.TRUE.equals(value))
        throw new IllegalArgumentException("Unsupported publication mode");
    }
  }

  void save(String topic, Draft change) {
    requireImage(change.configuration().image());
    io.github.orbit.guardrail.ResourceValidation.check(change.configuration().resources());
    var before = change.revision() == null ? null : read(topic).configuration();
    administration.save(
        topic,
        change,
        access(() -> objects.saveObject(ObjectKeys.drafts(topic), change.configuration())),
        before);
  }

  void publish(String topic, Publication publication) {
    var config = draft(topic, publication.revision());
    if (config.relevance() == null) throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
    requireImage(config.image());
    var resources = config.resources();
    io.github.orbit.guardrail.ResourceValidation.check(resources);
    var mcp = McpGrants.describe(resources, objects);
    long version = topics.nextVersion(topic);
    var key = access(() -> published.publish(topic, version, resources));
    administration.publish(topic, publication, config, version, key, mcp);
  }

  private interface Operation<T> {
    T perform() throws IOException;
  }

  private <T> T access(Operation<T> operation) {
    try {
      return operation.perform();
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
      boolean hasDraft,
      long revision) {}

  record Listing(List<Summary> topics, List<String> images) {}

  record Version(long version, String name, String image, boolean draftOnly, Instant createdAt) {}

  record View(Summary topic, Configuration configuration, List<Version> versions) {}

  record Configuration(
      @NotBlank @Size(max = 96) String name,
      @NotNull @Size(max = 512) String description,
      @NotBlank @Size(max = 256) String image,
      @jakarta.validation.constraints.Pattern(regexp = "[A-Za-z0-9_./:-]{0,128}") String model,
      @NotNull @Valid TopicResources resources,
      @NotNull @Size(max = 256) String denyInput,
      @NotNull @Size(max = 256) String denyOutput,
      @Positive int maxActive,
      @Valid ExecutionPolicy execution,
      Relevance relevance,
      TopicAccess.OutputMode outputMode) {
    public Configuration {
      // Older S3 drafts predate output_mode. ResourceStore verifies the original bytes before
      // decoding.
      outputMode = TopicAccess.OutputMode.effective(outputMode, false);
    }
  }

  record Stored(
      String name,
      String description,
      String image,
      String model,
      String resourcesId,
      String skills,
      String audience,
      String denyInput,
      String denyOutput,
      int maxActive,
      String executionJson,
      String relevanceJson,
      TopicAccess.OutputMode outputMode) {
    // Releases created through the original single-skill API have no resource manifest.
    TopicResources legacy() {
      return new TopicResources(List.of(skill(skills)), List.of(), List.of());
    }
  }

  Listing list() {
    return new Listing(topics.catalog(), images);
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
    return access(() -> objects.load(ObjectKeys.drafts(topic), key, Configuration.class));
  }

  Configuration release(String topic, long version) {
    var r =
        topics
            .release(topic, version)
            .orElseThrow(() -> new ServiceException(HttpStatus.NOT_FOUND));
    var resources =
        r.resourcesId() == null
            ? r.legacy()
            : access(() -> published.resources(topic, version, r.resourcesId()));
    return new Configuration(
        r.name(),
        r.description(),
        r.image(),
        r.model(),
        resources,
        r.denyInput(),
        r.denyOutput(),
        r.maxActive(),
        policies.read(r.executionJson()),
        r.relevanceJson() == null ? null : json.readValue(r.relevanceJson(), Relevance.class),
        r.outputMode());
  }
}

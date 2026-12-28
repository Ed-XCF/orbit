package io.github.orbit.topic;

import io.github.orbit.ExecutionPolicy;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.TopicResources;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.guardrail.Guardrails;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class TopicAdministration {
  private final AuditLog audit;
  private final TopicRepository topics;
  private final ExecutionPolicy.Codec policies;

  record Release(
      @Positive long version,
      @NotBlank @Pattern(regexp = "[a-z0-9_-]{1,128}") String audience,
      @NotBlank @Size(max = 256) String image,
      @NotBlank @Size(max = 65536) String skills,
      @NotNull @Size(max = 256) String denyInput,
      @NotNull @Size(max = 256) String denyOutput,
      Boolean observe,
      @Positive int maxActive,
      @Positive @Max(8388608) long maxBytes,
      @Valid ExecutionPolicy execution) {
    void selfCheck() {
      if (audience.equals("disabled") || Guardrails.embedsCredential(skills))
        throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
    }
  }

  record Activation(
      @Positive long version, @NotNull Boolean enabled, @PositiveOrZero Long revision) {}

  @Transactional(rollbackFor = Exception.class)
  public void create(String topic, Release release) {
    release.selfCheck();
    if (topics.initialize(topic, release.version()) == 1)
      audit.configuration(topic, null, "TOPIC_CREATE", Map.of());
    if (topics.add(
            topic,
            release.version(),
            release.image(),
            release.skills(),
            release.audience(),
            release.denyInput(),
            release.denyOutput(),
            Boolean.TRUE.equals(release.observe()),
            release.maxActive(),
            release.maxBytes(),
            null,
            "",
            null,
            null,
            policies.write(release.execution()))
        != 1) throw new ServiceException(HttpStatus.CONFLICT);
    audit.configuration(
        topic,
        release.version(),
        "TOPIC_PUBLISH",
        Map.of("mode", Boolean.TRUE.equals(release.observe()) ? "OBSERVE" : "ENFORCE"));
  }

  @Transactional(rollbackFor = Exception.class)
  public void save(
      String topic, TopicCatalog.Draft change, String key, TopicCatalog.Configuration before) {
    if (change.revision() == null && topics.initialize(topic, 0) != 1)
      throw new ServiceException(HttpStatus.CONFLICT);
    var config = change.configuration();
    if (topics.saveDraft(
            topic,
            change.revision() == null ? 0 : change.revision(),
            key,
            config.name(),
            config.description())
        != 1) throw new ServiceException(HttpStatus.CONFLICT);
    var detail = Map.of("revision", change.revision() == null ? 1L : change.revision() + 1);
    if (before == null) audit.configuration(topic, null, "TOPIC_CREATE", detail);
    else if (!config.name().equals(before.name())
        || !config.description().equals(before.description()))
      audit.configuration(topic, null, "TOPIC_UPDATE", detail);
    var previous =
        before == null
            ? new TopicResources(java.util.List.of(), java.util.List.of(), java.util.List.of())
            : before.resources();
    if (!config.resources().skills().equals(previous.skills()))
      audit.configuration(topic, null, "SKILL_UPDATE", detail);
    if (!config.resources().servers().equals(previous.servers()))
      audit.configuration(topic, null, "MCP_UPDATE", detail);
    if (!config.resources().helpers().equals(previous.helpers()))
      audit.configuration(topic, null, "EXCHANGE_UPDATE", detail);
    if (before == null
        || !config.image().equals(before.image())
        || config.maxBytes() != before.maxBytes()
        || config.maxActive() != before.maxActive())
      audit.configuration(topic, null, "RUNTIME_UPDATE", detail);
    if (before == null
        || !config.denyInput().equals(before.denyInput())
        || !config.denyOutput().equals(before.denyOutput())
        || !java.util.Objects.equals(config.execution(), before.execution()))
      audit.configuration(topic, null, "GUARD_UPDATE", detail);
    audit.configuration(topic, null, "DRAFT_SAVE", detail);
  }

  @Transactional(rollbackFor = Exception.class)
  public void discard(String topic, long revision) {
    audit.configuration(topic, null, "DRAFT_DISCARD", Map.of("revision", revision));
    if (topics.clearDraft(topic, revision, false) != 1)
      throw new ServiceException(HttpStatus.CONFLICT);
  }

  @Transactional(rollbackFor = Exception.class)
  public void publish(
      String topic,
      TopicCatalog.Publication publication,
      TopicCatalog.Configuration config,
      String key,
      String mcp) {
    // Claim exactly the draft that was staged outside the transaction.
    if (topics.clearDraft(topic, publication.revision(), true) != 1)
      throw new ServiceException(HttpStatus.CONFLICT);
    var before = topics.summary(topic).orElseThrow();
    var version = topics.nextVersion(topic);
    var resources = config.resources();
    var names =
        resources.skills().stream()
            .map(TopicResources.Skill::name)
            .collect(Collectors.joining("、"));
    var targets =
        resources.servers().stream()
            .map(TopicResources.Server::audience)
            .collect(Collectors.joining(","));
    if (topics.add(
                topic,
                version,
                config.image(),
                names,
                targets,
                config.denyInput(),
                config.denyOutput(),
                publication.observe(),
                config.maxActive(),
                config.maxBytes(),
                config.name(),
                config.description(),
                key,
                mcp,
                policies.write(config.execution()))
            != 1
        || topics.activate(topic, version, publication.enabled(), null) != 1)
      throw new ServiceException(HttpStatus.CONFLICT);
    audit.configuration(
        topic,
        version,
        "TOPIC_PUBLISH",
        Map.of(
            "revision",
            publication.revision(),
            "mode",
            publication.observe() ? "OBSERVE" : "ENFORCE",
            "enabled",
            publication.enabled()));
    enabled(before, version, publication.enabled());
  }

  private void enabled(TopicCatalog.Summary before, long version, boolean enabled) {
    if (before.enabled() != enabled)
      audit.configuration(
          before.topicId(), version, enabled ? "TOPIC_ENABLE" : "TOPIC_DISABLE", Map.of());
  }

  @Transactional(rollbackFor = Exception.class)
  public void activate(String topic, Activation activation) {
    var before =
        topics.lockSummary(topic).orElseThrow(() -> new ServiceException(HttpStatus.NOT_FOUND));
    if (topics.activate(topic, activation.version(), activation.enabled(), activation.revision())
        != 1)
      throw new ServiceException(
          activation.revision() == null ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT);
    enabled(before, activation.version(), activation.enabled());
    if (!java.util.Objects.equals(before.activeVersion(), activation.version())
        || before.observeVersion() != null)
      audit.configuration(
          topic, activation.version(), "TOPIC_SWITCH", Map.of("enabled", activation.enabled()));
  }
}

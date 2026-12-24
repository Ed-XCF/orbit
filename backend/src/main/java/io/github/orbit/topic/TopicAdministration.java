package io.github.orbit.topic;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.TopicResources;
import io.github.orbit.guardrail.Guardrails;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class TopicAdministration {
  private final TopicRepository topics;

  record Release(
      @Positive long version,
      @NotBlank @Pattern(regexp = "[a-z0-9_-]{1,128}") String audience,
      @NotBlank @Size(max = 256) String image,
      @NotBlank @Size(max = 65536) String skills,
      @NotNull @Size(max = 256) String denyInput,
      @NotNull @Size(max = 256) String denyOutput,
      Boolean observe,
      @Positive int maxActive,
      @Positive @Max(8388608) long maxBytes) {
    void selfCheck() {
      if (audience.equals("disabled") || Guardrails.embedsCredential(skills))
        throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
    }
  }

  record Activation(
      @Positive long version, @NotNull Boolean enabled, @PositiveOrZero Long revision) {}

  record Membership(@NotBlank @Size(max = 128) String userId, @NotNull Boolean enabled) {}

  @Transactional(rollbackFor = Exception.class)
  public void create(String topic, Release release) {
    release.selfCheck();
    topics.initialize(topic, release.version());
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
            null)
        != 1) throw new ServiceException(HttpStatus.CONFLICT);
  }

  @Transactional(rollbackFor = Exception.class)
  public void save(String topic, TopicCatalog.Draft change, String key) {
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
  }

  @Transactional(rollbackFor = Exception.class)
  public void discard(String topic, long revision) {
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
                mcp)
            != 1
        || topics.activate(topic, version, publication.enabled(), null) != 1)
      throw new ServiceException(HttpStatus.CONFLICT);
  }

  @Transactional(rollbackFor = Exception.class)
  public void activate(String topic, Activation activation) {
    if (topics.activate(topic, activation.version(), activation.enabled(), activation.revision())
        != 1)
      throw new ServiceException(
          activation.revision() == null ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT);
  }

  @Transactional(rollbackFor = Exception.class)
  public void membership(String topic, Membership membership) {
    if (topics.membership(topic, membership.userId(), membership.enabled()) != 1)
      throw new ServiceException(HttpStatus.NOT_FOUND);
  }
}

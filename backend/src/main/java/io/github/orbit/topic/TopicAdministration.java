package io.github.orbit.topic;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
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
      @Positive @Max(8388608) long maxBytes) {}

  record Activation(@Positive long version, @NotNull Boolean enabled) {}

  record Membership(@NotBlank @Size(max = 128) String userId, @NotNull Boolean enabled) {}

  @Transactional(rollbackFor = Exception.class)
  public void create(String topic, Release release) {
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
            release.maxBytes())
        != 1) throw new ServiceException(HttpStatus.CONFLICT);
  }

  @Transactional(rollbackFor = Exception.class)
  public void activate(String topic, Activation activation) {
    if (topics.activate(topic, activation.version(), activation.enabled()) != 1)
      throw new ServiceException(HttpStatus.NOT_FOUND);
  }

  @Transactional(rollbackFor = Exception.class)
  public void membership(String topic, Membership membership) {
    if (topics.membership(topic, membership.userId(), membership.enabled()) != 1)
      throw new ServiceException(HttpStatus.NOT_FOUND);
  }
}

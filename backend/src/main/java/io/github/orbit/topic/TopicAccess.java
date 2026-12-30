package io.github.orbit.topic;

import static io.github.orbit.LiteralRule.matches;

import io.github.orbit.EngineName;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.sandbox.PublishedObjects;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TopicAccess {
  private final TopicRepository topics;

  public enum OutputMode {
    @com.fasterxml.jackson.annotation.JsonProperty("enforce")
    ENFORCE,
    @com.fasterxml.jackson.annotation.JsonProperty("audit")
    AUDIT,
    @com.fasterxml.jackson.annotation.JsonProperty("off")
    OFF;

    static OutputMode effective(OutputMode mode, boolean blockOutput) {
      return blockOutput || mode == null ? ENFORCE : mode;
    }
  }

  public record Policy(
      EngineName engine,
      long policyVersion,
      boolean blockOutput,
      String image,
      String skills,
      String audience,
      String resourcesId,
      String mcpGrants,
      String denyInput,
      String denyOutput,
      int maxActive,
      String executionJson,
      String relevanceJson,
      OutputMode outputMode) {
    public Policy {
      outputMode = OutputMode.effective(outputMode, blockOutput);
    }

    public boolean permits(String target, String tool) {
      return McpGrants.permits(audience, mcpGrants, target, tool);
    }

    public boolean retains(Resources prior) {
      return McpGrants.retained(prior, this);
    }

    public boolean blocked(String text) {
      return blockOutput || matches(denyOutput, text);
    }

    public boolean deniesInput(String text) {
      return matches(denyInput, text);
    }
  }

  public record Resources(
      String image,
      String skills,
      String audience,
      String resourcesId,
      String mcpGrants,
      String executionJson) {
    public boolean includes(String target) {
      return audience != null
          && !audience.isEmpty()
          && List.of(audience.split(",")).contains(target);
    }
  }

  public Resources resources(String topic, long version, Policy current) {
    return version == current.policyVersion()
        ? new Resources(
            current.image(),
            current.skills(),
            current.audience(),
            current.resourcesId(),
            current.mcpGrants(),
            current.executionJson())
        : topics.resources(topic, version).orElseThrow();
  }

  public long memoryVersion(String topic, String user) {
    return topics.memoryVersion(topic, user);
  }

  public List<Long> memoryVersions(String topic, String user, Long before) {
    return topics.memoryVersions(topic, user, before);
  }

  public PublishedObjects.Memory publishedMemory(String topic, String user, long version) {
    if (!topics.published(topic, user, version)) throw new ServiceException(HttpStatus.NOT_FOUND);
    return topics.publishedMemory(topic, user, version);
  }

  public void requireAll(List<String> ids) {
    if (!ids.isEmpty() && topics.available(ids) != ids.size())
      throw new ServiceException(HttpStatus.FORBIDDEN);
  }

  public Policy require(String topic, boolean lock) {
    return lookup(topic, lock).orElseThrow(() -> new ServiceException(HttpStatus.FORBIDDEN));
  }

  public Optional<Policy> lookup(String topic, boolean lock) {
    return lock ? topics.lockId(topic).flatMap(topics::read) : topics.read(topic);
  }
}

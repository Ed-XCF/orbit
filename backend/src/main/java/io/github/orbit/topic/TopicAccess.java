package io.github.orbit.topic;

import static io.github.orbit.LiteralRule.matches;

import io.github.orbit.EngineName;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TopicAccess {
  private final TopicRepository topics;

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
      Long observeVersion,
      String observeInput,
      String observeOutput,
      int maxActive,
      long maxBytes,
      String executionJson,
      String observeExecutionJson,
      Long observeMaxBytes,
      String observeAudience,
      String observeMcpGrants) {
    public boolean candidateAllows(String target, String tool) {
      return McpGrants.permits(observeAudience, observeMcpGrants, target, tool);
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

    public boolean observesInput(String text) {
      return matches(observeInput, text);
    }

    public boolean observesOutput(String text) {
      return matches(observeOutput, text);
    }
  }

  public record Resources(
      String image,
      String skills,
      String audience,
      String resourcesId,
      String mcpGrants,
      long maxBytes,
      String executionJson) {
    public Resources restrictTo(String allowed) {
      return new Resources(image, skills, allowed, resourcesId, mcpGrants, maxBytes, executionJson);
    }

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
            current.maxBytes(),
            current.executionJson())
        : topics.resources(topic, version).orElseThrow();
  }

  public long memoryVersion(String topic, String user) {
    return topics.memoryVersion(topic, user);
  }

  public List<String> memory(String topic, String user, long version) {
    return topics.memory(topic, user, version);
  }

  public void requireAll(List<String> ids) {
    if (!ids.isEmpty() && topics.available(ids) != ids.size())
      throw new ServiceException(HttpStatus.FORBIDDEN);
  }

  public Policy require(String topic, boolean lock) {
    return lookup(topic, lock).orElseThrow(() -> new ServiceException(HttpStatus.FORBIDDEN));
  }

  public Optional<Policy> lookup(String topic, boolean lock) {
    return lock ? topics.lock(topic) : topics.read(topic);
  }
}

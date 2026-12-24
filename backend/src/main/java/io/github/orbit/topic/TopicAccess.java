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
      String denyInput,
      String denyOutput,
      Long observeVersion,
      String observeInput,
      String observeOutput,
      int maxActive,
      long maxBytes,
      long memoryVersion) {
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

  public record Resources(String image, String skills, String audience, long maxBytes) {}

  public Resources resources(String topic, long version, Policy current) {
    return version == current.policyVersion()
        ? new Resources(current.image(), current.skills(), current.audience(), current.maxBytes())
        : topics.resources(topic, version).orElseThrow();
  }

  public List<String> memory(String topic, String user, long version) {
    return topics.memory(topic, user, version);
  }

  public Policy require(String topic, String user, boolean lock) {
    return lookup(topic, user, lock).orElseThrow(() -> new ServiceException(HttpStatus.FORBIDDEN));
  }

  public Optional<Policy> lookup(String topic, String user, boolean lock) {
    return lock ? topics.lock(topic, user) : topics.read(topic, user);
  }
}

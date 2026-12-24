package io.github.orbit.topic;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TopicAccess {
  private final TopicRepository topics;

  public record Policy(
      String engine,
      long policyVersion,
      boolean blockOutput,
      String image,
      String skills,
      String audience,
      String denyInput,
      String denyOutput,
      boolean observe,
      long memoryVersion) {
    public boolean blocked(String text) {
      return blockOutput || (!observe && matches(text, denyOutput));
    }

    public boolean deniesInput(String text) {
      return !observe && matches(text, denyInput);
    }

    public boolean observesInput(String text) {
      return observe && matches(text, denyInput);
    }

    public boolean observesOutput(String text) {
      return observe && matches(text, denyOutput);
    }

    private boolean matches(String text, String rule) {
      return rule != null && !rule.isEmpty() && text.contains(rule);
    }
  }

  @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
  public void publish(String topic, String user, String run, String text) {
    topics.publish(topic, user, run, text);
  }

  public String memory(String topic, String user, long version) {
    return version == 0 ? "" : topics.memory(topic, user, version).orElseThrow();
  }

  public Policy require(String topic, String user, boolean lock) {
    return lookup(topic, user, lock).orElseThrow(() -> new ServiceException(HttpStatus.FORBIDDEN));
  }

  public Optional<Policy> lookup(String topic, String user, boolean lock) {
    return lock ? topics.lock(topic, user) : topics.read(topic, user);
  }
}

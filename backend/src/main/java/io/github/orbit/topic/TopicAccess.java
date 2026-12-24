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

  public record Policy(String engine, long policyVersion, boolean blockOutput) {}

  public Policy require(String topic, String user, boolean lock) {
    return lookup(topic, user, lock).orElseThrow(() -> new ServiceException(HttpStatus.FORBIDDEN));
  }

  public Optional<Policy> lookup(String topic, String user, boolean lock) {
    return lock ? topics.lock(topic, user) : topics.read(topic, user);
  }
}

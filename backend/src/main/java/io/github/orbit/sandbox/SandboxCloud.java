package io.github.orbit.sandbox;

import java.util.Map;

public interface SandboxCloud {
  enum State {
    STARTING,
    RUNNING,
    STOPPED,
    UNKNOWN
  }

  record Instance(String instanceId, State state) {}

  record Connection(String wssUrl, String trafficToken) {
    @Override
    public String toString() {
      return "Connection[redacted]";
    }
  }

  /** expiresAt is the STS expiration time in Unix seconds. */
  record Sts(String secretId, String secretKey, String token, long expiresAt) {
    @Override
    public String toString() {
      return "Sts[redacted]";
    }
  }

  Instance create(String sandboxId, String image, Map<String, String> env);

  Instance describe(String sandboxId, String instanceId);

  void stop(String instanceId);

  Connection connect(String instanceId);

  Sts issue(String instanceId);

  void cancel(String instanceId, String taskId);
}

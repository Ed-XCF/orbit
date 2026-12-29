package io.github.orbit.sandbox;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

public final class ObjectKeys {
  private ObjectKeys() {}

  private static String segment(String id) {
    return id.matches("[A-Za-z0-9_-]{1,128}")
        ? id
        : "~"
            + Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(id.getBytes(StandardCharsets.UTF_8));
  }

  private static String resources(String topic) {
    return "topics/" + segment(topic) + "/resources/";
  }

  static String resources(String topic, long version) {
    return resources(topic) + version + "/";
  }

  public static String drafts(String topic) {
    return resources(topic) + "drafts/";
  }

  private static String user(String topic, String user) {
    return "topics/" + segment(topic) + "/users/" + segment(user) + "/";
  }

  static String memory(String topic, String user, long version) {
    return user(topic, user) + "memory/" + version + "/preferences.json";
  }

  public record Session(String topicId, String userId, String sessionId) {
    private String base() {
      return user(topicId, userId) + "sessions/" + segment(sessionId) + "/";
    }

    String history() {
      return base() + "history/";
    }

    String snapshots() {
      return base() + "snapshots/";
    }

    public String events(String run) {
      return base() + "events/" + segment(run) + "/";
    }
  }
}

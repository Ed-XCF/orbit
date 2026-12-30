package io.github.orbit.session;

import io.github.orbit.session.SandboxCredentials.Credentials;
import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.springframework.util.Assert;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.params.SetParams;
import tools.jackson.databind.json.JsonMapper;

/** Called under the sandbox row lock. Never reissue after a lost response or ambiguous STS call. */
final class ReadyRetryCache {
  private static final JsonMapper JSON = new JsonMapper();
  private static final int MAX_INSTANCE_SECONDS = 86400;

  private record Entry(Instant expiresAt, Credentials value) {}

  private final Map<String, Entry> local = new ConcurrentHashMap<>();
  private final URI redis;

  ReadyRetryCache(String uri) {
    redis = uri.isBlank() ? null : URI.create(uri);
    if (redis != null)
      Assert.state(
          "rediss".equals(redis.getScheme())
              || ("redis".equals(redis.getScheme()) && "127.0.0.1".equals(redis.getHost())),
          "Remote ready cache requires TLS");
  }

  void expire(Instant now) {
    local.values().removeIf(value -> !value.expiresAt().isAfter(now));
  }

  Credentials resolve(String id, boolean first, Instant now, Supplier<Credentials> issue) {
    if (redis != null) return shared("orbit:ready:" + id, first, issue);
    var prior = local.get(id);
    if (prior != null) return prior.value();
    if (!first) return null;
    // Reserve before calling STS. A timeout could mean the cloud already issued the token.
    local.put(id, new Entry(now.plusSeconds(MAX_INSTANCE_SECONDS), null));
    var value = issue.get();
    local.put(id, new Entry(value.expiredAt(), value));
    return value;
  }

  private Credentials shared(String key, boolean first, Supplier<Credentials> issue) {
    try (var client = new Jedis(redis, 2000)) {
      Assert.state(
          "".equals(client.configGet("save").get("save"))
              && "no".equals(client.configGet("appendonly").get("appendonly")),
          "Ready cache requires volatile Redis");
      var prior = client.get(key);
      if (prior != null)
        return prior.equals("pending") ? null : JSON.readValue(prior, Credentials.class);
      if (!first
          || !"OK"
              .equals(
                  client.set(key, "pending", SetParams.setParams().nx().ex(MAX_INSTANCE_SECONDS))))
        return null;
      var value = issue.get();
      var ttl = SetParams.setParams().xx().exAt(value.expiredAt().getEpochSecond());
      Assert.state(
          "OK".equals(client.set(key, JSON.writeValueAsString(value), ttl)),
          "Lost STS reservation");
      return value;
    }
  }
}

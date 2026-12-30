package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.sandbox.SandboxCloud;
import io.github.orbit.session.SandboxBindings.Sandbox;
import io.github.orbit.session.SandboxBindings.Status;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Profile("runtime")
@RequiredArgsConstructor
class SandboxCredentials {
  private final SandboxBindings bindings;
  private final SessionAccess access;
  private final SandboxCloud cloud;
  private final ConnectionTickets tickets;
  private final AuditLog audit;
  private final Clock clock;
  private final TransactionTemplate tx;

  record Credentials(String tmpSecretId, String tmpSecretKey, String token, Instant expiredAt) {
    @Override
    public String toString() {
      return "Credentials[redacted]";
    }
  }

  record Ready(String sandboxId, long generation, Status status, Credentials sts) {}

  record Connection(
      String sessionId,
      String sandboxId,
      long generation,
      String wssUrl,
      String trafficToken,
      String ticket,
      int ticketExpiresIn) {
    @Override
    public String toString() {
      return "Connection[redacted]";
    }
  }

  record Identity(
      String userId, String topicId, String sessionId, String sandboxId, long generation) {}

  private ReadyRetryCache retries = new ReadyRetryCache("");

  @Value("${orbit.ags.ready-redis-uri:}")
  void configureRetries(String uri) {
    retries = new ReadyRetryCache(uri);
  }

  @Scheduled(fixedDelayString = "PT1M")
  void expire() {
    retries.expire(clock.instant());
  }

  private Credentials issueSts(Sandbox box) {
    var issued = cloud.issue(box.instanceId());
    return new Credentials(
        issued.secretId(),
        issued.secretKey(),
        issued.token(),
        Instant.ofEpochSecond(issued.expiresAt()));
  }

  Ready ready(String id, long generation) {
    return tx.execute(
        status -> {
          var box = bindings.lock(id);
          if (box.generation() != generation
              || box.instanceId() == null
              || (box.status() != Status.STARTING && box.status() != Status.RUNNING))
            throw new ServiceException(HttpStatus.CONFLICT);
          access.require(box.sessionId(), box.userId());
          Credentials value;
          try {
            value =
                retries.resolve(id, box.readyAt() == null, clock.instant(), () -> issueSts(box));
          } catch (RuntimeException unavailable) {
            throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
          }
          if (value == null
              || !value.expiredAt().isAfter(clock.instant())
              || (box.stsExpiresAt() != null
                  && !box.stsExpiresAt().toInstant().equals(value.expiredAt())))
            throw new ServiceException(HttpStatus.CONFLICT);
          if (box.readyAt() == null) {
            bindings.ready(id, value.expiredAt().getEpochSecond());
            audit.append(box.context(), "AGENT", "SANDBOX_READY", "SUCCESS", null, Map.of());
          }
          return new Ready(id, generation, Status.RUNNING, value);
        });
  }

  Connection issue(Sandbox box) {
    SandboxCloud.Connection entrance;
    try {
      entrance = cloud.connect(box.instanceId());
    } catch (RuntimeException unavailable) {
      throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
    }
    return tx.execute(
        status -> {
          requireAuthorized(box.sandboxId());
          String ticket = tickets.issue(box.sandboxId());
          audit.append(box.context(), "BACKEND", "TICKET_ISSUE", "SUCCESS", null, Map.of());
          return new Connection(
              box.sessionId(),
              box.sandboxId(),
              box.generation(),
              entrance.wssUrl(),
              entrance.trafficToken(),
              ticket,
              ConnectionTickets.LIFETIME_SECONDS);
        });
  }

  Identity redeem(String id, String ticket) {
    return tx.execute(
        status -> {
          var box = requireAuthorized(id);
          if (!tickets.consume(id, ticket)) throw new ServiceException(HttpStatus.FORBIDDEN);
          audit.append(box.context(), "AGENT", "TICKET_REDEEM", "SUCCESS", null, Map.of());
          return new Identity(box.userId(), box.topicId(), box.sessionId(), id, box.generation());
        });
  }

  private Sandbox requireAuthorized(String id) {
    var box = bindings.lock(id);
    if (box.status() != Status.RUNNING) throw new ServiceException(HttpStatus.CONFLICT);
    access.require(box.sessionId(), box.userId());
    return box;
  }
}

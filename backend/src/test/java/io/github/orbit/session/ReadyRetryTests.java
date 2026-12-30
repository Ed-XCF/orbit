package io.github.orbit.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.sandbox.SandboxCloud;
import io.github.orbit.session.SandboxBindings.Status;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "ORBIT_TEST_READY_REDIS_URI", matches = ".+")
class ReadyRetryTests {
  private final String id = UUID.randomUUID().toString();
  private final SandboxBindings bindings = mock(SandboxBindings.class);
  private final SandboxCloud cloud = mock(SandboxCloud.class);
  private final OffsetDateTime now = Instant.now().atOffset(ZoneOffset.UTC).withNano(0);
  private final long expires = now.plusHours(2).toEpochSecond();

  private SandboxCredentials node() {
    var service =
        new SandboxCredentials(
            bindings,
            mock(SessionAccess.class),
            cloud,
            mock(ConnectionTickets.class),
            mock(AuditLog.class),
            Clock.systemUTC(),
            new TransactionTemplate(mock(PlatformTransactionManager.class)));
    service.configureRetries(System.getenv("ORBIT_TEST_READY_REDIS_URI"));
    return service;
  }

  private SandboxBindings.Sandbox box(boolean ready) {
    return new SandboxBindings.Sandbox(
        id,
        "instance",
        "s",
        "u",
        "t",
        1,
        1,
        0,
        ready ? Status.RUNNING : Status.STARTING,
        false,
        false,
        null,
        now,
        ready ? now : null,
        ready ? now.plusHours(2) : null,
        null);
  }

  @Test
  void readySurvivesLossOfFirstProcessWithoutIssuingAgain() {
    when(bindings.lock(id)).thenReturn(box(false), box(true));
    when(cloud.issue("instance"))
        .thenReturn(new SandboxCloud.Sts("tmp", "secret", "token", expires));
    var first = node().ready(id, 1);
    assertThat(node().ready(id, 1)).isEqualTo(first);
    verify(cloud).issue("instance");
  }

  @Test
  void ambiguousStsFailureDoesNotTriggerAnotherIssuance() {
    when(bindings.lock(id)).thenReturn(box(false));
    when(cloud.issue("instance")).thenThrow(new IllegalStateException("timeout"));
    assertThatThrownBy(() -> node().ready(id, 1)).isInstanceOf(ServiceException.class);
    assertThatThrownBy(() -> node().ready(id, 1)).isInstanceOf(ServiceException.class);
    verify(cloud).issue("instance");
  }

  @Test
  void lossOfSharedCacheAfterCommitFailsClosed() {
    when(bindings.lock(id)).thenReturn(box(true));
    assertThatThrownBy(() -> node().ready(id, 1)).isInstanceOf(ServiceException.class);
    verifyNoInteractions(cloud);
  }
}

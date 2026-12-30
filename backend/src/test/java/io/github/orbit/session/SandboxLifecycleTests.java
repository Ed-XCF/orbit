package io.github.orbit.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.orbit.EngineName;
import io.github.orbit.ErrorRenderer;
import io.github.orbit.ServiceExceptionControllerAdvice;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.sandbox.SandboxCloud;
import io.github.orbit.topic.TopicAccess;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "ORBIT_INTEGRATION", matches = "true")
class SandboxLifecycleTests {
  private final String schema = "sandbox_test_" + UUID.randomUUID().toString().replace("-", "");
  private final DriverManagerDataSource source =
      new DriverManagerDataSource(
          System.getenv("ORBIT_DATABASE_URL"),
          System.getenv("ORBIT_DATABASE_USERNAME"),
          System.getenv("ORBIT_DATABASE_PASSWORD"));
  private final JdbcClient db = JdbcClient.create(source);

  @BeforeEach
  void prepare() throws Exception {
    db.sql("create schema " + schema).update();
    source.setSchema(schema);
    try (var connection = source.getConnection();
        var statement = connection.createStatement();
        var scripts = Files.list(Path.of("../sql"))) {
      for (var script :
          scripts.filter(path -> path.getFileName().toString().endsWith(".sql")).sorted().toList())
        statement.execute(Files.readString(script));
    }
    db.sql("insert into orbit_topic(topic_id,engine) values('topic','DSH_AGENT')").update();
    db.sql(
            "insert into orbit_session(session_id,topic_id,user_id,engine)"
                + " values('s','topic','u','DSH_AGENT'),('s2','topic','u','DSH_AGENT')")
        .update();
  }

  @AfterEach
  void teardown() {
    db.sql("drop schema " + schema + " cascade").update();
  }

  @Test
  void unknownBindingStillOccupiesTheSessionUntilConfirmedStopped() {
    String insert =
        """
        insert into orbit_sandbox(sandbox_id,generation,user_id,topic_id,session_id,status,config_version,memory_version)
        values(?,?,'u','topic','s','UNKNOWN',1,0)
        """;
    db.sql(insert).params("one", 1).update();
    assertThatThrownBy(() -> db.sql(insert).params("two", 2).update())
        .isInstanceOf(DuplicateKeyException.class);
    db.sql("update orbit_sandbox set status='STOPPED',stopped_at=now() where sandbox_id='one'")
        .update();
    assertThat(db.sql(insert).params("two", 2).update()).isOne();
  }

  @Test
  void concurrentReservationsSerializeAndDoNotDoubleBook() throws Exception {
    db.sql("update orbit_capacity set max_per_user=1").update();
    var bindings = new SandboxBindings(db);
    var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
    var start = new CyclicBarrier(2);
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      var attempts =
          List.of("s", "s2").stream()
              .map(
                  id ->
                      workers.submit(
                          () -> {
                            start.await();
                            return tx.execute(
                                status -> bindings.reserve(id, "u", "topic", 1L, 0L, 2, false));
                          }))
              .toList();
      var first = attempts.getFirst().get();
      var second = attempts.getLast().get();
      assertThat(List.of(first, second).stream().filter(result -> result.isPresent())).hasSize(1);
      var box = first.orElseGet(second::orElseThrow);
      assertThat(box.generation()).isOne();
      assertThatThrownBy(() -> bindings.requireRunning(box.sessionId()))
          .isInstanceOf(ServiceException.class);
      tx.executeWithoutResult(status -> bindings.terminate(box));
      var next =
          tx.execute(status -> bindings.reserve(box.sessionId(), "u", "topic", 1L, 0L, 2, false))
              .orElseThrow();
      assertThat(next.generation()).isEqualTo(2);
    }
  }

  @Test
  void ticketsCannotBeReplayedOrUsedAfterExpiry() throws Exception {
    var bindings = new SandboxBindings(db);
    String id = bindings.reserve("s", "u", "topic", 1, 0, 1, false).orElseThrow().sandboxId();
    var tickets = new ConnectionTickets(db);
    String ticket = tickets.issue(id);
    assertThat(db.sql("select digest from orbit_connection_ticket").query(String.class).single())
        .doesNotContain(ticket);
    assertThat(tickets.consume("other", ticket)).isFalse();
    var start = new CyclicBarrier(2);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var results =
          List.of(1, 2).stream()
              .map(
                  i ->
                      pool.submit(
                          () -> {
                            start.await();
                            return tickets.consume(id, ticket);
                          }))
              .toList();
      assertThat(List.of(results.getFirst().get(), results.getLast().get()))
          .containsExactlyInAnyOrder(true, false);
    }
    String expired = tickets.issue(id);
    db.sql("update orbit_connection_ticket set expires_at=now()").update();
    assertThat(tickets.consume(id, expired)).isFalse();
  }

  private final class Scenario {
    final SandboxBindings bindings = new SandboxBindings(db);
    final AuditLog audit = mock(AuditLog.class);
    final SandboxCloud cloud = mock(SandboxCloud.class);
    final SandboxBootstrap bootstrap = mock(SandboxBootstrap.class);
    final SandboxLifecycle lifecycle;
    final SandboxCredentials credentials;

    Scenario() throws Exception {
      var topics = mock(TopicAccess.class);
      var policy =
          new TopicAccess.Policy(
              EngineName.DSH_AGENT,
              1,
              false,
              "image",
              "skill",
              "",
              null,
              "",
              "",
              "",
              1,
              null,
              null,
              TopicAccess.OutputMode.ENFORCE);
      when(topics.require(eq("topic"), anyBoolean())).thenReturn(policy);
      var access = new SessionAccess(db, topics, audit);

      when(bootstrap.prepare(any(), eq(policy))).thenReturn(Map.of());
      var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
      lifecycle =
          new SandboxLifecycle(
              bindings, access, topics, cloud, bootstrap, audit, tx, Clock.systemUTC());
      credentials =
          new SandboxCredentials(
              bindings, access, cloud, new ConnectionTickets(db), audit, Clock.systemUTC(), tx);
    }
  }

  @Test
  void recoverUnknownReconcileQuotaAndNeverMintFreshStsOnRetry() throws Exception {
    db.sql("update orbit_capacity set max_active=1").update();
    var run = new Scenario();
    var cloud = run.cloud;
    var lifecycle = run.lifecycle;
    var credentials = run.credentials;
    var bindings = run.bindings;
    var audit = run.audit;
    var live = new SandboxCloud.Instance("i1", SandboxCloud.State.RUNNING);
    when(cloud.create(anyString(), eq("image"), anyMap()))
        .thenReturn(live, new SandboxCloud.Instance("i2", SandboxCloud.State.STARTING));
    when(cloud.describe(anyString(), eq("i1"))).thenReturn(live);
    when(cloud.issue("i1"))
        .thenReturn(
            new SandboxCloud.Sts(
                "id", "secret", "token", Instant.now().plusSeconds(7200).getEpochSecond()));
    when(cloud.connect("i1"))
        .thenReturn(new SandboxCloud.Connection("wss://example.org", "traffic"));
    var first = lifecycle.apply("s", "u", false);
    assertThat(first.status()).isEqualTo(SandboxBindings.Status.STARTING);
    String id = first.sandboxId();
    when(cloud.describe(id, "i1"))
        .thenReturn(new SandboxCloud.Instance("i1", SandboxCloud.State.STOPPED));
    assertThat(lifecycle.apply("s", "u", false).sandboxId()).isEqualTo(id);
    when(cloud.describe(id, "i1")).thenReturn(live);
    assertThat(lifecycle.apply("s", "u", false).status())
        .isEqualTo(SandboxBindings.Status.STARTING);
    assertThatThrownBy(() -> credentials.ready(id, 2)).isInstanceOf(ServiceException.class);
    var ready = credentials.ready(id, 1);
    assertThat(credentials.ready(id, 1)).isEqualTo(ready);
    verify(cloud, times(1)).issue("i1");
    var connected = credentials.issue(lifecycle.apply("s", "u", false));
    assertThat(connected.trafficToken()).isEqualTo("traffic");
    assertThat(credentials.redeem(id, connected.ticket()).userId()).isEqualTo("u");
    assertThatThrownBy(() -> credentials.redeem(id, connected.ticket()))
        .isInstanceOf(ServiceException.class);
    var revoked = credentials.issue(lifecycle.apply("s", "u", false));
    db.sql("insert into orbit_user_access values('topic','u',false)").update();
    assertThatThrownBy(() -> credentials.redeem(id, revoked.ticket()))
        .isInstanceOf(ServiceException.class);
    db.sql("delete from orbit_user_access").update();
    when(cloud.describe(id, "i1"))
        .thenReturn(new SandboxCloud.Instance("i1", SandboxCloud.State.UNKNOWN));
    assertThat(lifecycle.apply("s", "u", false).status()).isEqualTo(SandboxBindings.Status.UNKNOWN);
    assertThatThrownBy(() -> lifecycle.apply("s2", "u", false))
        .isInstanceOfSatisfying(
            ServiceException.class,
            e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    when(cloud.describe(id, "i1")).thenReturn(live);
    assertThat(lifecycle.apply("s", "u", false).status()).isEqualTo(SandboxBindings.Status.RUNNING);
    lifecycle.stop(id, null, false);
    verify(cloud).stop("i1");
    assertThatThrownBy(() -> bindings.requireRunning("s")).isInstanceOf(ServiceException.class);
    when(cloud.describe(id, "i1"))
        .thenReturn(new SandboxCloud.Instance("i1", SandboxCloud.State.STOPPED));
    var replacement = lifecycle.apply("s", "u", false);
    assertThat(replacement.generation()).isEqualTo(2);
    verify(audit, atLeastOnce())
        .append(any(), anyString(), eq("SANDBOX_REUSE"), eq("SUCCESS"), isNull(), anyMap());
    verify(audit)
        .append(any(), anyString(), eq("SANDBOX_RESTORE"), eq("SUCCESS"), isNull(), anyMap());
    verify(audit)
        .append(any(), anyString(), eq("SANDBOX_RECYCLE"), eq("SUCCESS"), isNull(), anyMap());
    assertThatThrownBy(() -> credentials.redeem(id, revoked.ticket()))
        .isInstanceOf(ServiceException.class);
  }

  @Test
  void failedInitializationAfterAmbiguousCreationKeepsCapacityUntilStopped() throws Exception {
    var run = new Scenario();
    var lifecycle = run.lifecycle;
    var cloud = run.cloud;
    var bindings = run.bindings;
    when(cloud.create(anyString(), eq("image"), anyMap()))
        .thenThrow(new IllegalStateException("timeout"));
    when(cloud.describe(anyString(), isNull()))
        .thenReturn(
            new SandboxCloud.Instance(null, SandboxCloud.State.UNKNOWN),
            new SandboxCloud.Instance("recovered", SandboxCloud.State.STARTING));
    var pending = lifecycle.apply("s", "u", false);
    assertThat(pending.status()).isEqualTo(SandboxBindings.Status.UNKNOWN);
    var recovered = lifecycle.apply("s", "u", false);
    assertThat(recovered.sandboxId()).isEqualTo(pending.sandboxId());
    assertThat(recovered.instanceId()).isEqualTo("recovered");
    verify(cloud, times(1)).create(anyString(), anyString(), anyMap());
    when(cloud.describe(recovered.sandboxId(), "recovered"))
        .thenReturn(
            new SandboxCloud.Instance("recovered", SandboxCloud.State.UNKNOWN),
            new SandboxCloud.Instance("recovered", SandboxCloud.State.STOPPED));
    lifecycle.stop(recovered.sandboxId(), 1L, false);
    assertThat(bindings.current("s").orElseThrow().stopRequested()).isTrue();
    lifecycle.sweep();
    assertThat(bindings.current("s")).isEmpty();
    assertThat(bindings.list(1, 0).getFirst().status()).isEqualTo(SandboxBindings.Status.FAILED);
  }

  @Test
  void restoreFailureRequiresExplicitRetry() throws Exception {
    var run = new Scenario();
    var mvc =
        MockMvcBuilders.standaloneSetup(
                new SandboxController(run.lifecycle, run.bindings, run.credentials))
            .setControllerAdvice(new ServiceExceptionControllerAdvice(new ErrorRenderer()))
            .build();
    when(run.cloud.create(anyString(), anyString(), anyMap()))
        .thenReturn(
            new SandboxCloud.Instance("first", SandboxCloud.State.STARTING),
            new SandboxCloud.Instance("second", SandboxCloud.State.STARTING));
    var id = run.lifecycle.apply("s", "u", false).sandboxId();
    when(run.cloud.describe(id, "first"))
        .thenReturn(new SandboxCloud.Instance("first", SandboxCloud.State.STOPPED));
    mvc.perform(
            post("/internal/sandboxes/" + id + "/ready")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"generation":1,"failed":true,"reason":"HISTORY_RESTORE_FAILED"}
                    """))
        .andExpect(status().isNoContent());
    for (int attempt = 0; attempt < 2; attempt++)
      mvc.perform(
              post("/sessions/s/connections")
                  .header("X-User-Id", "u")
                  .header("Accept-Language", "zh"))
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.detail").value("请求与当前状态冲突"))
          .andExpect(header().string("X-Orbit-Error", "HISTORY_RESTORE_FAILED"));
    verify(run.cloud, times(1)).create(anyString(), anyString(), anyMap());
    verifyHistoryFailure(run);
    mvc.perform(post("/sessions/s/connections?retry=true").header("X-User-Id", "u"))
        .andExpect(status().isAccepted());
    assertThat(run.bindings.current("s").orElseThrow().generation()).isEqualTo(2);
  }

  @Test
  void missingInstanceNeedsAdminConfirmationAndFreshCloudCheck() throws Exception {
    var run = new Scenario();
    var mvc =
        MockMvcBuilders.standaloneSetup(
                new SandboxController(run.lifecycle, run.bindings, run.credentials))
            .build();
    db.sql(
            """
            insert into orbit_sandbox(sandbox_id,generation,user_id,topic_id,session_id,status,config_version,memory_version,created_at)
            values('lost',1,'u','topic','s','UNKNOWN',1,0,now()-interval '4 hours')
            """)
        .update();
    when(run.cloud.describe("lost", null))
        .thenReturn(new SandboxCloud.Instance(null, SandboxCloud.State.UNKNOWN));
    mvc.perform(
            post("/admin/sandboxes/lost/confirm-absent")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"confirmed":true,"reference":"review-1"}
                    """))
        .andExpect(status().isNoContent());
    run.lifecycle.confirmAbsent("lost", "review-1");
    assertThatThrownBy(() -> run.lifecycle.confirmAbsent("lost", "review-2"))
        .isInstanceOf(ServiceException.class);
    verify(run.cloud).describe("lost", null);
    assertThat(run.bindings.current("s")).isEmpty();
    verify(run.audit)
        .append(
            any(), eq("ADMIN"), eq("SANDBOX_CONFIRM_ABSENT"), eq("SUCCESS"), isNull(), anyMap());
  }

  @Test
  void stopTimeoutIsNotConfirmation() throws Exception {
    var run = new Scenario();
    when(run.cloud.create(anyString(), anyString(), anyMap()))
        .thenReturn(new SandboxCloud.Instance("first", SandboxCloud.State.STARTING));
    var id = run.lifecycle.apply("s", "u", false).sandboxId();
    doThrow(new IllegalStateException()).when(run.cloud).stop("first");
    when(run.cloud.describe(id, "first")).thenThrow(new IllegalStateException());
    run.lifecycle.stop(id, null, false);
    verify(run.audit, never())
        .append(any(), anyString(), eq("SANDBOX_STOP"), eq("SUCCESS"), isNull(), anyMap());
    verify(run.audit)
        .append(any(), anyString(), eq("SANDBOX_STOP_REQUEST"), eq("PENDING"), isNull(), anyMap());
    assertThat(run.bindings.current("s").orElseThrow().stopRequested()).isTrue();
  }

  @Test
  void userQuotaDoesNotReconcileUnrelatedUsers() throws Exception {
    var run = new Scenario();
    db.sql("update orbit_capacity set max_per_user=1").update();
    db.sql("insert into orbit_topic(topic_id,engine) values('other','DSH_AGENT')").update();
    db.sql(
            "insert into orbit_session(session_id,topic_id,user_id,engine)"
                + " values('other','other','v','DSH_AGENT')")
        .update();
    db.sql(
            """
            insert into orbit_sandbox(sandbox_id,instance_id,generation,user_id,topic_id,session_id,status,config_version,memory_version)
            values('other','unrelated',1,'v','other','other','UNKNOWN',1,0),('mine','mine',1,'u','topic','s','UNKNOWN',1,0)
            """)
        .update();
    when(run.cloud.describe("mine", "mine"))
        .thenReturn(new SandboxCloud.Instance("mine", SandboxCloud.State.UNKNOWN));
    assertThatThrownBy(() -> run.lifecycle.apply("s2", "u", false))
        .isInstanceOf(ServiceException.class);
    verify(run.cloud).describe("mine", "mine");
    verify(run.cloud, never()).describe("other", "unrelated");
  }

  @Test
  void unresolvedOrPresentInstanceCannotBeManuallyReleased() throws Exception {
    var run = new Scenario();
    db.sql(
            """
            insert into orbit_sandbox(sandbox_id,generation,user_id,topic_id,session_id,status,config_version,memory_version)
            values('lost',1,'u','topic','s','UNKNOWN',1,0)
            """)
        .update();
    assertThatThrownBy(() -> run.lifecycle.confirmAbsent("lost", "case"))
        .isInstanceOf(ServiceException.class);
    verifyNoInteractions(run.cloud);
    db.sql("update orbit_sandbox set created_at=now()-interval '4 hours'").update();
    when(run.cloud.describe("lost", null))
        .thenThrow(new IllegalStateException())
        .thenReturn(new SandboxCloud.Instance("live", SandboxCloud.State.RUNNING));
    assertThatThrownBy(() -> run.lifecycle.confirmAbsent("lost", "case"))
        .isInstanceOfSatisfying(
            ServiceException.class,
            e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    assertThatThrownBy(() -> run.lifecycle.confirmAbsent("lost", "case"))
        .isInstanceOfSatisfying(
            ServiceException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));
    assertThat(run.bindings.current("s")).isPresent();
  }

  @Test
  void stopImmediatelyUsesIdDiscoveredAfterCreateTimeout() throws Exception {
    var run = new Scenario();
    when(run.cloud.create(anyString(), anyString(), anyMap()))
        .thenThrow(new IllegalStateException());
    when(run.cloud.describe(anyString(), isNull()))
        .thenReturn(
            new SandboxCloud.Instance(null, SandboxCloud.State.UNKNOWN),
            new SandboxCloud.Instance("found", SandboxCloud.State.RUNNING));
    var id = run.lifecycle.apply("s", "u", false).sandboxId();
    when(run.cloud.describe(id, "found"))
        .thenReturn(new SandboxCloud.Instance("found", SandboxCloud.State.STOPPED));
    var result = run.lifecycle.stop(id, null, false);
    verify(run.cloud).stop("found");
    verify(run.cloud).describe(id, "found");
    assertThat(result.stoppedAt()).isNotNull();
  }

  @Test
  void lateHistoryFailureAppliesOnlyToLatestGeneration() throws Exception {
    var run = new Scenario();
    when(run.cloud.create(anyString(), anyString(), anyMap()))
        .thenReturn(
            new SandboxCloud.Instance("first", SandboxCloud.State.STARTING),
            new SandboxCloud.Instance("second", SandboxCloud.State.STARTING));
    var id = run.lifecycle.apply("s", "u", false).sandboxId();
    when(run.cloud.describe(id, "first"))
        .thenReturn(new SandboxCloud.Instance("first", SandboxCloud.State.STOPPED));
    var stopped = run.lifecycle.stop(id, null, false);
    for (int i = 0; i < 2; i++) {
      var failed = run.lifecycle.stop(id, 1L, true);
      assertThat(failed.stoppedAt()).isEqualTo(stopped.stoppedAt());
      assertThat(failed.historyRestoreFailed()).isTrue();
      assertThat(failed.status()).isEqualTo(SandboxBindings.Status.FAILED);
    }
    verifyHistoryFailure(run);
    assertThatThrownBy(() -> run.lifecycle.apply("s", "u", false))
        .isInstanceOf(SandboxBindings.HistoryRestoreFailed.class);
    assertThat(run.lifecycle.apply("s", "u", true).generation()).isEqualTo(2);
    assertThatThrownBy(() -> run.lifecycle.stop(id, 1L, true))
        .isInstanceOfSatisfying(
            ServiceException.class,
            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT));
  }

  private void verifyHistoryFailure(Scenario run) {
    verify(run.audit)
        .append(
            any(),
            eq("AGENT"),
            eq("SANDBOX_CREATE"),
            eq("FAILED"),
            isNull(),
            eq(Map.of("generation", 1L, "reason", "HISTORY_RESTORE_FAILED")));
  }

  @Test
  void bootstrapFailureOnRecreationAuditsRestore() throws Exception {
    var run = new Scenario();
    when(run.cloud.create(anyString(), anyString(), anyMap()))
        .thenReturn(new SandboxCloud.Instance("first", SandboxCloud.State.STARTING));
    var id = run.lifecycle.apply("s", "u", false).sandboxId();
    when(run.cloud.describe(id, "first"))
        .thenReturn(new SandboxCloud.Instance("first", SandboxCloud.State.STOPPED));
    run.lifecycle.stop(id, null, false);
    doThrow(new java.io.IOException()).when(run.bootstrap).prepare(any(), any());
    assertThatThrownBy(() -> run.lifecycle.apply("s", "u", false))
        .isInstanceOf(ServiceException.class);
    verify(run.audit)
        .append(
            any(),
            eq("ORBIT"),
            eq("SANDBOX_RESTORE"),
            eq("FAILED"),
            isNull(),
            eq(Map.of("generation", 2L, "reason", "BOOTSTRAP_FAILED")));
  }
}

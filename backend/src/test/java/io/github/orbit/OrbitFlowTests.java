package io.github.orbit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.orbit.guardrail.DecisionModel;
import io.github.orbit.sandbox.Engine;
import io.github.orbit.sandbox.MemoryObjects;
import io.github.orbit.sandbox.ObjectStore;
import io.github.orbit.sandbox.SimulationClock;
import io.github.orbit.topic.TopicAccess;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@EnabledIfEnvironmentVariable(named = "ORBIT_INTEGRATION", matches = "true")
@ActiveProfiles({"runtime", "simulation"})
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "orbit.service-token=test-only-backend-credential-0000000000",
      "orbit.worker-enabled=false"
    })
class OrbitFlowTests {
  @LocalServerPort int port;
  private final String owner = "user-" + UUID.randomUUID();
  final HttpClient http = HttpClient.newHttpClient();
  final JsonMapper json = new JsonMapper();

  HttpResponse<String> call(String path, String body, String key, String user, String cursor)
      throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(6))
            .header("X-User-Id", user)
            .header("Content-Type", "application/json");
    if (!user.equals("forged"))
      request.header("Authorization", "Bearer test-only-backend-credential-0000000000");
    if (key != null) request.header("Idempotency-Key", key);
    if (cursor != null) request.header("Last-Event-ID", cursor);
    if (body != null) request.POST(HttpRequest.BodyPublishers.ofString(body));
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void authorizationWaitingForSwitchReadsCommittedRelease(
      @Autowired TopicAccess topics, @Autowired JdbcClient db, @Autowired TransactionTemplate tx)
      throws Exception {
    db.sql("insert into orbit_topic(topic_id,engine) values('switching','DSH_AGENT')").update();
    db.sql(
            "insert into orbit_release(topic_id,version,image,skills,audience) values"
                + " ('switching',1,'image','before',''), ('switching',2,'image','after','')")
        .update();
    try (var pool = Executors.newVirtualThreadPerTaskExecutor();
        var writer = connect();
        var statement = writer.createStatement()) {
      writer.setSchema(schema);
      writer.setAutoCommit(false);
      statement.executeUpdate("update orbit_topic set policy_version=2 where topic_id='switching'");
      var reader = pool.submit(() -> tx.execute(status -> topics.lookup("switching", true)));
      await()
          .atMost(Duration.ofSeconds(5))
          .until(
              () -> {
                try (var rows =
                    statement.executeQuery(
                        "select exists(select 1 from pg_locks where not granted and"
                            + " pg_backend_pid()=any(pg_blocking_pids(pid)))")) {
                  return rows.next() && rows.getBoolean(1);
                }
              });
      writer.commit();
      var result = reader.get();
      assertThat(result).isPresent();
      var policy = result.orElseThrow();
      assertThat(policy.policyVersion()).isEqualTo(2);
      assertThat(policy.skills()).isEqualTo("after");
    }
  }

  @Test
  void topicRuleRejectsBeforeAdmission(@Autowired ApplicationContext context) throws Exception {
    var db = context.getBean(JdbcClient.class);
    String session = open();
    String path = "/sessions/" + session + "/runs";
    db.sql("update orbit_release set deny_input='核对' where topic_id='finance' and version=1")
        .update();
    try {
      assertThat(call(path, input, "blocked", owner, null).statusCode()).isEqualTo(422);
      assertThat(
              db.sql("select count(*) from orbit_run where session_id=?")
                  .param(session)
                  .query(Integer.class)
                  .single())
          .isZero();
      assertThat(
              db.sql("select rule from orbit_audit where session_id=? and action='INPUT_CHECK'")
                  .param(session)
                  .query(String.class)
                  .single())
          .isEqualTo("TOPIC");
    } finally {
      db.sql("update orbit_release set deny_input='' where topic_id='finance' and version=1")
          .update();
    }
    assertThat(call(path, input, "allowed", owner, null).statusCode()).isEqualTo(202);
  }

  @Test
  void capacityAppliesToNewAdmissionsAcrossSessions(@Autowired ApplicationContext context)
      throws Exception {
    var db = context.getBean(JdbcClient.class);
    String first = "/sessions/" + open() + "/runs";
    String second = "/sessions/" + open() + "/runs";
    assertThat(call(first, input, "first", owner, null).statusCode()).isEqualTo(202);
    try {
      for (String field : List.of("max_active", "max_per_user", "max_per_topic")) {
        db.sql("update orbit_capacity set " + field + "=1").update();
        assertThat(call(second, input, "next", owner, null).statusCode()).as(field).isEqualTo(429);
        assertThat(call(first, input, "first", owner, null).statusCode()).isEqualTo(200);
        db.sql("update orbit_capacity set max_active=32,max_per_user=4,max_per_topic=32").update();
      }
    } finally {
      db.sql("update orbit_capacity set max_active=32,max_per_user=4,max_per_topic=32").update();
    }
    assertThat(call(second, input, "next", owner, null).statusCode()).isEqualTo(202);
  }

  @Test
  void untrustedBackendCannotImpersonateUser() throws Exception {
    assertThat(call("/sessions", "{\"topic_id\":\"finance\"}", null, "forged", null).statusCode())
        .isEqualTo(401);
  }

  @Test
  void firstRequestFromBusinessUserNeedsNoProvisioning() throws Exception {
    String user = "erp-" + UUID.randomUUID();
    var created = call("/sessions", "{\"topic_id\":\"finance\"}", null, user, null);
    assertThat(created.statusCode()).isEqualTo(201);
    String session = json.readTree(created.body()).get("session_id").asString();
    String path = "/sessions/" + session + "/runs";
    assertThat(call(path, input, "start", "bob", null).statusCode()).isEqualTo(404);
    assertThat(call(path, input, "start", user, null).statusCode()).isEqualTo(202);
    assertThat(call("/sessions", "{\"topic_id\":\"missing\"}", null, user, null).statusCode())
        .isEqualTo(403);
  }

  String open() throws Exception {
    var result = call("/sessions", "{\"topic_id\":\"finance\"}", null, owner, null);
    assertThat(result.statusCode()).isEqualTo(201);
    return json.readTree(result.body()).get("session_id").asString();
  }

  String input = "{\"input\":\"核对发票\"}";

  @Test
  void quotedCredentialCannotEnterMemory() throws Exception {
    String path = "/sessions/" + open() + "/runs";
    String body =
        json.writeValueAsString(java.util.Map.of("input", "记住：{\"token\":\"fixture-value\"}"));
    assertThat(call(path, body, "quoted", owner, null).statusCode()).isEqualTo(422);
  }

  @Test
  void exclusiveAdmissionAndCancellation() throws Exception {
    String path = "/sessions/" + open() + "/runs";
    assertThat(call(path, input, null, owner, null).statusCode()).isEqualTo(422);
    assertThat(call(path, input, "a", "bob", null).statusCode()).isEqualTo(404);
    assertThat(call(path, "{\"input\":\"password=secret\"}", "a", owner, null).statusCode())
        .isEqualTo(422);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var start = new CyclicBarrier(2);
      var results = new ArrayList<Future<HttpResponse<String>>>();
      for (String key : List.of("a", "b"))
        results.add(
            pool.submit(
                () -> {
                  start.await();
                  return call(path, input, key, owner, null);
                }));
      var first = results.get(0).get();
      var second = results.get(1).get();
      assertThat(List.of(first.statusCode(), second.statusCode()))
          .containsExactlyInAnyOrder(202, 409);
      String key = first.statusCode() == 202 ? "a" : "b";
      String id = json.readTree((key.equals("a") ? first : second).body()).get("run_id").asString();
      assertThat(call(path, input, key, owner, null).body()).contains(id);
      assertThat(call(path, "{\"input\":\"changed\"}", key, owner, null).statusCode())
          .isEqualTo(409);
      String run = "/runs/" + id;
      assertThat(call(run + "/cancel", "", null, "bob", null).statusCode()).isEqualTo(404);
      assertThat(call(run + "/cancel", "", null, owner, null).body()).contains("CANCELLED");
      assertThat(call(path, input, "new", owner, null).statusCode()).isEqualTo(202);
      assertThat(call(run + "/cancel", "", null, owner, null).body()).contains("CANCELLED");
      assertThat(call(path, input, "another", owner, null).statusCode()).isEqualTo(409);
    }
  }

  @Test
  void durableCompletionAndReplay(@Autowired ApplicationContext context) throws Exception {
    String session = open();
    String path = "/sessions/" + session + "/runs";
    var accepted = call(path, input, "run-one", owner, null);
    assertThat(accepted.statusCode()).isEqualTo(202);
    String id = json.readTree(accepted.body()).get("run_id").asString();
    String run = "/runs/" + id;
    String stream = run + "/events/stream";
    assertThat(call(stream, null, null, "bob", null).statusCode()).isEqualTo(404);
    var worker = context.getBean("runWorker", Runnable.class);
    for (int i = 0; i < 10; i++) worker.run();
    assertThat(call(run, null, null, owner, null).body()).contains("COMPLETED");
    String events = call(stream, null, null, owner, null).body();
    assertThat(events)
        .contains("run.started", "message.delta", "**** 1234", "run.completed")
        .doesNotContain("62220200");
    for (String endpoint : List.of("/artifacts", "/artifacts/report")) {
      assertThat(call(run + endpoint, null, null, owner, null).statusCode()).isEqualTo(404);
    }
    String replay = call(stream, null, null, owner, "2").body();
    assertThat(replay)
        .containsOnlyOnce("run.completed")
        .doesNotContain("message.delta", "run.started");
    assertThat(call(path, input, "run-one", owner, null).body()).contains(id, "COMPLETED");
    assertThat(call(path, input, "run-two", owner, null).statusCode()).isEqualTo(202);
  }

  static final String schema = "orbit_test_" + UUID.randomUUID().toString().replace("-", "");

  static Connection connect() throws SQLException {
    return DriverManager.getConnection(
        System.getenv("ORBIT_DATABASE_URL"),
        System.getenv("ORBIT_DATABASE_USERNAME"),
        System.getenv("ORBIT_DATABASE_PASSWORD"));
  }

  @AfterAll
  static void cleanup() throws Exception {
    try (var connection = connect();
        var statement = connection.createStatement()) {
      statement.execute("drop schema " + schema + " cascade");
    }
  }

  @TestBean DecisionModel decisionModel;

  static DecisionModel decisionModel() {
    return new DecisionModel(new JsonMapper(), "", "", "") {
      @Override
      public Result evaluate(
          String config, String input, List<java.util.Map<String, String>> history) {
        return new Result(
            Relevance.Decision.ALLOW, java.util.Map.of("decision", Relevance.Decision.ALLOW));
      }
    };
  }

  @TestBean ObjectStore storage;

  static MemoryObjects storage() {
    return new MemoryObjects();
  }

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    try (var connection = connect();
        var statement = connection.createStatement()) {
      statement.execute("create schema " + schema);
      statement.execute("set search_path to " + schema);
      for (String file :
          List.of(
              "001_orbit.sql",
              "002_lifecycle.sql",
              "003_guardrails.sql",
              "004_admin.sql",
              "006_execution.sql",
              "007_audit.sql",
              "008_enforced_policies.sql",
              "009_mcp.sql",
              "010_topic_guardrails.sql",
              "012_topic_relevance.sql")) {
        statement.execute(Files.readString(Path.of("../sql", file)));
      }
      statement.execute(Files.readString(Path.of("src/test/resources/simulation.sql")));
    } catch (SQLException | IOException failure) {
      throw new IllegalStateException(failure);
    }
    registry.add("spring.datasource.hikari.schema", () -> schema);
  }

  @Test
  void savingFailureKeepsSessionBusy(@Autowired ApplicationContext context) throws Exception {
    String path = "/sessions/" + open() + "/runs";
    var accepted = call(path, input, "first", owner, null);
    String id = json.readTree(accepted.body()).get("run_id").asString();
    var worker = context.getBean("runWorker", Runnable.class);
    ((MemoryObjects) storage).writable = false;
    try {
      for (int i = 0; i < 8; i++) worker.run();
      assertThat(call("/runs/" + id, null, null, owner, null).body()).contains("SAVING");
      assertThat(call(path, input, "second", owner, null).statusCode()).isEqualTo(409);
    } finally {
      ((MemoryObjects) storage).writable = true;
    }
    worker.run();
    assertThat(call("/runs/" + id, null, null, owner, null).body()).contains("COMPLETED");
  }

  @Test
  void concurrentWorkersAndTopicDisablement(@Autowired ApplicationContext context)
      throws Exception {
    var db = context.getBean(JdbcClient.class);
    var worker = context.getBean("runWorker", Runnable.class);
    String session = open();
    String id =
        json.readTree(call("/sessions/" + session + "/runs", input, "first", owner, null).body())
            .get("run_id")
            .asString();
    String stream = "/runs/" + id + "/events/stream";
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int step = 0; step < 7; step++) {
        var barrier = new CyclicBarrier(2);
        var tasks =
            List.of(
                pool.submit(
                    () -> {
                      barrier.await();
                      worker.run();
                      return true;
                    }),
                pool.submit(
                    () -> {
                      barrier.await();
                      worker.run();
                      return true;
                    }));
        for (var task : tasks) task.get();
      }
    }
    assertThat(
            db.sql("select count(*) from simulated_execution where run_id=?")
                .param(id)
                .query(Integer.class)
                .single())
        .isOne();
    assertThat(call(stream, null, null, owner, null).body()).containsOnlyOnce("run.completed");
    assertThat(call(stream, null, null, owner, "99").statusCode()).isEqualTo(409);
    db.sql("update orbit_topic set block_output=true,policy_version=2 where topic_id='finance'")
        .update();
    try {
      assertThat(call(stream, null, null, owner, null).body())
          .contains("**** 1234")
          .doesNotContain("内容已拦截");
      db.sql("update orbit_topic set enabled=false where topic_id='finance'").update();
      assertThat(call(stream, null, null, owner, null).statusCode()).isEqualTo(403);
      assertThat(call("/runs/" + id, null, null, owner, null).statusCode()).isEqualTo(403);
    } finally {
      db.sql(
              "update orbit_topic set"
                  + " enabled=true,block_output=false,policy_version=1 where"
                  + " topic_id='finance'")
          .update();
    }
  }

  @Test
  void cancellationBeforeEngineAcceptanceLeavesParentUntouched(
      @Autowired ApplicationContext context) throws Exception {
    var db = context.getBean(JdbcClient.class);
    var worker = context.getBean("runWorker", Runnable.class);
    String session = open();
    String id =
        json.readTree(call("/sessions/" + session + "/runs", input, "a", owner, null).body())
            .get("run_id")
            .asString();
    worker.run();
    worker.run();
    assertThat(call("/runs/" + id + "/cancel", "", null, owner, null).body())
        .contains("CANCELLING");
    worker.run();
    assertThat(call("/runs/" + id, null, null, owner, null).body()).contains("CANCELLED");
    assertThat(
            db.sql("select snapshot_id is null from orbit_session where session_id=?")
                .param(session)
                .query(Boolean.class)
                .single())
        .isTrue();
    String box =
        db.sql("select sandbox_id from orbit_session where session_id=?")
            .param(session)
            .query(String.class)
            .single();
    var engine = context.getBean(Engine.class);
    assertThat(engine.submit(new Engine.Command(box, session, id, "核对发票")).result())
        .isEqualTo(Engine.Result.CANCELLED);
  }

  @Test
  void disableTopicDuringSaving(@Autowired ApplicationContext context) throws Exception {
    var db = context.getBean(JdbcClient.class);
    var worker = context.getBean("runWorker", Runnable.class);
    String session = open();
    String id =
        json.readTree(call("/sessions/" + session + "/runs", input, "disable", owner, null).body())
            .get("run_id")
            .asString();
    for (int i = 0; i < 4; i++) worker.run();
    assertThat(call("/runs/" + id, null, null, owner, null).body()).contains("SAVING");
    db.sql("update orbit_topic set enabled=false where topic_id='finance'").update();
    try {
      worker.run();
      assertThat(
              db.sql("select status from orbit_run where run_id=?")
                  .param(id)
                  .query(String.class)
                  .single())
          .isEqualTo("COMPLETED");
    } finally {
      db.sql("update orbit_topic set enabled=true where topic_id='finance'").update();
    }
    assertThat(call("/runs/" + id, null, null, owner, null).body()).contains("BLOCKED");
    assertThat(call("/runs/" + id + "/artifacts/report", null, null, owner, null).statusCode())
        .isEqualTo(404);
  }

  @Test
  void databaseFailureAfterUpload(@Autowired ApplicationContext context) throws Exception {
    var db = context.getBean(JdbcClient.class);
    var worker = context.getBean("runWorker", Runnable.class);
    String session = open();
    String id =
        json.readTree(call("/sessions/" + session + "/runs", input, "commit", owner, null).body())
            .get("run_id")
            .asString();
    for (int i = 0; i < 4; i++) worker.run();
    db.sql(
            "alter table orbit_event add constraint inject_failure check(kind not in"
                + " ('run.completed','RUN_COMPLETED')) not valid")
        .update();
    try {
      worker.run();
      assertThat(call("/runs/" + id, null, null, owner, null).body()).contains("SAVING");
      assertThat(
              db.sql("select count(*) from orbit_event where run_id=?")
                  .param(id)
                  .query(Integer.class)
                  .single())
          .isOne();
    } finally {
      db.sql("alter table orbit_event drop constraint inject_failure").update();
    }
    // Final upload succeeded but the simulator is no longer reachable on retry.
    db.sql("alter table simulated_execution rename to disconnected_execution").update();
    try {
      worker.run();
      assertThat(call("/runs/" + id, null, null, owner, null).body()).contains("COMPLETED");
    } finally {
      db.sql("alter table disconnected_execution rename to simulated_execution").update();
    }
    assertThat(call("/runs/" + id + "/events/stream", null, null, owner, null).body())
        .containsOnlyOnce("run.completed");
    assertThat(
            db.sql("select count(*) from simulated_execution where run_id=?")
                .param(id)
                .query(Integer.class)
                .single())
        .isOne();
    assertThat(
            db.sql("select request_id from orbit_audit where run_id=? and action='RUN_FINISH'")
                .param(id)
                .query(String.class)
                .single())
        .isNotEqualTo(id);
  }

  @Test
  void cancellationOfRunningTaskStopsSimulation(@Autowired ApplicationContext context)
      throws Exception {
    var worker = context.getBean("runWorker", Runnable.class);
    String session = open();
    String id =
        json.readTree(call("/sessions/" + session + "/runs", input, "stop", owner, null).body())
            .get("run_id")
            .asString();
    for (int i = 0; i < 3; i++) worker.run();
    assertThat(call("/runs/" + id, null, null, owner, null).body()).contains("RUNNING");
    assertThat(call("/runs/" + id + "/cancel", "", null, owner, null).body())
        .contains("CANCELLING");
    worker.run();
    worker.run();
    assertThat(call("/runs/" + id, null, null, owner, null).body()).contains("CANCELLED");
  }

  @Test
  void lostReceiptRecoveredWithoutSecondInsert(@Autowired ApplicationContext context)
      throws Exception {
    var db = context.getBean(JdbcClient.class);
    var worker = context.getBean("runWorker", Runnable.class);
    String session = open();
    String id =
        json.readTree(call("/sessions/" + session + "/runs", input, "lost", owner, null).body())
            .get("run_id")
            .asString();
    worker.run();
    worker.run();
    String box =
        db.sql("select sandbox_id from orbit_session where session_id=?")
            .param(session)
            .query(String.class)
            .single();
    var engine = context.getBean(Engine.class);
    var command = new Engine.Command(box, session, id, "核对发票");
    engine.submit(command);
    context.getBean(SimulationClock.class).advance(command);
    worker.run();
    assertThat(call("/runs/" + id, null, null, owner, null).body()).contains("SAVING");
    var tail = engine.query(command, 1).orElseThrow();
    assertThat(tail.fragments()).hasSize(1);
    Assertions.assertThatThrownBy(() -> tail.checkedOutput(tail.result(), 0))
        .isInstanceOf(IllegalStateException.class);
    worker.run();
    assertThat(call("/runs/" + id + "/events/stream", null, null, owner, null).body())
        .containsOnlyOnce("run.completed");
  }
}

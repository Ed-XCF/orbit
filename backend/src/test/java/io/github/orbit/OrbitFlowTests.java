package io.github.orbit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

import io.github.orbit.sandbox.MemoryObjects;
import io.github.orbit.sandbox.ObjectKeys;
import io.github.orbit.sandbox.ObjectStore;
import io.github.orbit.sandbox.SandboxCloud;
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
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@EnabledIfEnvironmentVariable(named = "ORBIT_INTEGRATION", matches = "true")
@ActiveProfiles("runtime")
@SpringBootTest(
    properties = "ORBIT_SANDBOX_IMAGES=finance-v1",
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OrbitFlowTests {
  @LocalServerPort int port;
  private final String owner = "user-" + UUID.randomUUID();
  final HttpClient http = HttpClient.newHttpClient();
  final JsonMapper json = new JsonMapper();

  HttpResponse<String> call(String path, String body, String user) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(6))
            .header("X-User-Id", user)
            .header("Content-Type", "application/json");
    if (body != null) request.POST(HttpRequest.BodyPublishers.ofString(body));
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void sessionOwnerWithoutServiceTokenCanReadButOtherUsersCannot() throws Exception {
    var created = call("/sessions", "{\"topic_id\":\"finance\"}", "alice");
    assertThat(created.statusCode()).isEqualTo(201);
    String path = "/sessions/" + json.readTree(created.body()).get("session_id").asString();
    assertThat(call(path, null, "alice").statusCode()).isEqualTo(200);
    assertThat(call(path, null, owner).statusCode()).isEqualTo(404);
    assertThat(call(path + "/runs", "{}", "alice").statusCode()).isEqualTo(404);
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

  String open() throws Exception {
    var result = call("/sessions", "{\"topic_id\":\"finance\"}", owner);
    assertThat(result.statusCode()).isEqualTo(201);
    return json.readTree(result.body()).get("session_id").asString();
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
      try (var scripts = Files.list(Path.of("../sql"))) {
        for (Path script : scripts.sorted().toList()) {
          if (script.toString().endsWith(".sql")) statement.execute(Files.readString(script));
        }
      }
      statement.execute(Files.readString(Path.of("src/test/resources/simulation.sql")));
    } catch (SQLException | IOException failure) {
      throw new IllegalStateException(failure);
    }
    registry.add("spring.datasource.hikari.schema", () -> schema);
  }

  @Test
  void verifyRequiresCurrentBindingUserGrantAndOpenTask(@Autowired JdbcClient db) throws Exception {
    String session = open();
    String box = UUID.randomUUID().toString();
    db.sql(
            """
            insert into orbit_sandbox(sandbox_id,instance_id,generation,session_id,user_id,topic_id,
              config_version,memory_version,status,ready_at)
            values(?,?,1,?,?,'finance',2,0,'RUNNING',now())
            """)
        .params(box, "i-" + box, session, owner)
        .update();
    db.sql("update orbit_release set audience='orders' where topic_id='finance' and version=2")
        .update();
    String claim =
        """
        {"session_id":"%s","sandbox_id":"%s","user_id":"%s","topic_id":"finance",
         "generation":1,"task_id":"task1","audience":"orders"}
        """
            .formatted(session, box, owner);
    String path = "/internal/verify";
    assertThat(call(path, claim, owner).statusCode()).isEqualTo(403);
    assertThat(call("/admin/audit?view=EVENTS&runId=task1", null, owner).body())
        .contains("REQUESTED", "DENIED");
    String dir =
        "topics/finance/users/" + owner + "/sessions/" + session + "/generations/1/tasks/task1/";
    storage.putOnce(
        dir + "started.json",
        """
        {"sessionId":"%s","sandboxId":"%s","userId":"%s","topicId":"finance","generation":1,
         "taskId":"task1","startedAt":"2026-12-01T00:00:00Z"}
        """
            .formatted(session, box, owner)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertThat(call(path, claim, owner).statusCode()).isEqualTo(200);
    var auditPath =
        "/admin/audit?view=EVENTS&runId=task1&sessionId=" + session + "&sandboxId=" + box;
    assertThat(call(auditPath, null, owner).body()).contains("REQUESTED", "SUCCESS");
    assertThat(call(path, claim.replace("orders", "unknown"), owner).statusCode()).isEqualTo(403);
    assertThat(
            call(path, claim.replace("\"generation\":1", "\"generation\":2"), owner).statusCode())
        .isEqualTo(403);
    assertThat(
            call(path, claim.replace("task1", "unbound").replace(box, "unrelated"), owner)
                .statusCode())
        .isEqualTo(403);
    assertThat(call("/admin/audit?view=EVENTS&runId=unbound", null, owner).body())
        .contains("REQUESTED", "DENIED");
    assertThat(
            json.readTree(call("/admin/audit?view=TASK&runId=unbound", null, owner).body())
                .get("events")
                .size())
        .isZero();
    String userPath = "/admin/access";
    String revoke =
        """
        {"topic_id":"finance","user_id":"%s","enabled":false}
        """
            .formatted(owner);
    assertThat(call(userPath, revoke, owner).statusCode()).isEqualTo(200);
    assertThat(call(path, claim, owner).statusCode()).isEqualTo(403);
    assertThat(call("/sessions/" + session + "/connections", "{}", owner).statusCode())
        .isEqualTo(403);
    assertThat(call(userPath, revoke.replace("false", "true"), owner).statusCode()).isEqualTo(200);
    assertThat(call(path, claim, owner).statusCode()).isEqualTo(200);
    storage.putOnce(dir + "finished.json", "{}".getBytes());
    assertThat(call(path, claim, owner).statusCode()).isEqualTo(403);
  }

  @Test
  void verifyMissingTaskIsDenied() throws Exception {
    assertThat(
            call(
                    "/internal/verify",
                    """
                    {"session_id":"session","sandbox_id":"sandbox","user_id":"user","topic_id":"finance",
                      "generation":1,"task_id":"task1","audience":"orders"}
                    """,
                    "alice")
                .statusCode())
        .isEqualTo(403);
  }

  @MockitoBean SandboxCloud cloud;

  @Test
  void oneConnectionTicketPerHandshakeAcrossGenerations() throws Exception {
    var running = new SandboxCloud.Instance("i-first", SandboxCloud.State.RUNNING);
    var stopped = new SandboxCloud.Instance("i-first", SandboxCloud.State.STOPPED);
    when(cloud.create(anyString(), eq("finance-v1"), anyMap()))
        .thenReturn(running, new SandboxCloud.Instance("i-second", SandboxCloud.State.RUNNING));
    when(cloud.describe(anyString(), eq("i-first"))).thenReturn(running, stopped);
    when(cloud.issue("i-first"))
        .thenReturn(
            new SandboxCloud.Sts(
                "id", "secret", "token", java.time.Instant.now().getEpochSecond() + 7200));
    when(cloud.connect("i-first"))
        .thenReturn(new SandboxCloud.Connection("wss://example.invalid", "traffic"));
    String path = "/sessions/" + open() + "/connections";
    var first = call(path, "{}", owner);
    assertThat(first.statusCode()).isEqualTo(202);
    String box = json.readTree(first.body()).get("sandbox_id").asString();
    String callback = "/internal/sandboxes/" + box;
    var ready = call(callback + "/ready", "{\"generation\":1}", owner);
    assertThat(ready.statusCode()).isEqualTo(200);
    assertThat(call(callback + "/ready", "{\"generation\":1}", owner).body())
        .isEqualTo(ready.body());
    var connected = call(path, "{}", owner);
    assertThat(connected.statusCode()).isEqualTo(200);
    var credentials = json.readTree(connected.body());
    assertThat(credentials.get("traffic_token").asString()).isEqualTo("traffic");
    assertThat(credentials.get("ticket_expires_in").asInt()).isEqualTo(60);
    String redeem = "{\"ticket\":" + credentials.get("ticket") + "}";
    assertThat(call(callback + "/redeem", redeem, owner).statusCode()).isEqualTo(200);
    assertThat(call(callback + "/redeem", redeem, owner).statusCode()).isEqualTo(403);
    var next = call(path, "{}", owner);
    assertThat(next.statusCode()).isEqualTo(202);
    assertThat(json.readTree(next.body()).get("generation").asInt()).isEqualTo(2);
    assertThat(call(callback + "/ready", "{\"generation\":1}", owner).statusCode()).isEqualTo(409);
  }

  @Test
  void administrativeViewsAndHistoryNeedNoSandbox() throws Exception {
    var id = open();
    assertThat(call("/admin/topics", null, owner).statusCode()).isEqualTo(200);
    assertThat(call("/admin/capacity", null, owner).statusCode()).isEqualTo(200);
    assertThat(call("/admin/sessions?userId=" + owner, null, owner).body()).contains(id);
    assertThat(call("/admin/sandboxes", null, owner).statusCode()).isEqualTo(200);
    assertThat(call("/admin/audit?view=EVENTS&sessionId=" + id, null, owner).body())
        .contains("SESSION_CREATE");
    assertThat(call("/sessions", null, owner).body()).contains(id);
    assertThat(call("/sessions", null, "someone").body()).doesNotContain(id);
    var base = "topics/finance/users/" + owner + "/sessions/" + id + "/";
    storage.putOnce(
        base + "messages/000000000001.jsonl",
        """
        {"taskId":"task1","generation":1,"role":"user","content":"Hello"}
        """
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertThat(call("/sessions/" + id + "/messages", null, owner).body()).contains("Hello");
    assertThat(call("/sessions/" + id + "/messages", null, "someone").statusCode()).isEqualTo(404);
    assertThat(call("/sessions/" + id + "/tasks", null, owner).body()).contains("\"tasks\":[]");
    org.mockito.Mockito.verifyNoInteractions(cloud);
  }

  @Test
  void outputModesAreVersionedAndEnforcementOverridesStreaming(
      @Autowired JdbcClient db, @Autowired TopicAccess topics) throws Exception {
    String topic = "/admin/topics/review";
    String draft =
        """
        {"configuration":{"name":"review","description":"","image":"finance-v1","max_active":1,
         "resources":{"skills":[],"servers":[],"helpers":[]},"deny_input":"","deny_output":"word",
         "relevance":{"scope":"billing","clarify_min":0.3,"allow_min":0.8},"output_mode":"audit"}}
        """;
    assertThat(call(topic + "/draft", draft, owner).statusCode()).isEqualTo(200);
    assertThat(
            json.readTree(call(topic, null, owner).body())
                .at("/configuration/output_mode")
                .asString())
        .isEqualTo("audit");
    assertThat(call(topic + "/publish", "{\"revision\":1,\"enabled\":true}", owner).statusCode())
        .isEqualTo(200);
    assertThat(
            json.readTree(call(topic + "/releases/1", null, owner).body())
                .path("output_mode")
                .asString())
        .isEqualTo("audit");
    assertThat(
            json.readTree(call("/admin/topics/finance/releases/1", null, owner).body())
                .path("output_mode")
                .asString())
        .isEqualTo("enforce");
    when(cloud.create(anyString(), eq("finance-v1"), anyMap()))
        .thenReturn(new SandboxCloud.Instance("review-instance", SandboxCloud.State.RUNNING));
    String session =
        json.readTree(call("/sessions", "{\"topic_id\":\"review\"}", owner).body())
            .get("session_id")
            .asString();
    assertThat(call("/sessions/" + session + "/connections", "{}", owner).statusCode())
        .isEqualTo(202);
    String prefix = new ObjectKeys.Session("review", owner, session).generations() + "1/bootstrap/";
    String key = storage.keys(prefix, null, 1).getFirst();
    assertThat(json.readTree(storage.get(key)).at("/policy/output_mode").asString())
        .isEqualTo("audit");
    var manifest = json.readTree(storage.get(key)).path("manifest");
    assertThat(manifest.path("skills_sha256").asString())
        .isEqualTo("4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945");
    assertThat(manifest.path("template_kind").asString()).isEqualTo("empty");
    db.sql("update orbit_topic set block_output=true where topic_id='review'").update();
    assertThat(topics.require("review", false).outputMode())
        .isEqualTo(TopicAccess.OutputMode.ENFORCE);
    assertThat(json.readTree(storage.get(key)).at("/policy/output_mode").asString())
        .isEqualTo("audit");
    assertThat(
            call("/admin/topics/unknown-mode/draft", draft.replace("audit", "other"), owner)
                .statusCode())
        .isEqualTo(422);
  }

  @Test
  void sessionPinsModelAtCreation(@Autowired JdbcClient db) throws Exception {
    db.sql("insert into orbit_topic(topic_id,engine) values('tools','DSH_AGENT')").update();
    db.sql(
            "insert into orbit_release(topic_id,version,image,skills,audience,model)"
                + " values('tools',1,'finance-v1','','','alpha')")
        .update();
    var response = call("/sessions", "{\"topic_id\":\"tools\"}", owner);
    assertThat(response.statusCode()).isEqualTo(201);
    db.sql("update orbit_release set model='beta' where topic_id='tools'").update();
    assertThat(
            db.sql("select model from orbit_session where topic_id='tools'")
                .query(String.class)
                .single())
        .isEqualTo("alpha");
  }

  @Test
  void memoryVersionsAreScopedAndPublishingTheSameTaskIsIdempotent(
      @Autowired io.github.orbit.topic.MemoryPublisher publisher, @Autowired TopicAccess topics)
      throws Exception {
    var task =
        new io.github.orbit.audit.AuditLog.Context("finance", owner, "s", "t", "b", 1L, null);
    String source = "topics/finance/users/" + owner + "/sessions/s/generations/1/tasks/";
    publisher.remember(task, source + "t/", "蓝色");
    long first = topics.memoryVersion("finance", owner);
    assertThat(first).isPositive();
    publisher.remember(task, source + "t/", "蓝色");
    assertThat(topics.memoryVersion("finance", owner)).isEqualTo(first);
    publisher.remember(task, source + "u/", "绿色");
    long latest = topics.memoryVersion("finance", owner);
    String args = "?topicId=finance&userId=" + owner;
    String versions = "/admin/memory/versions" + args;
    var result = call(versions, null, owner);
    assertThat(result.statusCode()).isEqualTo(200);
    assertThat(json.readValue(result.body(), long[].class)).containsExactly(latest, first);
    assertThat(
            json.readValue(call(versions + "&before=" + latest, null, owner).body(), long[].class))
        .containsExactly(first);
    assertThat(call("/admin/memory" + args + "&version=" + first, null, owner).body())
        .contains("蓝色")
        .doesNotContain("绿色");
    assertThat(call("/admin/memory" + args, null, owner).body()).contains("蓝色", "绿色");
    for (String wrong : java.util.List.of(args + "x", args.replace("finance", "other"))) {
      assertThat(call("/admin/memory" + wrong + "&version=" + first, null, owner).statusCode())
          .isEqualTo(404);
    }
    assertThat(
            call("/admin/memory" + args + "&version=" + (latest + 10000), null, owner).statusCode())
        .isEqualTo(404);
  }
}

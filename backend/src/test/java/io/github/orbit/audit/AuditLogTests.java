package io.github.orbit.audit;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.orbit.sandbox.MemoryObjects;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AuditLogTests {
  private static final java.time.Clock CLOCK =
      java.time.Clock.fixed(
          java.time.Instant.parse("2026-12-01T00:00:00.123456Z"), java.time.ZoneOffset.UTC);

  @Test
  void controlAndHookRecordsAreQueryableWithoutReadingNativeHistory() throws Exception {
    var data = new MemoryObjects();
    var log = new AuditLog(data, CLOCK);
    log.configuration("topic", 3L, "TOPIC_PUBLISH", Map.of());
    data.putOnce("topics/topic/users/u/sessions/s/history/native/secret", new byte[] {1});
    String key = "topics/topic/users/u/sessions/s/generations/2/tasks/t/audit/";
    data.putOnce(
        key + "1.json",
        new JsonMapper()
            .writeValueAsBytes(
                Map.of(
                    "eventId",
                    "external",
                    "taskId",
                    "t",
                    "topicId",
                    "topic",
                    "userId",
                    "u",
                    "sessionId",
                    "s",
                    "source",
                    "SANDBOX",
                    "action",
                    "INPUT_CHECK",
                    "occurredAt",
                    "2026-12-30T09:02:00.123456789Z",
                    "createdAt",
                    "2026-12-30T09:02:00.123456789Z")));
    var filter =
        new AuditLog.Filter(
            "topic", null, null, null, null, null, null, null, null, null, null, null, null);
    assertThat(log.search(filter, false, "").events())
        .allSatisfy(e -> assertThat(e.detail().isObject()).isTrue());
    var hook = log.search(filter, false, "").events().getFirst();
    assertThat(hook.occurredAt()).isEqualTo(java.time.Instant.parse("2026-12-30T09:02:00.123456Z"));
    assertThat(hook.createdAt()).isEqualTo(hook.occurredAt());
    assertThat(log.search(filter, false, "").events().getLast().occurredAt())
        .isEqualTo(CLOCK.instant());
    assertThat(log.search(filter, false, "").events())
        .extracting(AuditLog.Event::action)
        .containsExactlyInAnyOrder("INPUT_CHECK", "TOPIC_PUBLISH");
  }

  @Test
  void nonRuntimeContextDoesNotRequireS3() {
    try (var context =
        new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
      context.register(AuditLog.class, io.github.orbit.guardrail.McpRegistry.class);
      context.refresh();
      assertThat(context.getBeansOfType(AuditLog.class)).isEmpty();
    }
  }

  @Test
  void damagedOrMisplacedHookRecordsCannotHideOrPolluteOtherTasks() throws Exception {
    var data = new MemoryObjects();
    var log = new AuditLog(data, CLOCK);
    String root = "topics/topic/users/u/sessions/s/generations/2/tasks/t/";
    String event =
        """
        {"eventId":"valid","topicId":"topic","userId":"u","sessionId":"s","sandboxId":"box","generation":2,
         "taskId":"t","action":"INPUT_CHECK","source":"SANDBOX","occurredAt":"2026-12-30T09:02:00Z"}
        """;
    data.putOnce(root + "audit/1.json", event.getBytes());
    data.putOnce(root + "audit/2.json", "{".getBytes());
    data.putOnce(
        root + "audit/3.json", event.replace("valid", "wrong").replace(":2,", ":3,").getBytes());
    data.putOnce(
        root + "audit/4.json",
        event.replace("valid", "wrong").replace("\"u\"", "\"x\"").getBytes());
    var task = new AuditLog.Context("topic", "u", "s", "t", "box", 2L, null);
    assertThat(log.forTask(task, root, "").events())
        .extracting(AuditLog.Event::eventId)
        .containsExactly("valid");
    var filter =
        new AuditLog.Filter(
            null, null, null, null, null, null, null, null, null, null, null, null, null);
    assertThat(log.search(filter, false, "").events())
        .extracting(AuditLog.Event::eventId)
        .containsExactly("valid");
  }

  @Test
  void taskViewGroupsBySessionAndSandboxAndOmitsUnboundEvents() {
    var log = new AuditLog(new MemoryObjects(), CLOCK);
    var unbound = new AuditLog.Context(null, null, null, "task", null, null, null);
    log.append(unbound, "IDENTITY", "TICKET_VERIFY", "DENIED", null, Map.of());
    for (String session : java.util.List.of("one", "two")) {
      var task = new AuditLog.Context("topic", "u", session, "task", "box-" + session, 1L, null);
      log.append(task, "IDENTITY", "TICKET_VERIFY", "REQUESTED", null, Map.of());
      log.append(task, "IDENTITY", "TICKET_VERIFY", "SUCCESS", null, Map.of());
    }
    var filter =
        new AuditLog.Filter(
            null,
            null,
            null,
            "task",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            AuditLog.View.TASK,
            false);
    assertThat(log.search(filter, false, "").events())
        .extracting(AuditLog.Event::sessionId)
        .containsExactlyInAnyOrder("one", "two");
  }

  @Test
  void taskCursorSurvivesANewerEventOnTheBoundaryTask() {
    var store = new MemoryObjects();
    var log = new AuditLog(store, CLOCK);
    for (int i = 0; i < 101; i++) {
      var task = new AuditLog.Context("topic", "u", "s", "task" + i, "box", 1L, null);
      log.append(task, "IDENTITY", "TICKET_VERIFY", "REQUESTED", null, Map.of());
    }
    var filter =
        new AuditLog.Filter(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            AuditLog.View.TASK,
            false);
    var first = log.search(filter, false, "");
    var last = first.events().getLast();
    var newer = new AuditLog(store, java.time.Clock.offset(CLOCK, java.time.Duration.ofSeconds(1)));
    newer.append(
        new AuditLog.Context("topic", "u", "s", last.runId(), "box", 1L, null),
        "IDENTITY",
        "TICKET_VERIFY",
        "SUCCESS",
        null,
        Map.of());
    var second = log.search(filter, false, first.nextCursor());
    assertThat(second.events()).hasSize(1);
    assertThat(first.events())
        .extracting(AuditLog.Event::runId)
        .doesNotContain(second.events().getFirst().runId());
    assertThat(second.nextCursor()).isNull();
  }
}

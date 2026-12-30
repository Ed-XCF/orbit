package io.github.orbit.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.sandbox.MemoryObjects;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class TaskRecordsTests {
  static final SessionAccess.Session OWNER =
      new SessionAccess.Session("s1", "finance", "jane", io.github.orbit.EngineName.DSH_AGENT);

  static SandboxBindings.Binding binding(String box, long generation) {
    return new SandboxBindings.Binding(box, generation, "i", 1);
  }

  static final String SESSION = "topics/finance/users/jane/sessions/s1/";
  static final String TASK = SESSION + "generations/2/tasks/t/";
  static final String START =
      """
      {"taskId":"t","topicId":"finance","userId":"jane","sessionId":"s1",
       "sandboxId":"box","generation":2,"startedAt":"2026-12-30T09:02:00+08:00"}
      """;
  static final String END =
      """
      {"taskId":"t","status":"COMPLETED","deliveryStatus":"DELIVERED","finishedAt":"2026-12-30T09:15:00+08:00"}
      """;
  static final String MESSAGE =
      """
      {"taskId":"t","generation":2,"role":"user","content":"记住：喜欢蓝色"}
      """;
  final MemoryObjects store = new MemoryObjects();
  final TaskRecords records = new TaskRecords(store);

  void put(String key, String data) throws IOException {
    store.putOnce(key, data.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void onlyAnUnfinishedTaskBoundToThisGenerationPassesVerification() throws IOException {
    assertThat(records.active(OWNER, binding("box", 2), "t")).isFalse();
    put(TASK + "started.json", START);
    assertThat(records.active(OWNER, binding("box", 2), "t")).isTrue();
    assertThat(records.active(OWNER, binding("other", 2), "t")).isFalse();
    put(SESSION + "generations/3/tasks/t/started.json", START);
    assertThat(records.active(OWNER, binding("box", 3), "t")).isFalse();
    put(TASK + "finished.json", "corrupt");
    assertThat(records.active(OWNER, binding("box", 2), "t")).isFalse();
  }

  @Test
  void historyPreservesAcpMessageIdsAndReadsLegacySegments() throws IOException {
    var withId = MESSAGE.replace("{", "{\"messageId\":\"msg-1\",");
    put(SESSION + "messages/0001.jsonl", withId + MESSAGE);
    var messages = records.messages(OWNER.directory(), "", 10).messages();
    assertThat(messages.getFirst().messageId()).isEqualTo("msg-1");
    assertThat(messages.getLast().messageId()).isNull();
  }

  @Test
  void historyCursorResumesWithinAndBetweenSegments() throws IOException {
    put(SESSION + "messages/0001.jsonl", MESSAGE + MESSAGE.replace("蓝色", "黄色"));
    put(SESSION + "messages/0002.jsonl", MESSAGE.replace("蓝色", "绿色"));
    put(SESSION + "history/native/raw", "secret");
    var first = records.messages(OWNER.directory(), "", 1);
    assertThat(first.messages().getFirst().content()).isEqualTo("记住：喜欢蓝色");
    var second = records.messages(OWNER.directory(), first.nextCursor(), 1);
    assertThat(second.messages().getFirst().content()).isEqualTo("记住：喜欢黄色");
    var last = records.messages(OWNER.directory(), second.nextCursor(), 1);
    assertThat(last.messages().getFirst().content()).isEqualTo("记住：喜欢绿色");
    assertThat(last.nextCursor()).isNull();
    assertThatThrownBy(() -> records.messages(OWNER.directory(), "../history/native/raw", 1))
        .isInstanceOf(ServiceException.class);
  }

  @Test
  void taskListDoesNotInferRunningFromMissingFinish() throws IOException {
    put(TASK + "started.json", START);
    put(TASK + "audit/1.json", "{}");
    assertThat(records.tasks(OWNER.directory(), "", 1).tasks())
        .singleElement()
        .satisfies(t -> assertThat(t.finished()).isNull());
    put(TASK + "finished.json", END);
    assertThat(
            records.tasks(OWNER.directory(), "", 1).tasks().getFirst().finished().deliveryStatus())
        .isEqualTo("DELIVERED");
  }

  @Test
  void memoryRequiresSuccessfulDeliveryOfTheSameTask() throws IOException {
    var question = new TaskRecords.Message("t", 2, "user", "记住：喜欢蓝色", null);
    put(TASK + "started.json", START);
    assertThat(records.preferenceSource(OWNER.directory(), question)).isEmpty();
    put(TASK + "finished.json", END);
    assertThat(records.preferenceSource(OWNER.directory(), question)).isPresent();
    assertThat(
            records.preferenceSource(
                OWNER.directory(), new TaskRecords.Message("t", 2, "assistant", "记住：喜欢蓝色", null)))
        .isEmpty();
    var second = TASK.replace("2/tasks", "3/tasks");
    put(second + "started.json", START.replace(":2,", ":3,"));
    put(second + "finished.json", END.replace("DELIVERED", "BLOCKED"));
    assertThat(
            records.preferenceSource(
                OWNER.directory(), new TaskRecords.Message("t", 3, "user", "记住：喜欢红色", null)))
        .isEmpty();
  }

  @Test
  void malformedStartIsAStorageFailureAndNeverAuthorizes() throws IOException {
    put(TASK + "started.json", "{");
    assertThatThrownBy(() -> records.active(OWNER, binding("box", 2), "t"))
        .isInstanceOf(IOException.class);
  }

  @Test
  void missingStartCannotPreventOtherPreferencesFromBeingProcessed() throws IOException {
    assertThat(
            records.preferenceSource(
                OWNER.directory(), new TaskRecords.Message("t", 2, "user", "记住：喜欢蓝色", null)))
        .isEmpty();
  }
}

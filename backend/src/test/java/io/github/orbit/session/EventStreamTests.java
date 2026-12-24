package io.github.orbit.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.topic.TopicAccess.Policy;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class EventStreamTests {
  @Test
  void completionCommitsBetweenStatusAndEventReads() throws Exception {
    var sessions = mock(SessionService.class);
    var runs = mock(RunRepository.class);
    var guards = mock(Guardrails.class, CALLS_REAL_METHODS);
    doReturn(mock(Guardrails.Rules.class)).when(guards).current(false);
    var pending = mock(Run.class);
    var committed = mock(Run.class);
    when(pending.status()).thenReturn(Run.Status.SAVING);
    when(committed.status()).thenReturn(Run.Status.COMPLETED);
    when(sessions.find("r_1", false)).thenReturn(pending, committed);
    when(sessions.currentPolicy(any(), eq("alice"))).thenReturn(mock(Policy.class));
    when(runs.events("r_1", 1))
        .thenReturn(
            List.of(
                new EventStream.Event("r_1", 2, Run.Kind.MESSAGE_DELTA, "核对完成"),
                new EventStream.Event("r_1", 3, Run.Kind.RUN_COMPLETED, null)));
    var events = new EventStream(sessions, runs, guards, new JsonMapper(), Optional.empty());
    var out = new ByteArrayOutputStream();
    events.send("alice", "r_1", 1, out);
    assertThat(out.toString(StandardCharsets.UTF_8))
        .containsOnlyOnce("核对完成")
        .containsOnlyOnce("run.completed")
        .doesNotContain("内容已拦截");
  }
}

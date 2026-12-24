package io.github.orbit;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

@HttpExchange(AgentEndpoints.BOX)
public interface AgentExchange {
  record Setup(
      String sessionId,
      String userId,
      String topicId,
      long version,
      String image,
      String skills,
      String audience,
      String memory,
      Map<String, String> files) {}

  record Ready(String sandboxId, String sessionId, boolean ready) {}

  record Submission(String runId, String input) {}

  record State(String runId, String result, Boolean started, long lastEventId) {}

  record Receipt(Boolean terminated) {}

  @PostExchange(AgentEndpoints.SESSIONS)
  ResponseEntity<Ready> open(@PathVariable String box, @RequestBody Setup setup);

  @GetExchange(AgentEndpoints.PING)
  ResponseEntity<Ready> ping(@PathVariable String box);

  @PostExchange(AgentEndpoints.SUBMIT)
  ResponseEntity<State> start(
      @PathVariable String box, @PathVariable String session, @RequestBody Submission request);

  @GetExchange(AgentEndpoints.RUN)
  ResponseEntity<State> query(@PathVariable String box, @PathVariable String run);

  @PostExchange(AgentEndpoints.CANCEL)
  ResponseEntity<State> cancel(@PathVariable String box, @PathVariable String run);

  @GetExchange(value = AgentEndpoints.STREAM, accept = "text/event-stream")
  ResponseEntity<String> stream(
      @PathVariable String box,
      @PathVariable String run,
      @RequestHeader(Constants.Headers.LAST_EVENT_ID) long cursor);

  @GetExchange(AgentEndpoints.FILES)
  ResponseEntity<Map<String, String>> files(@PathVariable String box);

  @PostExchange(AgentEndpoints.TERMINATE)
  ResponseEntity<Receipt> terminate(@PathVariable String box);
}

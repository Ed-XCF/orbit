package io.github.orbit;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

// Local wire double for AGS management operations, separate from the engine port.
@HttpExchange(AgentEndpoints.BOX)
public interface PlatformExchange {
  record Instance(
      String sandboxId,
      String sessionId,
      String userId,
      String topicId,
      String image,
      String audience,
      long version,
      long guardVersion,
      long memoryVersion,
      long maxBytes,
      ExecutionPolicy execution) {}

  record Provision(
      Instance instance,
      String skills,
      String memory,
      Map<String, String> files,
      TopicResources resources) {}

  record Receipt(Boolean terminated) {}

  @GetExchange(AgentEndpoints.INSTANCE)
  ResponseEntity<Instance> instance(@PathVariable String box);

  @PostExchange(AgentEndpoints.PROVISION)
  ResponseEntity<Instance> provision(@PathVariable String box, @RequestBody Provision provision);

  @GetExchange(AgentEndpoints.MANIFEST)
  ResponseEntity<Map<String, String>> manifest(@PathVariable String box);

  @PostExchange(AgentEndpoints.READ)
  ResponseEntity<Map<String, String>> read(
      @PathVariable String box, @RequestBody Map<String, String> versions);

  @PostExchange(AgentEndpoints.TERMINATE)
  ResponseEntity<Receipt> terminate(@PathVariable String box);
}

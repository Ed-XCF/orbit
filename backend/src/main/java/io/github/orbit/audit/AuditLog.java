package io.github.orbit.audit;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
public class AuditLog {
  private final AuditRepository repository;
  private final ObjectMapper json;

  public record Context(
      String topic,
      String user,
      String session,
      String run,
      String box,
      Long policy,
      Long guard,
      String request) {
    public Context versions(long policyVersion, long guardVersion) {
      return new Context(topic, user, session, run, box, policyVersion, guardVersion, request);
    }
  }

  public record Hit(String rule, String action, long hits) {}

  public boolean hasExecutionDenial(String run) {
    return repository.denied(run);
  }

  public List<Hit> hits(String topic, long version) {
    return repository.hits(topic, version);
  }

  private static final Set<String> FIELDS =
      Set.of(
          "phase",
          "mode",
          "scope",
          "expected",
          "actual",
          "candidate",
          "status",
          "audience",
          "revision",
          "artifact_id",
          "delivery",
          "reason",
          "channel",
          "count",
          "enabled",
          "version",
          "observe_version");

  public void append(
      Context c, String actor, String action, String outcome, Enum<?> rule, Map<String, ?> detail) {
    if (!FIELDS.containsAll(detail.keySet()))
      throw new IllegalArgumentException("Unknown audit field");
    var values = new HashMap<String, Object>(detail);
    String current = MDC.get("requestId");
    String request = c.request() != null ? c.request() : current;
    if (current != null && !current.equals(request)) values.put("subrequest_id", current);
    repository.append(
        request == null ? UUID.randomUUID().toString() : request,
        c.topic(),
        c.user(),
        c.session(),
        c.run(),
        c.box(),
        actor.equals("AGENT") ? "SANDBOX" : "ORBIT",
        actor,
        action,
        outcome,
        rule == null ? null : rule.name(),
        c.policy(),
        c.guard(),
        json.writeValueAsString(values));
  }

  public void configuration(String topic, Long version, String action, Map<String, ?> detail) {
    append(
        new Context(
            topic,
            null,
            null,
            null,
            null,
            topic == null ? null : version,
            topic == null ? version : null,
            null),
        "ADMIN",
        action,
        "SUCCESS",
        null,
        detail);
  }

  public record Filter(
      String topicId,
      String userId,
      String sessionId,
      String runId,
      String requestId,
      String sandboxId,
      String actor,
      String action,
      String outcome,
      Instant since,
      Instant until,
      Boolean tasks) {}

  public record Event(
      String eventId,
      String requestId,
      String topicId,
      String userId,
      String sessionId,
      String runId,
      String sandboxId,
      String source,
      String actor,
      String action,
      String outcome,
      String rule,
      Long policyVersion,
      Long guardVersion,
      JsonNode detail,
      Instant occurredAt,
      Instant createdAt) {}

  public record Page(List<Event> events, String nextCursor) {}

  public Page forUser(String user, String run, String request, String cursor) {
    return search(
        new Filter(
            null,
            Objects.requireNonNull(user),
            null,
            run,
            request,
            null,
            null,
            null,
            null,
            null,
            null,
            false),
        true,
        cursor);
  }

  Page search(Filter f, boolean ascending, String cursor) {
    long position =
        cursor.isEmpty()
            ? 0
            : repository
                .position(cursor)
                .orElseThrow(
                    () ->
                        new io.github.orbit.ServiceExceptionControllerAdvice.ServiceException(
                            org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT));
    var rows = repository.search(f, Boolean.TRUE.equals(f.tasks()), ascending, position);
    var events =
        rows.stream()
            .limit(100)
            .map(
                e ->
                    new Event(
                        e.eventId(),
                        e.requestId(),
                        e.topicId(),
                        e.userId(),
                        e.sessionId(),
                        e.runId(),
                        e.sandboxId(),
                        e.source(),
                        e.actor(),
                        e.action(),
                        e.outcome(),
                        e.rule(),
                        e.policyVersion(),
                        e.guardVersion(),
                        json.readTree(e.detail()),
                        e.occurredAt(),
                        e.createdAt()))
            .toList();
    return new Page(events, rows.size() > 100 ? events.getLast().eventId() : null);
  }
}

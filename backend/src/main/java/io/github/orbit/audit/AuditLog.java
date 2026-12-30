package io.github.orbit.audit;

import com.fasterxml.jackson.annotation.JsonAlias;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.TimePrecision;
import io.github.orbit.sandbox.ObjectKeys;
import io.github.orbit.sandbox.ObjectStore;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@Slf4j
@Service
@Profile("runtime")
@RequiredArgsConstructor
public class AuditLog {
  private static final String CONTROL = "audit/control/";
  private static final Pattern HOOK =
      Pattern.compile(
          "topics/[^/]+/users/[^/]+/sessions/[^/]+/generations/([1-9][0-9]{0,18})/tasks/([A-Za-z0-9_-]{1,128})/audit/[^/]+[.]json");
  private final ObjectStore store;
  private final Clock clock;
  private final JsonMapper json = new JsonMapper();

  public record Context(
      String topic,
      String user,
      String session,
      String run,
      String box,
      Long policy,
      String request) {
    public Context versions(long policyVersion) {
      return new Context(topic, user, session, run, box, policyVersion, request);
    }
  }

  private static final Set<String> FIELDS =
      Set.of(
          "phase",
          "actual",
          "decision",
          "probability",
          "clarify_min",
          "allow_min",
          "status",
          "audience",
          "tool",
          "revision",
          "delivery",
          "reason",
          "channel",
          "count",
          "enabled",
          "version",
          "generation");

  public void append(
      Context c, String actor, String action, String outcome, Enum<?> rule, Map<String, ?> detail) {
    if (!FIELDS.containsAll(detail.keySet()))
      throw new IllegalArgumentException("Unknown audit field");
    var values = new HashMap<String, Object>(detail);
    String current = MDC.get("requestId");
    String request = c.request() != null ? c.request() : current;
    if (current != null && !current.equals(request)) values.put("subrequest_id", current);
    var now = clock.instant();
    var event =
        new Event(
            UUID.randomUUID().toString(),
            request == null ? UUID.randomUUID().toString() : request,
            c.topic(),
            c.user(),
            c.session(),
            c.run(),
            c.box(),
            null,
            actor.equals("AGENT") ? "SANDBOX" : "ORBIT",
            actor,
            action,
            outcome,
            rule == null ? null : rule.name(),
            c.policy(),
            json.valueToTree(values),
            now,
            now);
    if ("SUCCESS".equals(outcome) && TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              write(event);
            }
          });
    } else write(event);
  }

  private void write(Event event) {
    try {
      store.putOnce(
          CONTROL + event.occurredAt().toEpochMilli() + "-" + event.eventId() + ".json",
          json.writeValueAsBytes(event));
    } catch (IOException failure) {
      log.warn("Could not write audit event {}", event.eventId());
    }
  }

  public void configuration(String topic, Long version, String action, Map<String, ?> detail) {
    append(
        new Context(topic, null, null, null, null, version, null),
        "ADMIN",
        action,
        "SUCCESS",
        null,
        detail);
  }

  public enum View {
    TASK,
    CONFIG,
    EVENTS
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
      View view,
      Boolean expand) {
    public Filter {
      if (view == null) view = View.EVENTS;
    }
  }

  public record Event(
      String eventId,
      String requestId,
      String topicId,
      String userId,
      String sessionId,
      @JsonAlias("taskId") String runId,
      String sandboxId,
      Long generation,
      String source,
      String actor,
      String action,
      String outcome,
      String rule,
      Long policyVersion,
      JsonNode detail,
      Instant occurredAt,
      Instant createdAt) {
    public Event {
      if (occurredAt != null) occurredAt = TimePrecision.canonical(occurredAt);
      if (createdAt != null) createdAt = TimePrecision.canonical(createdAt);
      if (detail == null || detail.isNull()) detail = JsonNodeFactory.instance.objectNode();
    }

    boolean boundTask() {
      return runId != null
          && !runId.isBlank()
          && sessionId != null
          && !sessionId.isBlank()
          && sandboxId != null
          && !sandboxId.isBlank();
    }
  }

  private record TaskKey(String sessionId, String sandboxId, String taskId) {}

  public record Page(List<Event> events, String nextCursor) {}

  public Page forTask(Context task, String directory, String cursor) {
    var filter =
        new Filter(
            task.topic(),
            task.user(),
            task.session(),
            task.run(),
            null,
            task.box(),
            null,
            null,
            null,
            null,
            null,
            View.EVENTS,
            true);
    return search(filter, true, cursor, directory + "audit/");
  }

  Page search(Filter f, boolean ascending, String cursor) {
    return search(f, ascending, cursor, "topics/");
  }

  private Page search(Filter filter, boolean ascending, String cursor, String hooks) {
    var events = new ArrayList<Event>();
    try {
      collect(events, filter, CONTROL);
      if (filter.view() != View.CONFIG) collect(events, filter, hooks);
    } catch (IOException failure) {
      throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
    }
    var order = Comparator.comparing(Event::occurredAt).thenComparing(Event::eventId);
    var direction = ascending ? order : order.reversed();
    // Resolve against immutable events before a newer event replaces the group representative.
    Event boundary =
        cursor.isEmpty()
            ? null
            : events.stream()
                .filter(e -> cursor.equals(e.eventId()))
                .findFirst()
                .orElseThrow(() -> new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT));
    events.sort(direction);
    if (!Boolean.TRUE.equals(filter.expand())) {
      if (filter.view() == View.TASK) {
        var tasks = new HashSet<TaskKey>();
        events.removeIf(e -> !tasks.add(new TaskKey(e.sessionId(), e.sandboxId(), e.runId())));
      } else if (filter.view() == View.CONFIG) {
        var requests = new HashSet<String>();
        events.removeIf(e -> !requests.add(request(e)));
      }
    }
    if (boundary != null) events.removeIf(e -> direction.compare(e, boundary) <= 0);
    int end = Math.min(100, events.size());
    return new Page(
        List.copyOf(events.subList(0, end)),
        end < events.size() ? events.get(end - 1).eventId() : null);
  }

  private void collect(List<Event> events, Filter filter, String prefix) throws IOException {
    String after = null;
    while (true) {
      var keys = store.keys(prefix, after, 256);
      for (String key : keys) {
        if (prefix.equals(CONTROL) ? !key.endsWith(".json") : !HOOK.matcher(key).matches())
          continue;
        var data = store.get(key);
        if (data == null) continue;
        try {
          var e = json.readValue(data, Event.class);
          if (e == null || e.eventId() == null || e.occurredAt() == null || !matches(filter, e))
            continue;
          if (prefix.equals(CONTROL) || ownsHook(key, e)) events.add(e);
        } catch (JacksonException malformed) {
          log.warn("Skipping malformed audit record");
        }
      }
      if (keys.size() < 256) return;
      after = keys.getLast();
    }
  }

  private static boolean ownsHook(String key, Event event) {
    var path = HOOK.matcher(key);
    if (!path.matches()
        || event.topicId() == null
        || event.userId() == null
        || event.sessionId() == null
        || !path.group(2).equals(event.runId())
        || !"SANDBOX".equals(event.source())) return false;
    var owner = new ObjectKeys.Session(event.topicId(), event.userId(), event.sessionId());
    return key.startsWith(owner.generations())
        && (event.generation() == null || path.group(1).equals(event.generation().toString()));
  }

  private static String request(Event e) {
    return e.detail().hasNonNull("subrequest_id")
        ? e.detail().get("subrequest_id").asString()
        : e.requestId();
  }

  private static boolean matches(Filter f, Event e) {
    return switch (f.view()) {
          case TASK -> e.boundTask();
          case CONFIG -> "ADMIN".equals(e.actor()) && e.runId() == null;
          case EVENTS -> true;
        }
        && accepts(f.topicId(), e.topicId())
        && accepts(f.userId(), e.userId())
        && accepts(f.sessionId(), e.sessionId())
        && accepts(f.runId(), e.runId())
        && (accepts(f.requestId(), e.requestId()) || accepts(f.requestId(), request(e)))
        && accepts(f.sandboxId(), e.sandboxId())
        && accepts(f.actor(), e.actor())
        && accepts(f.action(), e.action())
        && accepts(f.outcome(), e.outcome())
        && (f.since() == null || !e.occurredAt().isBefore(f.since()))
        && (f.until() == null || e.occurredAt().isBefore(f.until()));
  }

  private static boolean accepts(String filter, String value) {
    return filter == null || filter.equals(value);
  }
}

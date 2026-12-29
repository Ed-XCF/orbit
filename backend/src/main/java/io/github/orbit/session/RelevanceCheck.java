package io.github.orbit.session;

import io.github.orbit.Relevance.Decision;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.guardrail.DecisionModel;
import io.github.orbit.guardrail.Guardrails;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
class RelevanceCheck {
  private final SessionService sessions;
  private final RunRepository runs;
  private final EventStream events;
  private final Guardrails guards;
  private final DecisionModel model;

  private final SessionRepository repository;
  private final ObjectMapper json;
  private static final int MAX_CHARS = 4096;
  private static final long TTL = Duration.ofMinutes(15).toMillis();
  private static final Pattern RESET =
      Pattern.compile(
          "^(?:换(?:一)?个(?:话题|问题)|换话题|另一个问题|重新提问|不问这个了|先不问这个了|忘掉上面的问题|new"
              + " (?:topic|question)\\b|change (?:the )?subject\\b)",
          Pattern.CASE_INSENSITIVE);

  record Turn(String key, String text) {}

  record Pending(long version, List<Turn> turns) {
    String append(String input) {
      return turns.stream().map(Turn::text).collect(Collectors.joining("\n")) + "\n" + input;
    }
  }

  record Check(
      long version,
      SessionService.Session before,
      String prompt,
      boolean joined,
      DecisionModel.Result result,
      String next,
      Long expiry) {
    boolean current(SessionService.Session session) {
      return Objects.equals(before.snapshotId(), session.snapshotId())
          && Objects.equals(before.clarifyJson(), session.clarifyJson())
          && Objects.equals(before.clarifyUntil(), session.clarifyUntil())
          && (!joined || before.clarifyUntil() > System.currentTimeMillis());
    }
  }

  @Scheduled(fixedDelay = 60000)
  public void expire() {
    repository.expire(System.currentTimeMillis());
  }

  private Pending pending(SessionService.Session session, long version) {
    if (session.clarifyUntil() == null || session.clarifyUntil() <= System.currentTimeMillis())
      return null;
    var value = json.readValue(session.clarifyJson(), Pending.class);
    return value.version() == version ? value : null;
  }

  // Keep remote calls outside the admission transaction. The transaction verifies both fences.
  Check evaluate(String user, String id, String key, String input) {
    var session = sessions.session(id, false);
    var policy = sessions.authorize(session, user, false);
    if (guards.reject(input) || policy.deniesInput(input) || runs.previous(id, key).isPresent())
      return null;
    if (session.blockedReason() != null || runs.busy(id))
      throw new ServiceException(HttpStatus.CONFLICT);
    long version = policy.policyVersion();
    if (policy.relevanceJson() == null)
      return new Check(
          version,
          session,
          input,
          false,
          new DecisionModel.Result(Decision.UNAVAILABLE, Map.of("decision", Decision.UNAVAILABLE)),
          null,
          null);
    var prior = pending(session, version);
    if (prior != null) {
      for (var turn : prior.turns()) {
        if (!turn.key().equals(key)) continue;
        if (!turn.text().equals(input)) throw new ServiceException(HttpStatus.CONFLICT);
        return new Check(
            version,
            session,
            input,
            true,
            new DecisionModel.Result(Decision.CLARIFY, Map.of("decision", Decision.CLARIFY)),
            session.clarifyJson(),
            session.clarifyUntil());
      }
      if (RESET.matcher(input.stripLeading()).find()) prior = null;
    }
    String prompt = prior == null ? input : prior.append(input);
    if (prompt.codePointCount(0, prompt.length()) > MAX_CHARS) {
      prior = null;
      prompt = input;
    }
    if (guards.reject(prompt) || policy.deniesInput(prompt))
      return new Check(version, session, prompt, prior != null, null, null, null);
    var history = new ArrayList<Map<String, String>>();
    for (var run : runs.recent(id).reversed()) {
      String answer = events.answer(run.runId());
      if (guards.reject(run.inputText())
          || policy.deniesInput(run.inputText())
          || guards.reject(answer)
          || policy.blocked(answer)) continue;
      history.add(
          Map.of(
              "user",
              tail(guards.display(run.inputText(), false)),
              "assistant",
              tail(guards.display(answer, false))));
    }
    var result = model.evaluate(policy.relevanceJson(), guards.display(prompt, false), history);
    // The second clarification may still be answered. Never ask a third time for that chain.
    if (prior != null && prior.turns().size() == 2 && result.decision() == Decision.CLARIFY) {
      var standalone =
          model.evaluate(policy.relevanceJson(), guards.display(input, false), history);
      if (standalone.decision() != Decision.UNAVAILABLE) {
        prior = null;
        prompt = input;
      }
      result = standalone;
    }
    String next = null;
    Long expiry = null;
    if (result.decision() == Decision.CLARIFY
        && prompt.codePointCount(0, prompt.length()) <= MAX_CHARS) {
      var turns = new ArrayList<Turn>();
      if (prior != null) turns.addAll(prior.turns());
      turns.add(new Turn(key, input));
      next = json.writeValueAsString(new Pending(version, turns));
      expiry = prior == null ? System.currentTimeMillis() + TTL : session.clarifyUntil();
    }
    return new Check(version, session, prompt, prior != null, result, next, expiry);
  }

  private static String tail(String text) {
    int length = text.codePointCount(0, text.length());
    return length <= 1024 ? text : text.substring(text.offsetByCodePoints(text.length(), -1024));
  }
}

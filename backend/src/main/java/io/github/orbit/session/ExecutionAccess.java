package io.github.orbit.session;

import io.github.orbit.EngineName;
import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.topic.TopicAccess;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class ExecutionAccess {
  private final TopicAccess topics;
  private final Guardrails guards;

  record Decision(
      TopicAccess.Policy current,
      Guardrails.Rules rules,
      TopicAccess.Resources pinned,
      long maxBytes) {}

  // Keep the admitted resource versions for this run. A revoked target, a newly
  // forbidden request or a tighter sandbox limit invalidates the current grant.
  Optional<Decision> evaluate(SessionService.Session session, Run run, boolean lock) {
    var current = topics.lookup(session.topicId(), session.userId(), lock);
    if (current.isEmpty()) return Optional.empty();
    var policy = current.get();
    var rules = guards.current(lock);
    var pinned = topics.resources(session.topicId(), run.policyVersion(), policy);
    long limit = Math.min(pinned.maxBytes(), guards.storageLimit(run.guardVersion(), rules));
    if (session.engine() != EngineName.SIMULATOR
        && (!rules.allows(pinned.audience())
            || !pinned.audience().equals(policy.audience())
            || !pinned.image().equals(policy.image())
            || policy.deniesInput(run.inputText())
            || rules.deniesInput(run.inputText())
            || Math.min(policy.maxBytes(), rules.maxBytes()) < limit)) return Optional.empty();
    return Optional.of(new Decision(policy, rules, pinned, limit));
  }
}

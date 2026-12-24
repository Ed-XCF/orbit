package io.github.orbit.session;

import io.github.orbit.EngineName;
import io.github.orbit.ExecutionPolicy;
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
  private final ExecutionPolicy.Codec policies;

  record Decision(
      TopicAccess.Policy current,
      Guardrails.Rules rules,
      TopicAccess.Resources pinned,
      long maxBytes,
      ExecutionPolicy execution) {}

  // Keep the admitted resource versions for this run. A revoked target, a newly
  // forbidden request or a tighter sandbox limit invalidates the current grant.
  Optional<Decision> evaluate(SessionService.Session session, Run run, boolean lock) {
    var current = topics.lookup(session.topicId(), lock);
    if (current.isEmpty()) return Optional.empty();
    var policy = current.get();
    var rules = guards.current(lock);
    var pinned = topics.resources(session.topicId(), run.policyVersion(), policy);
    var admitted = guards.admitted(run.guardVersion(), rules);
    var limits = policies.effective(admitted.executionJson(), pinned.executionJson());
    var active = policies.effective(rules.executionJson(), policy.executionJson());
    long limit = Math.min(pinned.maxBytes(), admitted.maxBytes());
    if (session.engine() != EngineName.SIMULATOR)
      pinned = pinned.restrictTo(admitted.allowedTargets(pinned.audience()));
    if (session.engine() != EngineName.SIMULATOR
        && (!rules.allowsAll(pinned.audience())
            || !policy.retains(pinned)
            || !pinned.image().equals(policy.image())
            || policy.deniesInput(run.inputText())
            || rules.deniesInput(run.inputText())
            || !limits.restrict(active).equals(limits)
            || Math.min(policy.maxBytes(), rules.maxBytes()) < limit)) return Optional.empty();
    return Optional.of(new Decision(policy, rules, pinned, limit, limits));
  }
}

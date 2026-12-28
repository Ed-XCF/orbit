package io.github.orbit.session;

import io.github.orbit.ExecutionPolicy;
import io.github.orbit.topic.TopicAccess;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class ExecutionAccess {
  private final TopicAccess topics;
  private final ExecutionPolicy.Codec policies;

  record Decision(
      TopicAccess.Policy current, TopicAccess.Resources pinned, ExecutionPolicy execution) {}

  // Keep the admitted resource versions for this run. A revoked target, a newly
  // forbidden request or a tighter execution policy invalidates the current grant.
  Optional<Decision> evaluate(SessionService.Session session, Run run, boolean lock) {
    var current = topics.lookup(session.topicId(), lock);
    if (current.isEmpty()) return Optional.empty();
    var policy = current.get();
    var pinned = topics.resources(session.topicId(), run.policyVersion(), policy);
    var limits = policies.effective(pinned.executionJson());
    var active = policies.effective(policy.executionJson());
    if (!policy.retains(pinned)
        || !pinned.image().equals(policy.image())
        || policy.deniesInput(run.inputText())
        || !limits.restrict(active).equals(limits)) return Optional.empty();
    return Optional.of(new Decision(policy, pinned, limits));
  }
}

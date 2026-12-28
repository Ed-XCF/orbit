package io.github.orbit.guardrail;

import io.github.orbit.ExecutionPolicy;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class PolicyService {
  private final io.github.orbit.audit.AuditLog audit;
  private final RuleRepository rules;
  private final Guardrails guards;
  private final ExecutionPolicy.Codec policies;

  record Draft(
      @Positive long version,
      @NotNull @Size(max = 256) String denyInput,
      @NotNull @Size(max = 256) String denyOutput,
      @NotNull @Size(max = 64)
          List<@NotNull @Pattern(regexp = "(?!disabled$)[a-z0-9_-]{1,128}") String> audiences,
      @Positive int maxActive,
      @Positive int maxPerUser,
      @Positive int maxPerTopic,
      @Positive @Max(8388608) long maxBytes,
      @Valid ExecutionPolicy execution) {}

  record Catalog(long activeVersion, Long observeVersion, List<Draft> versions) {}

  Catalog list() {
    var current = guards.current(false);
    var versions =
        rules.versions().stream()
            .map(
                rule ->
                    new Draft(
                        rule.version(),
                        rule.denyInput(),
                        rule.denyOutput(),
                        Guardrails.targets(rule.audiences()),
                        rule.maxActive(),
                        rule.maxPerUser(),
                        rule.maxPerTopic(),
                        rule.maxBytes(),
                        policies.effective(rule.executionJson(), null)))
            .toList();
    return new Catalog(current.version(), current.observeVersion(), versions);
  }

  record Selection(
      @Positive long version,
      @Positive Long observeVersion,
      @Positive Long expectedVersion,
      @Positive Long expectedObserveVersion) {
    void selfCheck() {
      if (observeVersion != null && observeVersion == version)
        throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
    }
  }

  record Sample(
      @NotNull @Size(max = 16384) String input,
      @NotNull @Size(max = 16384) String output,
      @NotBlank @Size(max = 128) String audience) {}

  record Verdict(boolean inputBlocked, boolean outputBlocked, boolean targetAllowed) {}

  @Transactional(rollbackFor = Exception.class)
  public void create(Draft draft) {
    audit.configuration(null, draft.version(), "GUARD_UPDATE", Map.of("phase", "CREATE"));
    if (rules.add(
            draft.version(),
            draft.denyInput(),
            draft.denyOutput(),
            draft.audiences().isEmpty() ? "disabled" : String.join(",", draft.audiences()),
            draft.maxActive(),
            draft.maxPerUser(),
            draft.maxPerTopic(),
            draft.maxBytes(),
            policies.write(
                draft.execution() == null ? ExecutionPolicy.DEFAULTS : draft.execution()))
        != 1) throw new ServiceException(HttpStatus.CONFLICT);
  }

  record Trial(
      @NotNull @Valid ExecutionPolicy.Probe probe,
      @Valid ExecutionPolicy execution,
      @Positive @Max(8388608) Long maxBytes,
      @Size(max = 32) Map<String, @NotNull @Size(max = 128) List<String>> tools) {}

  record Result(boolean allowed, ExecutionPolicy.Action violationAction) {}

  Result testExecution(long version, Trial trial) {
    trial.probe().selfCheck();
    var rule = rules.preview(version).orElseThrow(() -> new ServiceException(HttpStatus.NOT_FOUND));
    var effective = policies.effective(rule.executionJson(), null).restrict(trial.execution());
    long bytes =
        trial.maxBytes() == null ? rule.maxBytes() : Math.min(rule.maxBytes(), trial.maxBytes());
    return new Result(
        effective.allows(
            trial.probe(),
            bytes,
            (target, tool) ->
                rule.allows(target)
                    && (trial.tools() == null
                        || (tool != null
                            && trial.tools().getOrDefault(target, List.of()).contains(tool)))),
        effective.violationAction());
  }

  Verdict test(long version, Sample sample) {
    var policy =
        rules.preview(version).orElseThrow(() -> new ServiceException(HttpStatus.NOT_FOUND));
    return new Verdict(
        guards.reject(sample.input()) || policy.deniesInput(sample.input()),
        guards.reject(sample.output()) || policy.deniesOutput(sample.output()),
        policy.allows(sample.audience()));
  }

  @Transactional(rollbackFor = Exception.class)
  public void activate(Selection selection) {
    selection.selfCheck();
    audit.configuration(
        null,
        selection.version(),
        "GUARD_UPDATE",
        selection.observeVersion() == null
            ? Map.of("phase", "ACTIVATE")
            : Map.of("phase", "ACTIVATE", "observe_version", selection.observeVersion()));
    if (rules.activate(
            selection.version(),
            selection.observeVersion(),
            selection.expectedVersion(),
            selection.expectedObserveVersion())
        != 1)
      throw new ServiceException(
          selection.expectedVersion() == null ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT);
  }
}

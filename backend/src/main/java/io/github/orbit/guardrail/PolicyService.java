package io.github.orbit.guardrail;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class PolicyService {
  private final RuleRepository rules;
  private final Guardrails guards;

  record Draft(
      @Positive long version,
      @NotNull @Size(max = 256) String denyInput,
      @NotNull @Size(max = 256) String denyOutput,
      @NotNull @Size(max = 64)
          List<@NotNull @Pattern(regexp = "(?!disabled$)[a-z0-9_-]{1,128}") String> audiences,
      @Positive int maxActive,
      @Positive int maxPerUser,
      @Positive int maxPerTopic,
      @Positive @Max(8388608) long maxBytes) {}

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
                        rule.maxBytes()))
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
    if (rules.add(
            draft.version(),
            draft.denyInput(),
            draft.denyOutput(),
            draft.audiences().isEmpty() ? "disabled" : String.join(",", draft.audiences()),
            draft.maxActive(),
            draft.maxPerUser(),
            draft.maxPerTopic(),
            draft.maxBytes())
        != 1) throw new ServiceException(HttpStatus.CONFLICT);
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

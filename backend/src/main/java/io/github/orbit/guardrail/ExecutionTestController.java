package io.github.orbit.guardrail;

import io.github.orbit.ExecutionPolicy;
import io.github.orbit.ServiceCredentials;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("local")
@RequiredArgsConstructor
class ExecutionTestController {
  private final ServiceCredentials access;

  @ModelAttribute
  void admin(HttpServletRequest request) {
    access.authenticate(request, ServiceCredentials.Caller.ADMIN);
  }

  record Trial(
      @NotNull @Valid ExecutionPolicy.Probe probe,
      @Valid ExecutionPolicy execution,
      @Size(max = 32) Map<String, @NotNull @Size(max = 128) List<String>> tools) {}

  record Result(boolean allowed) {}

  @PostMapping("/admin/execution_test")
  Result test(@Valid @RequestBody Trial trial) {
    trial.probe().selfCheck();
    var execution = trial.execution() == null ? ExecutionPolicy.DEFAULTS : trial.execution();
    return new Result(
        execution.allows(
            trial.probe(),
            (target, tool) ->
                trial.tools() != null
                    && tool != null
                    && trial.tools().getOrDefault(target, List.of()).contains(tool)));
  }
}

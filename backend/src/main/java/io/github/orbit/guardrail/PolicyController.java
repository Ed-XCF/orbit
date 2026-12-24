package io.github.orbit.guardrail;

import io.github.orbit.ServiceCredentials;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("local")
@RequestMapping("/admin/policies")
@RequiredArgsConstructor
class PolicyController {
  private final ServiceCredentials access;
  private final PolicyService service;

  @ModelAttribute
  void admin(HttpServletRequest request) {
    access.authenticate(request, ServiceCredentials.Caller.ADMIN);
  }

  @GetMapping
  PolicyService.Catalog list() {
    return service.list();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  void create(@Valid @RequestBody PolicyService.Draft draft) {
    service.create(draft);
  }

  @PostMapping("/{version}/test")
  PolicyService.Verdict test(
      @PathVariable @Positive long version, @Valid @RequestBody PolicyService.Sample sample) {
    return service.test(version, sample);
  }

  @PostMapping("/{version}/execution_test")
  PolicyService.Result testExecution(
      @PathVariable @Positive long version, @Valid @RequestBody PolicyService.Trial trial) {
    return service.testExecution(version, trial);
  }

  @PostMapping("/active")
  void activate(@Valid @RequestBody PolicyService.Selection selection) {
    service.activate(selection);
  }
}

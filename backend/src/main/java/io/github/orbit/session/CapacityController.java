package io.github.orbit.session;

import io.github.orbit.ServiceCredentials;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("local")
@RequestMapping("/admin/capacity")
@RequiredArgsConstructor
class CapacityController {
  private final ServiceCredentials access;
  private final RunRepository runs;
  private final AuditLog audit;

  @ModelAttribute
  void admin(HttpServletRequest request) {
    access.authenticate(request, ServiceCredentials.Caller.ADMIN);
  }

  @GetMapping
  RunRepository.Limits limits() {
    return runs.limits();
  }

  @PostMapping
  @Transactional(rollbackFor = Exception.class)
  public void update(@Valid @RequestBody RunRepository.Limits limits) {
    if (runs.updateLimits(
            limits.revision(), limits.maxActive(), limits.maxPerUser(), limits.maxPerTopic())
        != 1) throw new ServiceException(HttpStatus.CONFLICT);
    audit.configuration(null, null, "CAPACITY_UPDATE", Map.of("revision", limits.revision() + 1));
  }
}

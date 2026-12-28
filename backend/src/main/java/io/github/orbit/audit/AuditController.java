package io.github.orbit.audit;

import io.github.orbit.ServiceCredentials;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Profile("local")
@RestController
@RequiredArgsConstructor
class AuditController {
  private final ServiceCredentials credentials;
  private final AuditLog log;

  @GetMapping("/admin/audit")
  ResponseEntity<AuditLog.Page> search(
      HttpServletRequest request,
      @ModelAttribute AuditLog.Filter filter,
      @RequestParam(defaultValue = "") String cursor) {
    credentials.authenticate(request, ServiceCredentials.Caller.ADMIN);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(log.search(filter, false, cursor));
  }
}

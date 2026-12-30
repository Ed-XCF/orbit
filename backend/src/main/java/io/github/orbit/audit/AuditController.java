package io.github.orbit.audit;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Profile("runtime")
@RestController
@RequiredArgsConstructor
class AuditController {
  private final AuditLog log;

  @GetMapping("/admin/audit")
  ResponseEntity<AuditLog.Page> search(
      @ModelAttribute AuditLog.Filter filter, @RequestParam(defaultValue = "") String cursor) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(log.search(filter, false, cursor));
  }
}

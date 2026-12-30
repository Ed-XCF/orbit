package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import jakarta.validation.Valid;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("runtime")
@RequestMapping("/admin/capacity")
@RequiredArgsConstructor
class CapacityController {
  private final org.springframework.jdbc.core.simple.JdbcClient db;

  record Limits(
      @jakarta.validation.constraints.PositiveOrZero long revision,
      @jakarta.validation.constraints.Positive int maxActive,
      @jakarta.validation.constraints.Positive int maxPerUser,
      @jakarta.validation.constraints.Positive int maxPerTopic) {}

  private final AuditLog audit;

  @GetMapping
  Limits limits() {
    return db.sql("select * from orbit_capacity where id=1").query(Limits.class).single();
  }

  @PostMapping
  @Transactional(rollbackFor = Exception.class)
  public void update(@Valid @RequestBody Limits limits) {
    if (db.sql(
                """
                update orbit_capacity set revision=revision+1,max_active=?,max_per_user=?,max_per_topic=?
                where id=1 and revision=?
                """)
            .params(
                limits.maxActive(), limits.maxPerUser(), limits.maxPerTopic(), limits.revision())
            .update()
        != 1) throw new ServiceException(HttpStatus.CONFLICT);
    audit.configuration(null, null, "CAPACITY_UPDATE", Map.of("revision", limits.revision() + 1));
  }
}

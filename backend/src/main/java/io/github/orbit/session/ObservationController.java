package io.github.orbit.session;

import io.github.orbit.Constants;
import io.github.orbit.ServiceCredentials;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Profile("local")
@RestController
@RequiredArgsConstructor
class ObservationController {
  private final ServiceCredentials credentials;
  private final ExecutionAudit audit;

  @GetMapping("/admin/execution_observations")
  ExecutionAudit.Summary observations(
      HttpServletRequest request,
      @RequestParam(name = "topic_id", required = false)
          @Pattern(regexp = Constants.TOPIC_ID_PATTERN)
          String topicId,
      @RequestParam @Positive long version) {
    credentials.authenticate(request, ServiceCredentials.Caller.ADMIN);
    return audit.summary(topicId, version);
  }
}

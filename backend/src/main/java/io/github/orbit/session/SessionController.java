package io.github.orbit.session;

import io.github.orbit.Constants;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("runtime")
@RequiredArgsConstructor
class SessionController {
  private final SessionAccess sessions;

  record NewSession(@NotNull @Pattern(regexp = Constants.TOPIC_ID_PATTERN) String topicId) {}

  @PostMapping("/sessions")
  @ResponseStatus(HttpStatus.CREATED)
  SessionAccess.Session create(
      @RequestHeader(Constants.Headers.X_USER_ID) String user,
      @Valid @RequestBody NewSession request) {
    return sessions.create(request.topicId(), user);
  }

  @GetMapping("/sessions/{id}")
  SessionAccess.Session read(
      @RequestHeader(Constants.Headers.X_USER_ID) String user, @PathVariable String id) {
    return sessions.require(id, user);
  }

  @GetMapping("/sessions")
  List<SessionAccess.Session> list(
      @RequestHeader(Constants.Headers.X_USER_ID) String user,
      @RequestParam(defaultValue = "") String after,
      @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
    return sessions.list(user, after, limit);
  }
}

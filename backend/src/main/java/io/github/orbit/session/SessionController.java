package io.github.orbit.session;

import io.github.orbit.Constants.Headers;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@Profile({"local", "simulation"})
@RequiredArgsConstructor
class SessionController {
  private final SessionService service;
  private final Access access;

  @Configuration
  @ConfigurationProperties("orbit")
  @Profile({"local", "simulation"})
  static class Access {
    private byte[] expected;

    public void setServiceToken(String token) {
      if (token.isBlank() || token.length() < 32)
        throw new IllegalArgumentException("Invalid service credential");
      expected = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
    }
  }

  @ModelAttribute
  void authenticate(HttpServletRequest request) {
    String token = request.getHeader(HttpHeaders.AUTHORIZATION);
    String user = request.getHeader(Headers.X_USER_ID);
    if (access.expected == null
        || token == null
        || !MessageDigest.isEqual(access.expected, token.getBytes(StandardCharsets.UTF_8))
        || user == null
        || user.isBlank()
        || user.length() > 128) throw new ServiceException(HttpStatus.UNAUTHORIZED);
    request.setAttribute("actor", user);
  }

  record NewSession(@NotBlank @Size(max = 128) String topicId) {}

  record Instruction(@NotBlank @Size(max = 16384) String input) {}

  @PostMapping("/sessions")
  @ResponseStatus(HttpStatus.CREATED)
  SessionService.Created create(
      @RequestAttribute("actor") String user, @Valid @RequestBody NewSession request) {
    return service.create(user, request.topicId());
  }

  @PostMapping("/sessions/{session}/runs")
  ResponseEntity<Run.View> submit(
      @RequestAttribute("actor") String user,
      @PathVariable String session,
      @RequestHeader(Headers.IDEMPOTENCY_KEY) @NotBlank @Size(max = 128) String key,
      @Valid @RequestBody Instruction request) {
    var result = service.submit(user, session, key, request.input());
    if (result.rejected()) throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
    return ResponseEntity.status(result.fresh() ? 202 : 200).body(result.view());
  }

  @GetMapping("/runs/{run}")
  Run.View get(@RequestAttribute("actor") String user, @PathVariable String run) {
    return service.read(user, run).view();
  }

  @PostMapping("/runs/{run}/cancel")
  Run.View cancel(@RequestAttribute("actor") String user, @PathVariable String run) {
    return service.cancel(user, run);
  }

  private final EventStream events;

  @GetMapping(value = "/runs/{run}/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  ResponseEntity<StreamingResponseBody> stream(
      @RequestAttribute("actor") String user,
      @PathVariable String run,
      @RequestHeader(value = Headers.LAST_EVENT_ID, defaultValue = "0") String cursor) {
    long start = events.validate(user, run, cursor);
    return ResponseEntity.ok()
        .contentType(MediaType.TEXT_EVENT_STREAM)
        .cacheControl(CacheControl.noStore())
        .body(output -> events.send(user, run, start, output));
  }

  private final ArtifactService artifacts;

  @GetMapping("/runs/{run}/artifacts/report")
  ResponseEntity<String> report(@RequestAttribute("actor") String user, @PathVariable String run) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=report.txt")
        .body(artifacts.report(user, run));
  }
}

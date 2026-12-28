package io.github.orbit.session;

import io.github.orbit.Constants.Headers;
import io.github.orbit.ServiceCredentials;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile({"local", "simulation"})
@RequiredArgsConstructor
class SessionController {
  private final SessionService service;
  private final ServiceCredentials access;

  @ModelAttribute
  void authenticate(HttpServletRequest request) {
    access.authenticate(request, ServiceCredentials.Caller.BACKEND);
    var users = Collections.list(request.getHeaders(Headers.X_USER_ID));
    if (users.size() != 1) throw new ServiceException(HttpStatus.UNAUTHORIZED);
    String user = users.getFirst();
    if (user.isBlank() || user.contains(",") || user.length() > 128)
      throw new ServiceException(HttpStatus.UNAUTHORIZED);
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
    SessionService.Admission result;
    try {
      result = service.submit(user, session, key, request.input());
    } catch (ServiceException rejected) {
      service.submissionFailed(user, session, rejected.getStatus());
      throw rejected;
    }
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

  private final AuditLog audit;

  @GetMapping("/runs/{run}/audit")
  ResponseEntity<AuditLog.Page> timeline(
      @RequestAttribute("actor") String user,
      @PathVariable String run,
      @RequestParam(defaultValue = "") String cursor) {
    service.read(user, run);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(audit.forUser(user, run, null, cursor));
  }

  @GetMapping("/audit")
  ResponseEntity<AuditLog.Page> requestAudit(
      @RequestAttribute("actor") String user,
      @RequestParam @NotBlank String requestId,
      @RequestParam(defaultValue = "") String cursor) {
    var page = audit.forUser(user, null, requestId, cursor);
    service.requireTopics(page.events().stream().map(AuditLog.Event::topicId).distinct().toList());
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(page);
  }

  private final EventStream events;

  @GetMapping(value = "/runs/{run}/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  void stream(
      @RequestAttribute("actor") String user,
      @PathVariable String run,
      @RequestHeader(value = Headers.LAST_EVENT_ID, defaultValue = "0") String cursor,
      HttpServletResponse response)
      throws IOException {
    long start = events.validate(user, run, cursor);
    // The servlet runs on a virtual thread. Flush its stream directly so the
    // first event reaches a client even if the engine is waiting for input.
    response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
    response.setHeader(HttpHeaders.LINK, "</runs/" + run + "/events>; rel=\"history\"");
    response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
    events.send(user, run, start, response.getOutputStream());
  }

  private final ArtifactService artifacts;

  @GetMapping("/runs/{run}/events")
  ResponseEntity<EventStream.Page> history(
      @RequestAttribute("actor") String user,
      @PathVariable String run,
      @RequestParam(defaultValue = "0") String after,
      @RequestParam(defaultValue = "64") @Min(1) @Max(64) int limit) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(events.page(user, run, after, limit));
  }

  @GetMapping("/runs/{run}/artifacts")
  ResponseEntity<ArtifactService.Catalog> catalog(
      @RequestAttribute("actor") String user, @PathVariable String run) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(artifacts.catalog(user, run));
  }

  @GetMapping("/runs/{run}/artifacts/{artifact}")
  ResponseEntity<String> report(
      @RequestAttribute("actor") String user,
      @PathVariable String run,
      @PathVariable String artifact) {
    var file = artifacts.download(user, run, artifact);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename(file.filename(), StandardCharsets.UTF_8)
                .build()
                .toString())
        .body(file.text());
  }
}

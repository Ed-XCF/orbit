package io.github.orbit.session;

import io.github.orbit.Constants;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.session.SandboxBindings.Sandbox;
import io.github.orbit.session.SandboxBindings.Status;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("runtime")
@RequiredArgsConstructor
class SandboxController {
  private final SandboxLifecycle lifecycle;
  private final SandboxBindings bindings;
  private final SandboxCredentials credentials;

  record Starting(String sessionId, String sandboxId, long generation, Status status) {}

  private static final String HISTORY_FAILURE = "HISTORY_RESTORE_FAILED";

  record ReadyRequest(@Min(1) long generation, Boolean failed, String reason) {}

  record AbsenceConfirmation(
      @NotNull @AssertTrue Boolean confirmed,
      @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{1,128}") String reference) {}

  record Redeem(@NotBlank @Size(max = 128) String ticket) {}

  @PostMapping("/sessions/{id}/connections")
  ResponseEntity<?> connection(
      @PathVariable String id,
      @RequestHeader(Constants.Headers.X_USER_ID) String user,
      @RequestParam(defaultValue = "false") boolean retry,
      HttpServletResponse response) {
    Sandbox box;
    try {
      box = lifecycle.apply(id, user, retry);
    } catch (SandboxBindings.HistoryRestoreFailed failure) {
      response.setHeader("X-Orbit-Error", HISTORY_FAILURE);
      throw failure;
    }
    return switch (box.status()) {
      case RUNNING ->
          ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(credentials.issue(box));
      case STARTING ->
          ResponseEntity.accepted()
              .cacheControl(CacheControl.noStore())
              .header(HttpHeaders.RETRY_AFTER, "2")
              .body(new Starting(id, box.sandboxId(), box.generation(), box.status()));
      case STOPPING -> throw new ServiceException(HttpStatus.CONFLICT);
      default -> throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
    };
  }

  @PostMapping("/internal/sandboxes/{id}/ready")
  ResponseEntity<SandboxCredentials.Ready> ready(
      @PathVariable String id, @Valid @RequestBody ReadyRequest request) {
    if (Boolean.TRUE.equals(request.failed())) {
      lifecycle.stop(id, request.generation(), HISTORY_FAILURE.equals(request.reason()));
      return ResponseEntity.noContent().build();
    }
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(credentials.ready(id, request.generation()));
  }

  @PostMapping("/internal/sandboxes/{id}/redeem")
  SandboxCredentials.Identity redeem(@PathVariable String id, @Valid @RequestBody Redeem request) {
    return credentials.redeem(id, request.ticket());
  }

  @GetMapping("/admin/sandboxes")
  List<Sandbox> list(
      @RequestParam(defaultValue = "100") @Min(1) @Max(500) int limit,
      @RequestParam(defaultValue = "0") @Min(0) int offset) {
    return bindings.list(limit, offset);
  }

  @PostMapping("/admin/sandboxes/{id}/stop")
  ResponseEntity<Void> stop(@PathVariable String id) {
    var result = lifecycle.stop(id, null, false);
    return result.stoppedAt() == null
        ? ResponseEntity.accepted().build()
        : ResponseEntity.noContent().build();
  }

  @PostMapping("/admin/sandboxes/{id}/confirm-absent")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void confirmAbsent(
      @PathVariable String id, @Valid @RequestBody AbsenceConfirmation confirmation) {
    lifecycle.confirmAbsent(id, confirmation.reference());
  }
}

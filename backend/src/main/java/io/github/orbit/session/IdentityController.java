package io.github.orbit.session;

import io.github.orbit.Constants;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.sandbox.SandboxCloud;
import io.github.orbit.topic.TopicAccess;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.io.IOException;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("runtime")
@RequiredArgsConstructor
class IdentityController {
  private final SessionAccess access;
  private final SandboxBindings bindings;
  private final TaskRecords tasks;
  private final SandboxCloud cloud;
  private final TopicAccess topics;
  private final AuditLog audit;

  record Claim(
      @NotBlank String sandboxId,
      @NotBlank String sessionId,
      @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,128}") String taskId,
      @NotBlank String userId,
      @NotBlank String topicId,
      @Positive long generation,
      @NotBlank @Pattern(regexp = "[a-z0-9_-]{1,128}") String audience) {}

  record Verdict(boolean allowed) {}

  @PostMapping("/internal/verify")
  Verdict verify(@Valid @RequestBody Claim claim) {
    AuditLog.Context context = null;
    String outcome = "FAILED";
    try {
      var session = access.require(claim.sessionId(), claim.userId());
      var binding = bindings.requireRunning(session.sessionId());
      if (!session.topicId().equals(claim.topicId())
          || !binding.sandboxId().equals(claim.sandboxId())
          || binding.generation() != claim.generation())
        throw new ServiceException(HttpStatus.FORBIDDEN);
      context = context(session, binding, claim.taskId());
      recordRequest(context);
      var policy = topics.require(session.topicId(), false);
      if (!topics
              .resources(session.topicId(), binding.policyVersion(), policy)
              .includes(claim.audience())
          || !active(session, binding, claim.taskId()))
        throw new ServiceException(HttpStatus.FORBIDDEN);
      outcome = "SUCCESS";
      return new Verdict(true);
    } catch (ServiceException failure) {
      if (failure.getStatus().is4xxClientError()) outcome = "DENIED";
      throw new ServiceException(HttpStatus.FORBIDDEN);
    } catch (IOException failure) {
      throw new ServiceException(HttpStatus.FORBIDDEN);
    } finally {
      if (context == null) {
        // Preserve the failed attempt without trusting the caller's ownership claims.
        context = new AuditLog.Context(null, null, null, claim.taskId(), null, null, null);
        recordRequest(context);
      }
      audit.append(
          context,
          "IDENTITY",
          "TICKET_VERIFY",
          outcome,
          null,
          Map.of("audience", claim.audience(), "phase", "DECISION"));
    }
  }

  private void recordRequest(AuditLog.Context context) {
    audit.append(
        context, "IDENTITY", "TICKET_VERIFY", "REQUESTED", null, Map.of("phase", "REQUEST"));
  }

  private AuditLog.Context context(
      SessionAccess.Session session, SandboxBindings.Binding box, String task) {
    return new AuditLog.Context(
        session.topicId(),
        session.userId(),
        session.sessionId(),
        task,
        box.sandboxId(),
        box.policyVersion(),
        null);
  }

  // Repeat local checks after S3 I/O: permissions or the bound generation may have changed.
  private boolean active(SessionAccess.Session session, SandboxBindings.Binding box, String task)
      throws IOException {
    return tasks.active(session, box, task)
        && session.equals(access.require(session.sessionId(), session.userId()))
        && box.equals(bindings.requireRunning(session.sessionId()));
  }

  @PostMapping("/tasks/{id}/cancel")
  @ResponseStatus(HttpStatus.ACCEPTED)
  void cancel(
      @PathVariable String id,
      @RequestHeader(Constants.Headers.X_USER_ID) String user,
      @RequestParam String sessionId,
      @RequestParam long generation)
      throws IOException {
    var session = access.require(sessionId, user);
    var binding = bindings.requireRunning(sessionId);
    if (binding.generation() != generation || !active(session, binding, id))
      throw new ServiceException(HttpStatus.CONFLICT);
    cloud.cancel(binding.instanceId(), id);
    audit.append(
        context(session, binding, id), "BACKEND", "TASK_CANCEL", "REQUESTED", null, Map.of());
  }
}

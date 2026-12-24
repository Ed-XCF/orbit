package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.sandbox.SnapshotStore;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@Profile({"local", "simulation"})
@RequiredArgsConstructor
class ArtifactService {
  private final SessionService sessions;
  private final SnapshotStore storage;
  private final Guardrails guards;

  String report(String user, String id) {
    var run = sessions.read(user, id);
    if (run.status() != Run.Status.COMPLETED) throw new ServiceException(HttpStatus.NOT_FOUND);
    try {
      var snapshot = storage.read(run.snapshotId(), run.sessionId());
      if (!id.equals(snapshot.runId())) throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
      var policy = sessions.currentPolicy(run, user);
      var report = snapshot.files().get("worktree/report.txt");
      if (report == null) throw new ServiceException(HttpStatus.NOT_FOUND);
      if (run.delivery() == Run.Delivery.BLOCKED || policy.blocked(report) || guards.reject(report))
        throw new ServiceException(HttpStatus.FORBIDDEN);
      return guards.display(report, false);
    } catch (IOException failure) {
      throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
    }
  }
}

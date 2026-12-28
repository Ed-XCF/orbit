package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.guardrail.Guardrails;
import io.github.orbit.sandbox.SnapshotStore;
import io.github.orbit.topic.TopicAccess.Policy;
import java.io.IOException;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
@Profile({"local", "simulation"})
@RequiredArgsConstructor
class ArtifactService {
  private static final String REPORT = "worktree/report.txt";
  private final SessionService sessions;
  private final RunRepository runs;
  private final SnapshotStore storage;
  private final Guardrails guards;
  private final ObjectMapper json;

  record Entry(String artifactId, String path, Run.Delivery delivery) {}

  record Item(String artifactId, String filename, String version, Run.Delivery delivery) {}

  record Catalog(List<Item> artifacts) {}

  record Download(String filename, String text) {}

  private record Checked(Item item, String text) {}

  // Scan and serialize before the session lock. Only server-selected paths enter the catalog.
  String describe(
      Map<String, String> files, Policy policy, Guardrails.Rules rules, boolean blocked) {
    var entries =
        files.entrySet().stream()
            .filter(e -> e.getKey().startsWith("worktree/"))
            .map(
                e -> {
                  String path = e.getKey();
                  var decision = check(path, e.getValue(), policy, rules, blocked);
                  String id = REPORT.equals(path) ? "report" : SessionService.id("a");
                  return new Entry(id, path, decision);
                })
            .toList();
    return entries.isEmpty() ? null : json.writeValueAsString(entries);
  }

  private Run.Delivery check(
      String path, String text, Policy policy, Guardrails.Rules rules, boolean blocked) {
    if (blocked
        || text == null
        || !path.endsWith(".txt")
        || text.indexOf(0) >= 0
        || policy.blocked(text)
        || rules.deniesOutput(text)
        || guards.reject(text)
        || policy.blocked(path)
        || rules.deniesOutput(path)
        || !guards.display(path, false).equals(path)) return Run.Delivery.BLOCKED;
    return guards.display(text, false).equals(text)
        ? Run.Delivery.AVAILABLE
        : Run.Delivery.REDACTED;
  }

  Catalog catalog(String user, String id) {
    return new Catalog(checkFiles(user, id).stream().map(Checked::item).toList());
  }

  Download download(String user, String id, String artifact) {
    var run = sessions.read(user, id);
    try {
      var result = authorizedDownload(user, id, artifact, run);
      sessions.record(run, "ARTIFACT_DOWNLOAD", "SUCCESS", Map.of("artifact_id", artifact));
      return result;
    } catch (ServiceException failure) {
      sessions.record(
          run,
          "ARTIFACT_DOWNLOAD",
          failure.getStatus().is4xxClientError() ? "DENIED" : "FAILED",
          Map.of());
      throw failure;
    }
  }

  private Download authorizedDownload(String user, String id, String artifact, Run run) {
    if (run.delivery() == Run.Delivery.BLOCKED) throw new ServiceException(HttpStatus.FORBIDDEN);
    var file =
        checkFiles(user, id).stream()
            .filter(f -> artifact.equals(f.item().artifactId()))
            .findFirst()
            .orElseThrow(() -> new ServiceException(HttpStatus.NOT_FOUND));
    if (file.item().delivery() == Run.Delivery.BLOCKED)
      throw new ServiceException(HttpStatus.FORBIDDEN);
    return new Download(file.item().filename(), file.text());
  }

  private List<Checked> checkFiles(String user, String id) {
    var run = sessions.read(user, id);
    if (run.status() != Run.Status.COMPLETED) throw new ServiceException(HttpStatus.NOT_FOUND);
    try {
      var snapshot = storage.read(run.snapshotId(), run.sessionId());
      if (!run.runId().equals(snapshot.runId()))
        throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
      var entries = runs.artifacts(id);
      // Snapshots created before the artifact catalog exposed only the report.
      if (snapshot.lastEventId() == 0 && entries.isEmpty() && snapshot.files().containsKey(REPORT))
        entries = List.of(new Entry("report", REPORT, run.delivery()));
      var policy = sessions.currentPolicy(run, user);
      var rules = guards.current(false);
      var changes = EnumSet.noneOf(Run.Rule.class);
      var visible =
          entries.stream()
              .map(
                  entry -> {
                    var text = snapshot.files().get(entry.path());
                    var blocked =
                        run.delivery() == Run.Delivery.BLOCKED
                            || entry.delivery() == Run.Delivery.BLOCKED;
                    var decision = check(entry.path(), text, policy, rules, blocked);
                    if (decision != entry.delivery() && decision == Run.Delivery.BLOCKED) {
                      var reason =
                          rules.deniesOutput(entry.path())
                                  || (text != null && rules.deniesOutput(text))
                              ? Run.Rule.GLOBAL
                              : Run.Rule.TOPIC;
                      changes.add(reason);
                    }
                    String name =
                        policy.blocked(entry.path())
                                || rules.deniesOutput(entry.path())
                                || !entry.path().equals(guards.display(entry.path(), false))
                            ? "不可交付"
                            : entry.path().substring(entry.path().lastIndexOf('/') + 1);
                    return new Checked(
                        new Item(entry.artifactId(), name, id, decision),
                        decision == Run.Delivery.BLOCKED ? null : guards.display(text, false));
                  })
              .toList();
      changes.forEach(rule -> sessions.reevaluated(run, policy, rules, rule));
      if (policy.observeVersion() != null || rules.observeVersion() != null) {
        var observed = new java.util.HashSet<Run.Delivery>();
        var global = new java.util.HashSet<Run.Delivery>();
        for (int index = 0; index < entries.size(); index++) {
          String path = entries.get(index).path();
          String text = snapshot.files().getOrDefault(path, "");
          var actual = visible.get(index).item().delivery();
          if (policy.observesOutput(path) || policy.observesOutput(text)) observed.add(actual);
          if (rules.observesOutput(path) || rules.observesOutput(text)) global.add(actual);
        }
        for (var actual : Run.Delivery.values())
          if (observed.contains(actual) || global.contains(actual))
            sessions.observeRecheck(
                run, policy, rules, observed.contains(actual), global.contains(actual), actual);
      }
      return visible;
    } catch (IOException e) {
      throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
    }
  }
}

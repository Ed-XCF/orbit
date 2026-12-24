package io.github.orbit.sandbox;

import io.github.orbit.PlatformExchange;
import io.github.orbit.PlatformExchange.Instance;
import io.github.orbit.PlatformExchange.Provision;
import io.github.orbit.SandboxPath;
import io.github.orbit.TopicResources;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.web.client.HttpClientErrorException;

@Component
@Profile("local")
@RequiredArgsConstructor
class LocalPlatform {
  private final PlatformExchange platform;
  private final SnapshotStore objects;

  private TopicResources load(Engine.Setup setup) throws IOException {
    if (setup.resourcesId() == null) return null;
    var resources = objects.load(setup.resourcesId(), TopicResources.class);
    var allowed = List.of(setup.audience().split(","));
    var servers = resources.servers().stream().filter(s -> allowed.contains(s.audience())).toList();
    var required = servers.stream().map(TopicResources.Server::helper).toList();
    var helpers = resources.helpers().stream().filter(h -> required.contains(h.id())).toList();
    return new TopicResources(resources.skills(), servers, helpers);
  }

  static <T> T checked(ResponseEntity<T> response) {
    Assert.state(
        response.getStatusCode().is2xxSuccessful() && response.getBody() != null,
        "Invalid sandbox response");
    return response.getBody();
  }

  // The persisted creation key also identifies the instance in the local double.
  boolean connect(String box, Engine.Setup setup) throws IOException {
    var expected =
        new Instance(
            box,
            setup.sessionId(),
            setup.userId(),
            setup.topicId(),
            setup.image(),
            setup.audience(),
            setup.version(),
            setup.guardVersion(),
            setup.memoryVersion(),
            setup.maxBytes(),
            setup.execution());
    Instance actual;
    try {
      actual = checked(platform.instance(box));
    } catch (HttpClientErrorException.NotFound absent) {
      if (setup.warm()) throw absent;
      actual =
          checked(
              platform.provision(
                  box,
                  new Provision(
                      expected, setup.skills(), setup.memory(), setup.files(), load(setup))));
    }
    if (actual.execution() == null) return false;
    if (!expected.equals(actual)) throw new Engine.InvalidResponse("Invalid sandbox binding");
    return true;
  }

  Map<String, String> files(String box, Map<String, String> previous) {
    var manifest = checked(platform.manifest(box));
    if (!manifest.containsKey("history/messages.json") || manifest.size() > 1000)
      throw new Engine.InvalidResponse("Invalid manifest");
    var changes = new HashMap<String, String>();
    var files = new HashMap<String, String>();
    manifest.forEach(
        (path, hash) -> {
          if (!SandboxPath.valid(path) || !hash.matches("[0-9a-f]{64}"))
            throw new Engine.InvalidResponse("Invalid version");
          var prior = previous.get(path);
          if (prior != null && hash.equals(digest(prior))) files.put(path, prior);
          else changes.put(path, hash);
        });
    if (!changes.isEmpty()) {
      var downloaded = checked(platform.read(box, changes));
      if (!downloaded.keySet().equals(changes.keySet()))
        throw new Engine.InvalidResponse("Unexpected file set");
      downloaded.forEach(
          (path, text) -> {
            if (!digest(text).equals(changes.get(path)))
              throw new Engine.InvalidResponse("File version mismatch");
            files.put(path, text);
          });
    }
    return Map.copyOf(files);
  }

  private static String digest(String text) {
    return SnapshotStore.digest(text.getBytes(StandardCharsets.UTF_8));
  }

  void terminate(String box) {
    if (!Boolean.TRUE.equals(checked(platform.terminate(box)).terminated()))
      throw new Engine.InvalidResponse("Termination unconfirmed");
  }
}

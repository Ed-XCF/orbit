package io.github.orbit.sandbox;

import io.github.orbit.ExecutionPolicy;
import io.github.orbit.SandboxPath;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile("runtime")
@RequiredArgsConstructor
public class SnapshotStore {
  @Component
  @Profile("runtime")
  @ConfigurationProperties(prefix = "orbit")
  static class Storage {
    @Setter Path objectRoot;
  }

  private final Storage storage;
  private final ObjectMapper mapper;

  public record Snapshot(
      String sessionId,
      String runId,
      String parent,
      String instruction,
      String output,
      String engine,
      long version,
      Engine.Result result,
      Map<String, String> files,
      long lastEventId,
      List<ExecutionPolicy.Probe> probes) {
    public Snapshot {
      probes = probes == null ? List.of() : List.copyOf(probes);
    }

    Snapshot withFiles(Map<String, String> values) {
      return new Snapshot(
          sessionId,
          runId,
          parent,
          instruction,
          output,
          engine,
          version,
          result,
          values,
          lastEventId,
          probes);
    }
  }

  // Each manifest is complete. Omitting a path records deletion without replaying deltas.
  private record Manifest(Snapshot metadata, Map<String, String> entries) {}

  private record Legacy(
      String sessionId,
      String runId,
      String parent,
      String instruction,
      String output,
      String engine,
      long version,
      Engine.Result result,
      Map<String, String> files) {
    Snapshot convert() {
      return new Snapshot(
          sessionId,
          runId,
          parent,
          instruction,
          output,
          engine,
          version,
          result,
          files,
          0,
          List.of());
    }
  }

  static void validateFiles(String engine, Map<String, String> files) throws IOException {
    if (files == null
        || files.size() > 1000
        || ("dsh-agent".equals(engine) && !files.containsKey("history/messages.json")))
      throw new IOException("Incomplete file set");
    long size = 0;
    for (var entry : files.entrySet()) {
      if (!SandboxPath.valid(entry.getKey()) || entry.getValue() == null)
        throw new IOException("Invalid file path or content");
      size += entry.getValue().getBytes(StandardCharsets.UTF_8).length;
      if (size > 8388608) throw new IOException("File limit exceeded");
    }
  }

  public String save(Snapshot snapshot) throws IOException {
    validateFiles(snapshot.engine(), snapshot.files());
    var entries = new TreeMap<String, String>();
    for (var file : snapshot.files().entrySet()) {
      entries.put(file.getKey(), store(file.getValue().getBytes(StandardCharsets.UTF_8)));
    }
    return saveObject(new Manifest(snapshot.withFiles(Map.of()), entries));
  }

  public record Upload(String key, Snapshot snapshot) {}

  // Publish a receipt only after the immutable object is verified. This is never a
  // restore pointer: only the database transaction can make a snapshot current.
  public Upload stage(Snapshot snapshot) throws IOException {
    if (snapshot.result() == Engine.Result.RUNNING || snapshot.lastEventId() < 1)
      throw new IOException("Incomplete final snapshot");
    String key = save(snapshot);
    putOnce(receipt(snapshot.runId()), key.getBytes(StandardCharsets.US_ASCII));
    return uploaded(snapshot.runId(), snapshot.sessionId()).orElseThrow();
  }

  public Optional<Upload> uploaded(String runId, String sessionId) throws IOException {
    Path path = receipt(runId);
    String key;
    try {
      if (Files.isSymbolicLink(path)) throw new IOException("Invalid receipt");
      key = Files.readString(path);
    } catch (NoSuchFileException absent) {
      return Optional.empty();
    }
    Snapshot snapshot = read(key, sessionId);
    if (!runId.equals(snapshot.runId())) throw new IOException("Wrong run in receipt");
    return Optional.of(new Upload(key, snapshot));
  }

  private Path receipt(String runId) throws IOException {
    if (!runId.matches("r_[a-f0-9]{32}")) throw new IOException("Invalid run");
    return storage.objectRoot.resolve("final-" + runId);
  }

  public String fingerprint(Object value) {
    return digest(mapper.writeValueAsBytes(value));
  }

  public String saveObject(Object value) throws IOException {
    return store(mapper.writeValueAsBytes(value));
  }

  private String store(byte[] bytes) throws IOException {
    String key = digest(bytes);
    var target = storage.objectRoot.resolve(key);
    if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) putOnce(target, bytes);
    bytes(key);
    return key;
  }

  private void putOnce(Path target, byte[] bytes) throws IOException {
    Path root = storage.objectRoot;
    Files.createDirectories(root);
    Path temporary = Files.createTempFile(root, "upload-", ".tmp");
    try {
      Files.write(temporary, bytes, StandardOpenOption.SYNC);
      try {
        Files.createLink(target, temporary);
      } catch (FileAlreadyExistsException existing) {
        // Another worker may have published the same immutable version. Verify before committing.
      }
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  private byte[] bytes(String key) throws IOException {
    if (!key.matches("[0-9a-f]{64}")) throw new IOException("Invalid snapshot key");
    Path path = storage.objectRoot.resolve(key);
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Missing object");
    byte[] bytes = Files.readAllBytes(path);
    if (!key.equals(digest(bytes))) throw new IOException("Corrupt snapshot");
    return bytes;
  }

  public <T> T load(String key, Class<T> type) throws IOException {
    return mapper.readValue(bytes(key), type);
  }

  public Snapshot read(String key, String session) throws IOException {
    var json = mapper.readTree(bytes(key));
    Snapshot snapshot;
    if (json.has("entries")) {
      // Historical snapshots include sandbox quota samples retired from the engine contract.
      if (json.path("metadata").path("probes")
          instanceof tools.jackson.databind.node.ArrayNode probes) {
        for (int i = probes.size() - 1; i >= 0; i--) {
          switch (probes.get(i).path("operation").asString("")) {
            case "CPU", "MEMORY", "PROCESSES", "FILES", "STORAGE" -> probes.remove(i);
          }
        }
      }
      var manifest = mapper.treeToValue(json, Manifest.class);
      snapshot = manifest.metadata();
      if (!session.equals(snapshot.sessionId()) || manifest.entries().size() > 1000)
        throw new IOException("Invalid manifest");
      var files = new TreeMap<String, String>();
      long total = 0;
      for (var entry : manifest.entries().entrySet()) {
        byte[] content = bytes(entry.getValue());
        total += content.length;
        if (total > 8388608) throw new IOException("Manifest too large");
        files.put(entry.getKey(), new String(content, StandardCharsets.UTF_8));
      }
      snapshot = snapshot.withFiles(Map.copyOf(files));
    } else {
      snapshot = mapper.treeToValue(json, Legacy.class).convert();
    }
    if (!session.equals(snapshot.sessionId())) throw new IOException("Snapshot ownership mismatch");
    validateFiles(snapshot.engine(), snapshot.files());
    return snapshot;
  }

  static String digest(byte[] data) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}

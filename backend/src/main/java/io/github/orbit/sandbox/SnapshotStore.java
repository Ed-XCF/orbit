package io.github.orbit.sandbox;

import com.github.luben.zstd.ZstdInputStream;
import io.github.orbit.CredentialCheck;
import io.github.orbit.ExecutionPolicy;
import io.github.orbit.SandboxPath;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile("runtime")
@RequiredArgsConstructor
public class SnapshotStore {
  private final ObjectStore storage;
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

  private static boolean compressed(String path) {
    return path.startsWith("history/native/") && path.endsWith(".jsonl.zstd");
  }

  // Only the HTTP transport uses Base64. Object names hash the original bytes.
  static byte[] historyBytes(String path, String value) throws IOException {
    try {
      return compressed(path)
          ? Base64.getDecoder().decode(value)
          : value.getBytes(StandardCharsets.UTF_8);
    } catch (IllegalArgumentException invalid) {
      throw new IOException("Invalid native history encoding", invalid);
    }
  }

  private static String utf8(byte[] content) throws IOException {
    return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(content)).toString();
  }

  private void validateFiles(String engine, Map<String, String> files) throws IOException {
    if (files == null
        || files.size() > 1000
        || ("dsh-agent".equals(engine) && !files.containsKey("history/orbit.json")))
      throw new IOException("Incomplete file set");
    if (files.containsKey("history/orbit.json")) {
      var state = mapper.readTree(files.get("history/orbit.json"));
      String id = state.path("sessionId").asString("");
      if (!state.isObject()
          || files.containsKey("history/messages.json")
          || (id.isEmpty()
              ? !state.isEmpty()
                  || files.keySet().stream().anyMatch(path -> path.startsWith("history/native/"))
              : !id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                  || files.keySet().stream()
                      .noneMatch(
                          path ->
                              path.startsWith("history/native/")
                                  && path.contains("/" + id + "/")
                                  && (compressed(path) || path.endsWith(".jsonl")))))
        throw new IOException("Invalid native session binding");
    }
    for (var entry : files.entrySet()) {
      if (!SandboxPath.snapshot(entry.getKey()) || entry.getValue() == null)
        throw new IOException("Invalid file path or content");
    }
  }

  // Scan decompressed JSONL incrementally. Carry complete credential markers across reads.
  private static void checkHistory(ZstdInputStream input) throws IOException {
    var reader = new java.io.InputStreamReader(input, StandardCharsets.UTF_8.newDecoder());
    char[] buffer = new char[32768];
    String tail = "";
    boolean empty = true;
    for (int n; (n = reader.read(buffer)) != -1; ) {
      empty = false;
      String chunk = tail + new String(buffer, 0, n);
      if (CredentialCheck.reject(chunk)) throw new IOException("Unsafe native history");
      String normalized = chunk.replaceAll("\\s+", " ");
      tail = normalized.substring(Math.max(0, normalized.length() - 256));
    }
    if (empty) throw new IOException("Empty native history");
  }

  // Check before the first immutable write, including checkpoints and retries.
  private Snapshot guarded(Snapshot snapshot) throws IOException {
    var files = snapshot.files();
    for (var entry : files.entrySet()) {
      String content = entry.getValue();
      if (compressed(entry.getKey())) {
        try (var input =
            new ZstdInputStream(new ByteArrayInputStream(historyBytes(entry.getKey(), content)))) {
          checkHistory(input);
        }
        continue;
      }
      if (CredentialCheck.reject(entry.getValue())) throw new IOException("Unsafe history");
    }
    if (CredentialCheck.reject(snapshot.instruction())) throw new IOException("Unsafe input");
    return new Snapshot(
        snapshot.sessionId(),
        snapshot.runId(),
        snapshot.parent(),
        snapshot.instruction(),
        CredentialCheck.reject(snapshot.output()) ? CredentialCheck.BLOCKED : snapshot.output(),
        snapshot.engine(),
        snapshot.version(),
        snapshot.result(),
        Map.copyOf(files),
        snapshot.lastEventId(),
        snapshot.probes());
  }

  public String save(ObjectKeys.Session scope, Snapshot snapshot) throws IOException {
    if (!scope.sessionId().equals(snapshot.sessionId())) throw new IOException("Wrong session");
    validateFiles(snapshot.engine(), snapshot.files());
    snapshot = guarded(snapshot);
    var entries = new TreeMap<String, String>();
    for (var file : snapshot.files().entrySet()) {
      entries.put(
          file.getKey(), store(scope.history(), historyBytes(file.getKey(), file.getValue())));
    }
    return saveObject(scope.snapshots(), new Manifest(snapshot.withFiles(Map.of()), entries));
  }

  public record Upload(String key, Snapshot snapshot) {}

  // Publish a receipt only after the immutable object is verified. This is never a
  // restore pointer: only the database transaction can make a snapshot current.
  public Upload stage(ObjectKeys.Session scope, Snapshot snapshot) throws IOException {
    if (snapshot.result() == Engine.Result.RUNNING || snapshot.lastEventId() < 1)
      throw new IOException("Incomplete final snapshot");
    String key = save(scope, snapshot);
    storage.putOnce(
        scope.snapshots() + receipt(snapshot.runId()), key.getBytes(StandardCharsets.US_ASCII));
    return uploaded(snapshot.runId(), scope)
        .orElseThrow(() -> new IOException("Missing final receipt"));
  }

  public Optional<Upload> uploaded(String runId, ObjectKeys.Session scope) throws IOException {
    byte[] value = storage.get(scope.snapshots() + receipt(runId));
    if (value == null) return Optional.empty();
    String key = new String(value, StandardCharsets.US_ASCII);
    Snapshot snapshot = read(key, scope);
    if (!runId.equals(snapshot.runId())) throw new IOException("Wrong run in receipt");
    return Optional.of(new Upload(key, snapshot));
  }

  private String receipt(String runId) throws IOException {
    if (!runId.matches("r_[a-f0-9]{32}")) throw new IOException("Invalid run");
    return "final-" + runId;
  }

  public String fingerprint(Object value) {
    return digest(mapper.writeValueAsBytes(value));
  }

  public String saveObject(String prefix, Object value) throws IOException {
    return store(prefix, mapper.writeValueAsBytes(value));
  }

  String store(String prefix, byte[] bytes) throws IOException {
    String key = digest(bytes);
    putVerified(prefix + key, bytes);
    return key;
  }

  void putVerified(String path, byte[] bytes) throws IOException {
    var existing = storage.get(path);
    if (existing == null) {
      storage.putOnce(path, bytes);
      existing = required(path);
    }
    if (!MessageDigest.isEqual(existing, bytes)) throw new IOException("Object mismatch");
  }

  byte[] required(String path) throws IOException {
    var data = storage.get(path);
    if (data == null) throw new IOException("Missing object");
    return data;
  }

  byte[] optional(String path) throws IOException {
    return storage.get(path);
  }

  byte[] bytes(String prefix, String key) throws IOException {
    if (!key.matches("[0-9a-f]{64}")) throw new IOException("Invalid snapshot key");
    byte[] bytes = required(prefix + key);
    if (!key.equals(digest(bytes))) throw new IOException("Corrupt snapshot");
    return bytes;
  }

  public <T> T load(String prefix, String key, Class<T> type) throws IOException {
    return mapper.readValue(bytes(prefix, key), type);
  }

  public Snapshot read(String key, ObjectKeys.Session scope) throws IOException {
    String session = scope.sessionId();
    var json = mapper.readTree(bytes(scope.snapshots(), key));
    if (!json.has("entries")) throw new IOException("Missing snapshot manifest");
    var manifest = mapper.treeToValue(json, Manifest.class);
    var snapshot = manifest.metadata();
    if (!session.equals(snapshot.sessionId()) || manifest.entries().size() > 1000)
      throw new IOException("Invalid manifest");
    var files = new TreeMap<String, String>();
    for (var entry : manifest.entries().entrySet()) {
      String path = entry.getKey();
      if (!SandboxPath.snapshot(path)) throw new IOException("Invalid snapshot path");
      byte[] content = bytes(scope.history(), entry.getValue());
      files.put(
          path, compressed(path) ? Base64.getEncoder().encodeToString(content) : utf8(content));
    }
    snapshot = snapshot.withFiles(Map.copyOf(files));
    validateFiles(snapshot.engine(), snapshot.files());
    return guarded(snapshot);
  }

  static String digest(byte[] data) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}

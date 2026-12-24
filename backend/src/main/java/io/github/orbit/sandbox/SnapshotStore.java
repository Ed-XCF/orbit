package io.github.orbit.sandbox;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile("blackbox")
@RequiredArgsConstructor
public class SnapshotStore {
  @Component
  @Profile("blackbox")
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
      Engine.Result result) {}

  public String save(Snapshot snapshot) throws IOException {
    byte[] bytes = mapper.writeValueAsBytes(snapshot);
    String key = digest(bytes);
    Path root = storage.objectRoot;
    Files.createDirectories(root);
    Path temporary = Files.createTempFile(root, "upload-", ".tmp");
    try {
      Files.write(temporary, bytes, StandardOpenOption.SYNC);
      try {
        Files.createLink(root.resolve(key), temporary);
      } catch (FileAlreadyExistsException existing) {
        // Another worker may have published the same immutable version. Verify before committing.
      }
    } finally {
      Files.deleteIfExists(temporary);
    }
    read(key, snapshot.sessionId());
    return key;
  }

  public Snapshot read(String key, String session) throws IOException {
    if (!key.matches("[0-9a-f]{64}")) throw new IOException("Invalid snapshot key");
    byte[] bytes = Files.readAllBytes(storage.objectRoot.resolve(key));
    if (!key.equals(digest(bytes))) throw new IOException("Corrupt snapshot");
    Snapshot snapshot = mapper.readValue(bytes, Snapshot.class);
    if (!snapshot.sessionId().equals(session)) throw new IOException("Snapshot ownership mismatch");
    return snapshot;
  }

  private String digest(byte[] data) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}

package io.github.orbit.sandbox;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile("runtime")
@RequiredArgsConstructor
public class ResourceStore {
  private final ObjectStore storage;
  private final ObjectMapper mapper;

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
    if (!key.matches("[0-9a-f]{64}")) throw new IOException("Invalid object key");
    byte[] bytes = required(prefix + key);
    if (!key.equals(digest(bytes))) throw new IOException("Corrupt object");
    return bytes;
  }

  public <T> T load(String prefix, String key, Class<T> type) throws IOException {
    return mapper.readValue(bytes(prefix, key), type);
  }

  static String digest(byte[] data) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}

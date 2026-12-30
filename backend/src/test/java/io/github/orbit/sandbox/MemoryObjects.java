package io.github.orbit.sandbox;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class MemoryObjects implements ObjectStore {
  final Map<String, byte[]> data = new ConcurrentHashMap<>();
  public volatile boolean writable = true;

  public byte[] get(String key) {
    return data.get(key);
  }

  public void putOnce(String key, byte[] bytes) throws IOException {
    if (!writable) throw new IOException("Storage unavailable");
    data.putIfAbsent(key, bytes);
  }

  public List<String> keys(String prefix, String after, int limit) {
    return data.keySet().stream()
        .filter(key -> key.startsWith(prefix) && (after == null || key.compareTo(after) > 0))
        .sorted()
        .limit(limit)
        .toList();
  }
}

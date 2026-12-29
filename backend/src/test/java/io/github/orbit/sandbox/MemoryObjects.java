package io.github.orbit.sandbox;

import java.io.IOException;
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
}

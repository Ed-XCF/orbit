package io.github.orbit.sandbox;

import java.io.IOException;
import java.util.List;

public interface ObjectStore {
  // Only a missing key returns null. A missing bucket or failed request is an error.
  byte[] get(String key) throws IOException;

  void putOnce(String key, byte[] bytes) throws IOException;

  // Keys are sorted lexicographically. The marker is exclusive, null on the first request.
  List<String> keys(String prefix, String after, int limit) throws IOException;
}

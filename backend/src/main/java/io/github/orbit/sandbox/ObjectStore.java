package io.github.orbit.sandbox;

import java.io.IOException;

public interface ObjectStore {
  // Only a missing key returns null. A missing bucket or failed request is an error.
  byte[] get(String key) throws IOException;

  void putOnce(String key, byte[] bytes) throws IOException;
}

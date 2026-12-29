package io.github.orbit;

import java.text.Normalizer;

public final class SandboxPath {
  private SandboxPath() {}

  public static boolean snapshot(String path) {
    return valid(path) && path.startsWith("history/");
  }

  public static boolean valid(String path) {
    if (path == null || path.length() > 512 || !Normalizer.isNormalized(path, Normalizer.Form.NFC))
      return false;
    var parts = path.split("/", -1);
    if (parts.length < 2
        || parts.length > 32
        || !(parts[0].equals("worktree") || parts[0].equals("history"))) return false;
    for (String part : parts) if (!validSegment(part)) return false;
    return true;
  }

  public static boolean validSegment(String part) {
    return !part.isBlank()
        && part.equals(part.strip())
        && !part.equals(".")
        && !part.equals("..")
        && part.matches("[\\p{L}\\p{M}\\p{N} ._-]{1,128}");
  }
}

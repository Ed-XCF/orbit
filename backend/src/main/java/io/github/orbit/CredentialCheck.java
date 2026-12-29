package io.github.orbit;

import java.util.regex.Pattern;

public final class CredentialCheck {
  private CredentialCheck() {}

  public static final String BLOCKED = "[orbit:credential-blocked]";
  private static final Pattern SECRET =
      Pattern.compile(
          "(?i)(?:password|api[_-]?key|token|client[_-]?secret)[\\x22']?\\s*[:=]|\\bsk-[a-z0-9_-]{16,}|bearer\\s+|-----BEGIN"
              + " .*PRIVATE KEY");
  // Source files may assign an exchanged token to a variable. Reject embedded literals.
  private static final Pattern EMBEDDED_CREDENTIAL =
      Pattern.compile(
          "(?i)-----BEGIN [A-Z0-9 ]{0,48}PRIVATE KEY-----"
              + "|\\bbearer[ \\t]+[a-z0-9._~+/=-]{8,}"
              + "|(?m)^[ \\t]*(?:export[ \\t]+)?(?:password|api[_-]?key|token|client[_-]?secret)"
              + "[ \\t]*=[ \\t]*[a-z0-9._~+/=-]{8,}[ \\t]*$"
              + "|(?:password|api[_-]?key|token|client[_-]?secret)"
              + "[\\x22']?\\s*[:=]\\s*[\\x22'][^\\x22'\\r\\n]+[\\x22']");

  public static boolean embedsCredential(String text) {
    return EMBEDDED_CREDENTIAL.matcher(text).find();
  }

  public static boolean reject(String text) {
    return text.contains(BLOCKED) || SECRET.matcher(text).find() || embedsCredential(text);
  }
}

package io.github.orbit.guardrail;

import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class Guardrails {
  private static final Pattern SECRET =
      Pattern.compile(
          "(?i)(?:password|api[_-]?key|token)\\s*[:=]|bearer\\s+|-----BEGIN .*PRIVATE KEY");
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

  private static final Pattern ACCOUNT = Pattern.compile("(?<!\\d)(?:\\d[ -]?){8,}(\\d{4})(?!\\d)");

  public boolean reject(String input) {
    return SECRET.matcher(input).find() || embedsCredential(input);
  }

  public String display(String text, boolean blocked) {
    if (blocked || reject(text)) return "内容已拦截";
    return ACCOUNT.matcher(text).replaceAll("**** $1");
  }
}

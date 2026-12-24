package io.github.orbit.guardrail;

import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class Guardrails {
  private static final Pattern SECRET =
      Pattern.compile(
          "(?i)(?:password|api[_-]?key|token)\\s*[:=]|bearer\\s+|-----BEGIN .*PRIVATE KEY");
  private static final Pattern ACCOUNT = Pattern.compile("(?<!\\d)(?:\\d[ -]?){8,}(\\d{4})(?!\\d)");

  public boolean reject(String input) {
    return SECRET.matcher(input).find();
  }

  public String display(String text, boolean blocked) {
    if (blocked || reject(text)) return "内容已拦截";
    return ACCOUNT.matcher(text).replaceAll("**** $1");
  }
}

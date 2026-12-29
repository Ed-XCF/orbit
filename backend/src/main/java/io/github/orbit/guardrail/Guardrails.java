package io.github.orbit.guardrail;

import io.github.orbit.CredentialCheck;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class Guardrails {
  public static boolean embedsCredential(String text) {
    return CredentialCheck.embedsCredential(text);
  }

  private static final Pattern ACCOUNT = Pattern.compile("(?<!\\d)(?:\\d[ -]?){8,}(\\d{4})(?!\\d)");

  public boolean reject(String input) {
    return CredentialCheck.reject(input);
  }

  public String display(String text, boolean blocked) {
    if (blocked || reject(text)) return "内容已拦截";
    return ACCOUNT.matcher(text).replaceAll("**** $1");
  }
}

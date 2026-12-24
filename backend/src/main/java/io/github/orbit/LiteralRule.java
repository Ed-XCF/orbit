package io.github.orbit;

public final class LiteralRule {
  private LiteralRule() {}

  public static boolean matches(String rule, String text) {
    return rule != null && !rule.isBlank() && text.contains(rule);
  }
}

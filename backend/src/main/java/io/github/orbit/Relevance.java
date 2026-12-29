package io.github.orbit;

import java.math.BigDecimal;

/** Thresholds are inclusive lower bounds. Null policy means no relevance check. */
public record Relevance(String scope, BigDecimal clarifyMin, BigDecimal allowMin) {
  public Relevance {
    if (scope == null
        || scope.isBlank()
        || scope.length() > 2048
        || CredentialCheck.reject(scope)
        || clarifyMin == null
        || allowMin == null
        || clarifyMin.stripTrailingZeros().scale() > 2
        || allowMin.stripTrailingZeros().scale() > 2
        || clarifyMin.signum() <= 0
        || clarifyMin.compareTo(allowMin) >= 0
        || allowMin.compareTo(BigDecimal.ONE) > 0)
      throw new IllegalArgumentException("Invalid relevance policy");
    scope = scope.strip();
  }

  public enum Decision {
    DENY("这个问题超出了当前服务范围，请咨询与本主题相关的问题。"),
    CLARIFY("请补充一下您想办理的业务或要查询的内容。"),
    ALLOW(""),
    UNAVAILABLE("暂时无法判断服务范围，请稍后重试。");
    public final String reply;

    Decision(String reply) {
      this.reply = reply;
    }
  }

  public Decision decide(BigDecimal score) {
    if (score.signum() < 0 || score.compareTo(BigDecimal.ONE) > 0) return Decision.UNAVAILABLE;
    if (score.compareTo(allowMin) >= 0) return Decision.ALLOW;
    return score.compareTo(clarifyMin) >= 0 ? Decision.CLARIFY : Decision.DENY;
  }
}

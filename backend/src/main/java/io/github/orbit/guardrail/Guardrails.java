package io.github.orbit.guardrail;

import static io.github.orbit.LiteralRule.matches;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import java.util.Arrays;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class Guardrails {
  private final RuleRepository repository;

  public record Rules(
      long version,
      String denyInput,
      String denyOutput,
      String audiences,
      int maxActive,
      int maxPerUser,
      int maxPerTopic,
      long maxBytes,
      Long observeVersion,
      String observeInput,
      String observeOutput) {
    public boolean allows(String audience) {
      return audience != null && Arrays.asList(audiences.split(",")).contains(audience);
    }

    public boolean deniesInput(String text) {
      return matches(denyInput, text);
    }

    public boolean deniesOutput(String text) {
      return matches(denyOutput, text);
    }

    public boolean observesInput(String text) {
      return matches(observeInput, text);
    }

    public boolean observesOutput(String text) {
      return matches(observeOutput, text);
    }
  }

  public long storageLimit(long version, Rules current) {
    return version == current.version()
        ? current.maxBytes()
        : repository.preview(version).orElseThrow().maxBytes();
  }

  public Rules current(boolean lock) {
    return (lock ? repository.lock() : repository.current())
        .orElseThrow(() -> new ServiceException(HttpStatus.SERVICE_UNAVAILABLE));
  }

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

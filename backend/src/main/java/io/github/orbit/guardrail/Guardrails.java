package io.github.orbit.guardrail;

import static io.github.orbit.LiteralRule.matches;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class Guardrails {
  private final RuleRepository repository;

  // Old rows encode an empty allow-list as the reserved literal "disabled".
  static List<String> targets(String values) {
    return Arrays.stream(values.split(","))
        .filter(v -> !v.isEmpty() && !v.equals("disabled"))
        .toList();
  }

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
      String observeOutput,
      String executionJson,
      String observeExecutionJson,
      Long observeMaxBytes,
      String observeAudiences) {
    public boolean candidateAllows(String target) {
      return observeAudiences != null && targets(observeAudiences).contains(target);
    }

    public boolean allows(String audience) {
      return audience != null && targets(audiences).contains(audience);
    }

    public String allowedTargets(String requested) {
      var allowed = targets(audiences);
      return String.join(",", targets(requested).stream().filter(allowed::contains).toList());
    }

    public boolean allowsAll(String targets) {
      return targets != null
          && (targets.isEmpty() || Arrays.stream(targets.split(",")).allMatch(this::allows));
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

  public Rules admitted(long version, Rules current) {
    return version == current.version() ? current : repository.preview(version).orElseThrow();
  }

  public Rules current(boolean lock) {
    return (lock ? repository.lock() : repository.current())
        .orElseThrow(() -> new ServiceException(HttpStatus.SERVICE_UNAVAILABLE));
  }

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

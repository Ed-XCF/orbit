package io.github.orbit;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Locale;
import java.util.function.BiPredicate;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Effective limits for one sandbox. Business tools have their own grants. */
public record ExecutionPolicy(
    @NotNull @Size(max = 64)
        List<@NotNull @Size(max = 253) @Pattern(regexp = HOST) String> networkHosts,
    @NotNull FileAccess fileAccess,
    @Positive @Max(64) int cpuCores,
    @Min(64) @Max(262144) int memoryMib,
    @Positive @Max(4096) int maxProcesses,
    @Positive @Max(999) int maxFiles,
    @NotNull Action violationAction) {
  private static final String HOST =
      "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?";
  public static final ExecutionPolicy DEFAULTS =
      new ExecutionPolicy(List.of(), FileAccess.READ_WRITE, 2, 2048, 128, 999, Action.DENY);

  public enum FileAccess {
    NONE,
    READ_ONLY,
    READ_WRITE
  }

  public enum Action {
    DENY,
    STOP
  }

  public enum Operation {
    CONNECT,
    MCP,
    READ,
    WRITE,
    CPU,
    MEMORY,
    PROCESSES,
    FILES,
    STORAGE
  }

  public record Probe(
      @NotNull Operation operation,
      @Size(max = 512) String target,
      @PositiveOrZero long amount,
      @Size(max = 128) String tool) {
    public void selfCheck() {
      boolean named =
          switch (operation) {
            case READ, WRITE, CONNECT, MCP -> true;
            default -> false;
          };
      if (named ? target == null || target.isBlank() : amount <= 0)
        throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
    }
  }

  public ExecutionPolicy {
    if (networkHosts != null) networkHosts = networkHosts.stream().distinct().toList();
  }

  public ExecutionPolicy restrict(ExecutionPolicy topic) {
    if (topic == null) return this;
    return new ExecutionPolicy(
        networkHosts.stream().filter(topic.networkHosts::contains).toList(),
        fileAccess.compareTo(topic.fileAccess) < 0 ? fileAccess : topic.fileAccess,
        Math.min(cpuCores, topic.cpuCores),
        Math.min(memoryMib, topic.memoryMib),
        Math.min(maxProcesses, topic.maxProcesses),
        Math.min(maxFiles, topic.maxFiles),
        violationAction == Action.STOP ? Action.STOP : topic.violationAction);
  }

  public boolean allows(Probe probe, long maxBytes, BiPredicate<String, String> permitsTool) {
    String path = probe.target();
    return switch (probe.operation()) {
      case MCP -> permitsTool.test(probe.target(), probe.tool());
      case CONNECT -> path != null && networkHosts.contains(path.toLowerCase(Locale.ROOT));
      case READ, WRITE ->
          SandboxPath.valid(path)
              && path.startsWith("worktree/")
              && (probe.operation() == Operation.READ
                  ? fileAccess != FileAccess.NONE
                  : fileAccess == FileAccess.READ_WRITE);
      case CPU -> probe.amount() <= cpuCores;
      case MEMORY -> probe.amount() <= memoryMib;
      case PROCESSES -> probe.amount() <= maxProcesses;
      case FILES -> probe.amount() <= maxFiles;
      case STORAGE -> probe.amount() <= maxBytes;
    };
  }

  @Component
  @RequiredArgsConstructor
  public static class Codec {
    private final ObjectMapper mapper;
    private final Validator validator;

    public String write(ExecutionPolicy policy) {
      return policy == null ? null : mapper.writeValueAsString(policy);
    }

    public ExecutionPolicy read(String value) {
      if (value == null) return null;
      var policy = mapper.readValue(value, ExecutionPolicy.class);
      if (policy == null || !validator.validate(policy).isEmpty())
        throw new ServiceException(HttpStatus.SERVICE_UNAVAILABLE);
      return policy;
    }

    public ExecutionPolicy effective(String global, String topic) {
      return (global == null ? DEFAULTS : read(global)).restrict(read(topic));
    }
  }
}

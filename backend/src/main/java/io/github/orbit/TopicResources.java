package io.github.orbit;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/** Immutable, read-only resources shared by the console and the provisioning port. */
public record TopicResources(
    @NotNull @Size(max = 64) List<@NotNull @Valid Skill> skills,
    @NotNull @Size(max = 32) List<@NotNull @Valid Server> servers,
    @NotNull @Size(max = 32) List<@NotNull @Valid Helper> helpers,
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        @Size(max = 256)
        Map<@NotBlank @Size(max = 480) String, @NotNull String> templates,
    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @Valid
        Git git) {
  public record Git(
      @NotBlank @Size(max = 512) String url, @NotBlank @Size(max = 255) String branch) {}

  public TopicResources {
    templates =
        templates == null
            ? Map.of()
            : java.util.Collections.unmodifiableMap(new java.util.TreeMap<>(templates));
  }

  public TopicResources(List<Skill> skills, List<Server> servers, List<Helper> helpers) {
    this(skills, servers, helpers, Map.of(), null);
  }

  private static final String ID = "[a-z0-9_-]{1,128}";

  public record Skill(
      @NotNull @Pattern(regexp = ID) String id,
      @NotBlank @Size(max = 96) String name,
      @NotEmpty @Size(max = 256)
          Map<@NotBlank @Size(max = 512) String, @NotNull @Size(max = 1048576) String> files) {}

  public record Server(
      @NotNull @Pattern(regexp = ID) String audience,
      @NotBlank @Size(max = 96) String name,
      @NotBlank @Size(max = 512) String endpoint,
      @NotEmpty @Size(max = 128)
          List<@NotNull @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") String> tools,
      @NotNull @Pattern(regexp = ID) String helper) {}

  public record Helper(
      @NotNull @Pattern(regexp = ID) String id,
      @NotBlank @Size(max = 96) String name,
      @NotBlank @Size(max = 128) String filename,
      @NotBlank @Size(max = 1048576) String content) {}
}

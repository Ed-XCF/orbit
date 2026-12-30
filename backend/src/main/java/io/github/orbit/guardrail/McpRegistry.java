package io.github.orbit.guardrail;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.TopicResources;
import io.github.orbit.audit.AuditLog;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Profile("runtime")
@RequiredArgsConstructor
public class McpRegistry {
  private final RegistryRepository registry;
  private final ObjectMapper json;
  private final AuditLog audit;

  record Catalog(@PositiveOrZero long revision, @Valid @NotNull TopicResources resources) {}

  Catalog read() {
    var row = registry.registry();
    return new Catalog(row.revision(), json.readValue(row.catalog(), TopicResources.class));
  }

  @Transactional(rollbackFor = Exception.class)
  public void save(Catalog change) {
    var resources = change.resources();
    require(
        resources.skills().isEmpty() && resources.templates().isEmpty() && resources.git() == null);
    ResourceValidation.check(resources);
    require(
        resources.helpers().stream()
            .allMatch(h -> resources.servers().stream().anyMatch(s -> s.helper().equals(h.id()))));
    var existing = read();
    if (registry.register(change.revision(), json.writeValueAsString(resources)) != 1)
      throw new ServiceException(HttpStatus.CONFLICT);
    var detail = Map.<String, Object>of("revision", change.revision() + 1);
    audit.configuration(null, null, "MCP_UPDATE", detail);
    if (!resources.helpers().equals(existing.resources().helpers()))
      audit.configuration(null, null, "EXCHANGE_UPDATE", detail);
  }

  public TopicResources bind(TopicResources.Skill skill, String audience, List<String> tools) {
    var catalog = read().resources();
    var entry =
        catalog.servers().stream()
            .filter(s -> s.audience().equals(audience))
            .findFirst()
            .orElseThrow(() -> new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT));
    var selected =
        new TopicResources.Server(audience, entry.name(), entry.endpoint(), tools, entry.helper());
    var helpers = catalog.helpers().stream().filter(h -> h.id().equals(entry.helper())).toList();
    var resources = new TopicResources(List.of(skill), List.of(selected), helpers);
    ResourceValidation.check(resources);
    return resources;
  }

  // Each published version pins the exact registered binding and a subset of its tools.
  public void check(TopicResources selected) {
    if (selected.servers().isEmpty() && selected.helpers().isEmpty()) return;
    registry.lockRegistry();
    var catalog = read().resources();
    var used = new HashSet<String>();
    for (var s : selected.servers()) {
      require(
          catalog.servers().stream()
              .anyMatch(
                  r ->
                      r.audience().equals(s.audience())
                          && r.endpoint().equals(s.endpoint())
                          && r.helper().equals(s.helper())
                          && r.tools().containsAll(s.tools())));
      used.add(s.helper());
    }
    require(
        used.size() == selected.helpers().size()
            && catalog.helpers().containsAll(selected.helpers()));
  }

  private static void require(boolean ok) {
    if (!ok) throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
  }
}

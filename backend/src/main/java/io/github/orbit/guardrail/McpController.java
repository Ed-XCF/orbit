package io.github.orbit.guardrail;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("runtime")
@RequestMapping("/admin/mcp")
@RequiredArgsConstructor
class McpController {
  private final McpRegistry registry;
  private final McpDiscovery discovery;

  @PostMapping("/tools")
  java.util.List<String> tools(@Valid @RequestBody McpDiscovery.Target target) {
    return discovery.tools(target);
  }

  @GetMapping
  McpRegistry.Catalog read() {
    return registry.read();
  }

  @PostMapping
  void save(@Valid @RequestBody McpRegistry.Catalog catalog) {
    registry.save(catalog);
  }
}

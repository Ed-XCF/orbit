package io.github.orbit.guardrail;

import io.github.orbit.ServiceCredentials;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("local")
@RequestMapping("/admin/mcp")
@RequiredArgsConstructor
class McpController {
  private final ServiceCredentials access;
  private final McpRegistry registry;
  private final McpDiscovery discovery;

  @PostMapping("/tools")
  java.util.List<String> tools(@Valid @RequestBody McpDiscovery.Target target) {
    return discovery.tools(target);
  }

  @ModelAttribute
  void admin(HttpServletRequest request) {
    access.authenticate(request, ServiceCredentials.Caller.ADMIN);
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

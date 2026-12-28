package io.github.orbit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModuleStructureTests {
  @Test
  void moduleBoundariesAreClean() {
    var modules = ApplicationModules.of(OrbitApplication.class);
    assertThat(modules.stream().map(module -> module.getIdentifier().toString()))
        .containsExactlyInAnyOrder("topic", "session", "sandbox", "guardrail", "audit");
    modules.verify();
  }
}

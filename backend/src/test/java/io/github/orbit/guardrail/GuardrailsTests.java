package io.github.orbit.guardrail;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class GuardrailsTests {
  @Test
  void rejectsCredentialLiteralsWithoutBlockingDynamicExchange() {
    assertThat(Guardrails.embedsCredential("API_KEY=fixture-secret-123")).isTrue();
    assertThat(Guardrails.embedsCredential("token = \"fixture-123\"")).isTrue();
    assertThat(Guardrails.embedsCredential("token = identity.exchange(claim)")).isFalse();
    assertThat(Guardrails.embedsCredential("API_KEY=${INJECTED_KEY}")).isFalse();
  }
}

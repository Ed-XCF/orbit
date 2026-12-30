// Keep CredentialCheck.reject and LiteralRule.matches semantics on both sides of the bridge.
const credential =
  /(?:password|api[_-]?key|token|client[_-]?secret)["']?\s*[:=]|\bsk-[a-z0-9_-]{16,}|bearer\s+|-----BEGIN .*PRIVATE KEY/i

export function allowedInput(text: string, denied: string | null): boolean {
  return (
    !text.includes("[orbit:credential-blocked]") &&
    !credential.test(text) &&
    (!denied?.trim() || !text.includes(denied))
  )
}

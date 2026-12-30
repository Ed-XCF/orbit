import type { Policy } from "../../shared/types.ts"
import { allowedInput } from "./input.ts"

type OutputPolicy = Pick<Policy, "block_output" | "deny_output" | "output_mode">

export function outputPolicy(policy: OutputPolicy) {
  const mode = policy.block_output ? "block" : policy.output_mode
  const buffered = mode !== "off" && mode !== "audit"
  return {
    buffered,
    review(text: string) {
      if (mode === "block") return "BLOCK"
      if (mode === "off") return "SKIP"
      if (allowedInput(text, policy.deny_output)) return "ALLOW"
      return buffered ? "BLOCK" : "AUDIT"
    },
  }
}

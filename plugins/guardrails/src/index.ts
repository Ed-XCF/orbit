import type { Context } from "@deepseek-ai/cordis"
import { runtime } from "../../shared/context.ts"
import { install } from "./hooks.ts"
import { registerPrompt } from "./prompt.ts"

export default () => ({
  name: "orbit-guardrails",
  inject: ["tools", "systemPrompt"],
  async apply(ctx: Context) {
    const rt = await runtime()
    await registerPrompt(ctx, rt)
    install(ctx, rt)
  },
})

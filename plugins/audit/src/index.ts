import type { Context } from "@deepseek-ai/cordis"
import type {} from "@deepseek-ai/dsh-tools"
import { runtime, type createRuntime } from "../../shared/context.ts"
import { tasks } from "./task.ts"

export function registerAudit(rt: ReturnType<typeof createRuntime>) {
  rt.installAudit(tasks(rt))
}

export default () => ({
  name: "orbit-audit",
  inject: ["tools"],
  async apply(ctx: Context) {
    const rt = await runtime()
    ctx.on("tools/result", (exec, result) => {
      void rt.audit("TOOL_RESULT", { tool: exec.name, status: result.isError ? "FAILED" : "SUCCESS" })
    })
    registerAudit(rt)
  },
})

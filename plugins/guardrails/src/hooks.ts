import type { Context } from "@deepseek-ai/cordis"
import type {} from "@deepseek-ai/dsh-agent"
import type { ToolExecution } from "@deepseek-ai/dsh-tools"
import type { Runtime, Task } from "../../shared/types.ts"
import { executionPolicy } from "./execution.ts"
import { allowedInput } from "./input.ts"
import { outputPolicy } from "./output.ts"
import { relevancePolicy, relevanceWindow } from "./relevance.ts"

const blocked = "内容已拦截"

export function install(ctx: Context, rt: Runtime) {
  const policy = rt.config.policy
  const permits = executionPolicy(
    policy.execution_json,
    process.env.ALWITH_DSH_WORKSPACE_ROOT ?? "/workspace",
  )
  const output = outputPolicy(policy)
  const relevance = relevancePolicy(policy.relevance_json)
  const audit = (event: string, data: Record<string, unknown>) => rt.audit(event, data).catch(() => {})
  let admitted: Task | undefined
  const current = () => {
    const task = rt.current()
    return task && task.taskId === admitted?.taskId && task.input === admitted.input ? task : undefined
  }

  // ACP checks the prompt before title generation. The loop may propose several
  // steps; only re-use that decision for the identical task and input.
  ctx.on("agent/pre-step", async ({ messages }, next) => {
    const task = current()
    if (
      task &&
      messages.every(
        (message) =>
          message.source.kind !== "user" ||
          (message.content.length === 1 &&
            message.content[0].type === "text" &&
            message.content[0].text === task.input),
      )
    ) {
      return next()
    }
    await audit("INPUT_CHECK", { decision: "DENY", reason: "UNADMITTED_STEP" })
    return { kind: "reject" }
  })

  function denial(exec: ToolExecution) {
    try {
      if (current() && permits(exec.name, exec.arguments)) return
    } catch {
      // Path resolution and mandatory check failures must deny dispatch.
    }
    return "工具调用已被执行护栏拒绝"
  }
  ctx.tools.guard(denial)
  ctx.on("tools/pre-execute", async (exec, next) => {
    const reason = denial(exec)
    await audit("EXECUTION_CHECK", { tool: exec.name, decision: reason ? "DENY" : "ALLOW" })
    return reason ? { kind: "deny", reason } : next()
  })
  ctx.on(
    "tools/post-execute",
    async (exec, result, next) => {
      const decision = await next()
      if (decision.kind === "block") return decision
      const content = decision.content ?? result.content
      const text = content.map((block) => (block.type === "text" ? block.text : "")).join("")
      const verdict = output.review(text + "\n" + JSON.stringify([result, decision]))
      await audit("TOOL_RESULT_CHECK", { tool: exec.name, decision: verdict })
      return verdict === "BLOCK"
        ? { kind: "block", feedback: [{ type: "text", text: blocked }] }
        : decision
    },
    { prepend: true },
  )

  rt.installGuard({
    buffered: output.buffered,
    async input(text) {
      admitted = undefined
      const task = rt.current()
      const allowed = task?.input === text && allowedInput(text, policy.deny_input)
      await audit("INPUT_CHECK", { decision: allowed ? "ALLOW" : "DENY" })
      if (!task || !allowed) return "BLOCKED"
      const history =
        policy.relevance_json === null
          ? []
          : (await rt.recent(relevanceWindow)).filter(
              ({ user, assistant }) =>
                allowedInput(user, policy.deny_input) &&
                !policy.block_output &&
                allowedInput(assistant, policy.deny_output),
            )
      const result = await relevance(text, history)
      await audit("RELEVANCE_CHECK", result)
      if (result.decision !== "ALLOW") return result.decision
      admitted = { taskId: task.taskId, input: text }
      return "ALLOW"
    },
    async output(text) {
      const decision = output.review(text)
      if (decision !== "SKIP") await audit("OUTPUT_CHECK", { decision })
      return decision !== "BLOCK"
    },
  })
}

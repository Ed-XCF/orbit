import { expect, test } from "bun:test"
import { Context } from "@deepseek-ai/cordis"
import SystemPrompt from "@deepseek-ai/dsh-system-prompt"
import Tools, { type ToolExecution } from "@deepseek-ai/dsh-tools"
import type { Guard, Runtime } from "../../shared/types.ts"
import { install } from "../src/hooks.ts"

async function session(output_mode?: "off" | "audit" | "enforce", block_output = false) {
  const ctx = new Context()
  await ctx.plugin(SystemPrompt)
  await ctx.plugin(Tools)
  let guard!: Guard
  const events: unknown[] = []
  const task = { taskId: "1", input: "order #11" }
  const rt = {
    config: {
      policy: {
        deny_input: "denied",
        deny_output: "internal",
        output_mode,
        block_output,
        execution_json: null,
        relevance_json: null,
      },
    },
    current: () => task,
    installGuard(value: Guard) {
      guard = value
    },
    async audit(event: string, data: unknown) {
      events.push([event, data])
      throw new Error("storage failure")
    },
  } as unknown as Runtime
  install(ctx, rt)
  const step = (text?: string) => {
    const messages = text ? [{ source: { kind: "user" }, content: [{ type: "text", text }] }] : []
    return ctx.waterfall("agent/pre-step", { messages } as never, async () => ({
      kind: "enter" as const,
      messages: [],
    }))
  }
  return { ctx, guard, events, task, step }
}

test("pre-step binds every step to an admitted prompt, including when audit fails", async () => {
  const { guard, step, task, events } = await session()
  expect((await step(task.input)).kind).toBe("reject")
  expect(await guard.input(task.input)).toBe("ALLOW")
  expect((await step(task.input)).kind).toBe("enter")
  expect((await step()).kind).toBe("enter")
  expect((await step("different")).kind).toBe("reject")
  task.taskId = "2"
  expect((await step()).kind).toBe("reject")
  task.input = "denied"
  expect(await guard.input(task.input)).toBe("BLOCKED")
  expect((await step(task.input)).kind).toBe("reject")
  expect(guard.buffered).toBe(true)
  expect(await guard.output("internal")).toBe(false)
  expect(events.length).toBeGreaterThan(0)
  expect(JSON.stringify(events)).not.toContain("order #11")
})

test("tool guards survive a short-circuited waterfall; post-execute suppresses sensitive results", async () => {
  const { ctx, guard, task } = await session()
  const mcp = { name: "orbit_mcp", arguments: { audience: "orders", tool: "status" } } as ToolExecution
  const bash = { name: "bash", arguments: { command: "echo" } } as ToolExecution
  expect(ctx.tools.checkGuards(mcp)).toBeDefined()
  await guard.input(task.input)
  expect(ctx.tools.checkGuards(mcp)).toBeUndefined()
  const pre = () => ctx.waterfall("tools/pre-execute", bash, async () => ({ kind: "allow" as const }))
  expect((await pre()).kind).toBe("deny")
  ctx.on("tools/pre-execute", async () => ({ kind: "allow" as const }), { prepend: true })
  expect((await pre()).kind).toBe("allow")
  expect(ctx.tools.checkGuards(bash)).toBeDefined()
  const post = (text: string) =>
    ctx.waterfall(
      "tools/post-execute",
      mcp,
      {
        isError: false,
        value: text,
        content: [{ type: "text", text }],
      },
      async () => ({ kind: "accept" as const }),
    )
  expect((await post("internal")).kind).toBe("block")
  expect((await post("ok")).kind).toBe("accept")
})

test("stream eligibility agrees with the guard decision for every output mode", async () => {
  for (const mode of ["off", "audit", "enforce", undefined] as const) {
    const { guard } = await session(mode)
    expect(guard.buffered).toBe(mode === "enforce" || mode === undefined)
    expect(await guard.output("internal")).toBe(!guard.buffered)
    const { guard: forced } = await session(mode, true)
    expect(forced.buffered).toBe(true)
    expect(await forced.output("public")).toBe(false)
  }
})

test("skill documents require admission and retain execution and result audits", async () => {
  const { guard, ctx, task, events } = await session()
  const exec = {
    name: "orbit_skill_read",
    arguments: { skill_id: "orders", path: "references/help.md" },
  } as ToolExecution
  expect(ctx.tools.checkGuards(exec)).toBeDefined()
  await guard.input(task.input)
  expect(ctx.tools.checkGuards(exec)).toBeUndefined()
  const pre = await ctx.waterfall("tools/pre-execute", exec, async () => ({ kind: "allow" as const }))
  expect(pre.kind).toBe("allow")
  const post = await ctx.waterfall(
    "tools/post-execute",
    exec,
    { isError: false, value: "internal", content: [{ type: "text", text: "internal" }] },
    async () => ({ kind: "accept" as const }),
  )
  expect(post.kind).toBe("block")
  expect(events).toContainEqual(["EXECUTION_CHECK", { tool: exec.name, decision: "ALLOW" }])
  expect(events).toContainEqual(["TOOL_RESULT_CHECK", { tool: exec.name, decision: "BLOCK" }])
})

import { expect, test } from "bun:test"
import { Context } from "@deepseek-ai/cordis"
import SystemPrompt, { renderPrompt } from "@deepseek-ai/dsh-system-prompt"
import Tools, { type ToolRunContext } from "@deepseek-ai/dsh-tools"
import type { Resources } from "../../shared/types.ts"
import { registerPrompt } from "../src/prompt.ts"

async function render(id: string | null, published?: string, expected = published) {
  const ctx = new Context()
  await ctx.plugin(SystemPrompt)
  await ctx.plugin(Tools)
  ctx.tools.setExecutor({
    describe: () => ({ schemas: ctx.tools.schemas() }),
    async execute() {
      throw Error("Unexpected batch")
    },
  })
  await registerPrompt(ctx, {
    config: {
      policy: { resources_id: id, skills: "billing" },
      manifest: expected
        ? { skills_sha256: new Bun.CryptoHasher("sha256").update(expected).digest("hex") }
        : undefined,
      memory: "以中文回答",
      resources_prefix: "v7/",
    },
    store: {
      async get(key: string) {
        expect(key).toBe("v7/skills/" + id)
        return published
      },
    },
  } as unknown as Resources)
  return {
    text: renderPrompt(await ctx.systemPrompt.assemble()),
    tool: ctx.tools.get("orbit_skill_read"),
  }
}

test("skills use immutable SKILL.md content, not catalog labels or scripts", async () => {
  const skills = [
    { id: "b", name: "billing", files: { "SKILL.md": "Use {{order}}", "run.ts": "private" } },
  ]
  const { text } = await render("a".repeat(64), JSON.stringify(skills))
  expect(text).toContain("Use {{order}}")
  expect(text).toContain("以中文回答")
  expect(text).not.toContain("private")
  expect((await render(null)).text).toContain("billing")
})

test("missing or malformed published skill cannot become ready", async () => {
  for (const value of [undefined, "{}", '[{"files":{}}]']) {
    await expect(render("a".repeat(64), value)).rejects.toThrow()
  }
})

test("a valid but substituted skill cannot be loaded", async () => {
  await expect(render("a".repeat(64), '[{"files":{"SKILL.md":"substituted"}}]', "[]")).rejects.toThrow()
})

test("only exact published skill paths are readable as inert text", async () => {
  const raw = JSON.stringify([
    {
      id: "b",
      files: { "SKILL.md": "billing", "references/帮助.md": "help text", "script.ts": "throw Error()" },
    },
    { id: "c", files: { "SKILL.md": "other" } },
  ])
  const { text, tool } = await render("a".repeat(64), raw)
  expect(text).toContain("skill_id=b")
  expect(text).toContain("references/帮助.md")
  expect(text).not.toContain("help text")
  expect(tool).toBeDefined()
  const read = (args: unknown) => tool!.execute(args, {} as ToolRunContext)
  const query = { skill_id: "b", path: "references/帮助.md" }
  expect(await read(query)).toBe("help text")
  expect(await read({ ...query, path: "script.ts" })).toBe("throw Error()")
  for (const patch of [
    { skill_id: "c" },
    { path: "../other" },
    { path: "./references/帮助.md" },
    { path: "constructor" },
    { command: "execute" },
    { content: "write" },
  ]) {
    await expect(read({ ...query, ...patch })).rejects.toThrow()
  }
})

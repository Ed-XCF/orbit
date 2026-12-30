import { expect, test } from "bun:test"
import { Context } from "@deepseek-ai/cordis"
import SystemPrompt from "@deepseek-ai/dsh-system-prompt"
import Tools, { type ToolRunContext } from "@deepseek-ai/dsh-tools"
import type { Runtime } from "../../shared/types.ts"
import { createMcpTool } from "../src/tool.ts"

const digest = (data: string) => new Bun.CryptoHasher("sha256").update(data).digest("hex")
const helper = { id: "enterprise", filename: "exchange.py", content: "测试\n" }
const binding = {
  userId: "wang",
  topicId: "finance",
  sessionId: "chat",
  sandboxId: "box",
  generation: 7,
}
const claim = {
  user_id: "wang",
  topic_id: "finance",
  session_id: "chat",
  sandbox_id: "box",
  generation: 7,
  task_id: "question",
  audience: "billing",
}
const args = { audience: "billing", tool: "lookup", arguments: { order: "1234" } }
const exec = { signal: new AbortController().signal } as ToolRunContext
const token = "issued-for-current-task"

function fixture() {
  const requests: {
    path: string
    headers: Headers
    body: { method?: string; params?: unknown; task_id?: string }
  }[] = []
  const audit: unknown[] = []
  const state = {
    taskId: "question",
    allowed: true,
    issue: true,
    ambiguous: false,
    answer: "paid",
    switchTask: false,
    stream: false,
  }
  const server = Bun.serve({
    hostname: "127.0.0.1",
    port: 0,
    async fetch(req) {
      const path = new URL(req.url).pathname
      const body = (await req.json()) as { method?: string; id?: number }
      requests.push({ path, headers: req.headers, body })
      if (path === "/internal/verify") return Response.json({ allowed: state.allowed })
      if (path === "/exchange" && state.switchTask) state.taskId = "next"
      if (path === "/exchange" && state.ambiguous)
        return Response.json({ error: "denied", access_token: token })
      if (path === "/exchange")
        return Response.json(state.issue ? { access_token: token } : { error: token })
      if (body.method === "notifications/initialized") return new Response(null, { status: 202 })
      const result =
        body.method === "initialize"
          ? { protocolVersion: "2025-06-18" }
          : { content: [{ type: "text", text: state.answer }] }
      const reply = { jsonrpc: "2.0", id: body.id, result }
      if (state.stream)
        return new Response(": waiting\r\n\r\ndata: " + JSON.stringify(reply) + "\r\n\r\n", {
          headers: { "Content-Type": "text/event-stream; charset=utf-8" },
        })
      return Response.json(reply, { headers: { "Mcp-Session-Id": "m1" } })
    },
  })
  const origin = server.url.origin
  const endpoint = origin + "/mcp"
  const service = { audience: "billing", endpoint, helper: helper.id, tools: ["lookup"] }
  const fingerprint = digest(
    JSON.stringify({ endpoint, helper: helper.id, filename: helper.filename, content: helper.content }),
  )
  const policy = {
    audience: "billing",
    mcp_grants: `billing:${fingerprint}:lookup`,
    resources_id: "a".repeat(64),
  }
  const helpers = JSON.stringify({
    enterprise: { url: origin + "/exchange", sha256: digest(helper.content) },
  })
  const rt = {
    config: { resources_prefix: "topics/finance/resources/3/", policy },
    binding: { ...binding, internalUrl: origin },
    store: {
      get: async (key: string) => {
        expect(key).toBe("topics/finance/resources/3/mcp/" + policy.resources_id)
        return JSON.stringify({ servers: [service], helpers: [helper] })
      },
    },
    audit: async (...data: unknown[]) => {
      audit.push(data)
    },
    current: () => (state.taskId ? { taskId: state.taskId, input: "" } : undefined),
  } as unknown as Runtime
  return {
    rt,
    policy,
    service,
    state,
    requests,
    audit,
    helpers,
    tool: async () => (await createMcpTool(rt, helpers))!,
    [Symbol.dispose]() {
      server.stop(true)
    },
  }
}

test("Java McpGrants binding, including Unicode and newline, matches Jackson 3.1.7", async () => {
  using f = fixture()
  f.service.endpoint = "https://mcp.example/api"
  f.policy.mcp_grants = "billing:a942fc49e0ba18ba1ef807f89be0dc4051a0e05d0ca6f5bf0f78cfeb86626625:lookup"
  expect((await f.tool()).name).toBe("orbit_mcp")
})

test("verify the current binding, exchange, initialize and dispatch with a private bearer", async () => {
  using f = fixture()
  const tool = await f.tool()
  expect(await tool.execute(args, exec)).toBe("paid")
  expect(f.requests.map((r) => r.body.method ?? r.path)).toEqual([
    "/internal/verify",
    "/exchange",
    "initialize",
    "notifications/initialized",
    "tools/call",
  ])
  for (const r of f.requests.slice(0, 2)) {
    expect(r.body).toEqual(claim)
    expect(r.headers.get("authorization")).toBeNull()
  }
  for (const r of f.requests.slice(2)) expect(r.headers.get("authorization")).toBe("Bearer " + token)
  expect(f.requests[4]!.headers.get("mcp-session-id")).toBe("m1")
  expect(f.requests[4]!.body.params).toEqual({ name: args.tool, arguments: args.arguments })
  expect(f.audit.length).toBeGreaterThan(0)
  expect(JSON.stringify(f.audit)).not.toContain(token)
  f.state.taskId = "second"
  await tool.execute(args, exec)
  expect(f.requests[5]!.body.task_id).toBe("second")
})

test("no active task, wrong audience/tool, or invalid arguments cannot trigger a request", async () => {
  using f = fixture()
  const tool = await f.tool()
  for (const invalid of [{ tool: "transfer" }, { audience: "other" }, { arguments: null }]) {
    await expect(tool.execute({ ...args, ...invalid }, exec)).rejects.toThrow("MCP")
  }
  f.state.taskId = ""
  await expect(tool.execute(args, exec)).rejects.toThrow("MCP")
  expect(f.requests).toHaveLength(0)
})

test("refuse altered resources or an untrusted helper before installation", async () => {
  using f = fixture()
  await expect(createMcpTool(f.rt, "{}")).rejects.toThrow("MCP")
  f.service.endpoint += "/foreign"
  await expect(f.tool()).rejects.toThrow("MCP")
})

test("verification and exchange fail closed, even on a successful HTTP response", async () => {
  using f = fixture()
  const tool = await f.tool()
  f.state.allowed = false
  await expect(tool.execute(args, exec)).rejects.toThrow("MCP")
  expect(f.requests).toHaveLength(1)
  expect(f.audit[0]).toEqual(["MCP_CALL", { audience: "billing", tool: "lookup", status: "FAILED" }])
  f.state.allowed = true
  f.state.issue = false
  await expect(tool.execute(args, exec)).rejects.toThrow("MCP")
  expect(f.requests).toHaveLength(3)
  expect(JSON.stringify(f.audit)).not.toContain(token)
})

test("a reflected bearer never reaches a result or audit record", async () => {
  using f = fixture()
  f.state.answer = token
  await expect((await f.tool()).execute(args, exec)).rejects.toThrow("MCP")
  expect(JSON.stringify(f.audit)).not.toContain(token)
})

test("the DSH registry can execute a granted tool with a streamed MCP reply despite audit failure", async () => {
  using f = fixture()
  f.state.stream = true
  f.rt.audit = async () => {
    throw new Error("storage failure")
  }
  const ctx = new Context()
  await ctx.plugin(SystemPrompt)
  await ctx.plugin(Tools)
  ctx.tools.register(await f.tool())
  expect(await ctx.tools.get("orbit_mcp")!.execute(args, exec)).toBe("paid")
})

test("task replacement during exchange prevents the call", async () => {
  using f = fixture()
  f.state.switchTask = true
  await expect((await f.tool()).execute(args, exec)).rejects.toThrow("MCP")
  expect(f.requests).toHaveLength(2)
  expect(f.audit).toHaveLength(0)
})

test("a topic without MCP access installs no tools or helper", async () => {
  using f = fixture()
  f.policy.audience = ""
  f.policy.mcp_grants = ""
  expect(await createMcpTool(f.rt, "{}")).toBeUndefined()
})

test("a contradictory exchange response cannot authorize the business call", async () => {
  using f = fixture()
  f.state.ambiguous = true
  await expect((await f.tool()).execute(args, exec)).rejects.toThrow("MCP")
  expect(f.requests).toHaveLength(2)
})

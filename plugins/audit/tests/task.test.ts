import { expect, test, spyOn } from "bun:test"
import { createRuntime } from "../../shared/context.ts"
import { registerAudit } from "../src/index.ts"
import type { Store } from "../../shared/types.ts"

function setup(fail = "") {
  const files = new Map<string, string>()
  const store: Store = {
    async get(key) {
      return files.get(key)
    },
    async put(key, value, once) {
      if ((fail && key.includes(fail)) || (once && files.has(key))) throw Error("write failed")
      files.set(key, value)
    },
    async *keys(prefix) {
      yield* [...files.keys()].filter((k) => k.startsWith(prefix)).sort()
    },
  }
  const binding = {
    userId: "u",
    topicId: "t",
    sessionId: "s",
    sandboxId: "b",
    generation: 2,
    sessionPrefix: "base/",
    internalUrl: "http://orbit",
  }
  const config = {
    model: "test",
    memory: "",
    memory_version: 0,
    resources_prefix: "",
    policy: {
      policy_version: 1,
      block_output: false,
      deny_input: null,
      deny_output: null,
      execution_json: null,
      relevance_json: null,
      resources_id: null,
      audience: null,
      mcp_grants: null,
    },
  }
  const rt = createRuntime({ store, binding, config })
  const checks: string[] = []
  rt.installGuard({
    buffered: true,
    async input(t) {
      checks.push(t)
      return t === "deny" ? "BLOCKED" : "ALLOW"
    },
    async output(t) {
      if (t === "error") throw Error()
      return t !== "secret"
    },
  })
  registerAudit(rt)
  return { files, rt, checks }
}
const dir = "base/generations/2/tasks/t1/"
test("requires all three plugins and durable admission before checking input", async () => {
  const { rt, checks } = setup("started.json")
  expect(() => rt.lifecycle()).toThrow()
  rt.installMcp()
  await expect(rt.lifecycle().begin("t1", "hello")).rejects.toThrow()
  expect(checks).toEqual([])
  expect(rt.current()).toBeUndefined()
})
test("only one active task, one admission per taskId, blocked content never in projection", async () => {
  const { rt, files } = setup()
  rt.installMcp()
  const api = rt.lifecycle()
  await expect(api.begin("../", "bad")).rejects.toThrow()
  await api.begin("t1", "hello")
  await expect(api.begin("t2", "hi")).rejects.toThrow()
  expect(JSON.parse(files.get(dir + "started.json")!)).toMatchObject({
    taskId: "t1",
    sandboxId: "b",
    generation: 2,
  })
  expect((await api.finish("COMPLETED", "secret", () => "SENT")).blocked).toBe(true)
  expect(JSON.parse(files.get(dir + "finished.json")!)).toMatchObject({
    status: "COMPLETED",
    deliveryStatus: "BLOCKED",
  })
  await expect(api.begin("t1", "hello")).rejects.toThrow()
  expect(JSON.stringify(await api.history())).not.toContain("secret")
  expect([...files.values()].join("")).not.toContain("secret")
  expect(await api.begin("t3", "deny")).toBe("内容已被护栏拦截")
  expect(rt.current()).toBeUndefined()
  await api.begin("t4", "hi")
  expect((await api.finish("COMPLETED", "error", () => "SENT")).blocked).toBe(true)
})
for (const fail of ["finished.json", "/audit/"])
  test(fail + " failure does not prevent delivery", async () => {
    const { rt } = setup(fail)
    rt.installMcp()
    const api = rt.lifecycle()
    await api.begin("t1", "hello")
    expect(await api.finish("COMPLETED", "ok", () => "SENT")).toMatchObject({ text: "ok", blocked: false })
    expect((await api.history()).map((m) => m.text)).toEqual(["hello", "ok"])
    await api.saveNative("private")
    expect(await api.readNative()).toBe("private")
  })

test("cancel during review publishes no reply and records cancellation", async () => {
  const { rt, files } = setup()
  rt.installMcp()
  const api = rt.lifecycle()
  await api.begin("t1", "hello")
  await api.finish("COMPLETED", "late", () => "CANCELLED")
  expect(await api.history()).toEqual([])
  expect(JSON.parse(files.get(dir + "finished.json")!).status).toBe("CANCELLED")
})
test("relevance needs only the last two visible pairs", async () => {
  const { rt, files } = setup()
  rt.installMcp()
  const api = rt.lifecycle()
  for (const id of ["a", "b", "c"]) {
    await api.begin(id, id)
    await api.finish("COMPLETED", id, () => "SENT")
  }
  const first = [...files.keys()].filter((key) => key.includes("/messages/")).sort()[0]
  files.set(first, "malformed old segment")
  expect(await rt.recent(1)).toEqual([{ user: "c", assistant: "c" }])
  expect(await rt.recent(2)).toEqual([
    { user: "b", assistant: "b" },
    { user: "c", assistant: "c" },
  ])
})

test("audit UTC timestamps advance in microseconds even on the same clock tick", async () => {
  const { rt, files } = setup()
  rt.installMcp()
  const tick = spyOn(performance, "now").mockReturnValue(performance.now())
  try {
    await rt.lifecycle().begin("t1", "hello")
    await rt.audit("INPUT_CHECK", { decision: "ALLOW" })
    const [start, check] = [...files]
      .filter(([key]) => key.includes("/audit/"))
      .map(([, data]) => JSON.parse(data))
    expect(start.occurredAt).toMatch(/\.\d{6}Z$/)
    expect(start.createdAt).toBe(start.occurredAt)
    expect(check.occurredAt > start.occurredAt).toBe(true)
  } finally {
    tick.mockRestore()
  }
})

test("delivery failure retains reviewed messages with stable ACP IDs and an independent execution result", async () => {
  const { rt, files } = setup()
  rt.installMcp()
  const api = rt.lifecycle()
  await api.begin("t1", "hello", "user-id")
  await api.finish("COMPLETED", "ready", () => {
    throw Error("disconnected")
  })
  expect(JSON.parse(files.get(dir + "finished.json")!)).toMatchObject({
    status: "COMPLETED",
    deliveryStatus: "UNKNOWN",
  })
  expect((await api.history()).map((m) => m.id)).toEqual(["user-id", "t1"])
  const segment = [...files.keys()].find((k) => k.includes("/messages/"))!
  expect(JSON.parse(files.get(segment)!.split("\n")[0]).messageId).toBe("user-id")
  files.set(segment, '{"generation":2,"taskId":"old","role":"assistant","content":"hi"}')
  expect((await api.history())[0].id).toBe("2-old-assistant")
})

test("wait for asynchronous delivery cancellation before recording the result", async () => {
  const { rt, files } = setup()
  rt.installMcp()
  const api = rt.lifecycle()
  await api.begin("t1", "q")
  await api.finish("COMPLETED", "answer", async () => "CANCELLED" as const)
  expect(JSON.parse(files.get(dir + "finished.json")!).status).toBe("CANCELLED")
  expect(await api.history()).toEqual([])
})

test("relevance denials return safe guidance with no active task or blocked input history", async () => {
  const { rt, files } = setup()
  rt.installMcp()
  for (const [decision, reply] of [
    ["DENY", "这个问题超出了当前服务范围，请咨询与本主题相关的问题。"],
    ["CLARIFY", "请补充一下您想办理的业务或要查询的内容。"],
    ["UNAVAILABLE", "暂时无法判断服务范围，请稍后重试。"],
  ] as const) {
    rt.installGuard({
      buffered: true,
      async input() {
        return decision
      },
      async output() {
        return true
      },
    })
    const gate = rt.lifecycle()
    expect(await gate.begin(decision, "private")).toBe(reply)
    expect(rt.current()).toBeUndefined()
    expect(JSON.parse(files.get(dir.replace("t1", decision) + "finished.json")!).status).toBe("BLOCKED")
    expect([...files.values()].join("")).not.toContain("private")
  }
})

test("a synchronous admission error cannot wedge the session", async () => {
  const { rt } = setup()
  rt.installMcp()
  rt.installGuard({
    buffered: true,
    input() {
      throw Error("admission unavailable")
    },
    async output() {
      return true
    },
  })
  expect(await rt.lifecycle().begin("t1", "q")).toBe("暂时无法判断服务范围，请稍后重试。")
  expect(rt.current()).toBeUndefined()
})

for (const outcome of ["cancelled", "failed", "sent"]) {
  test("refusal delivery is settled before task close: " + outcome, async () => {
    const { rt, files } = setup()
    rt.installMcp()
    const gate = rt.lifecycle()
    let pending = false
    await gate.begin("t1", "deny", "user", async () => {
      pending = !files.has(dir + "finished.json")
      if (outcome === "failed") throw Error("offline")
      return outcome === "sent" ? "SENT" : "CANCELLED"
    })
    expect(pending).toBe(true)
    expect(JSON.parse(files.get(dir + "finished.json")!)).toMatchObject({
      status: outcome === "cancelled" ? "CANCELLED" : "BLOCKED",
      deliveryStatus: outcome === "sent" ? "BLOCKED" : "UNKNOWN",
    })
    expect(await gate.history()).toEqual([])
  })
}

test("audit-only checks actual stream while history uses only committed text", async () => {
  const { rt } = setup()
  rt.installMcp()
  let checked = ""
  rt.installGuard({
    buffered: false,
    async input() {
      return "ALLOW"
    },
    async output(text) {
      checked = text
      return true
    },
  })
  const gate = rt.lifecycle()
  await gate.begin("t1", "hello")
  await gate.finish("COMPLETED", "accepted", () => "SENT", "discardedaccepted")
  expect(checked).toBe("discardedaccepted")
  expect(JSON.stringify(await gate.history())).not.toContain("discarded")
})

test("explicit unknown delivery preserves reviewed output without claiming delivery", async () => {
  const { rt, files } = setup()
  rt.installMcp()
  const api = rt.lifecycle()
  await api.begin("t1", "question")
  await api.finish("COMPLETED", "answer", () => "UNKNOWN")
  expect(JSON.parse(files.get(dir + "finished.json")!)).toMatchObject({
    status: "COMPLETED",
    deliveryStatus: "UNKNOWN",
  })
  expect((await api.history()).at(-1)?.text).toBe("answer")
})

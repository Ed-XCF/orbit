import { expect, test, beforeEach } from "bun:test"
import { makeHarness as hostHarness, textResponse, rejection, untilFrame } from "./harness.ts"
import { calls, state } from "../src/lifecycle.ts"
import { createHttpServer } from "../src/http.ts"

const cwd = process.cwd()
function makeHarness(
  script: Parameters<typeof hostHarness>[0],
  options = { sessionsRoot: cwd + "/" + crypto.randomUUID() }
) {
  return hostHarness(script, options)
}
beforeEach(() => {
  state.delivery = undefined
  calls.length = 0
  state.native = undefined
  state.buffered = true
})
function prompt(sessionId: string, taskId?: string) {
  return { sessionId, prompt: [{ type: "text" as const, text: "hello" }], _meta: { taskId } }
}

test("missing taskId and unavailable task record stop execution before insertion", async () => {
  const h = await makeHarness([textResponse("unsafe")])
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    await rejection(h.agent.request("session/prompt", prompt(sessionId)))
    await rejection(h.agent.request("session/prompt", prompt(sessionId, "unavailable")))
    expect(calls).toEqual(["begin:unavailable:hello"])
    expect(h.adapter.requests).toHaveLength(0)
    expect(h.updates).toEqual([])
  } finally {
    await h.dispose()
  }
})

test("review before delivery and replay from the approved projection only", async () => {
  const h = await makeHarness([textResponse("secret")])
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    const receipt = await h.promptAndWait(prompt(sessionId, "one"))
    expect(state.messageId).toBe(receipt.messageId)
    expect(calls).toEqual(["begin:one:hello", "finish:COMPLETED:secret"])
    expect(sessionId).toBe(state.sessionId)
    await h.agent.request("session/resume", { sessionId, cwd, replayFrom: { type: "start" } })
    const chunks = () => h.updates.filter((u) => u.sessionUpdate === "agent_message_chunk")
    await untilFrame(() => chunks().length >= 2)
    expect(chunks().map((u) => "content" in u && u.content)).toEqual(
      Array(2).fill({ type: "text", text: "blocked" })
    )
    expect(JSON.stringify(h.updates)).not.toContain("secret")
    await rejection(h.agent.request("session/resume", { sessionId: "other", cwd }))
  } finally {
    await h.dispose()
  }
})

test("non-blocking policy retains incremental text", async () => {
  state.buffered = false
  const h = await makeHarness([textResponse("yes")])
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    await h.promptAndWait(prompt(sessionId, "stream"))
    expect(h.updates.filter((u) => u.sessionUpdate === "agent_message_chunk")).toHaveLength(3)
    expect(
      h.updates
        .filter((u) => u.sessionUpdate === "agent_message_chunk")
        .map((u) => "messageId" in u && u.messageId)
    ).toEqual(Array(3).fill("stream"))
    expect(calls).toEqual(["begin:stream:hello", "finish:COMPLETED:yes"])
  } finally {
    await h.dispose()
  }
})

test("HTTP transport forwards taskId", async () => {
  let taskId: string | undefined
  const server = createHttpServer({
    token: "test",
    model: "mock",
    port: 0,
    async chat(_, _emit, _signal, session) {
      taskId = session?.taskId
      return "stop"
    }
  })
  try {
    const response = await fetch(new URL("/v1/chat/completions", server.url), {
      method: "POST",
      headers: { authorization: "Bearer test" },
      body: JSON.stringify({
        taskId: "example",
        model: "mock",
        messages: [{ role: "user", content: "question" }]
      })
    })
    expect(response.status).toBe(200)
    expect(taskId).toBe("example")
  } finally {
    server.stop()
  }
})

test("private JSONL supports cold resume but client sees only approved projection", async () => {
  const { logPath } = await import("@deepseek-ai/dsh-session-persistence-jsonl/src/format.ts")
  const { SessionId } = await import("@deepseek-ai/dsh-session")
  const h = await makeHarness([textResponse("secret")], { sessionsRoot: cwd + "/first" })
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    await h.promptAndWait(prompt(sessionId, "first"))
    expect(state.native).toContain("secret")
  } finally {
    await h.dispose()
  }

  const root = cwd + "/second"
  await Bun.write(logPath(root, cwd, SessionId(state.sessionId), "none"), state.native!)
  const other = await makeHarness([textResponse("answer")], { sessionsRoot: root })
  try {
    await other.initialize()
    await other.agent.request("session/resume", {
      sessionId: state.sessionId,
      cwd,
      replayFrom: { type: "start" }
    })
    await other.promptAndWait(prompt(state.sessionId, "next"))
    expect(JSON.stringify(other.adapter.requests)).toContain("secret")
    expect(JSON.stringify(other.updates)).not.toContain("secret")
    expect(JSON.stringify(other.updates)).toContain("blocked")
    expect(state.native).toContain("answer")
  } finally {
    await other.dispose()
  }
})

test("admission reserves task ownership and cancellation terminates exactly once", async () => {
  const h = await makeHarness([])
  const release = Promise.withResolvers<void>()
  const begin = state.begin
  state.begin = async (id, input, mid, refuse) => {
    await begin(id, input, mid, refuse)
    await release.promise
    return undefined
  }
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    const receipt = rejection(h.agent.request("session/prompt", prompt(sessionId, "slow")))
    await untilFrame(() => calls.length === 1)
    await rejection(h.agent.request("session/prompt", prompt(sessionId, "second")))
    await h.agent.notify("session/cancel", { sessionId })
    await h.agent.request("session/resume", { sessionId, cwd })
    release.resolve()
    await receipt
    expect(calls).toEqual(["begin:slow:hello", "finish:CANCELLED:"])
    expect(h.adapter.requests).toHaveLength(0)
  } finally {
    release.resolve()
    state.begin = begin
    await h.dispose()
  }
})

for (const buffered of [true, false]) {
  test("cancellation during review takes priority over delivery mismatch, buffered=" + buffered, async () => {
    state.buffered = buffered
    const script = textResponse("held")
    if (!buffered) for (const chunk of script) if (chunk.type === "text-delta") chunk.text = "x"
    const h = await makeHarness([script])
    const release = Promise.withResolvers<void>()
    const reviewing = Promise.withResolvers<void>()
    const finish = state.finish
    state.finish = async (_status, text, deliver) => {
      reviewing.resolve()
      await release.promise
      calls.push(`delivered:${await deliver(text)}`)
      return { blocked: false, text }
    }
    try {
      await h.initialize()
      const { sessionId } = await h.agent.request("session/new", { cwd })
      await h.agent.request("session/prompt", prompt(sessionId, "hold"))
      await reviewing.promise
      await h.agent.notify("session/cancel", { sessionId })
      await h.agent.request("session/resume", { sessionId, cwd })
      release.resolve()
      await untilFrame(() => h.states().at(-1)?.state === "idle")
      expect(calls.at(-1)).toBe("delivered:CANCELLED")
      expect(h.states().at(-1)?.stopReason).toBe("cancelled")
      expect(JSON.stringify(h.updates)).not.toContain("held")
    } finally {
      release.resolve()
      state.finish = finish
      await h.dispose()
    }
  })
}

test("a session without any task can be restored after sandbox recycling", async () => {
  const h = await makeHarness([], { sessionsRoot: cwd + "/empty" })
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    expect(state.native).toContain(sessionId)
    expect(calls).toHaveLength(0)
  } finally {
    await h.dispose()
  }
})

test("inference failure records a single failed task without exposing raw errors", async () => {
  const h = await makeHarness([
    () => {
      throw Error("private-error")
    }
  ])
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    await h.promptAndWait(prompt(sessionId, "failing"))
    expect(calls).toEqual(["begin:failing:hello", "finish:FAILED:"])
    expect(h.states().at(-1)?.stopReason).toBe("_error")
    expect(JSON.stringify(h.updates)).not.toContain("private-error")
  } finally {
    await h.dispose()
  }
})

test("rejection before model execution delivers only the safe notice", async () => {
  const h = await makeHarness([textResponse("unsafe")])
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    await h.agent.request("session/prompt", prompt(sessionId, "blocked"))
    await untilFrame(() => h.states().at(-1)?.state === "idle")
    expect(JSON.stringify(h.updates)).not.toContain("hello")
    expect(JSON.stringify(h.updates)).toContain("Input refused")
    expect(calls).toEqual([])
    expect(h.adapter.requests).toHaveLength(0)
  } finally {
    await h.dispose()
  }
})

test("deliver the committed text rather than discarded stream deltas", async () => {
  const script = textResponse("committed")
  for (const chunk of script) if (chunk.type === "text-delta") chunk.text = "discard"
  const h = await makeHarness([script])
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    await h.promptAndWait(prompt(sessionId, "retry"))
    expect(calls.at(-1)).toBe("finish:COMPLETED:committed")
    expect(JSON.stringify(h.updates)).not.toContain("discard")
  } finally {
    await h.dispose()
  }
})

test("a persisted session cannot be overwritten by session/new", async () => {
  const h = await makeHarness([])
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    await h.agent.request("session/close", { sessionId })
    expect((await rejection(h.agent.request("session/new", { cwd }))).message).toContain("resume")
  } finally {
    await h.dispose()
  }
})

test("startup rejects a damaged native event after a valid header", async () => {
  const h = await makeHarness([textResponse("ok")])
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    await h.promptAndWait(prompt(sessionId, "archive"))
  } finally {
    await h.dispose()
  }
  const boot = (archive: string) =>
    Bun.spawnSync(["bun", "src/test-main.ts"], {
      stdin: "ignore",
      env: { ...process.env, TEST_ARCHIVE: archive }
    }).stderr.toString()
  expect(boot(state.native!)).toContain("ACP_READY")
  expect(boot(state.native! + "\n{damaged\n")).not.toContain("ACP_READY")
}, 15000)

test("failed asynchronous answer notification never acknowledges delivery", async () => {
  const delivery = Promise.withResolvers<string>()
  const finish = state.finish
  state.finish = async (_status, text, deliver) => {
    try {
      delivery.resolve(String(await deliver(text)))
    } catch {
      delivery.resolve("failed")
    }
    return { blocked: false, text }
  }
  const h = await hostHarness([textResponse("answer")], {
    sessionsRoot: cwd + "/failed-notify",
    wrap(stream) {
      const writer = stream.writable.getWriter()
      return {
        readable: stream.readable,
        writable: new WritableStream({
          async write(frame) {
            if (JSON.stringify(frame).includes("agent_message_chunk")) throw Error("transport unavailable")
            await writer.write(frame)
          }
        })
      }
    }
  })
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    await h.agent.request("session/prompt", prompt(sessionId, "offline"))
    expect(await delivery.promise).toBe("UNKNOWN")
  } finally {
    state.finish = finish
    await h.dispose()
  }
})

test("audit-only observes discarded stream deltas separately from final answer", async () => {
  state.buffered = false
  const script = textResponse("ok")
  for (const chunk of script) if (chunk.type === "text-delta") chunk.text = "sent"
  const h = await makeHarness([script])
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    await h.promptAndWait(prompt(sessionId, "retry"))
    expect(state.streamed).toBe("sentsent")
    expect(state.delivery).toBe("UNKNOWN")
    expect(calls.at(-1)).toBe("finish:COMPLETED:ok")
  } finally {
    await h.dispose()
  }
})

test("cancel while evaluating a rejected input skips notice and reports cancellation", async () => {
  const h = await makeHarness([])
  const begin = state.begin
  const entered = Promise.withResolvers<void>()
  const release = Promise.withResolvers<void>()
  state.begin = async (...args) => {
    entered.resolve()
    await release.promise
    return begin(...args)
  }
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    const receipt = h.agent.request("session/prompt", prompt(sessionId, "blocked"))
    await entered.promise
    await h.agent.notify("session/cancel", { sessionId })
    await h.agent.request("session/resume", { sessionId, cwd })
    release.resolve()
    await receipt
    await untilFrame(() => h.states().at(-1)?.state === "idle")
    expect(state.refusalSent).toBe("CANCELLED")
    expect(h.states().at(-1)?.stopReason).toBe("cancelled")
    expect(JSON.stringify(h.updates)).not.toContain("Input refused")
    expect(JSON.stringify(h.updates)).not.toContain("hello")
  } finally {
    release.resolve()
    state.begin = begin
    await h.dispose()
  }
})

for (const buffered of [true, false]) {
  test("reasoning is audited only when sent, buffered=" + buffered, async () => {
    state.buffered = buffered
    const h = await makeHarness([
      [
        { type: "block-start", index: 0, blockType: "reasoning" },
        { type: "reasoning-delta", index: 0, text: "private" },
        { type: "block-end", index: 0, block: { type: "reasoning", text: "private" } },
        ...textResponse("visible").map((c) => ("index" in c ? { ...c, index: 1 } : c))
      ]
    ])
    try {
      await h.initialize()
      const { sessionId } = await h.agent.request("session/new", { cwd })
      await h.promptAndWait(prompt(sessionId, "think"))
      expect(state.streamed.includes("private")).toBe(!buffered)
      expect(JSON.stringify(h.updates).includes("private")).toBe(!buffered)
      expect(calls.at(-1)).toBe("finish:COMPLETED:visible")
    } finally {
      await h.dispose()
    }
  })
}

for (const prefix of ["", "ans", "answer"]) {
  test(
    "streaming completes only missing committed suffix after prefix " + JSON.stringify(prefix),
    async () => {
      state.buffered = false
      let remaining = prefix.length
      const h = await makeHarness([
        textResponse("answer").filter((c) => c.type !== "text-delta" || remaining-- > 0)
      ])
      try {
        await h.initialize()
        const { sessionId } = await h.agent.request("session/new", { cwd })
        await h.promptAndWait(prompt(sessionId, "partial"))
        const frames = h.updates.filter((u) => u.sessionUpdate === "agent_message_chunk")
        expect(frames.map((u) => "content" in u && (u.content as { text: string }).text).join("")).toBe(
          "answer"
        )
        expect(state.streamed).toBe("answer")
        expect(state.delivery).toBe("SENT")
      } finally {
        await h.dispose()
      }
    }
  )
}
test("streaming input refusal sends the safe notice exactly once", async () => {
  state.buffered = false
  const h = await makeHarness([])
  try {
    await h.initialize()
    const { sessionId } = await h.agent.request("session/new", { cwd })
    await h.agent.request("session/prompt", prompt(sessionId, "blocked"))
    await untilFrame(() => h.states().at(-1)?.state === "idle")
    expect(state.refusalSent).toBe("SENT")
    expect(h.updates.filter((u) => u.sessionUpdate === "agent_message_chunk")).toHaveLength(1)
    expect(JSON.stringify(h.updates)).toContain("Input refused")
  } finally {
    await h.dispose()
  }
})
test("streaming rejected native step delivers the notice", async () => {
  state.buffered = false
  const h = await makeHarness([])
  try {
    await h.initialize()
    h.ctx.on("agent/pre-step", async () => ({ kind: "reject" as const }))
    const { sessionId } = await h.agent.request("session/new", { cwd })
    await h.agent.request("session/prompt", prompt(sessionId, "rejected"))
    await untilFrame(() => h.states().at(-1)?.state === "idle")
    expect(JSON.stringify(h.updates)).toContain("blocked")
    expect(state.delivery).toBe("SENT")
  } finally {
    await h.dispose()
  }
})

test("streaming fills missing first block before sending second block", async()=>{
  state.buffered=false
  const h=await makeHarness([[
    ...textResponse("first").filter(c=>c.type==="block-start" || c.type==="block-end"),
    ...textResponse("second").map(c=>"index" in c?{...c,index:1}:c)
  ]])
  try{
    await h.initialize()
    const {sessionId}=await h.agent.request("session/new",{cwd})
    await h.promptAndWait(prompt(sessionId,"blocks"))
    expect(calls.at(-1)).toBe("finish:COMPLETED:firstsecond")
    expect(state.streamed).toBe("firstsecond")
    expect(state.delivery).toBe("SENT")
  }finally{await h.dispose()}
})

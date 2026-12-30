import type { Runtime } from "../../shared/types.ts"
import type { Grant } from "./grants.ts"

const protocol = "2025-06-18"

function requireValid(condition: unknown): asserts condition {
  if (!condition) throw new Error("MCP request failed")
}

// Streamable HTTP permits ordinary JSON or an open event stream. Stop reading
// after the matching response, even when the server keeps the stream alive.
async function readReply(res: Response, id?: number): Promise<Record<string, unknown>> {
  const streamed = id !== undefined && res.headers.get("content-type")?.startsWith("text/event-stream")
  const reader = res.body?.getReader()
  requireValid(reader)
  const decoder = new TextDecoder("utf-8", { fatal: true })
  let remaining = 1024 * 1024
  let pending = ""
  try {
    while (true) {
      const { done, value } = await reader.read()
      if (done) break
      remaining -= value.byteLength
      requireValid(remaining >= 0)
      pending += decoder.decode(value, { stream: true })
      if (!streamed) continue
      const frames = pending.split(/\r?\n\r?\n/)
      pending = frames.pop()!
      for (const frame of frames) {
        const data = frame
          .split(/\r?\n/)
          .filter((s) => s.startsWith("data:"))
          .map((s) => s.slice(5))
          .join("\n")
        if (!data) continue
        const message = JSON.parse(data)
        if (message.id === id && !("method" in message)) return message
      }
    }
    requireValid(!streamed)
    return JSON.parse(pending + decoder.decode())
  } finally {
    await reader.cancel()
  }
}

// Keep the bearer scoped to this request. Do not forward redirects, raw HTTP
// errors, or server metadata into DSH (which persists tool results and errors).
export async function callMcp(
  rt: Runtime,
  taskId: string,
  grant: Grant,
  args: object,
  cancellation: AbortSignal,
) {
  const { userId, topicId, sessionId, sandboxId, generation, internalUrl } = rt.binding
  const claim = {
    user_id: userId,
    topic_id: topicId,
    session_id: sessionId,
    sandbox_id: sandboxId,
    generation,
    task_id: taskId,
    audience: grant.audience,
  }
  const signal = AbortSignal.any([cancellation, AbortSignal.timeout(30_000)])
  const headers = new Headers({ "Content-Type": "application/json" })
  async function post(url: string, body: object, status = 200, id?: number) {
    requireValid(rt.current()?.taskId === taskId)
    const res = await fetch(url, {
      method: "POST",
      body: JSON.stringify(body),
      headers,
      signal,
      redirect: "error",
    })
    if (res.status !== status || status === 202) {
      await res.body?.cancel()
      requireValid(res.status === status)
      return
    }
    const result = await readReply(res, id)
    requireValid(rt.current()?.taskId === taskId)
    return { result, session: res.headers.get("Mcp-Session-Id") }
  }

  const verdict = await post(internalUrl.replace(/\/$/, "") + "/internal/verify", claim)
  requireValid(verdict?.result.allowed === true)
  const issued = await post(grant.exchangeUrl, claim)
  requireValid(issued && !("error" in issued.result))
  const token = issued.result.access_token
  requireValid(typeof token === "string" && /^[A-Za-z0-9._~+/-]+=*$/.test(token))
  headers.set("Authorization", "Bearer " + token)
  headers.set("Accept", "application/json, text/event-stream")
  async function rpc(id: number, method: string, params: object) {
    const reply = await post(grant.endpoint, { jsonrpc: "2.0", id, method, params }, 200, id)
    requireValid(reply)
    const message = reply.result
    requireValid(message.jsonrpc === "2.0" && message.id === id && !("error" in message))
    const data = message.result
    requireValid(data && typeof data === "object")
    return { data, session: reply.session }
  }
  const init = await rpc(1, "initialize", {
    protocolVersion: protocol,
    capabilities: {},
    clientInfo: { name: "orbit-mcp", version: "1" },
  })
  requireValid("protocolVersion" in init.data && init.data.protocolVersion === protocol)
  if (init.session) headers.set("Mcp-Session-Id", init.session)
  headers.set("MCP-Protocol-Version", protocol)
  await post(grant.endpoint, { jsonrpc: "2.0", method: "notifications/initialized" }, 202)
  const { data } = await rpc(2, "tools/call", { name: grant.tool, arguments: args })
  requireValid(!("isError" in data) || data.isError === false)
  requireValid("content" in data && Array.isArray(data.content) && data.content.length)
  const parts = data.content.map((block) => {
    requireValid(block.type === "text" && typeof block.text === "string")
    return block.text
  })
  requireValid(!parts.join("").includes(token))
  return parts.join("\n")
}

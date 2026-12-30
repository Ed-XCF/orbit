import type { Admission, Guard, Resources, Task } from "../../shared/types.ts"
import { history } from "../../shared/history.ts"
import { identity, taskPath, record } from "./audit.ts"

type Delivery = "SENT" | "CANCELLED" | "UNKNOWN"
type Deliver = (text: string) => Delivery | Promise<Delivery>
type DeliveryStatus = "DELIVERED" | "BLOCKED" | "UNKNOWN"
type Status = "COMPLETED" | "CANCELLED" | "FAILED" | "BLOCKED"
const rejection = "内容已被护栏拦截"

const replies: Record<Exclude<Admission, "ALLOW">, string> = {
  BLOCKED: rejection,
  DENY: "这个问题超出了当前服务范围，请咨询与本主题相关的问题。",
  CLARIFY: "请补充一下您想办理的业务或要查询的内容。",
  UNAVAILABLE: "暂时无法判断服务范围，请稍后重试。",
}

async function deliveryResult(
  status: Status,
  blocked: boolean,
  text: string,
  send?: Deliver,
): Promise<{ status: Status; delivery: DeliveryStatus }> {
  try {
    const result = await send?.(text)
    if (result === "CANCELLED") return { status: "CANCELLED", delivery: "UNKNOWN" }
    if (result === "SENT") return { status, delivery: blocked ? "BLOCKED" : "DELIVERED" }
  } catch {
    // An interrupted transport does not establish delivery.
  }
  return { status, delivery: "UNKNOWN" }
}

export function tasks(rt: Resources) {
  const messages = history(rt)
  let active: Task | undefined
  let admitted = false
  async function audit(event: string, data: Record<string, unknown>) {
    if (active) await record(rt, active, event, data).catch(() => console.warn("Audit write failed"))
  }
  async function close(task: Task, status: Status, deliveryStatus: DeliveryStatus) {
    const finish = { taskId: task.taskId, status, deliveryStatus, finishedAt: new Date().toISOString() }
    await rt.store
      .put(taskPath(rt, task.taskId) + "finished.json", JSON.stringify(finish), true)
      .catch(() => console.warn("Task finish write failed"))
    await audit("TASK_END", { status, delivery: deliveryStatus })
    active = undefined
  }
  return {
    audit,
    async recent(limit: number) {
      if (!Number.isSafeInteger(limit) || limit <= 0) return []
      const history = await messages.history(limit)
      const pairs: { user: string; assistant: string }[] = []
      for (let i = 1; i < history.length; i++) {
        const input = history[i - 1],
          output = history[i]
        if (input.role === "user" && output.role === "assistant")
          pairs.push({ user: input.text, assistant: output.text })
      }
      return pairs.slice(-limit)
    },
    current: () => active,
    lifecycle(guard: Guard) {
      return {
        sessionId: rt.binding.sessionId,
        model: rt.config.model,
        buffered: guard.buffered,
        readNative: messages.readNative,
        saveNative: messages.saveNative,
        history: messages.history,
        async begin(
          taskId: string,
          input: string,
          messageId?: string,
          refuse?: Deliver,
        ): Promise<string | undefined> {
          if (active) throw Error("Session busy")
          const path = taskPath(rt, taskId)
          const task = (active = { taskId, input, messageId })
          try {
            const started = { ...identity(rt, task), startedAt: new Date().toISOString() }
            await rt.store.put(path + "started.json", JSON.stringify(started), true)
          } catch {
            active = undefined
            throw Error("Task registration failed")
          }
          await audit("TASK_START", { status: "STARTED" })
          let decision: Admission
          try {
            decision = await guard.input(input)
          } catch {
            decision = "UNAVAILABLE"
          }
          if (decision !== "ALLOW") {
            const notice = replies[decision] ?? rejection
            const result = await deliveryResult("BLOCKED", true, notice, refuse)
            await close(task, result.status, result.delivery)
            return notice
          }
          admitted = true
        },
        async finish(status: Status, output: string, deliver: Deliver, streamed = output) {
          if (!active || !admitted) throw Error("No admitted task")
          const task = active
          admitted = false
          let blocked = status === "BLOCKED"
          try {
            if (!(await guard.output(guard.buffered ? output : streamed)) && guard.buffered) blocked = true
          } catch {
            blocked = guard.buffered || blocked
          }
          const text = blocked ? rejection : output
          const send = status === "COMPLETED" || status === "BLOCKED" ? deliver : undefined
          const result = await deliveryResult(status, blocked, text, send)
          if (send && result.status !== "CANCELLED")
            await messages.publish(task, text).catch(() => console.warn("Message projection failed"))
          await close(task, result.status, result.delivery)
          return { blocked, text }
        },
      }
    },
  }
}

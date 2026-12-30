import type { Resources, Task } from "../../shared/types.ts"

export function taskPath({ binding: b }: Resources, id: string) {
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(id)) throw Error("Invalid task ID")
  return b.sessionPrefix + "generations/" + b.generation + "/tasks/" + id + "/"
}

export function identity({ binding: b }: Resources, task: Task) {
  const { topicId, userId, sessionId, sandboxId, generation } = b
  return { topicId, userId, sessionId, sandboxId, generation, taskId: task.taskId }
}

let lastMicros = 0
function auditTimestamp() {
  const now = Math.floor((performance.timeOrigin + performance.now()) * 1000)
  lastMicros = Math.max(now, lastMicros + 1)
  const iso = new Date(Math.floor(lastMicros / 1000)).toISOString()
  return iso.slice(0, -1) + String(lastMicros % 1000).padStart(3, "0") + "Z"
}

export async function record(
  rt: Resources,
  task: Task,
  action: string,
  detail: Record<string, unknown>,
) {
  const eventId = crypto.randomUUID()
  const occurredAt = auditTimestamp()
  const outcome = detail.decision ?? detail.status ?? "SUCCESS"
  const event = {
    ...identity(rt, task),
    eventId,
    requestId: task.taskId,
    source: "SANDBOX",
    actor: "AGENT",
    action,
    outcome,
    policyVersion: rt.config.policy.policy_version,
    detail,
    occurredAt,
    createdAt: occurredAt,
  }
  await rt.store.put(
    taskPath(rt, task.taskId) + "audit/" + eventId + ".json",
    JSON.stringify(event),
    true,
  )
}

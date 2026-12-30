import type { Resources, Task } from "./types.ts"

type Visible = { id: string; role: "user" | "assistant"; text: string }

// Private DSH logs include reasoning and unreviewed tool results. ACP replay and
// Orbit HTTP history consume only public, post-review message segments.
export function history({ binding, store }: Resources) {
  const prefix = binding.sessionPrefix + "messages/"
  const native = binding.sessionPrefix + "history/native/session.jsonl"
  let last = 0
  return {
    readNative: () => store.get(native),
    saveNative: (jsonl: string) => store.put(native, jsonl, false),
    async publish(task: Task, text: string) {
      const { taskId, input } = task
      const { generation } = binding
      const line = (role: string, content: string, messageId: string) =>
        JSON.stringify({ taskId, generation, role, content, messageId }) + "\n"
      last = Math.max(last + 1, Date.now() * 1000)
      await store.put(
        prefix + String(last).padStart(20, "0") + ".jsonl",
        line("user", input, task.messageId ?? generation + "-" + taskId + "-user") +
          line("assistant", text, taskId),
        true,
      )
    },
    async history(limit?: number) {
      const keys: string[] = []
      const messages: Visible[] = []
      for await (const key of store.keys(prefix)) {
        if (!key.startsWith(prefix) || !/^\d{1,20}\.jsonl$/.test(key.slice(prefix.length))) continue
        keys.push(key)
        if (limit && keys.length > limit) keys.shift()
      }
      for (const key of keys) {
        const data = await store.get(key)
        if (!data) throw Error("Missing public segment")
        for (const line of data.trim().split("\n")) {
          const { role, content, taskId, generation, messageId } = JSON.parse(line)
          if ((role !== "user" && role !== "assistant") || typeof content !== "string")
            throw Error("Malformed message")
          const id = messageId ?? generation + "-" + taskId + "-" + role
          if (typeof id !== "string" || !id) throw Error("Malformed message ID")
          messages.push({ role, text: content, id })
        }
      }
      return messages
    },
  }
}

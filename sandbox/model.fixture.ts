// Offline OpenAI streaming fixture. A first answer requires an actual skill
// tool result. A second answer requires the first turn from private history.
Bun.serve({
  hostname: "127.0.0.1",
  port: 8790,
  async fetch(request) {
    const { messages, tools } = await request.json()
    type Message = { role: string; content: unknown }
    const last = messages.findLast(
      (m: Message) =>
        m.role === "tool" || (m.role === "user" && JSON.stringify(m.content).includes("orbit-")),
    )
    const events: string[] = []
    function chunk(delta: object, finish_reason: string | null = null) {
      events.push(
        "data: " +
          JSON.stringify({
            id: "fixture",
            model: "orbit",
            object: "chat.completion.chunk",
            created: Math.floor(Date.now() / 1000),
            choices: [{ index: 0, delta, finish_reason }],
          }),
      )
    }
    if (JSON.stringify(last.content).includes("orbit-first")) {
      if (!tools.some((tool: { function: { name: string } }) => tool.function.name === "orbit_skill_read"))
        return new Response("Missing skill tool", { status: 400 })
      chunk({
        role: "assistant",
        tool_calls: [
          {
            index: 0,
            id: "read-help",
            type: "function",
            function: {
              name: "orbit_skill_read",
              arguments: JSON.stringify({ skill_id: "orders", path: "references/help.md" }),
            },
          },
        ],
      })
      chunk({}, "tool_calls")
    } else {
      const answer =
        last.role === "tool" && JSON.stringify(last.content).includes("Use the order number")
          ? "orbit-response"
          : JSON.stringify(last.content).includes("orbit-next") &&
              JSON.stringify(messages).includes("orbit-response")
            ? "orbit-restored"
            : "[orbit:credential-blocked]"
      chunk({ role: "assistant", content: answer })
      chunk({}, "stop")
    }
    return new Response([...events, "data: [DONE]", ""].join("\n\n"), {
      headers: { "Content-Type": "text/event-stream" },
    })
  },
})

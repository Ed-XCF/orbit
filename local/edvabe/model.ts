// Offline OpenAI-compatible model fixture. Only dsh-agent calls this loopback port.
Bun.serve({
  hostname: "127.0.0.1",
  port: 8790,
  async fetch(request) {
    const body = await request.json()
    const input = JSON.stringify(body.messages)
    if ((input.match(/orbit-first/g) ?? []).length > 1) throw new Error("duplicate history")
    if (input.includes("orbit-wait")) {
      await Bun.write("/home/user/waiting", "yes")
      for (let i = 0; i < 400 && !(await Bun.file("/home/user/release").exists()); i++) {
        await Bun.sleep(50)
      }
    }
    const content = input.includes("orbit-blocked-answer") ? "[orbit:credential-blocked]" :
      input.includes("orbit-next") && input.includes("orbit-response") &&
      input.includes("orbit-first") ? "orbit-restored" : "orbit-response"
    const base = { id: "local", model: "orbit", created: Math.floor(Date.now() / 1000) }
    const message = { role: "assistant", content }
    if (!body.stream) return Response.json({ ...base, object: "chat.completion",
      choices: [{ index: 0, message, finish_reason: "stop" }] })
    const chunk = (delta, finish_reason = null) => "data: " + JSON.stringify({
      ...base, object: "chat.completion.chunk", choices: [{ index: 0, delta, finish_reason }]
    }) + "\n\n"
    return new Response(chunk(message) + chunk({}, "stop") + "data: [DONE]\n\n",
      { headers: { "Content-Type": "text/event-stream" } })
  }
})

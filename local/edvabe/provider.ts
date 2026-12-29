import { checkedReply, safeText } from "./conversation.mjs";

// Runs outside the agent network namespace. Only this process gets the provider key.
// Keep stdin open as a lease. Closing the preview also stops this container.
const input = Bun.stdin
  .stream()
  .pipeThrough(new TextDecoderStream())
  .getReader();
let config = "";
while (!config.endsWith("\n")) {
  const { done, value } = await input.read();
  if (done) process.exit(1);
  config += value;
}
const { key, token, model, conversations } = JSON.parse(config);
input.read().then(() => process.exit(0));
// Stdout stays in Docker. Only status lines on stderr reach the preview log.
// dsh-agent HTTP packs the chat into one ACP prompt. Ignore separate runtime reminders.
function lastQuestion(messages) {
  for (const message of messages.toReversed()) {
    if (message.role !== "user") continue;
    const blocks =
      typeof message.content === "string"
        ? [message.content]
        : message.content
            .filter((part) => part.type === "text")
            .map((part) => part.text);
    for (const block of blocks.reverse()) {
      const marker = "[user]\n";
      const start = block.lastIndexOf(marker);
      if (start >= 0)
        return block
          .slice(start + marker.length)
          .split("<system-reminder>")[0]
          .trim();
    }
  }
  return "";
}

Bun.serve({
  port: 8790,
  development: false,
  idleTimeout: 120,
  maxRequestBodySize: 4 * 1024 * 1024,
  async fetch(req) {
    if (req.method !== "POST" || new URL(req.url).pathname !== "/v1/messages")
      return new Response(null, { status: 404 });
    if (
      req.headers.get("x-api-key") !== token &&
      req.headers.get("authorization") !== "Bearer " + token
    )
      return new Response(null, { status: 401 });
    const body = await req.json();
    if (body.model !== model) return new Response(null, { status: 400 });
    const id = crypto.randomUUID().slice(0, 8);
    if (conversations) {
      const text = safeText(lastQuestion(body.messages), [key, token]);
      console.log(JSON.stringify({ id, role: "user", text }));
    }
    const upstream = await fetch(
      "https://api.deepseek.com/anthropic/v1/messages",
      {
        method: "POST",
        redirect: "error",
        headers: {
          "Content-Type": "application/json",
          "anthropic-version": "2023-06-01",
          Authorization: "Bearer " + key,
        },
        body: JSON.stringify(body),
        signal: AbortSignal.timeout(110000),
      },
    );
    console.error("DeepSeek", model, upstream.status, id);
    if (!upstream.ok) return new Response(null, { status: upstream.status });
    const type = upstream.headers.get("content-type") ?? "";
    const reply = checkedReply(
      await upstream.text(),
      type.includes("text/event-stream"),
      [key, token],
    );
    if (conversations) {
      console.log(
        JSON.stringify({
          id,
          role: "assistant",
          text: safeText(reply.text, [key, token]),
        }),
      );
    }
    return new Response(reply.body, { headers: { "Content-Type": type } });
  },
});

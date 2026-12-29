// Inspect the assembled text so splitting a secret across model deltas cannot expose it.
const credentials =
  /(?:password|api[_-]?key|token|client[_-]?secret)["']?\s*[:=]|bearer\s+|-----BEGIN [A-Z0-9 ]*PRIVATE KEY|\bsk-[a-z0-9_-]{16,}/i;

function sensitive(text, secrets) {
  return (
    credentials.test(text) ||
    secrets.some((secret) => secret && text.includes(secret))
  );
}

export function safeText(text, secrets) {
  if (sensitive(text, secrets)) return "内容已拦截";
  return text.replace(/(?<!\d)(?:\d[ -]?){8,}(\d{4})(?!\d)/g, "**** $1");
}

// The HTTP engine writes its own transcript before Orbit sees the answer.
// Inspect a complete provider turn before forwarding any of its text deltas.
export function checkedReply(body, stream, secrets) {
  const lines = stream ? body.split("\n") : [body];
  const blocks = [];
  const frames = new Map();
  for (const [i, line] of lines.entries()) {
    if (stream && !line.startsWith("data:")) continue;
    const data = stream ? line.slice(5).trim() : line;
    if (!data || data === "[DONE]") continue;
    const event = JSON.parse(data);
    frames.set(i, event);
    if (!stream) blocks.push(...event.content.filter((p) => p.type === "text"));
    else if (event.delta?.type === "text_delta") blocks.push(event.delta);
    else if (event.content_block?.type === "text")
      blocks.push(event.content_block);
  }
  const text = blocks.map((p) => p.text).join("");
  if (!sensitive(text, secrets)) return { body, text };
  const marker = "[orbit:credential-blocked]";
  const target =
    blocks.find((block) => block.type === "text_delta") ?? blocks[0];
  for (const block of blocks) block.text = block === target ? marker : "";
  for (const [i, event] of frames)
    lines[i] = (stream ? "data: " : "") + JSON.stringify(event);
  return { body: lines.join("\n"), text: marker };
}

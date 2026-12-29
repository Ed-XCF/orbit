import { test } from "node:test";
import assert from "node:assert/strict";
import { checkedReply, safeText } from "./conversation.mjs";

test("conversation logs omit credentials in questions and replies", () => {
  assert.equal(safeText("几点了", []), "几点了");
  for (const text of [
    "token=example",
    "Bearer example",
    '{"client_secret":"example"}',
    "-----BEGIN RSA PRIVATE KEY-----",
    "answer contains the configured secret",
    "sk-abcdefghijklmnopqrstuv",
  ]) {
    assert.equal(safeText(text, ["configured secret"]), "内容已拦截");
  }
});

test("block split credentials before the model response reaches the agent", () => {
  const stream = ["Bea", "rer private-value"]
    .map(
      (text) =>
        "data: " +
        JSON.stringify({ delta: { type: "text_delta", text } }) +
        "\n\n",
    )
    .join("");
  const result = checkedReply(stream, true, []);
  assert.equal(result.text, "[orbit:credential-blocked]");
  assert.ok(!result.body.includes("private-value"));
  assert.equal(
    checkedReply(stream.replace("Bea", "X"), true, []).body,
    stream.replace("Bea", "X"),
  );
});

test("Anthropic clients receive the block marker in a text delta", () => {
  const frames = [
    { type: "content_block_start", content_block: { type: "text", text: "" } },
    {
      type: "content_block_delta",
      delta: { type: "text_delta", text: "password=hidden" },
    },
  ];
  const body = frames
    .map((frame) => "data: " + JSON.stringify(frame))
    .join("\n\n");
  const reply = checkedReply(body, true, []);
  assert.equal(
    JSON.parse(reply.body.split("\n\n")[1].slice(6)).delta.text,
    "[orbit:credential-blocked]",
  );
  assert.ok(!reply.body.includes("hidden"));
});

test("nonstreaming response removes a configured secret", () => {
  const body = JSON.stringify({
    content: [
      { type: "text", text: "first" },
      { type: "text", text: "second" },
    ],
  });
  const reply = checkedReply(body, false, ["firstsecond"]);
  assert.ok(!reply.body.includes("first"));
  assert.ok(!reply.body.includes("second"));
});

import { expect, test } from "bun:test"
import { allowedInput } from "../src/input.ts"
import { outputPolicy } from "../src/output.ts"
import { executionPolicy } from "../src/execution.ts"
import { relevancePolicy } from "../src/relevance.ts"

test("literal rules are case-sensitive; credentials are always rejected on input", () => {
  expect(allowedInput("cost?", "cost")).toBe(false)
  expect(allowedInput("Cost?", "cost")).toBe(true)
  expect(allowedInput("查询账单", " ")).toBe(true)
  for (const input of [
    '"API_KEY": "x"',
    "Bearer value",
    "[orbit:credential-blocked]",
    "sk-1234567890123456",
  ]) {
    expect(allowedInput(input, null)).toBe(false)
  }
})

test("output defaults to enforcement and distinguishes audit from blocking", () => {
  const policy = { deny_output: "private", block_output: false }
  expect(outputPolicy(policy).review("private")).toBe("BLOCK")
  expect(outputPolicy(policy).review("password=abcd")).toBe("BLOCK")
  expect(outputPolicy(policy).review("public")).toBe("ALLOW")
  expect(outputPolicy({ ...policy, block_output: true }).review("public")).toBe("BLOCK")
  expect(outputPolicy({ ...policy, output_mode: "audit" }).review("private")).toBe("AUDIT")
  expect(outputPolicy({ ...policy, output_mode: "off" }).review("private")).toBe("SKIP")
})

test("workspace permissions apply to editor commands and deny escaping paths", () => {
  const allow = executionPolicy('{"file_access":"READ_ONLY","network_hosts":[]}', "/workspace/")
  const view = (path: string) => allow("str_replace_editor", { command: "view", path })
  expect(view("/workspace/报价单 2026.md")).toBe(true)
  for (const path of [
    "/workspace/../a",
    "/workspace-other/a",
    "/opt/orbit/plugins/a",
    "./a",
    "/workspace//a",
    "/workspace/e\u0301",
    "/workspace/ bad",
    "/workspace/" + "a".repeat(129),
    "/workspace/" + "a/".repeat(31) + "a",
  ]) {
    expect(view(path)).toBe(false)
  }
  expect(allow("str_replace_editor", { command: "create", path: "/workspace/a" })).toBe(false)
  expect(allow("str_replace_editor", { command: "other", path: "/workspace/a" })).toBe(false)
  expect(allow("bash", { command: "ls" })).toBe(false)
  expect(allow("unknown", {})).toBe(false)
  expect(
    executionPolicy(null, "/workspace")("str_replace_editor", {
      command: "insert",
      path: "/workspace/a",
    }),
  ).toBe(true)
  expect(
    executionPolicy('{"file_access":"NONE","network_hosts":[]}', "/workspace")("str_replace_editor", {
      command: "view",
      path: "/workspace/a",
    }),
  ).toBe(false)
})

test("corrupt or incomplete restrictions fail at initialization", () => {
  for (const json of ["null", "{}", "x", '{"file_access":"INVALID","network_hosts":[]}']) {
    expect(() => executionPolicy(json, "/workspace")).toThrow()
    expect(() => relevancePolicy(json)).toThrow()
  }
  expect(() => relevancePolicy('{"scope":"s","clarify_min":0.5,"allow_min":0.5}')).toThrow()
})

test("inclusive relevance thresholds, invalid and unavailable responses fail closed", async () => {
  const policy = '{"scope":"orders","clarify_min":0.3,"allow_min":0.8}'
  const decide = (score: unknown) => relevancePolicy(policy, async () => score)("where is my order?")
  expect(await decide(0.3)).toMatchObject({ decision: "CLARIFY" })
  expect(await decide(0.8)).toMatchObject({ decision: "ALLOW" })
  expect(await decide(0)).toMatchObject({ decision: "DENY" })
  for (const score of [-1, 1.1, Infinity, NaN, "0.8", undefined]) {
    expect(await decide(score)).toEqual({ decision: "UNAVAILABLE" })
  }
  expect(
    await relevancePolicy(policy, async () => {
      throw new Error("timeout")
    })("input"),
  ).toEqual({ decision: "UNAVAILABLE" })
})

test("decision service receives masked in-scope context and does not redirect", async () => {
  let path = "/score"
  let requestBody: unknown
  const server = Bun.serve({
    hostname: "127.0.0.1",
    port: 0,
    async fetch(request) {
      if (path === "/other" && request.url.endsWith("/score"))
        return Response.redirect(new URL("/unexpected", request.url))
      requestBody = await request.json()
      return Response.json({ answers: { relevance: { noul: 0.8 } } })
    },
  })
  const env = {
    ORBIT_DECISION_URL: server.url.origin + "/score",
    ORBIT_DECISION_TOKEN: "test-value",
    ORBIT_DECISION_MODEL: "judge",
  }
  const saved = new Map(Object.keys(env).map((k) => [k, process.env[k]]))
  Object.assign(process.env, env)
  try {
    const check = relevancePolicy('{"scope":"orders","clarify_min":0.3,"allow_min":0.8}')
    const history = [{ user: "123456789012", assistant: "order number?" }]
    expect(await check("123456789098", history)).toMatchObject({ decision: "ALLOW" })
    expect(requestBody).toMatchObject({
      state: { history: [{ user: "**** 9012", assistant: "order number?" }], input: "**** 9098" },
      model: "judge",
      questions: { relevance: { type: "noul" } },
    })
    path = "/other"
    expect(await check("hi")).toMatchObject({ decision: "UNAVAILABLE" })
  } finally {
    server.stop(true)
    for (const [key, value] of saved) {
      if (value === undefined) delete process.env[key]
      else process.env[key] = value
    }
  }
})

test("configured relevance requires model access before ready", () => {
  const saved = process.env.ORBIT_DECISION_TOKEN
  delete process.env.ORBIT_DECISION_TOKEN
  try {
    expect(() => relevancePolicy('{"scope":"orders","clarify_min":0.3,"allow_min":0.8}')).toThrow()
  } finally {
    if (saved !== undefined) process.env.ORBIT_DECISION_TOKEN = saved
  }
})

test("global output block overrides a topic stream preference", () => {
  for (const output_mode of ["off", "audit"] as const)
    expect(outputPolicy({ block_output: true, deny_output: null, output_mode }).review("public")).toBe(
      "BLOCK",
    )
})

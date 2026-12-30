import { expect, test } from "bun:test"
import { load } from "./config.ts"

const session = "topics/t/users/~55So5oi3/sessions/s/"
const snapshot = JSON.stringify({
  policy: {
    policy_version: 4,
    block_output: false,
    deny_input: "",
    deny_output: "",
    execution_json: null,
    relevance_json: null,
    audience: "",
    resources_id: "a".repeat(64),
    mcp_grants: "",
  },
  manifest: { skills_sha256: "b".repeat(64), template_kind: "empty" },
  resources_prefix: "topics/t/resources/4/",
  memory: "",
  memory_version: 0,
  model: "test",
})
const key =
  session + "generations/3/bootstrap/" + new Bun.CryptoHasher("sha256").update(snapshot).digest("hex")
const env = {
  ORBIT_USER_ID: "用户",
  ORBIT_TOPIC_ID: "t",
  ORBIT_SESSION_ID: "s",
  ORBIT_GENERATION: "3",
  ORBIT_SANDBOX_ID: "b",
  ORBIT_SESSION_PREFIX: session,
  ORBIT_BOOTSTRAP_KEY: key,
  ORBIT_INTERNAL_URL: "http://orbit",
}
test("bootstrap binds encoded owner, generation and SHA-256 before registration", async () => {
  const store = {
    async get() {
      return snapshot
    },
    async put() {},
    async *keys() {},
  }
  const { config } = await load(env, store)
  expect(Object.isFrozen(config.policy)).toBe(true)
  await expect(load({ ...env, ORBIT_USER_ID: "other" }, store)).rejects.toThrow()
  await expect(load({ ...env, ORBIT_GENERATION: "4" }, store)).rejects.toThrow()
  await expect(
    load(env, {
      ...store,
      async get() {
        return snapshot + " "
      },
    }),
  ).rejects.toThrow()
})

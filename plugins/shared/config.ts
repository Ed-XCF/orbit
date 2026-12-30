import { sha256 } from "./digest.ts"
import type { Bootstrap, Resources, Store } from "./types.ts"

function segment(id: string) {
  return /^[A-Za-z0-9_-]{1,128}$/.test(id) ? id : "~" + Buffer.from(id).toString("base64url")
}

export function required(env: Record<string, string | undefined>, key: string) {
  const value = env[key]
  if (!value?.trim()) throw Error("Missing " + key)
  return value
}

export async function load(env: Record<string, string | undefined>, store: Store): Promise<Resources> {
  const read = (name: string) => required(env, "ORBIT_" + name)
  const binding = Object.freeze({
    topicId: read("TOPIC_ID"),
    userId: read("USER_ID"),
    sessionId: read("SESSION_ID"),
    sandboxId: read("SANDBOX_ID"),
    generation: Number(read("GENERATION")),
    internalUrl: read("INTERNAL_URL"),
    sessionPrefix: read("SESSION_PREFIX"),
  })
  const key = read("BOOTSTRAP_KEY")
  const { topicId, userId, sessionId, generation, sessionPrefix } = binding
  const topic = "topics/" + segment(topicId) + "/"
  const expected = topic + "users/" + segment(userId) + "/sessions/" + segment(sessionId) + "/"
  const prefix = expected + "generations/" + generation + "/bootstrap/"
  if (
    !Number.isSafeInteger(generation) ||
    generation < 1 ||
    sessionPrefix !== expected ||
    !key.startsWith(prefix) ||
    !/^[a-f0-9]{64}$/.test(key.slice(prefix.length)) ||
    !["http:", "https:"].includes(new URL(binding.internalUrl).protocol)
  )
    throw Error("Invalid sandbox binding")
  const raw = await store.get(key)
  if (!raw) throw Error("Missing bootstrap")
  if (prefix + sha256(raw) !== key) throw Error("Invalid bootstrap digest")
  const config: Bootstrap = JSON.parse(raw)
  const p = config.policy
  if (
    !p ||
    !Number.isSafeInteger(p.policy_version) ||
    p.policy_version < 1 ||
    config.resources_prefix !== topic + "resources/" + p.policy_version + "/" ||
    (p.output_mode !== undefined && !["off", "audit", "enforce"].includes(p.output_mode)) ||
    typeof p.block_output !== "boolean" ||
    ![p.deny_input, p.deny_output, p.audience, p.mcp_grants, p.execution_json, p.relevance_json].every(
      (s) => s === null || typeof s === "string",
    ) ||
    (p.resources_id !== null && !/^[a-f0-9]{64}$/.test(p.resources_id)) ||
    typeof config.model !== "string" ||
    typeof config.memory !== "string" ||
    !Number.isSafeInteger(config.memory_version) ||
    config.memory_version < 0
  )
    throw Error("Invalid bootstrap schema")
  const manifest = config.manifest
  if (p.resources_id !== null) {
    const digest = /^[a-f0-9]{64}$/
    if (
      !manifest ||
      !digest.test(manifest.skills_sha256) ||
      !["empty", "index", "git"].includes(manifest.template_kind) ||
      (manifest.template_kind === "empty"
        ? manifest.template_sha256 != null
        : !digest.test(manifest.template_sha256 ?? ""))
    )
      throw Error("Invalid published resource manifest")
    Object.freeze(manifest)
  }
  Object.freeze(p)
  Object.freeze(config)
  return { binding, store, config }
}

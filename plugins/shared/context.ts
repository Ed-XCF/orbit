import { sha256 } from "./digest.ts"
import { initializeTemplates } from "./workspace.ts"
import { load } from "./config.ts"
import { storage } from "./storage.ts"
import type { Guard, Resources, Runtime } from "./types.ts"
import type { tasks } from "../audit/src/task.ts"

export function createRuntime(resources: Resources) {
  let guard: Guard | undefined
  let audit: ReturnType<typeof tasks> | undefined
  let mcp = false
  return {
    ...resources,
    installMcp() {
      mcp = true
    },
    installGuard(value: Guard) {
      guard = value
    },
    installAudit(value: ReturnType<typeof tasks>) {
      audit = value
    },
    async recent(limit: number) {
      if (!audit) throw Error("Audit plugin not ready")
      return audit.recent(limit)
    },
    current() {
      return audit?.current()
    },
    async audit(event: string, data: Record<string, unknown>) {
      await audit?.audit(event, data)
    },
    lifecycle() {
      if (!guard || !audit || !mcp) throw Error("Required DSH plugins inactive")
      return audit.lifecycle(guard)
    },
  } satisfies Runtime & Record<string, unknown>
}

// One DSH process per sandbox generation. A rejected bootstrap stays rejected.
let pending: Promise<ReturnType<typeof createRuntime>> | undefined
let mounted: ReturnType<typeof createRuntime> | undefined
async function initialize() {
  const store = storage(process.env)
  const resources = await load(process.env, store)
  const { config } = resources
  await initializeTemplates(
    process.env.ALWITH_DSH_WORKSPACE_ROOT ?? "/workspace",
    config.resources_prefix,
    config.policy.resources_id,
    store,
    config.manifest,
    "/home/bun/.templates-" + sha256(resources.binding.sandboxId),
  )
  return (mounted = createRuntime(resources))
}
export function runtime() {
  return (pending ??= initialize())
}
export function lifecycle() {
  if (!mounted) throw Error("No DSH runtime")
  return mounted.lifecycle()
}

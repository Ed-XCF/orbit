import { lstatSync } from "node:fs"
import { resolve } from "node:path"
import { skillTool, validSkillRead } from "./skill.ts"
import { workspaceSegments } from "../../shared/workspace-path.ts"

// str_replace_editor takes absolute paths. Translate the trusted workspace prefix
// to Orbit's logical worktree/ and enforce SandboxPath before dispatch.
function workspaceFile(root: string, path: unknown): boolean {
  if (typeof path !== "string") return false
  const prefix = root + "/"
  if (path.length - prefix.length + "worktree/".length > 512) return false
  const parts = workspaceSegments(path, prefix)
  if (!parts || parts.length > 31) return false
  let current = root
  for (const part of parts) {
    current += "/" + part
    if (lstatSync(current, { throwIfNoEntry: false })?.isSymbolicLink()) return false
  }
  return true
}

export function executionPolicy(json: string | null, root: string) {
  const policy = json === null ? { file_access: "READ_WRITE", network_hosts: [] } : JSON.parse(json)
  if (
    !["NONE", "READ_ONLY", "READ_WRITE"].includes(policy?.file_access) ||
    !Array.isArray(policy.network_hosts) ||
    policy.network_hosts.length > 64 ||
    !policy.network_hosts.every(
      (host: unknown) =>
        typeof host === "string" &&
        host.length <= 253 &&
        /^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(host),
    ) ||
    !root.startsWith("/") ||
    resolve(root) === "/"
  )
    throw new Error("Invalid execution policy or workspace")
  const workspace = resolve(root)
  return (name: string, args: unknown): boolean => {
    if (!args || typeof args !== "object" || Array.isArray(args)) return false
    const { command, path, audience, tool } = args as Record<string, unknown>
    if (name === skillTool) return validSkillRead(args)
    // orbit_mcp additionally enforces the snapshot grant and requires a fresh exchange.
    if (name === "orbit_mcp") return typeof audience === "string" && typeof tool === "string"
    // No arbitrary shell/network capability is granted by file access or a host allowlist.
    if (
      name !== "str_replace_editor" ||
      policy.file_access === "NONE" ||
      !workspaceFile(workspace, path)
    )
      return false
    return (
      command === "view" ||
      (policy.file_access === "READ_WRITE" &&
        (command === "insert" || command === "create" || command === "str_replace"))
    )
  }
}

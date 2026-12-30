import type { ToolDefinition } from "@deepseek-ai/dsh-tools"
import { workspaceSegments } from "../../shared/workspace-path.ts"

export const skillTool = "orbit_skill_read"
type Read = { skill_id: string; path: string }

export function validSkillRead(raw: unknown): raw is Read {
  if (!raw || typeof raw !== "object" || Array.isArray(raw) || Object.keys(raw).length !== 2)
    return false
  const { skill_id, path } = raw as Partial<Read>
  if (
    typeof skill_id !== "string" ||
    !/^[a-z0-9_-]{1,128}$/.test(skill_id) ||
    typeof path !== "string" ||
    path.length > 512
  )
    return false
  const parts = workspaceSegments(path)
  return !!parts && parts.length <= 30
}

// The tool closes over verified text, never a filesystem or an S3 client.
export function skillReader(files: ReadonlyMap<string, string>): ToolDefinition {
  return {
    name: skillTool,
    description: "Read text from a published topic skill by exact skill_id and relative path.",
    parameters: {
      type: "object",
      properties: { skill_id: { type: "string" }, path: { type: "string" } },
      required: ["skill_id", "path"],
      additionalProperties: false,
    },
    output: {
      schema: { type: "string" },
      render: (_, value) => [{ type: "text", text: String(value) }],
    },
    async execute(raw) {
      const text = validSkillRead(raw) ? files.get(raw.skill_id + "/" + raw.path) : undefined
      if (text === undefined) throw new Error("Unknown skill document")
      return text
    },
  }
}

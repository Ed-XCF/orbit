import type { ToolDefinition } from "@deepseek-ai/dsh-tools"
import type { Runtime } from "../../shared/types.ts"
import { callMcp } from "./exchange.ts"
import { loadGrants } from "./grants.ts"

export async function createMcpTool(
  rt: Runtime,
  deployments: string,
): Promise<ToolDefinition | undefined> {
  const grants = await loadGrants(rt, deployments)
  if (!grants.length) return
  return {
    name: "orbit_mcp",
    description:
      "Call a granted MCP tool. Allowed audience:tool pairs: " +
      grants.map((g) => g.audience + ":" + g.tool).join(", "),
    parameters: {
      type: "object",
      properties: {
        audience: { type: "string" },
        tool: { type: "string" },
        arguments: { type: "object", additionalProperties: true },
      },
      additionalProperties: false,
      required: ["audience", "tool", "arguments"],
    },
    output: {
      schema: { type: "string" },
      render: (_, value) => [{ type: "text", text: String(value) }],
    },
    async execute(raw, exec) {
      const task = rt.current()
      const request = raw as Record<string, unknown> | null
      const grant = grants.find((g) => g.audience === request?.audience && g.tool === request.tool)
      const args = request?.arguments
      let status = "DENIED"
      try {
        if (!task || !grant || !args || typeof args !== "object" || Array.isArray(args))
          throw new Error()
        status = "FAILED"
        const text = await callMcp(rt, task.taskId, grant, args, exec.signal)
        status = "SUCCESS"
        return text
      } catch {
        throw new Error("MCP call rejected or failed")
      } finally {
        if (task && rt.current()?.taskId === task.taskId)
          await rt
            .audit("MCP_CALL", {
              audience: grant?.audience,
              tool: grant?.tool,
              status,
            })
            .catch(() => {})
      }
    },
  }
}

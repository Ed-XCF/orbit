import type { Context } from "@deepseek-ai/cordis"
import { runtime } from "../../shared/context.ts"
import { createMcpTool } from "./tool.ts"

export default () => ({
  name: "orbit-mcp",
  inject: ["tools"],
  async apply(ctx: Context) {
    const rt = await runtime()
    const tool = await createMcpTool(rt, process.env.ORBIT_MCP_HELPERS ?? "{}")
    if (tool) ctx.tools.register(tool)
    rt.installMcp()
  },
})

import { sha256 } from "../../shared/digest.ts"
import { serviceEndpoint } from "../../shared/endpoint.ts"
import type { Runtime } from "../../shared/types.ts"

interface Server {
  audience: string
  endpoint: string
  helper: string
  tools: string[]
}
interface Helper {
  id: string
  filename: string
  content: string
}
export interface Grant {
  audience: string
  tool: string
  endpoint: string
  exchangeUrl: string
}

function requireConfig(condition: unknown): asserts condition {
  if (!condition) throw new Error("Invalid MCP configuration")
}

// Match Jackson's McpGrants.Binding record field order and upper-case control escapes.
function fingerprint(server: Server, helper: Helper) {
  const json = JSON.stringify({
    endpoint: server.endpoint,
    helper: server.helper,
    filename: helper.filename,
    content: helper.content,
  })
  return sha256(
    json.replace(/\\\\|\\u00([01][a-f])/g, (s) => s.slice(0, -1) + s.slice(-1).toUpperCase()),
  )
}

export async function loadGrants(rt: Runtime, deployments: string): Promise<Grant[]> {
  const { resources_prefix, policy } = rt.config
  if (!policy.audience && !policy.mcp_grants) return []
  const { resources_id, audience, mcp_grants } = policy
  requireConfig(resources_id && /^[a-f0-9]{64}$/.test(resources_id) && audience && mcp_grants)
  const bytes = await rt.store.get(resources_prefix + "mcp/" + resources_id)
  requireConfig(bytes)
  const { servers, helpers }: { servers: Server[]; helpers: Helper[] } = JSON.parse(bytes)
  const trusted = JSON.parse(deployments)
  const expected = new Set(mcp_grants.split(","))
  const targets = new Set(audience.split(","))
  const grants: Grant[] = []
  for (const server of servers) {
    requireConfig(/^[a-z0-9_-]{1,128}$/.test(server.audience) && targets.delete(server.audience))
    const helper = helpers.find((h) => h.id === server.helper)
    requireConfig(helper && typeof helper.content === "string" && Object.hasOwn(trusted, helper.id))
    // The enterprise deploys the approved helper outside DSH. Never evaluate source from S3.
    const deployment = trusted[helper.id]
    requireConfig(deployment?.sha256 === sha256(helper.content))
    const hash = fingerprint(server, helper)
    requireConfig(Array.isArray(server.tools) && server.tools.length)
    for (const tool of server.tools) {
      requireConfig(typeof tool === "string" && /^[A-Za-z0-9_.-]{1,128}$/.test(tool))
      requireConfig(expected.delete(`${server.audience}:${hash}:${tool}`))
      grants.push({
        audience: server.audience,
        tool,
        endpoint: serviceEndpoint(server.endpoint),
        exchangeUrl: serviceEndpoint(deployment.url),
      })
    }
  }
  requireConfig(!expected.size && !targets.size)
  return grants
}

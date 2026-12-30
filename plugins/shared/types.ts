export interface Policy {
  skills?: string | null
  policy_version: number
  block_output: boolean
  deny_input: string | null
  deny_output: string | null
  execution_json: string | null
  relevance_json: string | null
  resources_id: string | null
  audience: string | null
  mcp_grants: string | null
  output_mode?: "off" | "audit" | "enforce"
}
export interface Manifest {
  skills_sha256: string
  template_kind: "empty" | "index" | "git"
  template_sha256?: string | null
}
export interface Bootstrap {
  manifest?: Manifest | null
  policy: Policy
  resources_prefix: string
  memory_version: number
  memory: string
  model: string
}
export interface Binding {
  userId: string
  topicId: string
  sessionId: string
  generation: number
  sandboxId: string
  internalUrl: string
  sessionPrefix: string
}
export interface Store {
  get(key: string): Promise<string | undefined>
  put(key: string, value: string, once: boolean): Promise<void>
  keys(prefix: string): AsyncIterable<string>
}
export type Admission = "ALLOW" | "BLOCKED" | "DENY" | "CLARIFY" | "UNAVAILABLE"
export interface Guard {
  buffered: boolean
  input(text: string): Promise<Admission>
  output(text: string): Promise<boolean>
}
export interface Task {
  taskId: string
  messageId?: string
  input: string
}
export interface Resources {
  config: Bootstrap
  binding: Binding
  store: Store
}
export interface Runtime extends Resources {
  installGuard(guard: Guard): void
  installMcp(): void
  recent(limit: number): Promise<{ user: string; assistant: string }[]>
  current(): Task | undefined
  audit(event: string, data: Record<string, unknown>): Promise<void>
}

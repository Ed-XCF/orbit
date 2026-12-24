export type Skill = { id: string; name: string; files: Record<string, string> }
export type Server = {
  audience: string
  name: string
  endpoint: string
  tools: string[]
  helper: string
}
export type Helper = { id: string; name: string; filename: string; content: string }
export type Resources = { skills: Skill[]; servers: Server[]; helpers: Helper[] }
export type Execution = {
  network_hosts: readonly string[]
  file_access: "NONE" | "READ_ONLY" | "READ_WRITE"
  cpu_cores: number
  memory_mib: number
  max_processes: number
  max_files: number
  violation_action: "DENY" | "STOP"
}
export type Operation =
  "CONNECT" | "MCP" | "READ" | "WRITE" | "CPU" | "MEMORY" | "PROCESSES" | "FILES" | "STORAGE"
export type ExecutionTrial = {
  probe: { operation: Operation; target: string; amount: number; tool?: string }
  tools?: Record<string, string[]>
  execution: Execution | null
  max_bytes: number
}
export type Observation = { rule: Operation; action: Execution["violation_action"]; hits: number }
export type ExecutionResult = { allowed: boolean; violation_action: Execution["violation_action"] }
export type Config = {
  execution: Execution | null
  name: string
  description: string
  image: string
  resources: Resources
  max_active: number
  max_bytes: number
  deny_input: string
  deny_output: string
}
export type Topic = {
  topic_id: string
  name: string
  description: string
  engine: string
  enabled: boolean
  active_version: number | null
  observe_version: number | null
  has_draft: boolean
  revision: number
}
export type Version = {
  version: number
  name: string
  image: string
  observe: boolean
  created_at: string | null
}
export type View = {
  topic: Topic
  configuration: Config
  versions: Version[]
}
export type Policy = Pick<Config, "deny_input" | "deny_output" | "max_bytes" | "max_active"> & {
  version: number
  execution: Execution
  audiences: string[]
  max_per_user: number
  max_per_topic: number
}
export type Policies = { active_version: number; observe_version: number | null; versions: Policy[] }
export type Catalog = { topics: Topic[] }
export type SampleResult = { input_blocked: boolean; output_blocked: boolean; target_allowed: boolean }
export const kinds = { skills: "Skill", servers: "MCP 服务" } as const
export type Kind = keyof typeof kinds
export const categories = Object.keys(kinds) as Kind[]
export const images = ["finance-v1", "contracts-v1"]
export const idPattern = "[a-z0-9_\\-]{1,128}"
export const split = (text: string) => [
  ...new Set(
    text
      .trim()
      .split(/[，,\s]+/)
      .filter(Boolean),
  ),
]
export const same = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b)

export function newConfiguration(name: string, description: string): Config {
  return {
    name,
    description,
    image: images[0],
    execution: null,
    max_active: 32,
    max_bytes: 8388608,
    deny_input: "",
    deny_output: "",
    resources: { skills: [], servers: [], helpers: [] },
  }
}

export function changes(current: Config | null, draft: Config) {
  const groups: string[] = []
  if (!current || current.name !== draft.name || current.description !== draft.description)
    groups.push("基本信息")
  for (const kind of categories) {
    const programChanged =
      kind === "servers" && !same(current?.resources.helpers ?? [], draft.resources.helpers)
    if (programChanged || !same(current?.resources[kind] ?? [], draft.resources[kind]))
      groups.push(kinds[kind])
  }
  if (
    !current ||
    current.image !== draft.image ||
    current.max_active !== draft.max_active ||
    current.max_bytes !== draft.max_bytes
  )
    groups.push("运行设置")
  if (!current || current.deny_input !== draft.deny_input || current.deny_output !== draft.deny_output)
    groups.push("主题护栏")
  if (!same(current?.execution ?? null, draft.execution)) groups.push("执行护栏")
  return groups
}

export function resourceErrors(resources: Resources) {
  for (const kind of [...categories, "helpers"] as const) {
    const items = resources[kind]
    const ids = items.map((r) => ("id" in r ? r.id : r.audience))
    if (new Set(ids).size !== ids.length)
      return (kind === "helpers" ? "换票程序" : kinds[kind]) + "标识重复，请使用其他标识。"
    if (items.some((r) => !r.name.trim())) return "请填写资源名称。"
  }
  for (const s of resources.servers) {
    if (s.helper && !resources.helpers.some((h) => h.id === s.helper))
      return s.name + " 仍在使用该换票程序，请先修改服务绑定。"
    if (!s.tools.length || s.tools.some((tool) => !/^[\w.-]{1,128}$/.test(tool)))
      return "请输入工具名称，仅允许英文、数字、点、短横线和下划线。"
    if (s.endpoint !== "mock://" + s.audience && !/^https:\/\/[^@/?#\s]+(\/[^?#\s]*)?$/.test(s.endpoint))
      return "请填写无凭证、无查询参数的 HTTPS 地址，或使用本地模拟地址。"
  }
  if (resources.skills.some((s) => !s.files["SKILL.md"]?.trim()))
    return "每个 Skill 的根目录都需要非空的 SKILL.md。"
  if (resources.helpers.some((h) => !h.content.trim())) return "请上传或输入换票程序。"
  const bytes = [
    ...resources.skills.flatMap((s) => Object.values(s.files)),
    ...resources.helpers.map((h) => h.content),
  ]
  if (bytes.some((text) => text.length > 1048576) || new Blob(bytes).size > 8388608)
    return "单个文件限 1048576 个字符，主题资源总计不超过 8 MiB。"
  return null
}

export async function readText(file: File) {
  if (file.size > 4194304) throw new Error(file.name + " 超出单文件限制。")
  try {
    const text = new TextDecoder("utf-8", { fatal: true }).decode(await file.arrayBuffer())
    if (text.includes("\0")) throw new Error()
    return text
  } catch {
    throw new Error(file.name + " 不是 UTF-8 文本文件。")
  }
}

export async function readSkill(input: File[]): Promise<Skill> {
  const files = input.filter(
    (file) => !file.webkitRelativePath.split("/").some((p) => p.startsWith(".")),
  )
  if (!files.length || files.length > 256 || files.reduce((n, file) => n + file.size, 0) > 8388608)
    throw new Error("目录应包含 1 至 256 个文本文件，共计不超过 8 MiB。")
  const folder = files[0].webkitRelativePath.split("/")[0]
  const entries = await Promise.all(
    files.map(async (file) => {
      const path = file.webkitRelativePath.slice(folder.length + 1).normalize("NFC")
      if (
        !path ||
        path
          .split("/")
          .some((p) => !p.trim() || p !== p.trim() || !/^[\p{L}\p{M}\p{N} ._-]{1,128}$/u.test(p))
      )
        throw new Error("文件路径不支持 " + path)
      return [path, await readText(file)] as const
    }),
  )
  const contents = Object.fromEntries(entries)
  if (!contents["SKILL.md"]?.trim()) throw new Error("请选择根目录包含 SKILL.md 的目录。")
  return { name: folder, id: /^[a-z0-9_-]{1,128}$/.test(folder) ? folder : "", files: contents }
}

export function effectiveExecution(global: Execution, topic: Execution | null): Execution {
  if (!topic) return global
  const access = ["NONE", "READ_ONLY", "READ_WRITE"]
  return {
    network_hosts: global.network_hosts.filter((host) => topic.network_hosts.includes(host)),
    file_access:
      access.indexOf(global.file_access) < access.indexOf(topic.file_access)
        ? global.file_access
        : topic.file_access,
    cpu_cores: Math.min(global.cpu_cores, topic.cpu_cores),
    memory_mib: Math.min(global.memory_mib, topic.memory_mib),
    max_processes: Math.min(global.max_processes, topic.max_processes),
    max_files: Math.min(global.max_files, topic.max_files),
    violation_action: global.violation_action === "STOP" ? "STOP" : topic.violation_action,
  }
}

function newProgramId(resources: Resources, audience: string) {
  const base = audience.slice(0, 110) + "-helper"
  let id = base
  for (let n = 2; resources.helpers.some((h) => h.id === id); n++) id = base + "-" + n
  return id
}

export function sameProgram(a: Helper | undefined, b: Helper) {
  return a?.filename === b.filename && a.content === b.content
}

// Edit the service and its credential program in a single draft revision.
export function withService(
  resources: Resources,
  previous?: string,
  service?: Server,
  program?: Helper,
): Resources {
  const before = resources.servers.find((s) => s.audience === previous)
  let helpers = resources.helpers
  let next = service
  if (service && program) {
    const original = helpers.find((h) => h.id === program.id)
    const shared = resources.servers.some((s) => s !== before && s.helper === program.id)
    if (shared && original && sameProgram(original, program) && original.name !== program.name) {
      throw new Error("共享程序的名称跟随原文件，修改脚本或文件名后可为副本命名。")
    }
    if (!original || (shared && !sameProgram(original, program))) {
      const id = newProgramId(resources, service.audience)
      helpers = [...helpers, { ...program, id }]
      next = { ...service, helper: id }
    } else {
      helpers = helpers.map((h) => (h === original ? program : h))
      next = { ...service, helper: program.id }
    }
  }
  const servers = before
    ? resources.servers.flatMap((s) => (s === before ? (next ? [next] : []) : [s]))
    : next
      ? [...resources.servers, next]
      : resources.servers
  if (before?.helper && !servers.some((s) => s.helper === before.helper))
    helpers = helpers.filter((h) => h.id !== before.helper)
  return { ...resources, servers, helpers }
}

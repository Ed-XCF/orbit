export type Skill = { id: string; name: string; files: Record<string, string> }
export type Server = {
  audience: string
  name: string
  endpoint: string
  tools: string[]
  helper: string
}
export type Helper = { id: string; name: string; filename: string; content: string }
export type Resources = {
  git?: { url: string; branch: string }
  templates?: Record<string, string>
  skills: Skill[]
  servers: Server[]
  helpers: Helper[]
}
export type Registry = { revision: number; resources: Resources }
export type Execution = {
  network_hosts: readonly string[]
  file_access: "NONE" | "READ_ONLY" | "READ_WRITE"
}
export type Operation = "CONNECT" | "MCP" | "READ" | "WRITE"
export type ExecutionTrial = {
  probe: { operation: Operation; target: string; tool?: string }
  tools?: Record<string, string[]>
  execution: Execution | null
}
export type ExecutionResult = { allowed: boolean }
export type Config = {
  relevance?: { scope: string; clarify_min: number; allow_min: number } | null
  execution: Execution | null
  name: string
  description: string
  image: string
  model?: string | null
  resources: Resources
  max_active: number
  deny_input: string
  deny_output: string
  output_mode?: "enforce" | "audit" | "off"
}
export type Topic = {
  topic_id: string
  name: string
  description: string
  engine: string
  enabled: boolean
  active_version: number | null
  has_draft: boolean
  revision: number
}
export type Version = {
  version: number
  name: string
  image: string
  draft_only: boolean
  created_at: string | null
}
export type View = {
  topic: Topic
  configuration: Config
  versions: Version[]
}
export type Capacity = {
  revision: number
  max_active: number
  max_per_user: number
  max_per_topic: number
}
export const defaultExecution: Execution = { network_hosts: [], file_access: "READ_WRITE" }
export type Catalog = { topics: Topic[]; images: string[] }
export const kinds = { skills: "Skill", servers: "MCP 服务" } as const
export type Kind = keyof typeof kinds
export const categories = Object.keys(kinds) as Kind[]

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

export function outputMode(config?: Config | null) {
  return config?.output_mode ?? "enforce"
}

export function newConfiguration(name: string, description: string, image: string): Config {
  return {
    name,
    description,
    image,
    execution: null,
    max_active: 32,
    deny_input: "",
    deny_output: "",
    output_mode: outputMode(),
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
    !same(current?.resources.templates ?? {}, draft.resources.templates ?? {}) ||
    !same(current?.resources.git, draft.resources.git)
  )
    groups.push("初始文件")
  if (
    !current ||
    current.image !== draft.image ||
    (current.model ?? "") !== (draft.model ?? "") ||
    current.max_active !== draft.max_active
  )
    groups.push("运行设置")
  if ((current?.deny_input ?? "") !== draft.deny_input) groups.push("输入护栏")
  if (!same(current?.relevance ?? null, draft.relevance ?? null)) groups.push("提问相关性")
  if (!same(current?.execution ?? null, draft.execution)) groups.push("执行护栏")
  if ((current?.deny_output ?? "") !== draft.deny_output || outputMode(current) !== outputMode(draft))
    groups.push("输出护栏")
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
    if (!s.helper || !resources.helpers.some((h) => h.id === s.helper))
      return s.name + " 需要绑定换票程序。"
    if (!s.tools.length || s.tools.some((tool) => !/^[\w.-]{1,128}$/.test(tool)))
      return "请输入工具名称，仅允许英文、数字、点、短横线和下划线。"
    if (!/^(https:\/\/[^@/?#\s]+|http:\/\/127\.0\.0\.1(:\d+)?)(\/[^?#\s]*)?$/.test(s.endpoint))
      return "请填写有效的服务地址。"
  }
  if (resources.skills.some((s) => !s.files["SKILL.md"]?.trim()))
    return "每个 Skill 的根目录都需要非空的 SKILL.md。"
  if (resources.helpers.some((h) => !h.content.trim())) return "请上传或输入换票程序。"
  const bytes = [
    ...resources.skills.flatMap((s) => Object.values(s.files)),
    ...resources.helpers.map((h) => h.content),
  ]
  const templates = Object.values(resources.templates ?? {})
  if (templates.length > 256) return "初始文件最多 256 个。"
  const git = resources.git
  if (git) {
    if (templates.length) return "本地上传和 Git 仓库只能选择一种。"
    if (
      !/^https:\/\/[a-zA-Z0-9.-]+(:[0-9]{1,5})?(\/[a-zA-Z0-9._~-]+)+\/?$/.test(git.url) ||
      !URL.canParse(git.url) ||
      new URL(git.url).port === "0" ||
      /\/\.{1,2}(\/|$)/.test(git.url)
    )
      return "请填写不含凭据、参数或片段的 HTTPS 仓库地址。"
    if (
      /^-|\.\.|\.$/.test(git.branch) ||
      git.branch
        .split("/")
        .some(
          (part) => !/^[\p{L}\p{N}_.+-]+$/u.test(part) || part.startsWith(".") || part.endsWith(".lock"),
        )
    )
      return "请填写有效的 Git 分支名称。"
  }
  if (bytes.some((text) => text.length > 1048576)) return "单个文本资源限 1048576 个字符。"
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
  if (!files.length || files.length > 256) throw new Error("目录应包含 1 至 256 个文本文件。")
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

function newProgramId(resources: Resources, audience: string) {
  const base = audience.slice(0, 110) + "-helper"
  let id = base
  for (let n = 2; resources.helpers.some((h) => h.id === id); n++) id = base + "-" + n
  return id
}

export function sameProgram(a: Helper | undefined, b: Helper) {
  return a?.filename === b.filename && a.content === b.content
}

// Resolve the existing grants against the directory without granting new tools.
export function syncServices(resources: Resources, registry: Resources) {
  const differences: string[] = []
  const servers = resources.servers.flatMap((s) => {
    const current = registry.servers.find((r) => r.audience === s.audience)
    const tools = s.tools.filter((t) => current?.tools.includes(t))
    if (!current || !tools.length) {
      differences.push(s.audience + " · 移除服务及授权（" + s.tools.join("、") + "）")
      return []
    }
    const removed = s.tools.filter((t) => !tools.includes(t))
    if (removed.length) differences.push(s.audience + " · 取消授权 " + removed.join("、"))
    if (s.endpoint !== current.endpoint) differences.push(s.audience + " · 地址改为 " + current.endpoint)
    if (s.name !== current.name) differences.push(s.audience + " · 更名为 " + current.name)
    const before = resources.helpers.find((h) => h.id === s.helper)
    const after = registry.helpers.find((h) => h.id === current.helper)
    if (!same(before, after))
      differences.push(s.audience + " · 更新认证程序为 " + (after?.name ?? "未绑定换票程序"))
    return [{ ...current, tools }]
  })
  const helpers = registry.helpers.filter((h) => servers.some((s) => s.helper === h.id))
  return { differences, resources: { ...resources, servers, helpers } }
}

// Save a service and its credential program in a single directory revision.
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

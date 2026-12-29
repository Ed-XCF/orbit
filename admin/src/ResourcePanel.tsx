import { Input } from "@/components/ui/input"
import { Textarea } from "@/components/ui/textarea"
import { NativeSelect } from "@/components/ui/native-select"
import { Button } from "@/components/ui/button"
import { useEffect, useRef, useState } from "react"
import {
  ChevronDown,
  KeyRound,
  FileText,
  FolderUp,
  Info,
  Pencil,
  Plus,
  Trash2,
  Waypoints,
} from "lucide-react"
import {
  categories,
  idPattern,
  kinds,
  readSkill,
  resourceErrors,
  same,
  syncServices,
  withService,
  type Config,
  type Helper,
  type Kind,
  type Resources,
  type Server,
  type Skill,
} from "./model"
import { Dialog, Empty, Field, Problem, ResourceIcon, SearchField, message } from "./ui"

type Row = { id: string; name: string; summary: string } & (
  { kind: "skills"; data: Skill; program?: never } | { kind: "servers"; data: Server; program?: Helper }
)
type Edit = { kind: Kind; row?: Row; remove?: boolean }
type Props = {
  config: Config
  live: Config | null
  save: (config: Config) => Promise<void>
  registry: Resources
}
function rows(resources: Resources): Row[] {
  const { skills, servers, helpers } = resources
  return [
    ...skills.map((s) => ({
      kind: "skills" as const,
      data: s,
      id: s.id,
      name: s.name,
      summary: Object.keys(s.files).length + " 个文件",
    })),
    ...servers.map((s) => ({
      kind: "servers" as const,
      data: s,
      id: s.audience,
      name: s.name,
      summary: s.tools.length + " 个工具",
      program: helpers.find((h) => h.id === s.helper),
    })),
  ]
}

export function ResourcePanel({ registry, config, live, save }: Props) {
  const [filter, select] = useState<Kind | "all">("all")
  const [query, search] = useState("")
  const [edit, setEdit] = useState<Edit | null>(null)
  const [menu, toggle] = useState(false)
  const actions = useRef<HTMLDivElement>(null)
  const { resources } = config
  const all = rows(resources)
  const publishedRows = live ? rows(live.resources) : []
  const items = all.filter(
    (r) =>
      (filter === "all" || filter === r.kind) &&
      [r.name, r.id, r.program?.name, r.program?.filename]
        .join(" ")
        .toLowerCase()
        .includes(query.trim().toLowerCase()),
  )
  useEffect(() => {
    if (!menu) return
    function dismiss(e: PointerEvent) {
      if (!actions.current?.contains(e.target as Node)) toggle(false)
    }
    function esc(e: KeyboardEvent) {
      if (e.key === "Escape") toggle(false)
    }
    document.addEventListener("pointerdown", dismiss)
    document.addEventListener("keydown", esc)
    return () => {
      document.removeEventListener("pointerdown", dismiss)
      document.removeEventListener("keydown", esc)
    }
  }, [menu])
  async function update(changed: Resources) {
    if (!edit) return
    const { kind, row } = edit
    const validation = resourceErrors(changed)
    if (validation) throw new Error(validation)
    await save({ ...config, resources: changed })
    if (!row) {
      search("")
      if (filter !== "all") select(kind)
    }
  }
  return (
    <section className="resource-area">
      <div className="section-title">
        <h2>
          主题资源<span className="num">{all.length}</span>
        </h2>
        <div className="actions">
          <SearchField value={query} onChange={search} placeholder="搜索资源名称或 ID" />
          <div className="dropdown" ref={actions}>
            <Button aria-expanded={menu} onClick={() => toggle(!menu)}>
              <Plus />
              添加资源
              <ChevronDown size={14} />
            </Button>
            {menu && (
              <div className="choices">
                {categories.map((kind) => (
                  <button
                    key={kind}
                    onClick={() => {
                      toggle(false)
                      setEdit({ kind })
                    }}
                  >
                    <ResourceIcon kind={kind} />
                    <div>
                      {kinds[kind]}
                      <small>
                        {
                          {
                            skills: "技能说明与脚本",
                            servers: "从全局服务中选择并授权工具",
                          }[kind]
                        }
                      </small>
                    </div>
                  </button>
                ))}
              </div>
            )}
          </div>
        </div>
      </div>
      <div className="filters">
        {(["all", ...categories] as const).map((k) => (
          <button key={k} aria-pressed={filter === k} onClick={() => select(k)}>
            {k === "all" ? "全部" : kinds[k]}
            {k !== "all" && <span>{resources[k].length}</span>}
          </button>
        ))}
      </div>
      <div className="resource-table list">
        <div className="tr labels">
          <span>资源名称</span>
          <span>类型</span>
          <span>配置摘要</span>
          <span>状态</span>
          <span>操作</span>
        </div>
        {items.map((row) => {
          const { kind, id, name } = row
          const current = publishedRows.find((r) => r.kind === kind && r.id === id)
          const published = same(current, row)
          const Icon = kind === "skills" ? FileText : Waypoints
          return (
            <div className="tr" key={kind + ":" + id}>
              <button className="resource-link" onClick={() => setEdit({ kind, row })}>
                <ResourceIcon kind={kind} />
                <span className="grow">
                  <strong>{name}</strong>
                  <small>{id}</small>
                </span>
              </button>
              <span className="type">{kinds[kind]}</span>
              <span className="summary">
                <span className="line">
                  <Icon size={15} />
                  {row.summary}
                </span>
                {kind === "servers" && (
                  <span
                    className="line program-name"
                    title={"换票程序 · " + (row.program?.name ?? "未绑定换票程序")}
                  >
                    <KeyRound size={14} />
                    <span>{row.program?.name ?? "未绑定换票程序"}</span>
                  </span>
                )}
              </span>
              <span className={"state " + (published ? "green" : "amber")}>
                <i />
                {published ? "已发布" : current ? "已修改" : "待发布"}
              </span>
              <div className="row-buttons">
                <button
                  aria-label={"编辑 " + name}
                  title="编辑"
                  className="icon"
                  onClick={() => setEdit({ kind, row })}
                >
                  <Pencil />
                </button>
                <button
                  aria-label={"移除 " + name}
                  title="移除"
                  className="icon negative"
                  onClick={() => setEdit({ kind, row, remove: true })}
                >
                  <Trash2 />
                </button>
              </div>
            </div>
          )
        })}
        {!items.length && (
          <Empty>{query ? "没有符合条件的资源" : "暂无资源，点击添加资源开始配置。"}</Empty>
        )}
      </div>
      <div className="footnote">
        <Info size={15} />
        资源修改先保存为草稿，发布后会在新任务中生效。
      </div>
      <InitialFiles config={config} save={save} />
      {edit?.remove ? (
        <Dialog
          title={"移除" + kinds[edit.kind]}
          close={() => setEdit(null)}
          save={() =>
            update(
              edit.kind === "servers"
                ? withService(resources, edit.row?.id)
                : { ...resources, skills: resources.skills.filter((item) => item.id !== edit.row?.id) },
            )
          }
          submit="确认移除"
          danger
        >
          <p>从草稿中移除「{edit.row?.name}」后，已发布的版本仍会保留这项资源。</p>
        </Dialog>
      ) : edit?.kind === "servers" ? (
        <McpEditor
          server={edit.row?.kind === "servers" ? edit.row.data : undefined}
          resources={resources}
          registry={registry}
          close={() => setEdit(null)}
          save={update}
        />
      ) : (
        edit && (
          <SkillEditor
            initial={edit.row?.kind === "skills" ? edit.row.data : undefined}
            resources={resources}
            close={() => setEdit(null)}
            save={update}
          />
        )
      )}
    </section>
  )
}

type EditorProps = {
  save: (resources: Resources) => Promise<void>
  close: () => void
  resources: Resources
}
function SkillEditor({ initial, resources, save, close }: EditorProps & { initial?: Skill }) {
  const [name, setName] = useState(initial?.name ?? "")
  const [id, setId] = useState(initial?.id ?? "")
  const [skill, setSkill] = useState<Skill>(initial ?? { id: "", name: "", files: { "SKILL.md": "" } })
  const [file, choose] = useState("SKILL.md")
  const [error, fail] = useState("")
  const [reading, wait] = useState(false)
  async function upload(files: FileList | null) {
    if (!files?.length) return
    fail("")
    wait(true)
    try {
      const next = await readSkill(Array.from(files))
      setSkill(next)
      choose("SKILL.md")
      if (!id) setId(next.id)
      if (!name) setName(next.name)
    } catch (e) {
      fail(message(e))
    } finally {
      wait(false)
    }
  }
  return (
    <Dialog
      drawer
      title={initial ? "编辑 Skill" : "添加 Skill"}
      close={close}
      disabled={reading}
      save={() => {
        const next = { ...skill, id, name: name.trim() }
        const skills = initial
          ? resources.skills.map((item) => (item.id === initial.id ? next : item))
          : [...resources.skills, next]
        return save({ ...resources, skills })
      }}
    >
      <div className="editor-kind">
        <ResourceIcon kind="skills" />
        <div>
          <strong>Skill 目录</strong>
          <small>技能说明和脚本按原目录结构只读分发。</small>
        </div>
      </div>
      <label className="upload">
        <input
          type="file"
          aria-label="导入 Skill 目录"
          {...{ webkitdirectory: "", multiple: true }}
          onChange={(e) => {
            void upload(e.target.files)
            e.target.value = ""
          }}
        />
        <FolderUp />
        <strong>{reading ? "正在读取…" : "导入 Skill 目录"}</strong>
        <small>包含 SKILL.md 的 UTF-8 文本目录</small>
      </label>
      {error && <Problem text={error} />}
      <Field
        label="资源名称"
        required
        value={name}
        maxLength={96}
        placeholder="例如 发票核验"
        onChange={(e) => setName(e.target.value)}
      />
      <Field
        label="资源 ID"
        value={id}
        required
        readOnly={!!initial}
        pattern={idPattern}
        title="小写英文、数字、短横线或下划线"
        placeholder="invoice-check"
        onChange={(e) => setId(e.target.value)}
        hint="仅限小写英文、数字、短横线和下划线。"
      />
      <label className="field">
        <span>目录文件（{Object.keys(skill.files).length}）</span>
        <NativeSelect value={file} onChange={(e) => choose(e.target.value)}>
          {Object.keys(skill.files).map((f) => (
            <option key={f}>{f}</option>
          ))}
        </NativeSelect>
      </label>
      <label className="field">
        <span>文件内容</span>
        <Textarea
          className="font-mono text-sm"
          spellCheck={false}
          rows={7}
          required={file === "SKILL.md"}
          placeholder="输入 SKILL.md 内容，或导入完整目录"
          value={skill.files[file]}
          onChange={(e) => setSkill({ ...skill, files: { ...skill.files, [file]: e.target.value } })}
        />
      </label>

      <small>请勿上传真实令牌、密钥或其他凭证。主题资源总计不超过 8 MiB。</small>
    </Dialog>
  )
}

function McpEditor({
  server,
  save,
  close,
  resources,
  registry,
}: EditorProps & { server?: Server; registry: Resources }) {
  const available = registry.servers.filter(
    (s) => !resources.servers.some((v) => v !== server && v.audience === s.audience),
  )
  const [id, select] = useState(server?.audience ?? "")
  const current = available.find((s) => s.audience === id)
  const [tools, allow] = useState(server?.tools.filter((t) => current?.tools.includes(t)) ?? [])
  const [query, search] = useState("")
  const [expanded, expand] = useState(false)
  const trigger = useRef<HTMLButtonElement>(null)
  const options =
    current?.tools.filter((t) => t.toLowerCase().includes(query.trim().toLowerCase())) ?? []
  return (
    <Dialog
      drawer
      title={server ? "编辑 MCP 服务" : "添加 MCP 服务"}
      close={close}
      disabled={!current || !tools.length}
      save={async () => {
        if (!current) return
        const servers = withService(resources, server?.audience, { ...current, tools }).servers
        const synced = syncServices({ ...resources, servers }, registry)
        if (syncServices(resources, registry).differences.length)
          throw new Error("请先在主题页查看 MCP 服务变更并同步到草稿。")
        await save(synced.resources)
      }}
    >
      {available.length ? (
        <label className="field">
          <span>选择服务</span>
          <NativeSelect
            required
            value={id}
            disabled={!!server && !!current}
            onChange={(e) => {
              select(e.target.value)
              allow([])
              search("")
              expand(false)
            }}
          >
            <option value="">请选择 MCP 服务</option>
            {available.map((s) => (
              <option key={s.audience} value={s.audience}>
                {s.name} · {s.audience}
              </option>
            ))}
          </NativeSelect>
        </label>
      ) : (
        <div className="hint">没有可添加的服务。请先在「MCP 服务」注册。</div>
      )}
      {current && (
        <>
          <div className="grid gap-1 rounded-lg bg-muted px-3 py-2 text-xs text-muted-foreground">
            <span>{current.endpoint}</span>
            <span>
              认证　{registry.helpers.find((h) => h.id === current.helper)?.name ?? "未绑定换票程序"}
            </span>
          </div>
          <div
            role="group"
            aria-label="允许的工具"
            className="grid min-w-0 gap-2"
            onKeyDown={(e) => {
              if (expanded && e.key === "Escape") {
                e.preventDefault()
                expand(false)
                trigger.current?.focus()
              }
            }}
          >
            <div className="flex items-center justify-between">
              <strong>允许的工具</strong>
              <span className="text-xs text-muted-foreground">
                已选 {tools.length} / {current.tools.length}
              </span>
            </div>
            <Button
              type="button"
              variant="outline"
              ref={trigger}
              aria-label="选择允许的工具"
              aria-expanded={expanded}
              className="w-full min-w-0 justify-between"
              onClick={() => {
                search("")
                expand(!expanded)
              }}
            >
              <span className="truncate">{tools.length ? tools.join("、") : "请选择工具"}</span>
              <ChevronDown className={expanded ? "rotate-180" : ""} />
            </Button>
            {expanded && (
              <div className="grid min-w-0 gap-1 rounded-lg border bg-background p-2 shadow-md">
                <div className="flex items-center gap-2">
                  <Input
                    autoFocus
                    type="search"
                    aria-label="搜索工具"
                    placeholder="搜索工具"
                    value={query}
                    onChange={(e) => search(e.target.value)}
                    onKeyDown={(e) => {
                      if (e.key === "Enter") e.preventDefault()
                    }}
                  />
                  <Button type="button" size="xs" variant="ghost" onClick={() => allow([])}>
                    清空
                  </Button>
                </div>
                <div className="grid max-h-52 gap-1 overflow-y-auto">
                  {options.map((tool) => (
                    <label
                      className="flex cursor-pointer items-center gap-3 rounded-md px-3 py-2 hover:bg-muted has-checked:bg-accent has-checked:text-accent-foreground"
                      key={tool}
                    >
                      <input
                        className="shrink-0"
                        type="checkbox"
                        checked={tools.includes(tool)}
                        onChange={(e) =>
                          allow(e.target.checked ? [...tools, tool] : tools.filter((t) => t !== tool))
                        }
                      />
                      <code className="break-all">{tool}</code>
                    </label>
                  ))}
                  {!options.length && <small>没有匹配的工具</small>}
                </div>
              </div>
            )}
            <small>至少选择一个工具。服务新增工具后，需在主题中单独授权。</small>
          </div>
        </>
      )}
    </Dialog>
  )
}

function InitialFiles({ config, save }: Pick<Props, "config" | "save">) {
  const files = config.resources.templates ?? {}
  const [draft, edit] = useState<Record<string, string> | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, fail] = useState("")
  async function upload(input: HTMLInputElement) {
    const selected = Array.from(input.files ?? [])
    input.value = ""
    setBusy(true)
    fail("")
    try {
      const next = { ...draft }
      if (selected.reduce((n, f) => n + f.size, 0) > 8388608) throw new Error("上传文件总计不能超过 8 MiB。")
      for (const file of selected) {
        const path = (file.webkitRelativePath || file.name).normalize("NFC")
        if (Object.hasOwn(next, path)) throw new Error(path + " 已存在，请先移除再上传。")
        const data = await new Promise<string>((resolve, reject) => {
          const reader = new FileReader()
          reader.onload = () => resolve(String(reader.result).split(",")[1])
          reader.onerror = () => reject(new Error("读取失败，请重新选择文件。"))
          reader.readAsDataURL(file)
        })
        Object.defineProperty(next, path, { value: data, enumerable: true, configurable: true })
      }
      const problem = resourceErrors({ ...config.resources, templates: next })
      if (problem) throw new Error(problem)
      edit(next)
    } catch (e) {
      fail(message(e))
    } finally {
      setBusy(false)
    }
  }
  return (
    <section className="mt-6 space-y-3 border-t pt-4">
      <div className="section-title">
        <div>
          <h2>初始文件<span className="num">{Object.keys(files).length}</span></h2>
          <p className="hint">新建或重建沙箱时复制到 templates/，副本修改仅在当前沙箱保留。</p>
        </div>
        <Button variant="outline" onClick={() => { fail(""); edit(files) }}><FolderUp />管理初始文件</Button>
      </div>
      {Object.keys(files).map((path) => <p className="break-all text-sm" key={path}>{path}</p>)}
      {draft && (
        <Dialog title="管理初始文件" close={() => edit(null)} disabled={busy}
          save={() => save({ ...config, resources: { ...config.resources, templates: draft } })}
          submit="保存草稿">
          <p className="hint">可选多个文件或整个文件夹。最多 256 个初始文件，主题资源总计不超过 8 MiB。</p>
          <div className="flex gap-3">
            {["上传文件", "上传文件夹"].map((label, index) => (
              <label className="cursor-pointer rounded-md border px-3 py-2 text-sm focus-within:ring-2" key={label}>
                {label}
                <input type="file" className="sr-only" multiple disabled={busy}
                  {...(index ? { webkitdirectory: "" } : {})} onChange={(e) => upload(e.currentTarget)} />
              </label>
            ))}
          </div>
          {error && <Problem text={error} />}
          {Object.keys(draft).map((path) => (
            <div className="flex items-center justify-between gap-2 border-b py-2" key={path}>
              <span className="break-all">{path}</span>
              <button type="button" disabled={busy} className="icon negative" aria-label={"移除 " + path}
                onClick={() => { const next = { ...draft }; delete next[path]; edit(next); fail("") }}>
                <Trash2 />
              </button>
            </div>
          ))}
        </Dialog>
      )}
    </section>
  )
}

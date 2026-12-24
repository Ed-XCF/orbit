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
  Upload,
  Waypoints,
} from "lucide-react"
import {
  categories,
  idPattern,
  kinds,
  readSkill,
  readText,
  resourceErrors,
  same,
  sameProgram,
  split,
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
  audiences: string[]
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

export function ResourcePanel({ config, live, save, audiences }: Props) {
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
            <button className="btn primary" aria-expanded={menu} onClick={() => toggle(!menu)}>
              <Plus />
              添加资源
              <ChevronDown size={14} />
            </button>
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
                            servers: "工具授权与换票程序",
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
                    title={"换票程序 · " + (row.program?.name ?? "内置模拟换票")}
                  >
                    <KeyRound size={14} />
                    <span>{row.program?.name ?? "内置模拟换票"}</span>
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
          {edit.row?.program && (
            <p>同时解除与「{edit.row.program.name}」的绑定。其他服务仍在使用的程序会保留。</p>
          )}
        </Dialog>
      ) : edit?.kind === "servers" ? (
        <McpEditor
          server={edit.row?.kind === "servers" ? edit.row.data : undefined}
          resources={resources}
          audiences={audiences}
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
        <select value={file} onChange={(e) => choose(e.target.value)}>
          {Object.keys(skill.files).map((f) => (
            <option key={f}>{f}</option>
          ))}
        </select>
      </label>
      <label className="field">
        <span>文件内容</span>
        <textarea
          className="code"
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
  audiences,
}: EditorProps & { server?: Server; audiences: string[] }) {
  const [name, setName] = useState(server?.name ?? "")
  const [id, setId] = useState(server?.audience ?? "")
  const [endpoint, address] = useState(
    server?.endpoint.startsWith("mock://") ? "" : (server?.endpoint ?? ""),
  )
  const [tools, allow] = useState(server?.tools.join(", ") ?? "")
  const [program, change] = useState(resources.helpers.find((h) => h.id === server?.helper))
  const [error, fail] = useState("")
  const [reading, wait] = useState(false)
  const otherServices = resources.servers.filter(
    (s) => s !== server && program?.id && s.helper === program.id,
  )
  const original = resources.helpers.find((h) => h.id === program?.id)
  const usingSharedFile = !!(program && otherServices.length && sameProgram(original, program))
  const available = audiences.filter(
    (a) => !resources.servers.some((s) => s.audience === a && s !== server),
  )
  async function upload(file?: File) {
    if (!file || !program) return
    fail("")
    wait(true)
    try {
      const content = await readText(file)
      change((current) => current && { ...current, filename: file.name.normalize("NFC"), content })
    } catch (e) {
      fail(message(e))
    } finally {
      wait(false)
    }
  }
  return (
    <Dialog
      drawer
      title={server ? "编辑 MCP 服务" : "添加 MCP 服务"}
      close={close}
      disabled={reading}
      save={() => {
        const next = {
          name: name.trim(),
          audience: id,
          endpoint: endpoint.trim() || "mock://" + id,
          tools: split(tools),
          helper: program?.id ?? "",
        }
        return save(
          withService(
            resources,
            server?.audience,
            next,
            program && {
              ...program,
              name: usingSharedFile && original ? original.name : program.name.trim(),
              filename: program.filename.trim(),
            },
          ),
        )
      }}
    >
      <Field
        label="资源名称"
        required
        value={name}
        maxLength={96}
        placeholder="例如 发票查询服务"
        onChange={(e) => setName(e.target.value)}
      />
      <label className="field">
        <span>目标服务（Audience）</span>
        <select value={id} disabled={!!server} required onChange={(e) => setId(e.target.value)}>
          <option value="">请选择目标服务</option>
          {(server && !available.includes(id) ? [id, ...available] : available).map((a) => (
            <option key={a}>{a}</option>
          ))}
        </select>
        <small>
          {!available.length && !server
            ? "当前没有可用目标，可在全局护栏中添加并发布新目标。"
            : "目标需在全局护栏允许列表中，同一主题内不能重复。"}
        </small>
      </label>
      <Field
        label="服务地址"
        value={endpoint}
        maxLength={512}
        placeholder={"mock://" + (id || "目标服务")}
        onChange={(e) => address(e.target.value)}
        hint="留空使用本地模拟，也可配置不含凭证的 HTTPS 地址。"
      />
      <Field
        label="允许的工具"
        value={tools}
        required
        placeholder="query, list, verify"
        onChange={(e) => allow(e.target.value)}
        hint="多个工具名用逗号分隔。"
      />

      <section className="program-binding">
        <div className="line">
          <KeyRound size={17} />
          <h3>服务认证</h3>
        </div>
        <label className="field">
          <span>换票程序</span>
          <select
            disabled={reading}
            value={program ? program.id || "@new" : ""}
            onChange={(e) => {
              const value = e.target.value
              fail("")
              change(
                value === "@new"
                  ? { id: "", name: "", filename: "exchange.py", content: "" }
                  : resources.helpers.find((h) => h.id === value),
              )
            }}
          >
            <option value="">内置模拟换票</option>
            <option value="@new">新建换票程序</option>
            {resources.helpers.length > 0 && (
              <optgroup label="复用主题内的程序">
                {resources.helpers.map((h) => (
                  <option key={h.id} value={h.id}>
                    {h.name} · {h.id}
                  </option>
                ))}
              </optgroup>
            )}
          </select>
        </label>
        {!program && (
          <small>本地由模拟身份服务为当前 MCP 换票。选择新建或复用程序可随服务一起发布。</small>
        )}
        {program && (
          <>
            {otherServices.length > 0 && (
              <div className="hint">
                「{otherServices.map((s) => s.name).join("、")}
                」也在使用此程序。修改脚本或文件名后，可为当前服务的独立副本命名。
              </div>
            )}
            <div className="pair">
              <Field
                label="换票程序名称"
                required
                readOnly={usingSharedFile}
                value={usingSharedFile ? original?.name : program.name}
                maxLength={96}
                placeholder="例如 企业身份换票"
                onChange={(e) => change({ ...program, name: e.target.value })}
              />
              <Field
                label="文件名"
                disabled={reading}
                required
                value={program.filename}
                maxLength={128}
                onChange={(e) => change({ ...program, filename: e.target.value })}
              />
            </div>
            <label className="upload compact">
              <input
                type="file"
                aria-label="上传程序文件"
                disabled={reading}
                onChange={(e) => {
                  void upload(e.target.files?.[0])
                  e.target.value = ""
                }}
              />
              <Upload />
              <strong>{reading ? "正在读取…" : "上传程序文件"}</strong>
              <small>UTF-8 文本</small>
            </label>
            {error && <Problem text={error} />}
            <label className="field">
              <span>程序内容</span>
              <textarea
                className="code"
                disabled={reading}
                required
                spellCheck={false}
                rows={6}
                placeholder="粘贴换票程序，请勿包含真实密钥或令牌"
                value={program.content}
                onChange={(e) => change({ ...program, content: e.target.value })}
              />
            </label>
            <small>程序随 MCP 服务只读分发。本地仅模拟换票，不运行上传的代码。</small>
          </>
        )}
      </section>
    </Dialog>
  )
}

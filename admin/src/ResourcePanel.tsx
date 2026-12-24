import { useEffect, useRef, useState } from "react"
import {
  ChevronDown,
  FileCode2,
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
  split,
  type Config,
  type Helper,
  type Kind,
  type Resources,
  type Server,
  type Skill,
} from "./model"
import { Dialog, Empty, Field, Problem, ResourceIcon, SearchField, message } from "./ui"

type Row = { kind: Kind; id: string; name: string; summary: string; data: Skill | Server | Helper }
type Edit = { kind: Kind; row?: Row; remove?: boolean }
type Props = {
  config: Config
  live: Config | null
  save: (config: Config) => Promise<void>
  audiences: string[]
}
const keyOf = (r: Row["data"]) => ("audience" in r ? r.audience : r.id)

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
    })),
    ...helpers.map((h) => ({
      kind: "helpers" as const,
      data: h,
      id: h.id,
      name: h.name,
      summary: "已绑定 " + servers.filter((s) => s.helper === h.id).length + " 个服务",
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
  const items = all.filter(
    (r) =>
      (filter === "all" || filter === r.kind) &&
      (r.name + " " + r.id).toLowerCase().includes(query.trim().toLowerCase()),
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
  async function update(value?: Row["data"]) {
    if (!edit) return
    const { kind, row } = edit
    const list = resources[kind]
    const next = row
      ? list.flatMap((item) => (keyOf(item) === row.id ? (value ? [value] : []) : [item]))
      : [...list, value!]
    const changed = { ...resources, [kind]: next }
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
                            servers: "服务地址与工具",
                            helpers: "Token Helper",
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
          const { kind, id, name, data } = row
          const current = live?.resources[kind].find((r) => keyOf(r) === id)
          const published = same(current, data)
          const Icon = { skills: FileText, servers: Waypoints, helpers: FileCode2 }[kind]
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
                <Icon size={15} />
                {row.summary}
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
          save={() => update()}
          submit="确认移除"
          danger
        >
          <p>从草稿中移除「{edit.row?.name}」后，已发布的版本仍会保留这项资源。</p>
        </Dialog>
      ) : (
        edit && (
          <ResourceEditor
            edit={edit}
            save={update}
            close={() => setEdit(null)}
            resources={resources}
            audiences={audiences}
          />
        )
      )}
    </section>
  )
}

type FormProps = {
  edit: Edit
  save: (value: Row["data"]) => Promise<void>
  close: () => void
  resources: Resources
  audiences: string[]
}
function ResourceEditor({ edit: { row, kind }, save, close, resources, audiences }: FormProps) {
  const [name, setName] = useState(row?.name ?? "")
  const [id, setId] = useState(row?.id ?? "")
  const [skill, setSkill] = useState<Skill>(
    row?.kind === "skills" ? (row.data as Skill) : { id: "", name: "", files: { "SKILL.md": "" } },
  )
  const [file, choose] = useState("SKILL.md")
  const [helper, change] = useState<Helper>(
    row?.kind === "helpers"
      ? (row.data as Helper)
      : { id: "", name: "", filename: "exchange.py", content: "" },
  )
  const server = row?.kind === "servers" ? (row.data as Server) : undefined
  const [endpoint, address] = useState(
    server?.endpoint.startsWith("mock://") ? "" : (server?.endpoint ?? ""),
  )
  const [tools, allow] = useState(server?.tools.join(", ") ?? "")
  const [binding, bind] = useState(server?.helper ?? "")
  const [error, fail] = useState("")
  const [reading, wait] = useState(false)
  async function upload(files: FileList | null) {
    if (!files?.length) return
    fail("")
    wait(true)
    try {
      if (kind === "skills") {
        const next = await readSkill(Array.from(files))
        setSkill(next)
        choose("SKILL.md")
        if (!id) setId(next.id)
        if (!name) setName(next.name)
      } else {
        const filename = files[0].name
        change({ ...helper, filename, content: await readText(files[0]) })
      }
    } catch (e) {
      fail(message(e))
    } finally {
      wait(false)
    }
  }
  const used = resources.servers.map((s) => s.audience)
  const available = audiences.filter((a) => !used.includes(a) || a === row?.id)
  const ids = { name: name.trim(), id }
  return (
    <Dialog
      drawer
      title={(row ? "编辑" : "添加") + (kind === "helpers" ? "" : " ") + kinds[kind]}
      close={close}
      disabled={reading}
      save={() => {
        if (kind === "skills") return save({ ...skill, ...ids })
        if (kind === "helpers") return save({ ...helper, ...ids, filename: helper.filename.trim() })
        return save({
          name: ids.name,
          audience: id,
          endpoint: endpoint.trim() || "mock://" + id,
          tools: split(tools),
          helper: binding,
        })
      }}
    >
      <div className="editor-kind">
        <ResourceIcon kind={kind} />
        <div>
          <strong>{{ skills: "Skill 目录", servers: "MCP 服务", helpers: "Token Helper" }[kind]}</strong>
          <small>
            {
              {
                skills: "技能说明和脚本按原目录结构只读分发。",
                servers: "配置服务和允许调用的工具。本地不会连接外部地址。",
                helpers: "换票程序只读分发，本地使用模拟身份服务。",
              }[kind]
            }
          </small>
        </div>
      </div>
      {kind !== "servers" && (
        <label className="upload">
          <input
            type="file"
            aria-label={kind === "skills" ? "导入 Skill 目录" : "上传程序文件"}
            {...(kind === "skills" ? { webkitdirectory: "", multiple: true } : {})}
            onChange={(e) => {
              void upload(e.target.files)
              e.target.value = ""
            }}
          />
          {kind === "skills" ? <FolderUp /> : <Upload />}
          <strong>
            {reading ? "正在读取…" : kind === "skills" ? "导入 Skill 目录" : "上传程序文件"}
          </strong>
          <small>{kind === "skills" ? "包含 SKILL.md 的 UTF-8 文本目录" : "支持 UTF-8 文本脚本"}</small>
        </label>
      )}
      {error && <Problem text={error} />}
      <Field
        label="资源名称"
        required
        value={name}
        maxLength={96}
        placeholder={
          { skills: "例如 发票核验", servers: "例如 发票查询服务", helpers: "例如 企业身份换票" }[kind]
        }
        onChange={(e) => setName(e.target.value)}
      />
      {kind === "servers" ? (
        <>
          <label className="field">
            <span>目标服务（Audience）</span>
            <select value={id} disabled={!!row} required onChange={(e) => setId(e.target.value)}>
              <option value="">请选择目标服务</option>
              {(row && !available.includes(id) ? [id, ...available] : available).map((a) => (
                <option key={a}>{a}</option>
              ))}
            </select>
            <small>
              {!available.length && !row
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
          <label className="field">
            <span>换票程序</span>
            <select value={binding} onChange={(e) => bind(e.target.value)}>
              <option value="">内置模拟换票</option>
              {resources.helpers.map((h) => (
                <option key={h.id} value={h.id}>
                  {h.name}
                </option>
              ))}
            </select>
          </label>
        </>
      ) : (
        <>
          <Field
            label="资源 ID"
            value={id}
            required
            readOnly={!!row}
            pattern={idPattern}
            title="小写英文、数字、短横线或下划线"
            placeholder={kind === "skills" ? "invoice-check" : "enterprise"}
            onChange={(e) => setId(e.target.value)}
            hint="仅限小写英文、数字、短横线和下划线。"
          />
          {kind === "skills" ? (
            <>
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
                  onChange={(e) =>
                    setSkill({ ...skill, files: { ...skill.files, [file]: e.target.value } })
                  }
                />
              </label>
            </>
          ) : (
            <>
              <Field
                label="文件名"
                required
                value={helper.filename}
                maxLength={128}
                onChange={(e) => change({ ...helper, filename: e.target.value })}
              />
              <label className="field">
                <span>程序内容</span>
                <textarea
                  className="code"
                  required
                  spellCheck={false}
                  rows={9}
                  placeholder="粘贴换票程序，不要包含真实密钥或令牌"
                  value={helper.content}
                  onChange={(e) => change({ ...helper, content: e.target.value })}
                />
              </label>
            </>
          )}
          <small>请勿上传真实令牌、密钥或其他凭证。主题资源总计不超过 8 MiB。</small>
        </>
      )}
    </Dialog>
  )
}

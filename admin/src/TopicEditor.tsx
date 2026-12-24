import { useState } from "react"
import {
  Box,
  CalendarClock,
  Check,
  ChevronRight,
  CloudCheck,
  FileClock,
  History,
  Info,
  Layers,
  LoaderCircle,
  Pencil,
  Power,
  RotateCcw,
  Send,
  ShieldCheck,
  SlidersHorizontal,
  UserPlus,
  Users,
} from "lucide-react"
import type { Api } from "./api"
import { changes, images, type Config, type Policies, type Version, type View } from "./model"
import { Dialog, Empty, Field, Problem, SearchField, Status, TopicIcon, message } from "./ui"
import { ResourcePanel } from "./ResourcePanel"

type Actions = { api: Api; reload: () => Promise<void>; notify: (text: string) => void }
type Props = Actions & { detail: View; live: Config | null; policies: Policies }
type Modal =
  "info" | "publish" | "history" | "settings" | "rules" | "discard" | "toggle" | "invite" | "stop"
const tabs = {
  resources: [Layers, "资源配置"],
  members: [Users, "成员管理"],
  settings: [SlidersHorizontal, "运行设置"],
  rules: [ShieldCheck, "主题护栏"],
} as const

export function TopicEditor({ detail, live, api, reload, notify, policies }: Props) {
  const { topic, configuration: cfg, members } = detail
  const {
    topic_id: id,
    active_version: active,
    observe_version: observed,
    enabled,
    has_draft: draft,
    revision,
  } = topic
  const [tab, setTab] = useState<keyof typeof tabs>("resources")
  const [modal, open] = useState<Modal | null>(null)
  const [user, selectUser] = useState<{ user_id: string; enabled: boolean } | null>(null)
  const [restore, setRestore] = useState<Version | null>(null)
  const [filter, setFilter] = useState("")
  const close = () => {
    open(null)
    selectUser(null)
    setRestore(null)
  }
  async function run(action: Promise<void>, text: string) {
    await action
    await reload()
    notify(text)
  }
  const save = (config: Config) => run(api.draft(id, config, revision), "已保存草稿，发布后生效")
  const currentRule = policies.versions.find((p) => p.version === policies.active_version)!
  const audiences = currentRule.audiences
  const excluded = cfg.resources.servers.filter((s) => !audiences.includes(s.audience))
  const visible = members.filter((m) => m.user_id.toLowerCase().includes(filter.toLowerCase()))
  return (
    <>
      <div className="heading">
        <div className="identity">
          <TopicIcon topic={topic} />
          <div className="grow">
            <div className="headline">
              <h1>{cfg.name}</h1>
              <Status topic={topic} />
              {active && <span className="version">v{active}</span>}
              <button
                className="icon mini"
                aria-label="编辑基本信息"
                title="编辑基本信息"
                onClick={() => open("info")}
              >
                <Pencil />
              </button>
            </div>
            <p>{cfg.description || id}</p>
          </div>
        </div>
        <div className="actions">
          <button className="btn" onClick={() => open("history")}>
            <History />
            版本记录
          </button>
          <button className="btn primary" onClick={() => open("publish")}>
            <Send />
            发布版本
          </button>
        </div>
      </div>
      <nav className="tabs">
        {(Object.keys(tabs) as (keyof typeof tabs)[]).map((k) => {
          const [Icon, text] = tabs[k]
          return (
            <button key={k} aria-current={tab === k ? "page" : undefined} onClick={() => setTab(k)}>
              <Icon />
              {text}
              {k === "members" && <span className="num">{topic.member_count}</span>}
            </button>
          )
        })}
      </nav>
      {draft && (
        <div className="banner">
          <CloudCheck size={18} />
          草稿已保存，{active ? "发布后生效" : "首次发布后可启用主题"}。
          {active && <button onClick={() => open("discard")}>放弃草稿</button>}
        </div>
      )}
      {observed && (
        <div className="banner observe">
          <Info size={18} />
          正在观察 v{observed} 的护栏，v{active} 继续生效。
          <button onClick={() => open("stop")}>停止观察</button>
        </div>
      )}
      {excluded.length > 0 && (
        <div className="problem">
          全局护栏尚未允许 {excluded.map((s) => s.audience).join("、")}，请先调整服务或全局策略。
        </div>
      )}
      {tab === "resources" && (
        <ResourcePanel config={cfg} live={live} save={save} audiences={audiences} />
      )}
      {tab === "members" && (
        <>
          <div className="section-title">
            <div>
              <h2>成员管理</h2>
              <p>成员与企业用户 ID 关联，授权和停用立即生效。</p>
            </div>
            <button className="btn primary" onClick={() => open("invite")}>
              <UserPlus />
              添加成员
            </button>
          </div>
          <div className="toolbar">
            <SearchField value={filter} onChange={setFilter} placeholder="搜索用户 ID" />
          </div>
          <div className="list members">
            {visible.map((m) => (
              <div key={m.user_id}>
                <span className="avatar">{m.user_id[0].toUpperCase()}</span>
                <strong className="grow">{m.user_id}</strong>
                <span className={"badge " + (m.enabled ? "green" : "gray")}>
                  <i />
                  {m.enabled ? "已授权" : "已停用"}
                </span>
                <button className="text" onClick={() => selectUser(m)}>
                  {m.enabled ? "停用" : "恢复授权"}
                </button>
              </div>
            ))}
            {!visible.length && <Empty>{filter ? "未找到匹配成员" : "还未授权任何成员"}</Empty>}
          </div>
        </>
      )}
      {tab === "settings" && (
        <>
          <div className="section-title">
            <h2>运行设置</h2>
            <button className="btn" onClick={() => open("settings")}>
              <Pencil />
              编辑设置
            </button>
          </div>
          <dl className="facts">
            <dt>主题 ID</dt>
            <dd>{id}</dd>
            <dt>引擎</dt>
            <dd>
              dsh-agent<small>会话创建后固定使用该引擎。</small>
            </dd>
            <dt>沙箱镜像</dt>
            <dd>{cfg.image}</dd>
            <dt>并发任务上限</dt>
            <dd>
              {cfg.max_active}
              <small>
                同时受全局上限 {currentRule.max_active} 和单主题上限 {currentRule.max_per_topic} 约束。
              </small>
            </dd>
            <dt>存储上限</dt>
            <dd>{cfg.max_bytes.toLocaleString()} 字节</dd>
            <dt>用户记忆</dt>
            <dd>
              自动提取<small>按主题和用户隔离。创建或重建沙箱时加载最新版本。</small>
            </dd>
            <dt>主题状态</dt>
            <dd>
              <Status topic={topic} />
              {active && (
                <button className="text" onClick={() => open("toggle")}>
                  <Power size={15} />
                  {enabled ? "停用主题" : "启用主题"}
                </button>
              )}
            </dd>
          </dl>
        </>
      )}
      {tab === "rules" && (
        <>
          <div className="section-title">
            <div>
              <h2>主题护栏</h2>
              <p>主题与全局策略同时生效。任意一方拒绝时，内容都会被拦截。</p>
            </div>
            <button className="btn" onClick={() => open("rules")}>
              <Pencil />
              编辑护栏
            </button>
          </div>
          <dl className="facts">
            <dt>输入拦截词</dt>
            <dd>{cfg.deny_input || "未设置"}</dd>
            <dt>输出拦截词</dt>
            <dd>{cfg.deny_output || "未设置"}</dd>
            <dt>全局策略</dt>
            <dd>
              <a className="text" href="#policies">
                查看 v{currentRule.version}
                <ChevronRight size={14} />
              </a>
            </dd>
            <dt>允许的 MCP 目标</dt>
            <dd>{audiences.join("、") || "未授权"}</dd>
            <dt>观察版本</dt>
            <dd>{observed ? "v" + observed : "未开启"}</dd>
          </dl>
        </>
      )}
      {(modal === "info" || modal === "settings" || modal === "rules") && (
        <EditConfig mode={modal} close={close} config={cfg} save={save} />
      )}
      {modal === "publish" && (
        <Publish
          close={close}
          config={cfg}
          live={live}
          detail={detail}
          blocked={!!excluded.length}
          publish={(enable, observe) =>
            run(api.publish(id, revision, enable, observe), observe ? "已开启护栏观察" : "已发布新版本")
          }
        />
      )}
      {modal === "history" && (
        <HistoryDialog
          close={close}
          detail={detail}
          load={(version) => api.release(id, version)}
          copy={save}
          choose={(v) => {
            open(null)
            setRestore(v)
          }}
        />
      )}
      {restore && (
        <Dialog
          title={restore.observe ? "观察历史护栏" : "切换生效版本"}
          close={close}
          submit={restore.observe ? "开始观察" : "确认切换"}
          save={() =>
            run(
              api.activate(id, restore.version, enabled, revision),
              restore.observe ? "已开启观察" : "已切换到 v" + restore.version,
            )
          }
        >
          <p>
            {restore.observe
              ? "只观察该版本的护栏，保留当前生效配置。"
              : "将主题资源和护栏切换到 v" +
                restore.version +
                "，结束当前观察。成员名单和启停状态保持不变。"}
          </p>
          {draft && <div className="hint">已保存的草稿会保留，编辑页继续显示草稿内容。</div>}
        </Dialog>
      )}
      {modal === "invite" && (
        <Invite
          close={close}
          existing={members.filter((m) => m.enabled).map((m) => m.user_id)}
          save={(name) => run(api.member(id, name, true), "已授权 " + name)}
        />
      )}
      {user && (
        <Dialog
          title={user.enabled ? "停用成员" : "恢复授权"}
          close={close}
          submit={user.enabled ? "确认停用" : "恢复授权"}
          danger={user.enabled}
          save={() =>
            run(api.member(id, user.user_id, !user.enabled), user.enabled ? "已停用成员" : "已恢复授权")
          }
        >
          <p>
            {user.user_id}{" "}
            {user.enabled
              ? "将立即失去本主题的访问权限，包括历史会话和文件。"
              : "将重新获得本主题的访问权限。"}
          </p>
        </Dialog>
      )}
      {modal === "discard" && (
        <Dialog
          title="放弃草稿"
          close={close}
          danger
          submit="放弃草稿"
          save={() => run(api.discard(id, revision), "已放弃草稿")}
        >
          <p>所有未发布的修改都会被丢弃，编辑页将恢复到 v{active}。</p>
        </Dialog>
      )}
      {modal === "stop" && active && (
        <Dialog
          title="停止观察"
          close={close}
          submit="停止观察"
          save={() => run(api.activate(id, active, enabled, revision), "已停止观察")}
        >
          <p>
            停止记录 v{observed} 的命中情况，保留 v{active}。
          </p>
        </Dialog>
      )}
      {modal === "toggle" && active && (
        <Dialog
          title={enabled ? "停用主题" : "启用主题"}
          danger={enabled}
          close={close}
          submit={enabled ? "确认停用" : "启用主题"}
          save={() =>
            run(
              api.activate(id, observed ?? active, !enabled, revision),
              enabled ? "已停用主题" : "已启用主题",
            )
          }
        >
          <p>
            {enabled
              ? "所有成员将立即失去本主题的访问权限，历史数据仍会保存。"
              : "恢复本主题的成员访问权限，生效版本为 v" + active + "。"}
          </p>
        </Dialog>
      )}
    </>
  )
}

function Invite({
  close,
  save,
  existing,
}: {
  close: () => void
  save: (id: string) => Promise<void>
  existing: string[]
}) {
  const [id, setId] = useState("")
  return (
    <Dialog
      title="添加成员"
      submit="确认授权"
      close={close}
      save={() => {
        if (!id.trim() || existing.includes(id.trim())) throw new Error("请填写尚未授权的用户 ID。")
        return save(id.trim())
      }}
    >
      <Field
        label="企业用户 ID"
        placeholder="输入企业目录中的用户 ID"
        maxLength={128}
        required
        value={id}
        onChange={(e) => setId(e.target.value)}
        hint="本地模拟按 ID 授权，不查询真实企业目录。"
      />
    </Dialog>
  )
}

export function Limits({
  value,
  onChange,
}: {
  value: Pick<Config, "max_bytes" | "max_active">
  onChange: (k: "max_bytes" | "max_active", v: number) => void
}) {
  return (
    <div className="pair">
      {(["max_active", "max_bytes"] as const).map((k) => (
        <Field
          key={k}
          label={k === "max_bytes" ? "存储上限（字节）" : "并发任务上限"}
          type="number"
          value={value[k] || ""}
          required
          min={1}
          max={k === "max_bytes" ? 8388608 : 2147483647}
          onChange={(e) => onChange(k, Number(e.target.value))}
        />
      ))}
    </div>
  )
}
export function Rules({
  value,
  onChange,
}: {
  value: Pick<Config, "deny_input" | "deny_output">
  onChange: (k: "deny_input" | "deny_output", v: string) => void
}) {
  return (
    <>
      {(["deny_input", "deny_output"] as const).map((k) => (
        <Field
          key={k}
          label={k === "deny_input" ? "输入拦截词" : "输出拦截词"}
          value={value[k]}
          maxLength={256}
          placeholder="可留空"
          onChange={(e) => onChange(k, e.target.value)}
        />
      ))}
      <small>每项按一个完整字符串匹配，留空不增加限制。凭证检查始终开启。</small>
    </>
  )
}
function EditConfig({
  config,
  save,
  close,
  mode,
}: {
  config: Config
  save: (c: Config) => Promise<void>
  close: () => void
  mode: "info" | "rules" | "settings"
}) {
  const [cfg, set] = useState(config)
  const update = (key: string, value: string | number) => set({ ...cfg, [key]: value })
  return (
    <Dialog
      title={{ info: "编辑基本信息", settings: "运行设置", rules: "编辑主题护栏" }[mode]}
      save={() => save({ ...cfg, name: cfg.name.trim() })}
      close={close}
    >
      {mode === "info" ? (
        <>
          <Field
            label="主题名称"
            maxLength={96}
            value={cfg.name}
            required
            onChange={(e) => update("name", e.target.value)}
          />
          <label className="field">
            <span>主题描述</span>
            <textarea
              rows={3}
              maxLength={512}
              value={cfg.description}
              onChange={(e) => update("description", e.target.value)}
            />
          </label>
        </>
      ) : mode === "settings" ? (
        <>
          <Field label="引擎" value="dsh-agent" disabled />
          <label className="field">
            <span>沙箱镜像</span>
            <select value={cfg.image} onChange={(e) => update("image", e.target.value)}>
              {images.map((i) => (
                <option key={i}>{i}</option>
              ))}
            </select>
          </label>
          <Limits value={cfg} onChange={update} />
        </>
      ) : (
        <Rules value={cfg} onChange={update} />
      )}
    </Dialog>
  )
}

function Publish({
  config,
  live,
  detail,
  blocked,
  publish,
  close,
}: {
  config: Config
  live: Config | null
  detail: View
  blocked: boolean
  publish: (enable: boolean, observe: boolean) => Promise<void>
  close: () => void
}) {
  const [observe, setObserve] = useState(false)
  const [enabled, setEnabled] = useState(!live || detail.topic.enabled)
  const diff = changes(live, config)
  const v = (detail.versions[0]?.version ?? 0) + 1
  const observing = observe && !!live
  return (
    <Dialog
      title="发布版本"
      close={close}
      save={detail.topic.has_draft ? () => publish(enabled, observing) : undefined}
      submit={observing ? "开始观察" : "确认发布"}
      disabled={!observing && blocked}
    >
      {!detail.topic.has_draft ? (
        <div className="hint">
          当前已发布 v{detail.topic.active_version}
          ，没有待发布的草稿。编辑资源或设置并保存后，即可发布新版本。
        </div>
      ) : (
        <>
          <h3>
            {config.name} · v{v}
          </h3>
          <p>变更范围　{diff.join("、") || "与生效版本一致"}</p>
          <div className="hint">
            {observing
              ? "只记录新护栏的命中情况。资源和设置继续使用当前版本，稍后可从版本记录恢复为草稿再发布。"
              : "资源和设置会在新任务中加载。收紧授权可能会中止不再允许的任务，成员权限保持不变。"}
          </div>
          {live && (
            <label className="check">
              <input
                type="checkbox"
                checked={observe}
                onChange={(e) => {
                  setObserve(e.target.checked)
                  setEnabled(detail.topic.enabled)
                }}
              />
              仅观察护栏
            </label>
          )}
          {!observing && (
            <label className="check">
              <input type="checkbox" checked={enabled} onChange={(e) => setEnabled(e.target.checked)} />
              发布后启用主题
            </label>
          )}
          {!observing && blocked && <Problem text="存在全局护栏未允许的 MCP 目标，请先调整配置。" />}
        </>
      )}
    </Dialog>
  )
}

function HistoryDialog({
  detail,
  load,
  copy,
  choose,
  close,
}: {
  copy: (c: Config) => Promise<void>
  detail: View
  load: (version: number) => Promise<Config>
  choose: (v: Version) => void
  close: () => void
}) {
  const [preview, set] = useState<{ version: Version; config: Config } | null>(null)
  const [loading, busy] = useState(false)
  const [error, fail] = useState("")
  const { topic, versions } = detail
  return (
    <Dialog
      drawer
      title={preview ? "版本详情 · v" + preview.version.version : "版本记录"}
      close={close}
      save={preview ? () => copy(preview.config) : undefined}
      submit={topic.has_draft ? "覆盖现有草稿" : "恢复为草稿"}
    >
      {error && <Problem text={error} />}
      {preview ? (
        <>
          <button type="button" className="text" onClick={() => set(null)}>
            返回版本记录
          </button>
          <ReleaseView config={preview.config} />
        </>
      ) : (
        <>
          {!versions.length && <Empty>尚未发布版本</Empty>}
          {versions.map((v) => {
            const active = v.version === topic.active_version,
              observing = v.version === topic.observe_version
            return (
              <article className="history" key={v.version}>
                <div className="line">
                  <FileClock size={18} />
                  <strong>
                    v{v.version} · {v.name}
                  </strong>
                  {active ? (
                    <span className="badge green">
                      <Check size={13} />
                      当前版本
                    </span>
                  ) : v.observe ? (
                    <span className="badge amber">{observing ? "观察中" : "观察版本"}</span>
                  ) : null}
                </div>
                <small>
                  <CalendarClock size={14} />
                  {v.created_at ? new Date(v.created_at).toLocaleString("zh-CN") : "历史导入"}　{v.image}
                </small>
                <div className="actions">
                  <button
                    type="button"
                    disabled={loading}
                    className="text"
                    onClick={async () => {
                      busy(true)
                      fail("")
                      try {
                        set({ version: v, config: await load(v.version) })
                      } catch (e) {
                        fail(message(e))
                      } finally {
                        busy(false)
                      }
                    }}
                  >
                    {loading && <LoaderCircle className="spinner" size={14} />}查看详情
                  </button>
                  {!active && !observing && (
                    <button className="text" type="button" onClick={() => choose(v)}>
                      <RotateCcw size={14} />
                      {v.observe
                        ? "重新观察"
                        : v.version < (topic.active_version ?? 0)
                          ? "回滚至此版本"
                          : "切换至此版本"}
                    </button>
                  )}
                </div>
              </article>
            )
          })}
        </>
      )}
    </Dialog>
  )
}

function ReleaseView({ config: c }: { config: Config }) {
  return (
    <>
      <h3>{c.name}</h3>
      <p>{c.description}</p>
      <div className="hint">
        {c.image}　并发 {c.max_active}　{c.max_bytes.toLocaleString()} 字节
      </div>
      <div>
        输入拦截词　{c.deny_input || "无"}
        <br />
        输出拦截词　{c.deny_output || "无"}
      </div>
      <h3>
        <Box size={17} /> 资源清单
      </h3>
      {c.resources.skills.map((skill) => (
        <details key={skill.id}>
          <summary>{skill.name} · Skill</summary>
          {Object.entries(skill.files).map(([name, content]) => (
            <div key={name}>
              <small>{name}</small>
              <pre>{content}</pre>
            </div>
          ))}
        </details>
      ))}
      {c.resources.servers.map((s) => (
        <details key={s.audience}>
          <summary>{s.name} · MCP 服务</summary>
          <p>
            {s.audience}　{s.endpoint}
          </p>
          <p>工具　{s.tools.join("、")}</p>
          <p>换票程序　{s.helper || "内置"}</p>
        </details>
      ))}
      {c.resources.helpers.map((h) => (
        <details key={h.id}>
          <summary>{h.name} · 换票程序</summary>
          <small>{h.filename}</small>
          <pre>{h.content}</pre>
        </details>
      ))}
    </>
  )
}

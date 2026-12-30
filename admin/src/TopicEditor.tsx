import { RelevanceEditor, RelevanceSummary } from "./Relevance"
import { Textarea } from "@/components/ui/textarea"
import { NativeSelect } from "@/components/ui/native-select"
import { Button } from "@/components/ui/button"
import { useState } from "react"
import {
  Box,
  CalendarClock,
  Check,
  CloudCheck,
  FileClock,
  History,
  Layers,
  LoaderCircle,
  Pencil,
  Power,
  RotateCcw,
  Send,
  ShieldCheck,
  SlidersHorizontal,
} from "lucide-react"
import type { Api } from "./api"
import {
  defaultExecution,
  changes,
  outputMode,
  syncServices,
  type Resources,
  type Config,
  type Capacity,
  type Version,
  type View,
} from "./model"
import { Dialog, Empty, Field, Problem, Status, TopicIcon, message } from "./ui"
import { ExecutionPanel, ExecutionSummary } from "./ExecutionPanel"
import { ResourcePanel } from "./ResourcePanel"

type Actions = { api: Api; reload: () => Promise<void>; notify: (text: string) => void }
type Props = Actions & {
  images: string[]
  registry: Resources
  detail: View
  live: Config | null
  capacity: Capacity
}
const outputModes = {
  enforce: "强制审核",
  audit: "仅审计",
  off: "关闭",
}
const checks = {
  deny_input: { title: "输入护栏", hint: "命中拦截词时拒绝提交。凭证检查始终生效。" },
  relevance: { title: "提问相关性", hint: "根据服务范围判断是否放行、请用户补充信息或拒绝提问。" },
  deny_output: { title: "输出护栏", hint: "强制审核通过后才交付回答。仅审计或关闭时实时输出。" },
}
type CheckKey = keyof typeof checks
type EditMode = "info" | "settings" | CheckKey
type Modal = "sync" | "publish" | "history" | "discard" | "toggle" | EditMode
const tabs = {
  resources: [Layers, "资源配置"],
  settings: [SlidersHorizontal, "运行设置"],
  rules: [ShieldCheck, "主题护栏"],
} as const

export function TopicEditor({ images, registry, detail, live, api, reload, notify, capacity }: Props) {
  const { topic, configuration: cfg } = detail
  const { topic_id: id, active_version: active, enabled, has_draft: draft, revision } = topic
  const [tab, setTab] = useState<keyof typeof tabs>("resources")
  const [modal, open] = useState<Modal | null>(null)
  const [restore, setRestore] = useState<Version | null>(null)
  const close = () => {
    open(null)
    setRestore(null)
  }
  async function run(action: Promise<void>, text: string) {
    await action
    await reload()
    notify(text)
  }
  const save = (config: Config) => run(api.draft(id, config, revision), "已保存草稿，发布后生效")
  const sync = syncServices(cfg.resources, registry)
  return (
    <>
      <div className="heading">
        <div className="identity">
          <TopicIcon />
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
          <Button variant="outline" onClick={() => open("history")}>
            <History />
            版本记录
          </Button>
          <Button onClick={() => open("publish")}>
            <Send />
            发布版本
          </Button>
        </div>
      </div>
      <nav className="tabs">
        {(Object.keys(tabs) as (keyof typeof tabs)[]).map((k) => {
          const [Icon, text] = tabs[k]
          return (
            <button key={k} aria-current={tab === k ? "page" : undefined} onClick={() => setTab(k)}>
              <Icon />
              {text}
            </button>
          )
        })}
      </nav>
      {draft && (
        <div className="banner">
          <CloudCheck size={18} />
          草稿已保存，{active ? "发布后生效" : "首次发布后自动启用主题"}。
          {active && <button onClick={() => open("discard")}>放弃草稿</button>}
        </div>
      )}
      {sync.differences.length > 0 && (
        <div className="banner flex-wrap">
          MCP 服务目录已变更，当前主题仍保留原配置。
          <button type="button" onClick={() => open("sync")}>
            查看变更
          </button>
        </div>
      )}
      {modal === "sync" && (
        <Dialog
          title="同步 MCP 服务"
          submit="同步到草稿"
          close={close}
          save={() => save({ ...cfg, resources: sync.resources })}
        >
          {sync.differences.map((d) => (
            <p key={d}>{d}</p>
          ))}
          <div className="hint">同步只保留仍可用的工具授权。新工具需手动勾选，发布后生效。</div>
        </Dialog>
      )}
      {tab === "resources" && <ResourcePanel registry={registry} config={cfg} live={live} save={save} />}
      {tab === "settings" && (
        <>
          <div className="section-title">
            <h2>运行设置</h2>
            <Button variant="outline" onClick={() => open("settings")}>
              <Pencil />
              编辑设置
            </Button>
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
            <dt>模型</dt>
            <dd>{cfg.model || "部署默认模型"}</dd>
            <dt>并发沙箱上限</dt>
            <dd>
              {cfg.max_active}
              <small>
                同时受全局上限 {capacity.max_active} 和单主题上限 {capacity.max_per_topic} 约束。
              </small>
            </dd>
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
          <CheckPanel kind="deny_input" config={cfg} open={open} />
          <CheckPanel kind="relevance" config={cfg} open={open} />
          <ExecutionPanel api={api} config={cfg} draft={draft} save={save} />
          <CheckPanel kind="deny_output" config={cfg} open={open} />
        </>
      )}
      {(modal === "info" ||
        modal === "settings" ||
        modal === "deny_input" ||
        modal === "relevance" ||
        modal === "deny_output") && (
        <EditConfig images={images} mode={modal} close={close} config={cfg} save={save} />
      )}
      {modal === "publish" && (
        <Publish
          close={close}
          config={cfg}
          live={live}
          detail={detail}
          blocked={!!sync.differences.length}
          publish={(enable) => run(api.publish(id, revision, enable), "已发布新版本")}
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
          title={"切换生效版本"}
          close={close}
          submit={"确认切换"}
          save={() =>
            run(api.activate(id, restore.version, enabled, revision), "已切换到 v" + restore.version)
          }
        >
          <p>将主题资源和护栏切换到 v{restore.version}。主题启停状态保持不变。</p>
          {draft && <div className="hint">已保存的草稿会保留，编辑页继续显示草稿内容。</div>}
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
      {modal === "toggle" && active && (
        <Dialog
          title={enabled ? "停用主题" : "启用主题"}
          danger={enabled}
          disabled={!enabled && !live?.relevance}
          close={close}
          submit={enabled ? "确认停用" : "启用主题"}
          save={() =>
            run(api.activate(id, active, !enabled, revision), enabled ? "已停用主题" : "已启用主题")
          }
        >
          <p>
            {enabled
              ? "停用期间，业务系统无法使用本主题。已有沙箱到期后回收，历史数据仍会保留。"
              : !live?.relevance
                ? "当前版本缺少提问相关性。请先配置并发布新版本。"
                : "业务系统可再次使用本主题，生效版本为 v" + active + "。"}
          </p>
        </Dialog>
      )}
    </>
  )
}

function Limits({
  value,
  onChange,
}: {
  value: Pick<Config, "max_active">
  onChange: (k: "max_active", v: number) => void
}) {
  return (
    <Field
      label="并发沙箱上限"
      type="number"
      value={value.max_active || ""}
      required
      min={1}
      max={2147483647}
      onChange={(e) => onChange("max_active", Number(e.target.value))}
    />
  )
}

function CheckPanel({
  kind,
  config,
  open,
}: {
  kind: CheckKey
  config: Config
  open?: (kind: CheckKey) => void
}) {
  const { title, hint } = checks[kind]
  return (
    <section className={open && kind !== "deny_input" ? "mt-[30px]" : undefined}>
      {open ? (
        <div className="section-title flex-wrap">
          <div>
            <h2>{title}</h2>
            <p>{hint}</p>
          </div>
          <Button variant="outline" onClick={() => open(kind)}>
            <Pencil />
            编辑{title}
          </Button>
        </div>
      ) : (
        <h3 className="mb-2">{title}</h3>
      )}
      {kind === "relevance" ? (
        <RelevanceSummary value={config.relevance} />
      ) : (
        <dl className="execution-facts">
          {kind === "deny_output" && (
            <>
              <dt>输出模式</dt>
              <dd>{outputModes[outputMode(config)]}</dd>
            </>
          )}
          <dt>{kind === "deny_input" ? "输入拦截词" : "输出拦截词"}</dt>
          <dd className="break-all">{config[kind] || "未设置"}</dd>
        </dl>
      )}
    </section>
  )
}

function EditConfig({
  images,
  config,
  save,
  close,
  mode,
}: {
  images: string[]
  config: Config
  save: (c: Config) => Promise<void>
  close: () => void
  mode: EditMode
}) {
  const [cfg, set] = useState(config)
  const update = (key: string, value: string | number) => set({ ...cfg, [key]: value })
  return (
    <Dialog
      title={
        mode === "info" ? "编辑基本信息" : mode === "settings" ? "运行设置" : "编辑" + checks[mode].title
      }
      disabled={mode === "relevance" && !cfg.relevance?.scope.trim()}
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
            <Textarea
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
          <Field
            label="模型"
            maxLength={128}
            value={cfg.model ?? ""}
            placeholder="部署默认模型"
            pattern="[A-Za-z0-9_.\/\:\-]{0,128}"
            onChange={(e) => update("model", e.target.value)}
          />
          <small>模型应用于新会话。恢复已有会话时沿用创建时的模型。</small>
          <label className="field">
            <span>沙箱镜像</span>
            <NativeSelect value={cfg.image} onChange={(e) => update("image", e.target.value)}>
              {images.map((i) => (
                <option key={i}>{i}</option>
              ))}
            </NativeSelect>
          </label>
          <Limits value={cfg} onChange={update} />
        </>
      ) : mode === "relevance" ? (
        <RelevanceEditor value={cfg.relevance} change={(relevance) => set({ ...cfg, relevance })} />
      ) : (
        <>
          {mode === "deny_output" && (
            <label className="field">
              <span>输出模式</span>
              <NativeSelect
                value={outputMode(cfg)}
                onChange={(event) => update("output_mode", event.target.value)}
              >
                {Object.entries(outputModes).map(([value, label]) => (
                  <option key={value} value={value}>
                    {label}
                  </option>
                ))}
              </NativeSelect>
              <small>
                仅审计会记录命中结果，关闭会跳过输出检查。两种模式均可能直接交付敏感内容。平台强制阻断始终优先。
              </small>
            </label>
          )}
          <Field
            label={mode === "deny_input" ? "输入拦截词" : "输出拦截词"}
            disabled={mode === "deny_output" && outputMode(cfg) === "off"}
            value={cfg[mode]}
            maxLength={256}
            placeholder="可留空"
            onChange={(e) => update(mode, e.target.value)}
          />
          <small>
            按一个完整字符串匹配，留空不增加限制。{mode === "deny_input" && "凭证检查始终开启。"}
          </small>
        </>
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
  publish: (enable: boolean) => Promise<void>
  close: () => void
}) {
  const enabled = !detail.topic.active_version || detail.topic.enabled
  const diff = changes(live, config)
  const v = (detail.versions[0]?.version ?? 0) + 1
  return (
    <Dialog
      title="发布版本"
      close={close}
      save={detail.topic.has_draft ? () => publish(enabled) : undefined}
      submit="确认发布"
      disabled={blocked || !config.relevance?.scope.trim()}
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
            {!detail.topic.active_version
              ? "首次发布后自动启用主题，业务系统即可提交任务。"
              : enabled
                ? "新建或重建的沙箱使用此版本，运行中的沙箱沿用原配置。"
                : "发布后主题保持停用，可在运行设置中启用。"}
          </div>
          {!config.relevance?.scope.trim() && <Problem text="请先在主题护栏中配置提问相关性。" />}
          {blocked && <Problem text="请先同步 MCP 服务目录。" />}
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
            const active = v.version === topic.active_version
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
                  ) : v.draft_only ? (
                    <span className="badge amber">仅可恢复为草稿</span>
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
                  {!active && !v.draft_only && (
                    <button className="text" type="button" onClick={() => choose(v)}>
                      <RotateCcw size={14} />
                      {v.version < (topic.active_version ?? 0) ? "回滚至此版本" : "切换至此版本"}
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
        {c.image}　并发 {c.max_active}
      </div>
      <CheckPanel kind="deny_input" config={c} />
      <CheckPanel kind="relevance" config={c} />
      <h3>执行护栏</h3>
      <ExecutionSummary value={c.execution ?? defaultExecution} />
      <CheckPanel kind="deny_output" config={c} />
      <h3>
        <Box size={17} /> 资源清单
      </h3>
      {c.resources.git && (
        <p className="break-all">
          初始文件 · {c.resources.git.url} · {c.resources.git.branch}
        </p>
      )}
      {Object.keys(c.resources.templates ?? {}).map((path) => (
        <p className="break-all" key={path}>
          初始文件 · {path}
        </p>
      ))}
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
      {c.resources.servers.map((s) => {
        const helper = c.resources.helpers.find((h) => h.id === s.helper)
        return (
          <details key={s.audience}>
            <summary>{s.name} · MCP 服务</summary>
            <p>
              {s.audience}　{s.endpoint}
            </p>
            <p>工具　{s.tools.join("、")}</p>
            {helper ? (
              <>
                <p>换票程序　{helper.name}</p>
                <small>{helper.filename}</small>
                <pre>{helper.content}</pre>
              </>
            ) : (
              <p>未绑定换票程序</p>
            )}
          </details>
        )
      })}
    </>
  )
}

import { useEffect, useState } from "react"
import { ChevronRight, ListFilter, RefreshCw } from "lucide-react"
import type { Api, AuditEvent, AuditPage } from "./api"
import { message, Problem } from "./ui"
import "./audit.css"

const actions: Record<string, string> = {
  SESSION_CREATE: "创建会话",
  SESSION_RESUME: "恢复会话",
  RUN_SUBMIT: "提交任务",
  RUN_QUEUE: "进入队列",
  RUN_START: "开始执行",
  RUN_CANCEL: "取消任务",
  RUN_RECOVER: "任务恢复",
  RUN_FINISH: "任务结束",
  SANDBOX_CREATE: "创建沙箱",
  SANDBOX_INIT: "初始化沙箱",
  SANDBOX_REUSE: "复用沙箱",
  SANDBOX_STOP: "停止沙箱内任务",
  SANDBOX_RESUME: "恢复沙箱",
  SANDBOX_DESTROY: "销毁沙箱",
  TICKET_VERIFY: "换票身份核验",
  INPUT_CHECK: "输入检查",
  EXECUTION_CHECK: "执行检查",
  OUTPUT_CHECK: "输出检查",
  OUTPUT_RECHECK: "输出复查",
  OUTPUT_DELIVER: "输出交付",
  EXECUTION_SUMMARY: "历史观察汇总",
  TOPIC_CREATE: "创建主题",
  TOPIC_UPDATE: "修改主题",
  TOPIC_PUBLISH: "发布主题",
  TOPIC_SWITCH: "切换版本",
  TOPIC_ENABLE: "启用主题",
  TOPIC_DISABLE: "停用主题",
  DRAFT_SAVE: "保存草稿",
  DRAFT_DISCARD: "丢弃草稿",
  GUARD_UPDATE: "修改护栏",
  RUNTIME_UPDATE: "修改运行设置",
  MCP_UPDATE: "修改 MCP 服务",
  EXCHANGE_UPDATE: "修改换票程序",
  SKILL_UPDATE: "修改 Skill",
  SNAPSHOT_SAVE: "保存快照",
  SNAPSHOT_RESTORE: "恢复快照",
  MEMORY_LOAD: "加载记忆",
  MEMORY_SAVE: "保存记忆",
  ARTIFACT_CREATE: "生成文件",
  ARTIFACT_DOWNLOAD: "下载文件",
}
const results: Record<string, string> = {
  SUCCESS: "成功",
  FAILED: "失败",
  ALLOWED: "放行",
  DENIED: "拒绝",
  OBSERVED: "观察",
  REDACTED: "脱敏",
  UNKNOWN: "未知",
}
const actors: Record<string, string> = {
  BACKEND: "业务后端",
  ORBIT: "Orbit",
  AGENT: "Agent",
  ADMIN: "管理员",
  IDENTITY: "身份服务",
}
const fields = {
  topicId: "主题 ID",
  userId: "用户 ID",
  requestId: "请求 ID",
  sessionId: "会话 ID",
  runId: "任务 ID",
  sandboxId: "沙箱 ID",
  since: "开始时间",
  until: "结束时间",
}

function usePage(api: Api, query: string, refresh = 0) {
  const [page, setPage] = useState<AuditPage>()
  const [error, setError] = useState("")
  useEffect(() => {
    let live = true
    setPage(undefined)
    setError("")
    api
      .audit(new URLSearchParams(query))
      .then((p) => {
        if (live) setPage(p)
      })
      .catch((e) => {
        if (live) setError(message(e))
      })
    return () => {
      live = false
    }
  }, [api, query, refresh])
  return { page, error }
}
function Summary({ event: e }: { event: AuditEvent }) {
  return (
    <>
      <time dateTime={e.occurred_at}>
        {new Date(e.occurred_at).toLocaleString("zh-CN", { hour12: false })}
      </time>
      <strong>{actions[e.action] ?? e.action}</strong>
      <span>
        {e.topic_id ?? "—"} · {e.user_id ?? actors[e.actor ?? ""] ?? "—"}
      </span>
      <b data-result={e.outcome}>{results[e.outcome] ?? e.outcome}</b>
    </>
  )
}
function Details({ event: e }: { event: AuditEvent }) {
  const pairs = {
    请求: e.request_id,
    会话: e.session_id,
    任务: e.run_id,
    沙箱: e.sandbox_id,
    来源: e.source,
    执行方: actors[e.actor ?? ""],
    规则: e.rule,
    主题版本: e.policy_version,
    全局版本: e.guard_version,
    动作: e.action,
    ...e.detail,
  }
  return (
    <dl>
      {Object.entries(pairs).map(
        ([k, v]) =>
          v != null && (
            <div key={k}>
              <dt>{k}</dt>
              <dd>{String(v)}</dd>
            </div>
          ),
      )}
    </dl>
  )
}
function Timeline({ api, run }: { api: Api; run: string }) {
  const [cursor, setCursor] = useState("")
  const [older, setOlder] = useState<AuditEvent[]>([])
  const { page, error } = usePage(
    api,
    new URLSearchParams({ runId: run, cursor: String(cursor) }).toString(),
  )
  if (error) return <Problem text={error} />
  if (!page) return <p>正在读取任务记录…</p>
  const events = [...older, ...page.events]
  return (
    <div className="audit-timeline">
      {page.next_cursor ? (
        <button
          className="text"
          onClick={() => {
            setOlder(events)
            setCursor(page.next_cursor!)
          }}
        >
          加载更早事件
        </button>
      ) : (
        !events.some((e) => e.source === "SANDBOX" && e.action === "EXECUTION_CHECK") && (
          <p>未收到执行证据</p>
        )
      )}
      {events.toReversed().map((e) => (
        <div key={e.event_id}>
          <div className="audit-row">
            <Summary event={e} />
          </div>
          <Details event={e} />
        </div>
      ))}
    </div>
  )
}
export function AuditPanel({ api }: { api: Api }) {
  const [tasks, setTasks] = useState(true)
  const [filter, setFilter] = useState("")
  const [pages, setPages] = useState([""])
  const [refresh, update] = useState(0)
  const params = new URLSearchParams(filter)
  params.set("tasks", String(tasks))
  params.set("cursor", String(pages.at(-1)))
  const { page, error } = usePage(api, params.toString(), refresh)
  function reset() {
    setPages([""])
    update((n) => n + 1)
  }
  return (
    <section className="audit-panel">
      <div className="heading">
        <div>
          <h1>审计中心</h1>
          <p>按任务查看执行过程，或在事件视图查找受理前的拒绝和配置变更。</p>
        </div>
        <button className="btn" onClick={reset}>
          <RefreshCw size={15} />
          刷新记录
        </button>
      </div>
      <nav className="tabs">
        {[true, false].map((mode) => (
          <button
            key={String(mode)}
            aria-current={tasks === mode ? "page" : undefined}
            onClick={() => {
              setTasks(mode)
              reset()
            }}
          >
            {mode ? "任务视图" : "事件视图"}
          </button>
        ))}
      </nav>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          const q = new URLSearchParams()
          for (const [k, value] of new FormData(e.currentTarget)) {
            const v = String(value).trim()
            if (v) q.set(k, k === "since" || k === "until" ? new Date(v).toISOString() : v)
          }
          setFilter(q.toString())
          reset()
        }}
        onReset={() => {
          setFilter("")
          reset()
        }}
      >
        {Object.entries(fields).map(([key, label]) => (
          <label key={key}>
            {label}
            <input
              name={key}
              type={key === "since" || key === "until" ? "datetime-local" : "text"}
              placeholder="全部"
            />
          </label>
        ))}
        {Object.entries({
          actor: ["执行方", actors],
          action: ["动作", actions],
          outcome: ["结果", results],
        } as const).map(([name, [title, options]]) => (
          <label key={name}>
            {title}
            <select name={name}>
              <option value="">全部</option>
              {Object.entries(options).map(([key, value]) => (
                <option key={key} value={key}>
                  {value}
                </option>
              ))}
            </select>
          </label>
        ))}
        <div className="actions">
          <button className="btn primary">
            <ListFilter size={15} />
            查询
          </button>
          <button type="reset" className="text">
            重置
          </button>
        </div>
      </form>
      <p>
        {tasks
          ? "每个任务显示最近一条匹配的事件，展开可查看完整时间线。"
          : "按记录顺序倒序展示，时间使用本地时区。"}
      </p>
      {error ? (
        <Problem text={error} />
      ) : !page ? (
        <p>正在查询…</p>
      ) : page.events.length === 0 ? (
        <p className="audit-empty">暂无匹配记录</p>
      ) : (
        page.events.map((e) => <AuditRow key={e.event_id} api={api} e={e} tasks={tasks} />)
      )}
      <div className="actions">
        <button
          className="btn"
          disabled={pages.length === 1}
          onClick={() => setPages(pages.slice(0, -1))}
        >
          上一页
        </button>
        第 {pages.length} 页
        <button
          className="btn"
          disabled={!page?.next_cursor}
          onClick={() => setPages([...pages, page!.next_cursor!])}
        >
          下一页
        </button>
      </div>
    </section>
  )
}

function AuditRow({ api, e, tasks }: { api: Api; e: AuditEvent; tasks: boolean }) {
  const [open, setOpen] = useState(false)
  return (
    <details onToggle={(event) => setOpen(event.currentTarget.open)}>
      <summary className="audit-row">
        <ChevronRight size={16} />
        <Summary event={e} />
        {tasks && <code>{e.run_id}</code>}
      </summary>
      {tasks ? open && <Timeline api={api} run={e.run_id!} /> : <Details event={e} />}
    </details>
  )
}

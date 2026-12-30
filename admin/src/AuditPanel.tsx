import { useEffect, useState } from "react"
import {
  UserRound,
  ChevronRight,
  Search,
  SlidersHorizontal,
  ListChecks,
  Settings2,
  RefreshCw,
} from "lucide-react"
import type { Api, AuditEvent, AuditPage } from "./api"
import { message, Problem } from "./ui"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { NativeSelect } from "@/components/ui/native-select"
import { Badge } from "@/components/ui/badge"
import { Tabs, TabsList, TabsTrigger, TabsContent } from "@/components/ui/tabs"
import { cn } from "@/lib/utils"

const actions: Record<string, string> = {
  SESSION_CREATE: "创建会话",
  RUN_SUBMIT: "提交任务",
  RUN_QUEUE: "进入队列",
  RUN_START: "开始执行",
  RUN_CANCEL: "取消任务",
  RUN_RECOVER: "任务恢复",
  RUN_FINISH: "任务结束",
  SANDBOX_CREATE: "创建沙箱",
  SANDBOX_INIT: "初始化沙箱",
  SANDBOX_REUSE: "复用沙箱",
  SANDBOX_STOP_REQUEST: "请求回收沙箱",
  SANDBOX_RECYCLE: "沙箱已回收",
  SANDBOX_RESTORE: "重建沙箱",
  SANDBOX_READY: "沙箱就绪",
  SANDBOX_DESTROY: "销毁沙箱",
  USER_ACCESS: "用户授权变更",
  TICKET_ISSUE: "签发连接票据",
  TICKET_REDEEM: "核销连接票据",
  TASK_CANCEL: "请求取消任务",
  SANDBOX_CONFIRM_ABSENT: "确认实例不存在",
  TICKET_VERIFY: "换票身份核验",
  INPUT_CHECK: "输入检查",
  EXECUTION_CHECK: "执行检查",
  OUTPUT_CHECK: "输出检查",
  OUTPUT_DELIVER: "输出交付",
  TOPIC_CREATE: "创建主题",
  TOPIC_UPDATE: "修改主题",
  TOPIC_PUBLISH: "发布主题",
  TOPIC_SWITCH: "切换版本",
  TOPIC_ENABLE: "启用主题",
  TOPIC_DISABLE: "停用主题",
  DRAFT_SAVE: "保存草稿",
  DRAFT_DISCARD: "丢弃草稿",
  CAPACITY_UPDATE: "修改并发上限",
  GUARD_UPDATE: "修改护栏",
  RUNTIME_UPDATE: "修改运行设置",
  MCP_UPDATE: "修改 MCP 服务",
  EXCHANGE_UPDATE: "修改换票程序",
  TEMPLATE_UPDATE: "修改初始文件",
  SKILL_UPDATE: "修改 Skill",
  SNAPSHOT_SAVE: "保存快照",
  SNAPSHOT_RESTORE: "恢复快照",
  MEMORY_LOAD: "加载记忆",
  MEMORY_SAVE: "保存记忆",
}
const results: Record<string, string> = {
  SUCCESS: "成功",
  FAILED: "失败",
  ALLOWED: "放行",
  DENIED: "拒绝",
  REQUESTED: "已发起",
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
const tabs = { TASK: "任务审计", CONFIG: "配置审计", EVENTS: "全部事件" }
type View = keyof typeof tabs
const hints = {
  EVENTS: "按时间查看控制面与沙箱事件。",
  TASK: "展开查看执行时间线或输入拦截详情。",
  CONFIG: "展开查看本次操作的配置变更。",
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
const ruleNames: Record<string, string> = {
  RELEVANCE: "提问相关性",
  CREDENTIAL: "敏感凭证",
  TOPIC: "主题护栏",
}
const decisionNames: Record<string, string> = {
  CLARIFY: "请补充信息",
  DENY: "超出服务范围",
  UNAVAILABLE: "相关性检查不可用",
  ALLOW: "放行",
}
function Outcome({ event: e, final = false }: { event: AuditEvent; final?: boolean }) {
  const status =
    final && !e.run_id
      ? (decisionNames[String(e.detail.decision)] ?? "输入拦截")
      : final && e.detail.delivery === "BLOCKED"
        ? "输出拦截"
        : final || e.action === "RUN_FINISH"
          ? ({ COMPLETED: "已完成", FAILED: "执行失败", CANCELLED: "已取消" } as Record<string, string>)[
              String(e.detail.status)
            ]
          : undefined
  return (
    <Badge
      variant="secondary"
      className={cn(
        "rounded-md px-2",
        ["SUCCESS", "ALLOWED"].includes(e.outcome) && "bg-emerald-50 text-emerald-800",
        (["FAILED", "DENIED"].includes(e.outcome) || status === "执行失败" || status === "输出拦截") &&
          "bg-rose-50 text-rose-800",
      )}
    >
      {status ?? results[e.outcome] ?? e.outcome}
    </Badge>
  )
}
function Summary({ event: e, view }: { event: AuditEvent; view?: View }) {
  return (
    <>
      <time className="text-muted-foreground tabular-nums" dateTime={e.occurred_at}>
        {new Date(e.occurred_at).toLocaleString("zh-CN", { hour12: false })}
      </time>
      <strong>{actions[e.action] ?? e.action}</strong>
      <span className="mr-auto text-muted-foreground">
        {e.topic_id ?? (view === "CONFIG" ? "全局" : "—")} · {e.user_id ?? actors[e.actor ?? ""] ?? "—"}
      </span>
      <Outcome event={e} />
    </>
  )
}
function TaskHeader({ event: e }: { event: AuditEvent }) {
  return (
    <>
      <strong className="text-[15px]">{e.topic_id}</strong>
      <Outcome event={e} final />
      {!e.run_id && e.rule && <span className="text-rose-700">{ruleNames[e.rule] ?? e.rule}</span>}
      <span className="flex items-center gap-1.5 text-muted-foreground max-sm:order-2 max-sm:w-full">
        <UserRound size={14} />
        {e.user_id}
      </span>
      <time className="ml-auto text-xs tabular-nums text-muted-foreground" dateTime={e.occurred_at}>
        {new Date(e.occurred_at).toLocaleString("zh-CN", { hour12: false })}
      </time>
      <span className="order-last grid w-full gap-x-6 gap-y-1 pt-1 text-xs text-muted-foreground sm:pl-7 md:grid-cols-2 xl:grid-cols-[1fr_1fr_auto] xl:grid-rows-2 xl:grid-flow-col">
        {Object.entries(taskFields(e)).map(
          ([label, value]) =>
            value != null && (
              <span key={label} className="flex min-w-0 items-baseline gap-3">
                <span className="shrink-0">{label}</span>
                <code className="font-mono text-slate-600">{value}</code>
              </span>
            ),
        )}
      </span>
    </>
  )
}
const terms: Record<string, string> = {
  REQUEST: "发起请求",
  DECISION: "核验决定",
  STARTED: "已启动",
  PENDING: "待交付",
  BLOCKED: "输出已拦截",
  DELIVERED: "已交付",
  FAILED: "失败",
  CANCELLED: "已取消",
}
const executionNames: Record<string, string> = {
  MCP: "MCP 工具授权",
  CONNECT: "网络访问",
  READ: "文件读取",
  WRITE: "文件写入",
}
function requestId(e: AuditEvent) {
  const subrequest = e.detail.subrequest_id
  return typeof subrequest === "string" && subrequest.trim() ? subrequest : e.request_id
}

function taskSteps(events: AuditEvent[]) {
  const requests = new Map<string, AuditEvent>()
  const paired = new Map<string, AuditEvent>()
  const merged = new Set<string>()
  for (const e of events) {
    if (e.action !== "TICKET_VERIFY") continue
    const id = requestId(e)
    if (!id) continue
    if (e.detail.phase === "REQUEST") requests.set(id, e)
    if (e.detail.phase === "DECISION") {
      const request = requests.get(id)
      if (!request) continue
      paired.set(e.event_id, request)
      merged.add(request.event_id)
      requests.delete(id)
    }
  }
  return events
    .filter((e) => !merged.has(e.event_id))
    .map((event) => ({ event, request: paired.get(event.event_id) }))
}

function TaskStep({
  event: e,
  task,
  request,
}: {
  event: AuditEvent
  task: AuditEvent
  request?: AuditEvent
}) {
  const date = new Date(e.occurred_at)
  const time = date.toLocaleTimeString("zh-CN", { hour12: false })
  const sameDay = date.toDateString() === new Date(task.occurred_at).toDateString()
  const warning = ["DENIED", "FAILED"].includes(e.outcome)
  const blockedDelivery = e.action === "OUTPUT_DELIVER" && e.detail.delivery === "BLOCKED"
  const operation = blockedDelivery
    ? "交付拦截提示"
    : e.action === "EXECUTION_CHECK"
      ? executionNames[String(e.detail.phase ?? e.rule)]
      : undefined
  const version = e.rule === "TOPIC" ? e.policy_version : undefined
  const note = blockedDelivery
    ? String(e.detail.channel ?? "")
    : [
        !operation && e.rule && (ruleNames[e.rule] ?? e.rule),
        version != null && `v${version}`,
        typeof e.detail.probability === "number" &&
          `相关性 ${Number((e.detail.probability * 100).toFixed(2))}%`,
        decisionNames[String(e.detail.decision)],
        e.detail.audience,
        e.detail.tool,
        !request && terms[String(e.detail.phase)],
        e.action !== "RUN_FINISH" && terms[String(e.detail.status)],
        terms[String(e.detail.delivery)],
      ]
        .filter(Boolean)
        .join(" · ")
  return (
    <details className="group/step relative ml-[82px] border-l pl-5 max-sm:ml-[66px] max-sm:pl-3">
      <summary className="mb-0 flex cursor-pointer list-none items-center gap-3 rounded-lg px-2 py-2 hover:bg-slate-50 group-open/step:bg-slate-50 max-sm:flex-wrap max-sm:gap-1.5 [&::-webkit-details-marker]:hidden">
        <time
          dateTime={e.occurred_at}
          title={date.toLocaleString("zh-CN")}
          className="absolute top-2.5 -left-[82px] text-xs tabular-nums text-muted-foreground max-sm:-left-[66px]"
        >
          {!sameDay && (
            <>
              {date.getMonth() + 1}/{date.getDate()}
              <br />
            </>
          )}
          {time}
        </time>
        <span
          className={cn(
            "absolute -left-[5px] top-3.5 size-[9px] rounded-full ring-4 ring-white",
            warning
              ? "bg-rose-500"
              : !["SUCCESS", "ALLOWED"].includes(e.outcome)
                ? "bg-blue-400"
                : "bg-emerald-500",
          )}
        />
        <strong className={cn("sm:w-32", warning && "text-rose-700")}>
          {operation ?? actions[e.action] ?? e.action}
        </strong>
        <Outcome event={e} />
        <span className="text-xs text-muted-foreground sm:w-24">
          {actors[e.actor ?? ""] ?? e.actor ?? e.source}
        </span>
        {note && (
          <span className="min-w-0 text-xs text-slate-600 max-sm:order-last max-sm:w-full">{note}</span>
        )}
        <ChevronRight size={14} className="ml-auto text-slate-400 group-open/step:rotate-90" />
      </summary>
      <div className="grid gap-2 px-2 py-2">
        {request && (
          <>
            <div className="flex items-center gap-2 text-xs">
              发起请求 <Outcome event={request} />{" "}
              {new Date(request.occurred_at).toLocaleString("zh-CN")}
            </div>
            <Details event={request} task={task} />
            <div className="flex items-center gap-2 border-t pt-2 text-xs">
              核验决定 <Outcome event={e} /> {date.toLocaleString("zh-CN")}
            </div>
          </>
        )}
        <Details event={e} task={task} />
      </div>
    </details>
  )
}
function taskFields(e: AuditEvent) {
  return {
    任务: e.run_id,
    会话: e.session_id,
    请求: e.request_id,
    沙箱: e.sandbox_id,
    主题版本: e.policy_version,
  }
}
function Details({ event: e, task }: { event: AuditEvent; task?: AuditEvent }) {
  const common = task && taskFields(task)
  const pairs = {
    ...taskFields(e),
    主题: task && task.topic_id !== e.topic_id ? e.topic_id : undefined,
    用户: task && task.user_id !== e.user_id ? e.user_id : undefined,
    来源: e.source,
    执行方: task ? undefined : actors[e.actor ?? ""],
    规则: e.rule,
    动作: e.action,
    ...e.detail,
  }
  return (
    <dl className="flex flex-wrap gap-x-5 gap-y-1 text-xs empty:hidden">
      {Object.entries(pairs).map(
        ([k, v]) =>
          v != null &&
          (!common || !(k in common) || common[k as keyof typeof common] !== v) && (
            <div key={k} className="flex min-w-0 gap-2">
              <dt className="shrink-0 text-muted-foreground">{k}</dt>
              <dd className="min-w-0 font-mono">{String(v)}</dd>
            </div>
          ),
      )}
    </dl>
  )
}
function Timeline({ api, view, id, task }: { task?: AuditEvent; api: Api; view: View; id: string }) {
  const [cursor, setCursor] = useState("")
  const [older, setOlder] = useState<AuditEvent[]>([])
  const { page, error } = usePage(
    api,
    new URLSearchParams({
      view,
      expand: "true",
      ...(task?.session_id ? { sessionId: task.session_id } : {}),
      ...(task?.sandbox_id ? { sandboxId: task.sandbox_id } : {}),
      ...(task && !task.session_id && task.request_id ? { requestId: task.request_id } : {}),
      [view === "TASK" ? "runId" : "requestId"]: id,
      cursor,
    }).toString(),
  )
  if (error) return <Problem text={error} />
  if (!page) return <p>正在读取关联记录…</p>
  const events = [...older, ...page.events]
  const steps = events.toReversed()
  return (
    <div
      className={cn(
        "audit-timeline text-sm",
        task ? "px-3 py-3 sm:px-6" : "ml-5 mr-3 my-2 border-l-2 pl-4 sm:ml-6 sm:mr-5 sm:pl-6",
      )}
    >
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
        view === "TASK" &&
        !events.some((e) => e.source === "SANDBOX" && e.action === "EXECUTION_CHECK") && (
          <p>未收到执行证据</p>
        )
      )}
      {task
        ? taskSteps(steps).map(({ event, request }) => (
            <TaskStep key={event.event_id} event={event} request={request} task={task} />
          ))
        : steps.map((e) => (
            <div key={e.event_id} className="relative grid gap-1 border-b py-2 last:border-0">
              <span className="absolute -left-[21px] top-4 size-2 rounded-full bg-primary/60 ring-4 ring-white sm:-left-[29px]" />
              <div className="flex flex-wrap items-center gap-x-4 gap-y-1">
                <Summary event={e} />
              </div>
              <Details event={e} task={task} />
            </div>
          ))}
    </div>
  )
}
export function AuditPanel({ api }: { api: Api }) {
  const [view, setView] = useState<View>("TASK")
  const [more, setMore] = useState(false)
  const [filter, setFilter] = useState("")
  const [pages, setPages] = useState([""])
  const [refresh, update] = useState(0)
  const params = new URLSearchParams(filter)
  const advancedCount = [
    "requestId",
    "sessionId",
    "runId",
    "sandboxId",
    "since",
    "until",
    "actor",
  ].filter((key) => params.has(key)).length
  params.set("view", view)
  params.set("cursor", String(pages.at(-1)))
  const { page, error } = usePage(api, params.toString(), refresh)
  function reset() {
    setPages([""])
    update((n) => n + 1)
  }
  return (
    <section className="audit-panel min-w-0">
      <Tabs
        value={view}
        className="gap-4"
        onValueChange={(mode) => {
          setView(mode as View)
          setMore(false)
          setFilter("")
          reset()
        }}
      >
        <div className="flex flex-wrap items-center gap-3">
          <h1 className="text-[22px]">审计中心</h1>
          <TabsList aria-label="审计视图" className="max-sm:order-last max-sm:w-full">
            {(Object.keys(tabs) as View[]).map((mode) => (
              <TabsTrigger key={mode} value={mode} className="px-4 data-[state=active]:text-primary">
                {mode === "TASK" ? <ListChecks /> : <Settings2 />}
                {tabs[mode]}
              </TabsTrigger>
            ))}
          </TabsList>
          <Button variant="outline" className="ml-auto" onClick={reset}>
            <RefreshCw />
            刷新记录
          </Button>
        </div>
        <TabsContent value={view} key={view} className="min-w-0">
          <form
            className="flex flex-wrap items-end gap-3 rounded-xl border bg-slate-50/70 p-3 text-sm"
            key={view}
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
            {Object.entries(fields)
              .filter(
                ([key]) => view !== "CONFIG" || ["topicId", "requestId", "since", "until"].includes(key),
              )
              .map(([key, label]) => (
                <label
                  key={key}
                  className={cn(
                    "grid min-w-0 flex-[1_1_130px] gap-1 text-muted-foreground",
                    !["topicId", "userId"].includes(key) && (more ? "order-2 basis-48" : "hidden"),
                  )}
                >
                  {label}
                  <Input
                    className="min-h-0 bg-white text-foreground text-sm"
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
            } as const)
              .filter(([name]) => view !== "CONFIG" || name === "action")
              .map(([name, [title, options]]) => (
                <label
                  key={name}
                  className={cn(
                    "grid min-w-0 flex-[1_1_120px] gap-1 text-muted-foreground",
                    name === "actor" && (more ? "order-2" : "hidden"),
                  )}
                >
                  {title}
                  <NativeSelect className="min-h-0 bg-white text-foreground" name={name}>
                    <option value="">全部</option>
                    {Object.entries(options)
                      .filter(
                        ([key]) =>
                          name !== "action" ||
                          view === "EVENTS" ||
                          (view === "CONFIG") ===
                            /^(TOPIC|DRAFT|CAPACITY|GUARD|RUNTIME|MCP|EXCHANGE|SKILL|USER|TEMPLATE)_/.test(
                              key,
                            ),
                      )
                      .map(([key, value]) => (
                        <option key={key} value={key}>
                          {value}
                        </option>
                      ))}
                  </NativeSelect>
                </label>
              ))}
            <div className="flex flex-wrap items-center gap-1">
              <Button type="button" variant="ghost" aria-expanded={more} onClick={() => setMore(!more)}>
                <SlidersHorizontal />
                {more ? "收起筛选" : "更多筛选"}
                {!more && advancedCount > 0 && <Badge>{advancedCount}</Badge>}
              </Button>
              <Button type="submit">
                <Search />
                查询
              </Button>
              <Button type="reset" variant="ghost">
                重置
              </Button>
            </div>
            {more && <div className="order-1 w-full border-t" />}
          </form>
          <div className="my-3 flex items-center justify-between gap-2 text-xs text-muted-foreground">
            <span>{hints[view]}</span>
            <span className="shrink-0">本地时间</span>
          </div>
          <div className="overflow-hidden rounded-xl border text-sm shadow-xs [&>p]:p-6">
            {error ? (
              <Problem text={error} />
            ) : !page ? (
              <p>正在查询…</p>
            ) : page.events.length === 0 ? (
              <p className="text-center">暂无匹配记录</p>
            ) : (
              page.events.map((e) => <AuditRow key={e.event_id} api={api} e={e} view={view} />)
            )}
          </div>
          <div className="mt-4 flex items-center justify-end gap-3 text-sm text-muted-foreground">
            <Button
              size="sm"
              variant="outline"
              disabled={pages.length === 1}
              onClick={() => setPages(pages.slice(0, -1))}
            >
              上一页
            </Button>
            第 {pages.length} 页
            <Button
              size="sm"
              variant="outline"
              disabled={!page?.next_cursor}
              onClick={() => setPages([...pages, page!.next_cursor!])}
            >
              下一页
            </Button>
          </div>
        </TabsContent>
      </Tabs>
    </section>
  )
}

function AuditRow({ api, e, view }: { api: Api; e: AuditEvent; view: View }) {
  const id = view === "TASK" ? e.run_id : requestId(e)
  const [open, setOpen] = useState(false)
  return (
    <details
      className="group border-b last:border-0 [overflow-wrap:anywhere]"
      onToggle={(event) => setOpen(event.currentTarget.open)}
    >
      <summary className="mb-0 flex cursor-pointer list-none flex-wrap items-center gap-x-3 gap-y-2 px-4 py-3 hover:bg-slate-50 group-open:bg-slate-50 group-open:border-b [&::-webkit-details-marker]:hidden">
        <ChevronRight
          className="text-muted-foreground transition-transform group-open:rotate-90"
          size={16}
        />
        {view === "TASK" ? (
          <TaskHeader event={e} />
        ) : (
          <>
            <Summary event={e} view={view} />
            {id && <code className="text-xs text-muted-foreground">{id}</code>}
          </>
        )}
      </summary>
      {open &&
        (id ? (
          <Timeline api={api} view={view} id={id} task={view === "TASK" ? e : undefined} />
        ) : (
          <div className="audit-timeline grid gap-2 px-5 py-3 text-sm">
            <Details event={e} />
          </div>
        ))}
    </details>
  )
}

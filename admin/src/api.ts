import type { Catalog, Registry, Config, ExecutionTrial, ExecutionResult, Capacity, View } from "./model"

export function apiFor() {
  async function request<T>(path: string, data?: unknown): Promise<T> {
    const response = await fetch("/admin/" + path, {
      method: data === undefined ? "GET" : "POST",
      redirect: "error",
      cache: "no-store",
      headers: {
        "Content-Type": "application/json",
        "Accept-Language": "zh",
      },
      body: data === undefined ? undefined : JSON.stringify(data),
    }).catch(() => {
      throw new Error("无法连接 Orbit，请检查服务和网络。")
    })
    if (!response.ok) {
      const errors: Record<number, string> = {
        403: "当前账号没有操作权限。",
        404: "未找到配置，请刷新后重试。",
        409: "标识已存在或配置已变更，请检查标识或刷新后重试。",
        413: "上传内容过大，请精简后重试。",
        422: "配置不符合要求，请检查输入、资源路径、服务授权及大小限制。",
        503: "配置存储暂不可用，请稍后重试。",
      }
      throw new Error(errors[response.status] ?? "操作失败，请刷新后确认当前状态。")
    }
    const body = await response.text()
    return (body ? JSON.parse(body) : undefined) as T
  }
  const topic = (id: string) => "topics/" + encodeURIComponent(id)
  return {
    sessions: (after: string) => request<SessionRow[]>("sessions?" + new URLSearchParams({ after })),
    sandboxes: (offset: number) => request<Box[]>("sandboxes?offset=" + offset),
    stop: (id: string) => request<void>("sandboxes/" + encodeURIComponent(id) + "/stop", {}),
    access: (topic_id: string, user_id: string, enabled: boolean) =>
      request<void>("access", { topic_id, user_id, enabled }),
    versions: (topicId: string, userId: string, before?: number) =>
      request<number[]>(
        "memory/versions?" +
          new URLSearchParams({ topicId, userId, ...(before ? { before: String(before) } : {}) }),
      ),
    memory: (topicId: string, userId: string, version: number) =>
      request<string[]>("memory?" + new URLSearchParams({ topicId, userId, version: String(version) })),
    tasks: (id: string, cursor: string) =>
      request<TaskPage>(
        "sessions/" + encodeURIComponent(id) + "/tasks?" + new URLSearchParams({ cursor }),
      ),
    audit: (query: URLSearchParams) => request<AuditPage>("audit?" + query),
    list: () => request<Catalog>("topics"),
    read: (id: string) => request<View>(topic(id)),
    release: (id: string, v: number) => request<Config>(topic(id) + "/releases/" + v),
    draft: (id: string, configuration: Config, revision?: number) =>
      request<void>(topic(id) + "/draft", { revision, configuration }),
    discard: (id: string, revision: number) => request<void>(topic(id) + "/discard", { revision }),
    publish: (id: string, revision: number, enabled: boolean) =>
      request<void>(topic(id) + "/publish", { revision, enabled }),
    activate: (id: string, version: number, enabled: boolean, revision: number) =>
      request<void>(topic(id) + "/active", { version, enabled, revision }),
    registry: () => request<Registry>("mcp"),
    register: (catalog: Registry) => request<void>("mcp", catalog),
    discover: (audience: string, endpoint: string) =>
      request<string[]>("mcp/tools", { audience, endpoint }),
    capacity: () => request<Capacity>("capacity"),
    saveCapacity: (limits: Capacity) => request<void>("capacity", limits),
    testExecution: (trial: ExecutionTrial) => request<ExecutionResult>("execution_test", trial),
  }
}
export type Api = ReturnType<typeof apiFor>

export type AuditEvent = {
  event_id: string
  request_id?: string | null
  topic_id?: string
  user_id?: string
  run_id?: string
  session_id?: string
  sandbox_id?: string
  source?: string
  actor?: string
  action: string
  outcome: string
  rule?: string
  policy_version?: number
  detail: Record<string, string | boolean | number>
  occurred_at: string
}
export type AuditPage = { events: AuditEvent[]; next_cursor?: string }

export type SessionRow = { session_id: string; topic_id: string; user_id: string; enabled: boolean }
export type Box = Omit<SessionRow, "enabled"> & {
  sandbox_id: string
  generation: number
  status: string
  stopped_at?: string
}
export type TaskPage = {
  tasks: {
    started: { task_id: string; generation: number }
    finished?: { status: string; delivery_status: string }
  }[]
  next_cursor?: string
}

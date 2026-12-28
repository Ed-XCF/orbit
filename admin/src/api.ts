import type {
  Catalog,
  Config,
  ExecutionTrial,
  ExecutionResult,
  Observation,
  Policies,
  Policy,
  SampleResult,
  View,
} from "./model"

export function apiFor(token: string, onExpired: () => void) {
  async function request<T>(path: string, data?: unknown): Promise<T> {
    const response = await fetch("/admin/" + path, {
      method: data === undefined ? "GET" : "POST",
      redirect: "error",
      cache: "no-store",
      headers: {
        Authorization: "Bearer " + token,
        "Content-Type": "application/json",
        "Accept-Language": "zh",
      },
      body: data === undefined ? undefined : JSON.stringify(data),
    }).catch(() => {
      throw new Error("无法连接 Orbit，请检查服务和网络。")
    })
    if (!response.ok) {
      if (response.status === 401) onExpired()
      const errors: Record<number, string> = {
        401: "管理员令牌无效，请核对 ORBIT_ADMIN_TOKEN。",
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
    audit: (query: URLSearchParams) => request<AuditPage>("audit?" + query),
    list: () => request<Catalog>("topics"),
    read: (id: string) => request<View>(topic(id)),
    release: (id: string, v: number) => request<Config>(topic(id) + "/releases/" + v),
    draft: (id: string, configuration: Config, revision?: number) =>
      request<void>(topic(id) + "/draft", { revision, configuration }),
    discard: (id: string, revision: number) => request<void>(topic(id) + "/discard", { revision }),
    publish: (id: string, revision: number, enabled: boolean, observe: boolean) =>
      request<void>(topic(id) + "/publish", { revision, enabled, observe }),
    activate: (id: string, version: number, enabled: boolean, revision: number) =>
      request<void>(topic(id) + "/active", { version, enabled, revision }),
    policies: () => request<Policies>("policies"),
    createPolicy: (policy: Policy) => request<void>("policies", policy),
    test: (version: number, sample: { input: string; output: string; audience: string }) =>
      request<SampleResult>("policies/" + version + "/test", sample),
    observations: (version: number, topicId?: string) =>
      request<{ hits: Observation[] }>(
        "execution_observations?version=" +
          version +
          (topicId ? "&topic_id=" + encodeURIComponent(topicId) : ""),
      ),
    testExecution: (version: number, trial: ExecutionTrial) =>
      request<ExecutionResult>("policies/" + version + "/execution_test", trial),
    apply: (version: number, observe_version: number | null, current: Policies) =>
      request<void>("policies/active", {
        version,
        observe_version,
        expected_version: current.active_version,
        expected_observe_version: current.observe_version,
      }),
  }
}
export type Api = ReturnType<typeof apiFor>

export type AuditEvent = {
  event_id: string
  request_id: string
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
  guard_version?: number
  detail: Record<string, string | boolean | number>
  occurred_at: string
}
export type AuditPage = { events: AuditEvent[]; next_cursor?: string }

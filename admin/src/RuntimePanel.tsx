import { NativeSelect } from "@/components/ui/native-select"
import { useEffect, useState } from "react"
import { Button } from "@/components/ui/button"
import type { Api, Box, SessionRow, TaskPage } from "./api"
import { message, Problem } from "./ui"

export function RuntimePanel({ api }: { api: Api }) {
  const [sessions, setSessions] = useState<SessionRow[]>([])
  const [boxes, setBoxes] = useState<Box[]>([])
  const [moreBoxes, setMoreBoxes] = useState(false)
  const [moreSessions, setMoreSessions] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  const [detail, show] = useState<{
    id: string
    memory: string[]
    page: TaskPage
    versions: number[]
    version?: number
    more: boolean
  }>()

  async function run(action: () => Promise<void>) {
    setBusy(true)
    setError("")
    try {
      await action()
    } catch (e) {
      setError(message(e))
    } finally {
      setBusy(false)
    }
  }
  async function loadBoxes(offset = 0) {
    const batch = await api.sandboxes(offset)
    setBoxes((old) => (offset ? [...old, ...batch] : batch))
    setMoreBoxes(batch.length === 100)
  }
  async function loadSessions(after = "") {
    const batch = await api.sessions(after)
    setSessions((old) => (after ? [...old, ...batch] : batch))
    setMoreSessions(batch.length === 100)
  }
  useEffect(() => {
    void run(async () => {
      await loadBoxes()
      await loadSessions()
    })
  }, [api])
  return (
    <div className="stack">
      <h1>沙箱实例</h1>
      {error && <Problem text={error} />}
      {!busy && !boxes.length && <p>暂无沙箱实例</p>}
      {boxes.map((box) => (
        <div className="flex flex-wrap items-center gap-3 rounded-lg bg-muted p-4" key={box.sandbox_id}>
          <div className="min-w-0 grow break-all">
            <strong>
              {box.topic_id} · {box.user_id}
            </strong>
            　第 {box.generation} 代 · {box.status}
            <div className="text-xs text-muted-foreground">
              实例 {box.sandbox_id}　会话 {box.session_id}
            </div>
          </div>
          {!box.stopped_at && (
            <Button
              variant="outline"
              disabled={busy || box.status === "STOPPING"}
              onClick={() => {
                if (window.confirm("回收将终止运行中的任务，并丢弃工作区文件。确认强制回收？"))
                  void run(async () => {
                    await api.stop(box.sandbox_id)
                    await loadBoxes()
                  })
              }}
            >
              强制回收
            </Button>
          )}
        </div>
      ))}
      {moreBoxes && (
        <Button disabled={busy} onClick={() => void run(() => loadBoxes(boxes.length))}>
          更多实例
        </Button>
      )}
      <h1>会话与用户权限</h1>
      <p>权限变更适用于该用户在同一主题下的所有会话。撤权后，已有沙箱到期回收。</p>
      {!busy && !sessions.length && <p>暂无会话</p>}
      {sessions.map((s) => (
        <section key={s.session_id} className="rounded-lg bg-muted p-4">
          <div className="flex flex-wrap items-center gap-3">
            <div className="min-w-0 grow break-all">
              <strong>
                {s.topic_id} · {s.user_id}
              </strong>
              　{s.enabled ? "允许使用" : "已撤权"}
              <div className="text-xs text-muted-foreground">{s.session_id}</div>
            </div>
            <Button
              disabled={busy}
              variant="outline"
              onClick={() =>
                void run(async () => {
                  if (detail?.id === s.session_id) {
                    show(undefined)
                    return
                  }
                  const [page, versions] = await Promise.all([
                    api.tasks(s.session_id, ""),
                    api.versions(s.topic_id, s.user_id),
                  ])
                  const version = versions[0]
                  const memory = version ? await api.memory(s.topic_id, s.user_id, version) : []
                  show({
                    id: s.session_id,
                    page,
                    memory,
                    versions,
                    version,
                    more: versions.length === 100,
                  })
                })
              }
            >
              {detail?.id === s.session_id ? "收起" : "任务与记忆"}
            </Button>
            <Button
              disabled={busy}
              variant="outline"
              onClick={() => {
                if (
                  window.confirm(
                    `确认${s.enabled ? "撤销" : "恢复"} ${s.user_id} 在 ${s.topic_id} 下的使用权限？`,
                  )
                )
                  void run(async () => {
                    await api.access(s.topic_id, s.user_id, !s.enabled)
                    await loadSessions()
                  })
              }}
            >
              {s.enabled ? "撤销权限" : "恢复权限"}
            </Button>
          </div>
          {detail?.id === s.session_id && (
            <div className="mt-4 grid gap-2 break-all text-sm">
              <strong>主题记忆</strong>
              {detail.version && (
                <NativeSelect
                  aria-label="用户记忆版本"
                  value={String(detail.version)}
                  disabled={busy}
                  onChange={(e) => {
                    const version = Number(e.target.value)
                    void run(async () =>
                      show({
                        ...detail,
                        version,
                        memory: await api.memory(s.topic_id, s.user_id, version),
                      }),
                    )
                  }}
                >
                  {detail.versions.map((v) => (
                    <option key={v} value={v}>
                      版本 {v}
                    </option>
                  ))}
                </NativeSelect>
              )}
              {detail.more && (
                <Button
                  disabled={busy}
                  onClick={() =>
                    void run(async () => {
                      const next = await api.versions(s.topic_id, s.user_id, detail.versions.at(-1))
                      show({
                        ...detail,
                        versions: [...detail.versions, ...next],
                        more: next.length === 100,
                      })
                    })
                  }
                >
                  更早版本
                </Button>
              )}
              {detail.memory.join(" · ") || "暂无记忆"}
              <strong>任务记录</strong>
              {!detail.page.tasks.length && "暂无任务"}
              {detail.page.tasks.map(({ started, finished }) => (
                <div key={started.generation + "-" + started.task_id}>
                  第 {started.generation} 代 · {started.task_id} ·{" "}
                  {finished ? finished.status + " / " + finished.delivery_status : "未收到结束记录"}
                </div>
              ))}
              {detail.page.next_cursor && (
                <Button
                  disabled={busy}
                  onClick={() =>
                    void run(async () => {
                      const next = await api.tasks(s.session_id, detail.page.next_cursor!)
                      show({
                        ...detail,
                        page: { ...next, tasks: [...detail.page.tasks, ...next.tasks] },
                      })
                    })
                  }
                >
                  更多任务
                </Button>
              )}
            </div>
          )}
        </section>
      ))}
      {moreSessions && (
        <Button
          disabled={busy}
          onClick={() => void run(() => loadSessions(sessions.at(-1)!.session_id))}
        >
          更多会话
        </Button>
      )}
      {busy && <p role="status">加载中…</p>}
    </div>
  )
}

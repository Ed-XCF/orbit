import { Button } from "@/components/ui/button"
import { Gauge, Pencil } from "lucide-react"
import { useState } from "react"
import type { Api } from "./api"
import type { Capacity } from "./model"
import { Dialog, Field } from "./ui"

const fields = [
  ["max_active", "全局并发上限", "所有主题的任务总数"],
  ["max_per_user", "每用户并发上限", "同一用户跨主题的任务数"],
  ["max_per_topic", "每主题并发上限", "单个主题的任务总数"],
] as const

type Props = {
  api: Api
  capacity: Capacity
  reload: () => Promise<void>
  notify: (text: string) => void
}

export function CapacityPanel({ api, capacity, reload, notify }: Props) {
  const [draft, edit] = useState<Capacity | null>(null)
  return (
    <>
      <div className="heading">
        <div className="identity">
          <span className="topic-icon">
            <Gauge />
          </span>
          <div>
            <h1>并发上限</h1>
            <p>任一上限达到后，暂停接收对应的新任务。同一会话始终串行执行。</p>
          </div>
        </div>
        <Button variant="outline" onClick={() => edit(capacity)}>
          <Pencil />
          编辑上限
        </Button>
      </div>
      <dl className="content-rules limits mt-6">
        {fields.map(([key, label, hint]) => (
          <div key={key}>
            <dt>{label}</dt>
            <dd className="text-2xl tabular-nums">{capacity[key]}</dd>
            <small className="hidden sm:block">{hint}</small>
          </div>
        ))}
      </dl>
      <div className="footnote">各主题还可在「运行设置」中设置更低的并发上限。</div>
      {draft && (
        <Dialog
          title="编辑并发上限"
          submit="保存"
          close={() => edit(null)}
          save={async () => {
            await api.saveCapacity(draft)
            await reload()
            notify("并发上限已更新")
          }}
        >
          {fields.map(([key, label, hint]) => (
            <Field
              key={key}
              label={label}
              hint={hint}
              required
              type="number"
              min={1}
              max={2147483647}
              value={draft[key] || ""}
              onChange={(e) => edit({ ...draft, [key]: Number(e.target.value) })}
            />
          ))}
          <div className="hint">保存后立即生效，正在执行的任务不受影响。</div>
        </Dialog>
      )}
    </>
  )
}

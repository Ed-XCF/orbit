import * as Slider from "@radix-ui/react-slider"
import { Textarea } from "@/components/ui/textarea"
import type { Config } from "./model"

type Policy = NonNullable<Config["relevance"]>

function Band({ policy, change }: { policy: Policy; change?: (p: Policy) => void }) {
  const low = Math.round(policy.clarify_min * 100)
  const high = Math.round(policy.allow_min * 100)
  const background = `linear-gradient(to right, #fb7185 ${low}%, #fbbf24 ${low}% ${high}%, #34d399 ${high}%)`
  return (
    <div className="grid gap-1.5 text-xs tabular-nums">
      {change ? (
        <Slider.Root
          className="relative flex h-6 touch-none select-none items-center"
          min={0}
          max={100}
          step={1}
          minStepsBetweenThumbs={1}
          value={[low, high]}
          onValueChange={([a, b]) =>
            change({
              ...policy,
              clarify_min: Math.max(1, Math.min(a, b - 1)) / 100,
              allow_min: Math.max(2, b) / 100,
            })
          }
        >
          <Slider.Track className="h-1.5 w-full rounded-full" style={{ background }} />
          {["补充信息下限", "放行下限"].map((label) => (
            <Slider.Thumb
              key={label}
              aria-label={label}
              className="block size-4 rounded-full border-2 border-primary bg-background shadow-sm focus-visible:ring-4 focus-visible:ring-ring/30 focus-visible:outline-none"
            />
          ))}
        </Slider.Root>
      ) : (
        <div className="h-1.5 rounded-full" style={{ background }} />
      )}
      <div className="flex flex-wrap justify-between gap-2">
        <span className="text-rose-700">拒绝 &lt; {low}%</span>
        <span className="text-amber-800">
          请补充 {low}% 至不足 {high}%
        </span>
        <span className="text-emerald-700">放行 ≥ {high}%</span>
      </div>
    </div>
  )
}

export function RelevanceSummary({ value }: { value: Config["relevance"] }) {
  return (
    <dl className="execution-facts">
      <dt>服务范围</dt>
      <dd className="whitespace-pre-wrap break-all">
        {value?.scope || <span className="text-amber-700">待配置 · 发布前必填</span>}
      </dd>
      {value && (
        <>
          <dt>相关性阈值</dt>
          <dd>
            <Band policy={value} />
          </dd>
        </>
      )}
    </dl>
  )
}

export function RelevanceEditor({
  value,
  change,
}: {
  value: Config["relevance"]
  change: (value: Policy) => void
}) {
  const policy = value ?? { scope: "", clarify_min: 0.3, allow_min: 0.8 }
  return (
    <section className="grid gap-3">
      <label className="field">
        <span>
          服务范围{" "}
          <span aria-hidden="true" className="text-rose-600">
            *
          </span>
        </span>
        <Textarea
          aria-label="服务范围"
          rows={4}
          maxLength={2048}
          required
          placeholder="例如，仅处理本店订单、物流和退款咨询，包括相关追问。"
          value={policy.scope}
          onChange={(e) => change({ ...policy, scope: e.target.value })}
        />
      </label>
      <div className="text-sm font-medium">相关性阈值</div>
      <Band policy={policy} change={change} />
      <small>仅放行的问题会交给 Agent。决策模型未配置或不可用时，暂停受理并提示稍后重试。</small>
    </section>
  )
}

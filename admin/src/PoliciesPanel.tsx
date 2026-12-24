import { useState } from "react"
import { Check, FlaskConical, Plus, ShieldCheck } from "lucide-react"
import type { Api } from "./api"
import { split, type Policies, type Policy, type SampleResult } from "./model"
import { Dialog, Field, Problem, message } from "./ui"
import { ExecutionPanel, ExecutionFields } from "./ExecutionPanel"
import { Limits, Rules } from "./TopicEditor"

type Props = {
  api: Api
  policies: Policies
  reload: () => Promise<void>
  notify: (text: string) => void
}
type Action = { mode: "apply" | "watch" | "stop" | "test"; version: number }
export function PoliciesPanel({ api, policies, reload, notify }: Props) {
  const { active_version: active, observe_version: watch, versions } = policies
  const [create, open] = useState(false)
  const [action, set] = useState<Action | null>(null)
  const [selected, select] = useState<number | null>(null)
  const policy =
    versions.find((p) => p.version === selected) ?? versions.find((p) => p.version === active)!
  const v = policy.version
  const close = () => set(null)
  const labels = { apply: "启用策略", watch: "开始观察", stop: "停止观察", test: "样本测试" }
  return (
    <>
      <div className="heading">
        <div className="identity">
          <span className="topic-icon">
            <ShieldCheck />
          </span>
          <div>
            <h1>全局护栏</h1>
            <p>全局规则适用于所有主题，凭证检查始终生效。</p>
          </div>
        </div>
        <button className="btn primary" onClick={() => open(true)}>
          <Plus />
          新建策略
        </button>
      </div>
      <section className="policies">
        <div className="policy-list">
          <h3>策略版本</h3>
          {versions.map((rule) => (
            <button
              key={rule.version}
              aria-pressed={rule.version === v}
              onClick={() => select(rule.version)}
            >
              v{rule.version}
              {rule.version === active ? (
                <span className="badge green">
                  <Check size={13} />
                  生效中
                </span>
              ) : rule.version === watch ? (
                <span className="badge amber">观察中</span>
              ) : null}
            </button>
          ))}
        </div>
        <div className="grow">
          <div className="section-title">
            <h2>策略 v{v}</h2>
            <div className="actions">
              <button className="btn" onClick={() => set({ mode: "test", version: v })}>
                <FlaskConical />
                样本测试
              </button>
              {v !== active && (
                <>
                  <button
                    className="btn"
                    onClick={() => set({ mode: v === watch ? "stop" : "watch", version: v })}
                  >
                    {v === watch ? "停止观察" : "开始观察"}
                  </button>
                  <button className="btn primary" onClick={() => set({ mode: "apply", version: v })}>
                    启用策略
                  </button>
                </>
              )}
            </div>
          </div>
          <dl className="facts">
            <dt>输入拦截词</dt>
            <dd>{policy.deny_input || "未设置"}</dd>
            <dt>输出拦截词</dt>
            <dd>{policy.deny_output || "未设置"}</dd>
            <dt>全局并发上限</dt>
            <dd>{policy.max_active}</dd>
            <dt>每用户并发上限</dt>
            <dd>{policy.max_per_user}</dd>
            <dt>每主题并发上限</dt>
            <dd>{policy.max_per_topic}</dd>
          </dl>
          <ExecutionPanel api={api} watch={v === watch ? watch : null} policy={policy} />
        </div>
      </section>
      {create && (
        <PolicyForm
          initial={{ ...policy, version: versions[0].version + 1 }}
          close={() => open(false)}
          save={async (p) => {
            await api.createPolicy(p)
            await reload()
            select(p.version)
            notify("已保存策略，尚未启用")
          }}
        />
      )}
      {action?.mode === "test" ? (
        <Sample api={api} policy={policy} close={close} />
      ) : (
        action && (
          <Dialog
            title={labels[action.mode] + " · v" + action.version}
            close={close}
            submit={labels[action.mode]}
            save={async () => {
              await api.apply(
                action.mode === "apply" ? action.version : active,
                action.mode === "watch" ? action.version : null,
                policies,
              )
              await reload()
              notify("全局策略已更新")
            }}
          >
            <p>
              {action.mode === "apply"
                ? "策略立即作用于全部主题，并结束现有观察。收紧执行权限或资源上限时，超出新范围的在途任务将被停止。"
                : action.mode === "watch"
                  ? "观察会记录输入、执行和输出护栏的命中情况，替换当前观察版本。生效规则保持不变。"
                  : "停止记录观察规则的命中情况。当前生效版本保持不变。"}
            </p>
          </Dialog>
        )
      )}
    </>
  )
}

function PolicyForm({
  initial,
  close,
  save,
}: {
  initial: Policy
  close: () => void
  save: (p: Policy) => Promise<void>
}) {
  const [p, set] = useState(initial)
  const [targets, edit] = useState(p.audiences.join(", "))
  const update = (k: string, value: string | number) => set({ ...p, [k]: value })
  return (
    <Dialog
      drawer
      title={"新建策略 · v" + p.version}
      close={close}
      submit="保存策略"
      save={() => {
        const audiences = split(targets)
        if (audiences.some((a) => !/^[a-z0-9_-]{1,128}$/.test(a) || a === "disabled"))
          throw new Error("目标标识仅支持小写英文、数字、短横线和下划线。disabled 为保留值。")
        return save({ ...p, audiences })
      }}
    >
      <h3>输入与输出护栏</h3>
      <Rules value={p} onChange={update} />
      <h3>执行护栏</h3>
      <Field
        label="允许的 MCP 目标"
        value={targets}
        onChange={(e) => edit(e.target.value)}
        hint="用逗号分隔目标标识。留空禁用所有 MCP 目标。"
      />
      <ExecutionFields value={p.execution} change={(execution) => set({ ...p, execution })} />
      <h3>并发与存储</h3>
      <Limits value={p} onChange={update} />
      <div className="pair">
        {(["max_per_user", "max_per_topic"] as const).map((k) => (
          <Field
            key={k}
            required
            label={k === "max_per_user" ? "每用户并发上限" : "每主题并发上限"}
            type="number"
            min={1}
            max={2147483647}
            value={p[k] || ""}
            onChange={(e) => update(k, Number(e.target.value))}
          />
        ))}
      </div>
      <div className="hint">保存后可以用样本测试策略。明确启用前，当前规则保持不变。</div>
    </Dialog>
  )
}

function Sample({ api, policy, close }: { api: Api; policy: Policy; close: () => void }) {
  const [sample, set] = useState({
    input: "",
    output: "",
    audience: policy.audiences[0] ?? "invoice-mcp",
  })
  const [result, show] = useState<SampleResult>()
  const [error, fail] = useState("")
  const [loading, busy] = useState(false)
  return (
    <Dialog title={"样本测试 · v" + policy.version} close={close} drawer>
      {(["input", "output", "audience"] as const).map((k) => (
        <Field
          key={k}
          label={{ input: "输入样本", output: "输出样本", audience: "MCP 目标" }[k]}
          maxLength={k === "audience" ? 128 : 16384}
          value={sample[k]}
          onChange={(e) => {
            set({ ...sample, [k]: e.target.value })
            show(undefined)
          }}
        />
      ))}
      <button
        className="btn primary"
        type="button"
        disabled={loading || !sample.audience.trim()}
        onClick={async () => {
          busy(true)
          fail("")
          show(undefined)
          try {
            show(await api.test(policy.version, sample))
          } catch (e) {
            fail(message(e))
          } finally {
            busy(false)
          }
        }}
      >
        执行测试
      </button>
      {error && <Problem text={error} />}
      {result && (
        <div className="list results">
          {[
            ["输入", result.input_blocked],
            ["输出", result.output_blocked],
            ["目标", !result.target_allowed],
          ].map(([label, deny]) => (
            <div key={String(label)}>
              <span>{label}</span>
              <span className={"badge " + (deny ? "amber" : "green")}>{deny ? "拦截" : "允许"}</span>
            </div>
          ))}
        </div>
      )}
    </Dialog>
  )
}

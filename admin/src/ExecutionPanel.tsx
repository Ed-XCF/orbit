import { useEffect, useState } from "react"
import { Cpu, Files, FlaskConical, HardDrive, MemoryStick, Pencil, Workflow } from "lucide-react"
import type { Api } from "./api"
import {
  effectiveExecution,
  split,
  type Config,
  type Execution,
  type ExecutionResult,
  type Operation,
  type Observation,
  type Policy,
} from "./model"
import { Dialog, Field, Problem, message } from "./ui"

const access = { NONE: "禁止访问", READ_ONLY: "只读", READ_WRITE: "可读写" }
const action = { DENY: "拒绝操作", STOP: "拒绝并停止任务" }
const operations: Record<Operation, string> = {
  CONNECT: "访问出站域名",
  MCP: "调用 MCP 服务",
  READ: "读取文件",
  WRITE: "写入或删除文件",
  CPU: "CPU 核数",
  MEMORY: "内存用量（MiB）",
  PROCESSES: "进程数",
  FILES: "工作目录文件数",
  STORAGE: "存储用量（字节）",
}

export function ExecutionFields({
  value,
  change,
  global,
}: {
  value: Execution
  change: (p: Execution) => void
  global?: Execution
}) {
  const [hosts, edit] = useState(value.network_hosts.join(", "))
  const excluded = global ? value.network_hosts.filter((h) => !global.network_hosts.includes(h)) : []
  return (
    <>
      <Field
        label="出站域名白名单"
        value={hosts}
        onChange={(e) => {
          edit(e.target.value)
          change({ ...value, network_hosts: split(e.target.value.toLowerCase()) })
        }}
        placeholder="例如 reports.example.com"
        hint="仅填完整域名，用逗号分隔。留空禁止额外出站连接。MCP 服务单独授权。"
      />
      {global && (
        <small className="global-hint">
          全局允许　{global.network_hosts.join("、") || "无额外域名"}
          {excluded.length > 0 && (
            <span>以下域名不在全局范围内，当前不会放行　{excluded.join("、")}</span>
          )}
        </small>
      )}
      <div className="pair">
        <label className="field">
          <span>工作目录权限</span>
          <select
            value={value.file_access}
            onChange={(e) =>
              change({ ...value, file_access: e.target.value as Execution["file_access"] })
            }
          >
            {Object.entries(access).map(([id, label]) => (
              <option key={id} value={id}>
                {label}
              </option>
            ))}
          </select>
          {global && <small>全局　{access[global.file_access]}</small>}
        </label>
        <label className="field">
          <span>违规处理</span>
          <select
            value={value.violation_action}
            onChange={(e) =>
              change({ ...value, violation_action: e.target.value as Execution["violation_action"] })
            }
          >
            {Object.entries(action).map(([id, label]) => (
              <option key={id} value={id}>
                {label}
              </option>
            ))}
          </select>
          {global && <small>全局　{action[global.violation_action]}</small>}
        </label>
      </div>
      <div className="pair">
        {(
          [
            ["cpu_cores", "CPU 核数", 1, 64],
            ["memory_mib", "内存上限（MiB）", 64, 262144],
            ["max_processes", "进程数上限", 1, 4096],
            ["max_files", "工作目录文件数上限", 1, 999],
          ] as const
        ).map(([key, label, min, max]) => (
          <Field
            key={key}
            label={label}
            required
            type="number"
            min={min}
            max={max}
            value={value[key] || ""}
            hint={global ? "全局上限　" + global[key] : undefined}
            onChange={(e) => change({ ...value, [key]: Number(e.target.value) })}
          />
        ))}
      </div>
    </>
  )
}

export function ExecutionSummary({
  value,
  bytes,
  targets,
}: {
  value: Execution
  bytes: number
  targets?: string[]
}) {
  return (
    <div className="execution-summary">
      <dl className="quotas">
        {(
          [
            [Cpu, "CPU", value.cpu_cores + " 核"],
            [MemoryStick, "内存", value.memory_mib + " MiB"],
            [Workflow, "进程数", value.max_processes],
            [Files, "工作目录文件数", value.max_files],
            [
              HardDrive,
              "存储上限",
              bytes % 1048576 === 0 ? bytes / 1048576 + " MiB" : bytes.toLocaleString() + " 字节",
            ],
          ] as const
        ).map(([Icon, label, amount]) => (
          <div key={label}>
            <dt>
              <Icon size={15} />
              {label}
            </dt>
            <dd>{amount}</dd>
          </div>
        ))}
      </dl>
      <dl className="execution-facts">
        <dt>出站域名</dt>
        <dd>{value.network_hosts.join("、") || "禁止额外出站连接"}</dd>
        {targets && (
          <>
            <dt>允许的 MCP 目标</dt>
            <dd>{targets.join("、") || "无"}</dd>
          </>
        )}
        <dt>工作目录权限</dt>
        <dd>{access[value.file_access]}</dd>
        <dt>违规处理</dt>
        <dd>{action[value.violation_action]}</dd>
      </dl>
    </div>
  )
}

type Props = {
  api: Api
  policy: Policy
  config?: Config
  watch?: number | null
  topicId?: string
  draft?: boolean
  save?: (c: Config) => Promise<void>
}

export function ExecutionPanel({ api, policy, config, draft, save, watch, topicId }: Props) {
  const [modal, open] = useState<"edit" | "test" | null>(null)
  const close = () => open(null)
  const value = effectiveExecution(policy.execution, config?.execution ?? null)
  const targets = config
    ? config.resources.servers.map((s) => s.audience).filter((a) => policy.audiences.includes(a))
    : policy.audiences
  const bytes = Math.min(config?.max_bytes ?? policy.max_bytes, policy.max_bytes)
  return (
    <section className="execution-panel">
      <div className="section-title">
        <div>
          <h2>执行护栏</h2>
          <p>
            {config
              ? (draft ? "草稿预览" : "当前配置") +
                " · " +
                (config.execution
                  ? "与全局 v" + policy.version + " 合并后取更严格的限制"
                  : "沿用全局 v" + policy.version + "，存储上限取较小值")
              : "沙箱按策略 v" + policy.version + " 限制网络、文件访问和资源用量。"}
          </p>
        </div>
        <div className="actions">
          <button className="btn" onClick={() => open("test")}>
            <FlaskConical />
            测试执行护栏
          </button>
          {save && (
            <button className="btn" onClick={() => open("edit")}>
              <Pencil />
              编辑执行护栏
            </button>
          )}
        </div>
      </div>
      <ExecutionSummary value={value} bytes={bytes} targets={targets} />
      {watch && <ObservationSummary key={watch} api={api} version={watch} topicId={topicId} />}
      {modal === "edit" && config && save && (
        <ExecutionEditor policy={policy} config={config} save={save} close={close} />
      )}
      {modal === "test" && (
        <ExecutionTest api={api} policy={policy} config={config} draft={draft} close={close} />
      )}
    </section>
  )
}

function ExecutionEditor({
  policy,
  config,
  save,
  close,
}: {
  policy: Policy
  config: Config
  save: (c: Config) => Promise<void>
  close: () => void
}) {
  const [inherit, setInherit] = useState(!config.execution)
  const [limits, change] = useState(config.execution ?? policy.execution)
  const [bytes, setBytes] = useState(config.max_bytes)
  return (
    <Dialog
      drawer
      title="编辑执行护栏"
      close={close}
      save={() => save({ ...config, execution: inherit ? null : limits, max_bytes: bytes })}
    >
      <label className="check">
        <input type="checkbox" checked={inherit} onChange={(e) => setInherit(e.target.checked)} />
        沿用全局执行护栏
      </label>
      <div className="hint">
        {inherit
          ? "除存储上限外，自动跟随全局策略。取消勾选可单独收紧本主题的权限和配额。"
          : "出站域名取交集，工作目录权限和违规处理取更严格的一项，资源上限取较小值。"}
      </div>
      {!inherit && <ExecutionFields value={limits} change={change} global={policy.execution} />}
      <Field
        label="存储上限（字节）"
        required
        type="number"
        min={1}
        max={8388608}
        value={bytes || ""}
        hint={"与运行设置共用，包含会话历史。全局上限 " + policy.max_bytes.toLocaleString() + " 字节。"}
        onChange={(e) => setBytes(Number(e.target.value))}
      />
      <small>本地沙箱模拟资源用量和访问行为。工作目录权限只针对 Agent，历史由引擎单独维护。</small>
    </Dialog>
  )
}

function ExecutionTest({ api, policy, config, draft, close }: Props & { close: () => void }) {
  const [tool, editTool] = useState("")
  const [op, select] = useState<Operation>("CONNECT")
  const [input, edit] = useState("")
  const [result, show] = useState<ExecutionResult>()
  const [error, fail] = useState("")
  const [loading, busy] = useState(false)
  const named = op === "MCP" || op === "CONNECT" || op === "READ" || op === "WRITE"
  const reset = (value: string) => {
    edit(value)
    show(undefined)
    fail("")
  }
  async function test() {
    show(undefined)
    fail("")
    busy(true)
    try {
      show(
        await api.testExecution(policy.version, {
          execution: config?.execution ?? null,
          max_bytes: config?.max_bytes ?? policy.max_bytes,
          tools:
            op === "MCP" && config
              ? Object.fromEntries(config.resources.servers.map((s) => [s.audience, s.tools]))
              : undefined,
          probe: {
            operation: op,
            target: named ? input.trim() : "",
            amount: named ? 0 : Number(input),
            tool: op === "MCP" && config ? tool.trim() : undefined,
          },
        }),
      )
    } catch (e) {
      fail(message(e))
    } finally {
      busy(false)
    }
  }
  return (
    <Dialog drawer title="测试执行护栏" close={close}>
      <div className="hint">
        {config
          ? (draft ? "主题草稿" : "主题配置") + "与全局策略 v" + policy.version + " 合并后测试。"
          : "测试全局策略 v" + policy.version + "。"}
        仅判断是否允许，不会创建任务或访问真实资源。
      </div>
      <label className="field">
        <span>模拟操作</span>
        <select
          disabled={loading}
          value={op}
          onChange={(e) => {
            select(e.target.value as Operation)
            editTool("")
            reset("")
          }}
        >
          {Object.entries(operations).map(([id, label]) => (
            <option key={id} value={id}>
              {label}
            </option>
          ))}
        </select>
      </label>
      {op === "MCP" ? (
        <>
          <Field
            label="目标服务"
            value={input}
            maxLength={128}
            disabled={loading}
            onChange={(e) => reset(e.target.value)}
            placeholder="invoice-mcp"
            hint={
              config
                ? "输入该服务的 Audience，另填工具名以测试绑定。"
                : "全局仅检查目标授权。可在主题护栏中测试具体工具。"
            }
          />
          {config && (
            <Field
              label="工具名称"
              disabled={loading}
              maxLength={128}
              value={tool}
              placeholder="query"
              onChange={(e) => {
                editTool(e.target.value)
                reset(input)
              }}
            />
          )}
        </>
      ) : named ? (
        <Field
          label={op === "CONNECT" ? "出站域名" : "文件路径"}
          disabled={loading}
          maxLength={512}
          value={input}
          placeholder={op === "CONNECT" ? "reports.example.com" : "worktree/report.txt"}
          onChange={(e) => reset(e.target.value)}
        />
      ) : (
        <Field
          label={operations[op]}
          disabled={loading}
          value={input}
          type="number"
          min={1}
          onChange={(e) => reset(e.target.value)}
        />
      )}
      <button
        type="button"
        className="btn primary"
        disabled={
          loading ||
          !input.trim() ||
          (op === "MCP" && !!config && !tool.trim()) ||
          (!named && !(Number.isSafeInteger(Number(input)) && Number(input) > 0))
        }
        onClick={test}
      >
        {loading ? "测试中…" : "执行测试"}
      </button>
      {error && <Problem text={error} />}
      {result && (
        <div className="list results" role="status">
          <div>
            <span>{operations[op]}</span>
            <span className={"badge " + (result.allowed ? "green" : "amber")}>
              {result.allowed ? "允许操作" : action[result.violation_action]}
            </span>
          </div>
        </div>
      )}
    </Dialog>
  )
}

function ObservationSummary({ api, version, topicId }: { api: Api; version: number; topicId?: string }) {
  const [hits, show] = useState<Observation[]>()
  const [failure, fail] = useState("")
  const [revision, reload] = useState(0)
  useEffect(() => {
    let stale = false
    fail("")
    api
      .observations(version, topicId)
      .then((result) => {
        if (!stale) show(result.hits)
      })
      .catch((error) => {
        if (!stale) fail(message(error))
      })
    return () => {
      stale = true
    }
  }, [api, version, topicId, revision])
  return (
    <div className="observations">
      <div className="section-title">
        <h3>观察结果 · v{version}</h3>
        <button className="text" onClick={() => reload(revision + 1)}>
          刷新统计
        </button>
      </div>
      {failure ? (
        <Problem text={failure} />
      ) : !hits ? (
        <small>读取中…</small>
      ) : !hits.length ? (
        <small>该版本尚无执行护栏命中。</small>
      ) : (
        <>
          <div className="list results">
            {hits.map((h) => (
              <div key={h.rule + h.action}>
                <span>{operations[h.rule]}</span>
                <span>预计{action[h.action]}</span>
                <strong>{h.hits} 个任务</strong>
              </div>
            ))}
          </div>
          <small>按候选版本累计，每个任务同类规则只计一次。观察不会改变当前执行结果。</small>
        </>
      )}
    </div>
  )
}

import { NativeSelect } from "@/components/ui/native-select"
import { Button } from "@/components/ui/button"
import { useState } from "react"
import { FlaskConical, Pencil } from "lucide-react"
import type { Api } from "./api"
import {
  defaultExecution,
  split,
  type Config,
  type Execution,
  type ExecutionResult,
  type Operation,
} from "./model"
import { Dialog, Field, Problem, message } from "./ui"

const access = { NONE: "禁止访问", READ_ONLY: "只读", READ_WRITE: "可读写" }
const operations: Record<Operation, string> = {
  CONNECT: "访问出站域名",
  MCP: "调用 MCP 服务",
  READ: "读取文件",
  WRITE: "写入或删除文件",
}

function ExecutionFields({ value, change }: { value: Execution; change: (p: Execution) => void }) {
  const [hosts, edit] = useState(value.network_hosts.join(", "))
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
      <label className="field">
        <span>工作目录权限</span>
        <NativeSelect
          value={value.file_access}
          onChange={(e) => change({ ...value, file_access: e.target.value as Execution["file_access"] })}
        >
          {Object.entries(access).map(([id, label]) => (
            <option key={id} value={id}>
              {label}
            </option>
          ))}
        </NativeSelect>
      </label>
      <small>执行违规时，系统会拒绝操作并停止当前任务。</small>
    </>
  )
}

export function ExecutionSummary({ value, targets }: { value: Execution; targets?: string[] }) {
  return (
    <div className="execution-summary">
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
      </dl>
    </div>
  )
}

type Props = {
  api: Api
  config: Config
  draft?: boolean
  save: (c: Config) => Promise<void>
}

export function ExecutionPanel({ api, config, draft, save }: Props) {
  const [modal, open] = useState<"edit" | "test" | null>(null)
  const close = () => open(null)
  const value = config.execution ?? defaultExecution
  const targets = config.resources.servers.map((s) => s.audience)
  return (
    <section className="execution-panel">
      <div className="section-title">
        <div>
          <h2>执行护栏</h2>
          <p>{draft ? "草稿预览" : "当前配置"} · MCP 工具权限在资源配置中管理。</p>
        </div>
        <div className="actions">
          <Button variant="outline" onClick={() => open("test")}>
            <FlaskConical />
            测试执行护栏
          </Button>
          <Button variant="outline" onClick={() => open("edit")}>
            <Pencil />
            编辑执行护栏
          </Button>
        </div>
      </div>
      <ExecutionSummary value={value} targets={targets} />
      {modal === "edit" && <ExecutionEditor config={config} save={save} close={close} />}
      {modal === "test" && <ExecutionTest api={api} config={config} draft={draft} close={close} />}
    </section>
  )
}

function ExecutionEditor({
  config,
  save,
  close,
}: {
  config: Config
  save: (c: Config) => Promise<void>
  close: () => void
}) {
  const [limits, change] = useState(config.execution ?? defaultExecution)
  return (
    <Dialog
      drawer
      title="编辑执行护栏"
      close={close}
      save={() => save({ ...config, execution: limits })}
    >
      <ExecutionFields value={limits} change={change} />
      <small>工作目录权限只针对 Agent，历史由引擎单独维护。</small>
    </Dialog>
  )
}

function ExecutionTest({ api, config, draft, close }: Omit<Props, "save"> & { close: () => void }) {
  const [tool, editTool] = useState("")
  const [op, select] = useState<Operation>("CONNECT")
  const [input, edit] = useState("")
  const [result, show] = useState<ExecutionResult>()
  const [error, fail] = useState("")
  const [loading, busy] = useState(false)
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
        await api.testExecution({
          execution: config.execution,
          tools:
            op === "MCP"
              ? Object.fromEntries(config.resources.servers.map((s) => [s.audience, s.tools]))
              : undefined,
          probe: {
            operation: op,
            target: input.trim(),
            tool: op === "MCP" ? tool.trim() : undefined,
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
        使用{draft ? "主题草稿" : "当前主题配置"}。 仅判断是否允许，不会创建任务或访问真实资源。
      </div>
      <label className="field">
        <span>模拟操作</span>
        <NativeSelect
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
        </NativeSelect>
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
            hint="输入该服务的 Audience 和工具名以测试绑定。"
          />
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
        </>
      ) : (
        <Field
          label={op === "CONNECT" ? "出站域名" : "文件路径"}
          disabled={loading}
          maxLength={512}
          value={input}
          placeholder={op === "CONNECT" ? "reports.example.com" : "worktree/report.txt"}
          onChange={(e) => reset(e.target.value)}
        />
      )}
      <Button
        type="button"

        disabled={loading || !input.trim() || (op === "MCP" && !tool.trim())}
        onClick={test}
      >
        {loading ? "测试中…" : "执行测试"}
      </Button>
      {error && <Problem text={error} />}
      {result && (
        <div className="list results" role="status">
          <div>
            <span>{operations[op]}</span>
            <span className={"badge " + (result.allowed ? "green" : "amber")}>
              {result.allowed ? "允许操作" : "拒绝并停止任务"}
            </span>
          </div>
        </div>
      )}
    </Dialog>
  )
}

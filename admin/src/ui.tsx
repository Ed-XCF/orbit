import { useEffect, useId, useRef, useState, type ReactNode, type InputHTMLAttributes } from "react"
import {
  AlertCircle,
  BookOpen,
  Boxes,
  BriefcaseBusiness,
  ChartNoAxesCombined,
  Check,
  CircleX,
  FileText,
  FolderClosed,
  KeyRound,
  LoaderCircle,
  Orbit,
  Plug,
  Search,
  X,
} from "lucide-react"
import type { Kind, Topic } from "./model"

export function Brand() {
  return (
    <div className="brand">
      <Orbit strokeWidth={2.35} size={32} />
      <strong>Orbit</strong>
      <span>管理控制台</span>
    </div>
  )
}

export function TopicIcon({ topic }: { topic: Topic }) {
  const Icon =
    topic.topic_id === "finance"
      ? ChartNoAxesCombined
      : topic.topic_id === "contracts"
        ? FileText
        : BriefcaseBusiness
  return (
    <span className={"topic-icon " + (topic.topic_id === "contracts" ? "copper" : "")}>
      <Icon size={21} />
    </span>
  )
}
export function Status({ topic }: { topic: Topic }) {
  return (
    <span className={"badge " + (topic.enabled ? "green" : !topic.active_version ? "amber" : "gray")}>
      <i />
      {topic.enabled ? "已启用" : topic.active_version ? "已停用" : "未发布"}
    </span>
  )
}

export function ResourceIcon({ kind }: { kind: Kind }) {
  const Icon = { skills: Boxes, servers: Plug, helpers: KeyRound }[kind]
  return (
    <span className={"resource-icon " + kind}>
      <Icon size={19} />
    </span>
  )
}

export function SearchField({
  placeholder,
  value,
  onChange,
}: {
  placeholder: string
  value: string
  onChange: (s: string) => void
}) {
  return (
    <div className="search">
      <Search size={16} />
      <input
        placeholder={placeholder}
        aria-label={placeholder}
        value={value}
        onChange={(e) => onChange(e.target.value)}
      />
      {value && (
        <button aria-label="清空搜索" onClick={() => onChange("")}>
          <CircleX size={14} />
        </button>
      )}
    </div>
  )
}
export function Field({
  label,
  hint,
  ...attrs
}: { label: string; hint?: string } & InputHTMLAttributes<HTMLInputElement>) {
  const id = useId()
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <input {...attrs} id={id} aria-describedby={hint ? id + "-hint" : undefined} />
      {hint && <small id={id + "-hint"}>{hint}</small>}
    </div>
  )
}
export function Empty({ children }: { children: ReactNode }) {
  return (
    <div className="empty">
      <FolderClosed size={32} />
      {children}
    </div>
  )
}
export function Problem({ text }: { text: string }) {
  return (
    <div role="alert" className="problem">
      <AlertCircle size={17} />
      {text}
    </div>
  )
}
export const message = (e: unknown) => (e instanceof Error ? e.message : "操作失败，请稍后再试。")

type DialogProps = {
  title: string
  close: () => void
  children: ReactNode
  save?: () => Promise<void> | void
  submit?: string
  danger?: boolean
  drawer?: boolean
  disabled?: boolean
}
export function Dialog({ title, children, save, submit, close, danger, drawer, disabled }: DialogProps) {
  const ref = useRef<HTMLDialogElement>(null)
  const [busy, setBusy] = useState(false)
  const [error, showError] = useState("")
  useEffect(() => {
    const d = ref.current!
    d.showModal()
    return () => d.close()
  }, [])
  return (
    <dialog
      aria-label={title}
      className={drawer ? "drawer" : "modal"}
      ref={ref}
      onCancel={(e) => {
        e.preventDefault()
        if (!busy) close()
      }}
    >
      <form
        onSubmit={async (e) => {
          e.preventDefault()
          if (busy || disabled || !save) return
          setBusy(true)
          showError("")
          try {
            await save()
            close()
          } catch (e) {
            showError(message(e))
          } finally {
            setBusy(false)
          }
        }}
      >
        <header>
          <h2>{title}</h2>
          <button type="button" className="icon" disabled={busy} aria-label="关闭" onClick={close}>
            <X />
          </button>
        </header>
        <fieldset disabled={busy}>{children}</fieldset>
        {error && <Problem text={error} />}
        <footer>
          <button className="btn" type="button" disabled={busy} onClick={close}>
            {save ? "取消" : "关闭"}
          </button>
          {save && (
            <button
              className={"btn " + (danger ? "danger" : "primary")}
              type="submit"
              disabled={busy || disabled}
            >
              {busy && <LoaderCircle className="spinner" size={16} />}
              {submit ?? "保存草稿"}
            </button>
          )}
        </footer>
      </form>
    </dialog>
  )
}
export function Guide({ close }: { close: () => void }) {
  return (
    <Dialog drawer title="操作指南" close={close}>
      <div className="guide">
        <BookOpen size={24} />
        <h3>创建主题</h3>
        <p>在左侧新建主题，指定企业后端使用的唯一主题 ID。首次发布前，成员无法发起任务。</p>
        <h3>配置资源</h3>
        <p>
          一个 Skill 对应一个含 SKILL.md 的目录。可上传脚本和说明文件。MCP
          服务按目标和工具授权，可绑定独立的 Token Helper。请勿在文件或地址中写入密钥。
        </p>
        <h3>授予成员权限</h3>
        <p>输入企业用户 ID 即可授权。停用成员会立即撤销访问权限，版本回滚不会还原成员名单。</p>
        <h3>发布与回滚</h3>
        <p>
          资源与设置保存到共享草稿。发布后，新任务采用最新版本。只观察护栏时，当前版本继续执行，观察结果写入审计。可从版本记录查看历史配置并恢复。
        </p>
        <h3>本地模拟</h3>
        <p>
          沙箱、身份和 MCP
          均为本地模拟。仅分发资源文件，不运行上传的代码，不连接外部服务。令牌仅保留在当前页面内，刷新后需重新登录。
        </p>
      </div>
    </Dialog>
  )
}
export function Toast({ text }: { text: string }) {
  return (
    <div className="toast" role="status">
      <Check size={16} />
      {text}
    </div>
  )
}

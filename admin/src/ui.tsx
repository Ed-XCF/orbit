import { Input } from "@/components/ui/input"
import { Button } from "@/components/ui/button"
import { useEffect, useId, useRef, useState, type ReactNode, type InputHTMLAttributes } from "react"
import {
  AlertCircle,
  BookOpen,
  Boxes,
  BriefcaseBusiness,
  Check,
  CircleX,
  FolderClosed,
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

export function TopicIcon() {
  return (
    <span className="topic-icon">
      <BriefcaseBusiness size={21} />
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
  const Icon = { skills: Boxes, servers: Plug }[kind]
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
      <Input
        className="pr-7 pl-[34px] text-sm text-foreground bg-white/80"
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
      <Input {...attrs} id={id} aria-describedby={hint ? id + "-hint" : undefined} />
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
  const pressedBackdrop = useRef(false)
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
      onPointerDown={(e) => {
        pressedBackdrop.current = e.target === e.currentTarget && e.button === 0
      }}
      onClick={(e) => {
        if (!busy && pressedBackdrop.current && e.target === e.currentTarget) close()
        pressedBackdrop.current = false
      }}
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
          <Button variant="outline" type="button" disabled={busy} onClick={close}>
            {save ? "取消" : "关闭"}
          </Button>
          {save && (
            <Button
              variant={danger ? "destructive" : "default"}
              type="submit"
              disabled={busy || disabled}
            >
              {busy && <LoaderCircle className="spinner" size={16} />}
              {submit ?? "保存草稿"}
            </Button>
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
        <p>在左侧新建主题，填写名称和唯一的主题 ID。发布并启用后，业务系统即可通过主题 ID 创建会话。</p>
        <h3>配置资源</h3>
        <p>
          一个 Skill 对应一个含 SKILL.md 的目录。先在「MCP
          服务」注册服务、获取工具清单并绑定换票程序。主题只需选择服务并勾选工具。发布后生效。请勿在文件或地址中写入密钥。
        </p>
        <h3>执行护栏</h3>
        <p>
          在「主题护栏」设置沙箱权限。出站域名和 MCP
          目标分别授权，工作目录可设为禁止访问、只读或可读写。违规时拒绝操作并停止任务。用「测试执行护栏」验证操作是否允许。
        </p>
        <h3>发布与回滚</h3>
        <p>资源与设置保存到共享草稿。发布后，新任务采用最新版本。可从版本记录查看历史配置并恢复。</p>
        <h3>服务认证</h3>
        <p>
          请为每个 MCP
          服务绑定换票程序。服务地址需在部署配置允许的范围内。管理令牌仅保留在当前页面内，刷新后需重新登录。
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

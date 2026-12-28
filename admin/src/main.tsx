import { Textarea } from "@/components/ui/textarea"
import { Input } from "@/components/ui/input"
import { Button } from "@/components/ui/button"
import { useCallback, useEffect, useRef, useState } from "react"
import { createRoot } from "react-dom/client"
import {
  ArrowRight,
  ClipboardList,
  BookOpen,
  ChevronRight,
  CircleHelp,
  Eye,
  EyeOff,
  KeyRound,
  Layers,
  LoaderCircle,
  LogOut,
  Menu,
  Waypoints,
  PanelLeft,
  Plus,
  RefreshCw,
  ShieldCheck,
  Gauge,
  UserRound,
  X,
} from "lucide-react"
import { apiFor, type Api } from "./api"
import {
  newConfiguration,
  type Registry,
  type Catalog,
  type Config,
  type Capacity,
  type View,
} from "./model"
import {
  Brand,
  Dialog,
  Empty,
  Field,
  Guide,
  Problem,
  SearchField,
  Status,
  Toast,
  TopicIcon,
  message,
} from "./ui"
import { TopicEditor } from "./TopicEditor"
import { CapacityPanel } from "./CapacityPanel"
import { McpPanel } from "./McpPanel"
import { AuditPanel } from "./AuditPanel"
import "./styles.css"

type Session = { api: Api; initial: Catalog }
function App() {
  const [session, login] = useState<Session | null>(null)
  const [visible, setVisible] = useState(false)
  const [error, setError] = useState("")
  const [busy, setBusy] = useState(false)
  function logout(reason = "") {
    login(null)
    setError(reason)
    setVisible(false)
  }
  if (session) return <Workspace {...session} logout={() => logout()} />
  return (
    <main className="login">
      <section className="login-box">
        <div className="poster">
          <Brand />
          <div className="sky" aria-hidden="true">
            <div />
            <div />
            <div />
            <div />
            <span />
          </div>
          <div className="poster-copy">
            <h1>主题与资源管理</h1>
            <p>为企业团队配置 Agent 工作环境</p>
          </div>
        </div>
        <form
          onSubmit={async (e) => {
            e.preventDefault()
            const token = String(new FormData(e.currentTarget).get("token")).trim()
            setBusy(true)
            setError("")
            try {
              const api = apiFor(token, () => logout("管理员令牌已失效，请重新登录。"))
              login({ api, initial: await api.list() })
            } catch (e) {
              setError(message(e))
            } finally {
              setBusy(false)
            }
          }}
        >
          <span className="key">
            <KeyRound size={24} />
          </span>
          <h2>管理员登录</h2>
          <p>使用当前 Orbit 实例的管理员令牌登录。</p>
          <label htmlFor="token">管理员令牌</label>
          <div className="password">
            <Input
              className="h-11 pr-11"
              id="token"
              name="token"
              type={visible ? "text" : "password"}
              placeholder="输入 ORBIT_ADMIN_TOKEN"
              required
              autoFocus
              autoComplete="off"
            />
            <button
              className="icon"
              type="button"
              onClick={() => setVisible(!visible)}
              aria-label={visible ? "隐藏令牌" : "显示令牌"}
            >
              {visible ? <EyeOff /> : <Eye />}
            </button>
          </div>
          {error && <Problem text={error} />}
          <Button size="lg" className="enter h-11" disabled={busy}>
            {busy ? (
              <LoaderCircle className="spinner" />
            ) : (
              <>
                进入控制台 <ArrowRight size={17} />
              </>
            )}
          </Button>
          <small>
            <ShieldCheck size={15} />
            令牌仅保存在当前页面，刷新后需重新登录。
          </small>
        </form>
      </section>
    </main>
  )
}

type Page = {
  registry: Registry
  catalog: Catalog
  capacity: Capacity
  detail?: View
  live: Config | null
}
function Workspace({ api, initial, logout }: Session & { logout: () => void }) {
  const [page, setPage] = useState<Page>()
  const [error, setError] = useState("")
  const [loading, setLoading] = useState(true)
  const [mobile, toggle] = useState(false)
  const [collapsed, collapse] = useState(false)
  const [dialog, popup] = useState<"create" | "guide" | null>(null)
  const [filter, setFilter] = useState("")
  const [notice, show] = useState("")
  const timer = useRef<number>(0)
  const request = useRef(0)
  const defaultTopic = initial.topics[0]
  const [route, go] = useState(
    () => location.hash || (defaultTopic ? "#topics/" + defaultTopic.topic_id : "#topics"),
  )
  function notify(text: string) {
    show(text)
    clearTimeout(timer.current)
    timer.current = window.setTimeout(() => show(""), 3200)
  }
  const reload = useCallback(async () => {
    const seq = ++request.current
    const match = route.match(/^#topics\/([a-zA-Z0-9_-]{1,128})$/)
    setLoading(true)
    setError("")
    try {
      const [catalog, capacity, detail, registry] = await Promise.all([
        api.list(),
        api.capacity(),
        match ? api.read(match[1]) : undefined,
        api.registry(),
      ])
      const live = detail?.topic.active_version
        ? detail.topic.has_draft
          ? await api.release(detail.topic.topic_id, detail.topic.active_version)
          : detail.configuration
        : null
      if (seq === request.current) setPage({ catalog, capacity, detail, live, registry })
    } catch (e) {
      if (seq === request.current) setError(message(e))
    } finally {
      if (seq === request.current) setLoading(false)
    }
  }, [api, route])
  useEffect(() => {
    void reload()
  }, [reload])
  useEffect(() => {
    function navigate() {
      toggle(false)
      go(location.hash || "#topics")
    }
    window.addEventListener("hashchange", navigate)
    return () => {
      window.removeEventListener("hashchange", navigate)
      clearTimeout(timer.current)
    }
  }, [])
  const current = page?.detail?.topic
  const mcp = route === "#mcp"
  const auditing = route === "#audit"
  const limitsPage = route === "#capacity"
  const topics = page?.catalog.topics ?? initial.topics
  const found = topics.filter((t) =>
    (t.name + " " + t.topic_id).toLowerCase().includes(filter.trim().toLowerCase()),
  )
  const tools = { api, reload, notify }
  function create() {
    popup("create")
    toggle(false)
  }
  return (
    <div className={"workspace " + (mobile ? "with-nav " : "") + (collapsed ? "collapsed" : "")}>
      {mobile && <button className="scrim" aria-label="关闭侧栏" onClick={() => toggle(false)} />}
      <aside>
        <div className="side-head">
          <Brand />
          <button className="icon mobile" aria-label="收起菜单" onClick={() => toggle(false)}>
            <X />
          </button>
        </div>
        <nav>
          <a
            href="#topics"
            onClick={() => toggle(false)}
            aria-current={route === "#topics" ? "page" : undefined}
          >
            <Layers />
            主题管理
          </a>
          <a href="#mcp" onClick={() => toggle(false)} aria-current={mcp ? "page" : undefined}>
            <Waypoints />
            MCP 服务
          </a>
          <a
            href="#capacity"
            onClick={() => toggle(false)}
            aria-current={limitsPage ? "page" : undefined}
          >
            <Gauge />
            并发上限
          </a>
          <a href="#audit" onClick={() => toggle(false)} aria-current={auditing ? "page" : undefined}>
            <ClipboardList />
            审计中心
          </a>
        </nav>
        <div className="side-label">
          <span>主题列表</span>
          <button className="icon" aria-label="新建主题" title="新建主题" onClick={create}>
            <Plus />
          </button>
        </div>
        <SearchField placeholder="搜索主题" value={filter} onChange={setFilter} />
        <div className="side-list">
          {found.map((t) => (
            <a
              href={"#topics/" + t.topic_id}
              onClick={() => toggle(false)}
              key={t.topic_id}
              aria-current={route === "#topics/" + t.topic_id ? "page" : undefined}
            >
              <TopicIcon />
              <span className="cut" title={t.name}>
                {t.name}
              </span>
              {t.has_draft && <i className="unsaved" title="有草稿" />}
            </a>
          ))}
          {found.length === 0 && <small>{filter ? "未找到主题" : "暂无主题"}</small>}
        </div>
        <div className="account">
          <span className="avatar">
            <UserRound size={19} />
          </span>
          <div>
            系统管理员<small>Administrator</small>
          </div>
          <button className="icon" onClick={logout} aria-label="退出登录" title="退出登录">
            <LogOut />
          </button>
        </div>
      </aside>
      <main>
        <div className="topbar">
          <button
            className="icon desktop"
            title="切换侧栏"
            aria-label="切换侧栏"
            onClick={() => collapse(!collapsed)}
          >
            <PanelLeft />
          </button>
          <button className="icon mobile" aria-label="展开菜单" onClick={() => toggle(true)}>
            <Menu />
          </button>
          <span className="divider" />
          {mcp ? (
            "MCP 服务"
          ) : auditing ? (
            "审计中心"
          ) : limitsPage ? (
            "并发上限"
          ) : (
            <>
              <a href="#topics">主题管理</a>
              {current && (
                <>
                  <ChevronRight size={14} />
                  <span className="cut">{current.name}</span>
                </>
              )}
            </>
          )}
          <div className="spacer" />
          <button
            className="icon"
            title="刷新配置"
            aria-label="刷新配置"
            onClick={() => void reload()}
            disabled={loading}
          >
            <RefreshCw className={loading ? "spinner" : ""} />
          </button>
          <button className="icon" title="操作指南" aria-label="操作指南" onClick={() => popup("guide")}>
            <CircleHelp />
          </button>
        </div>
        <div className="content">
          {error ? (
            <div className="stack">
              <Problem text={error} />
              <Button variant="outline" onClick={() => void reload()}>
                重新加载
              </Button>
            </div>
          ) : !page || (loading && page.detail?.topic.topic_id !== route.split("/")[1]) ? (
            <div className="loading">
              <LoaderCircle className="spinner" />
              正在加载配置
            </div>
          ) : mcp ? (
            <McpPanel {...tools} registry={page.registry} />
          ) : auditing ? (
            <AuditPanel api={api} />
          ) : limitsPage ? (
            <CapacityPanel {...tools} capacity={page.capacity} />
          ) : page.detail ? (
            <TopicEditor
              images={page.catalog.images}
              key={page.detail.topic.topic_id}
              {...tools}
              registry={page.registry.resources}
              detail={page.detail}
              live={page.live}
              capacity={page.capacity}
            />
          ) : (
            <section>
              <div className="heading">
                <div>
                  <h1>主题管理</h1>
                  <p>
                    共 {topics.length} 个主题，{topics.filter((t) => t.enabled).length} 个已启用
                  </p>
                </div>
                <Button onClick={create}>
                  <Plus />
                  新建主题
                </Button>
              </div>
              <div className="catalog list">
                {topics.map((t) => (
                  <a key={t.topic_id} href={"#topics/" + t.topic_id}>
                    <TopicIcon />
                    <div className="grow">
                      <strong>{t.name}</strong>
                      <small>{t.topic_id}</small>
                    </div>
                    <Status topic={t} />
                    <ChevronRight size={17} />
                  </a>
                ))}
                {!topics.length && <Empty>还没有主题，点击新建主题开始配置。</Empty>}
              </div>
              <button className="text" onClick={() => popup("guide")}>
                <BookOpen size={16} />
                查看操作指南
              </button>
            </section>
          )}
        </div>
      </main>
      {dialog === "guide" && <Guide close={() => popup(null)} />}
      {dialog === "create" && (
        <CreateTopic
          image={(page?.catalog ?? initial).images[0]}
          close={() => popup(null)}
          save={async (id, config) => {
            await api.draft(id, config)
            setFilter("")
            location.hash = "topics/" + id
            notify("已创建主题草稿")
          }}
        />
      )}
      {notice && <Toast text={notice} />}
    </div>
  )
}

function CreateTopic({
  image,
  save,
  close,
}: {
  close: () => void
  image: string
  save: (id: string, c: Config) => Promise<void>
}) {
  const [id, setId] = useState("")
  const [cfg, set] = useState(newConfiguration("", "", image))
  return (
    <Dialog
      title="新建主题"
      close={close}
      submit="创建主题"
      save={() => save(id, { ...cfg, name: cfg.name.trim() })}
    >
      <Field
        label="主题名称"
        placeholder="例如 采购管理"
        value={cfg.name}
        required
        maxLength={96}
        onChange={(e) => set({ ...cfg, name: e.target.value })}
      />
      <Field
        label="主题 ID"
        value={id}
        placeholder="procurement"
        required
        pattern="[A-Za-z0-9_\-]{1,128}"
        title="英文、数字、短横线或下划线"
        onChange={(e) => setId(e.target.value)}
        hint="企业后端使用的唯一标识，创建后不能修改。"
      />
      <label className="field">
        <span>主题描述</span>
        <Textarea
          rows={3}
          value={cfg.description}
          maxLength={512}
          placeholder="说明适用范围和主要任务"
          onChange={(e) => set({ ...cfg, description: e.target.value })}
        />
      </label>
      <div className="hint">主题将保存为草稿。发布并启用后，业务系统即可使用此主题。</div>
    </Dialog>
  )
}

createRoot(document.getElementById("root")!).render(<App />)

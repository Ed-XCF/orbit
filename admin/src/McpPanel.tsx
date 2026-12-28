import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { NativeSelect } from "@/components/ui/native-select"
import { Textarea } from "@/components/ui/textarea"
import { useState } from "react"
import { KeyRound, Plus, Upload, Waypoints, Pencil, Trash2, RefreshCw } from "lucide-react"
import type { Api } from "./api"
import { Dialog, Empty, Field, Problem, SearchField, message } from "./ui"
import {
  idPattern,
  readText,
  resourceErrors,
  sameProgram,
  withService,
  type Registry,
  type Resources,
  type Server,
} from "./model"

type Props = {
  api: Api
  registry: Registry
  reload: () => Promise<void>
  notify: (text: string) => void
}
export function McpPanel({ api, registry, reload, notify }: Props) {
  const { resources } = registry
  const [query, search] = useState("")
  const [edit, open] = useState<{ server?: Server; remove?: boolean } | null>(null)
  const close = () => open(null)
  const items = resources.servers.filter((s) =>
    [s.name, s.audience, s.endpoint, ...s.tools].join(" ").toLowerCase().includes(query.toLowerCase()),
  )
  async function save(changed: Resources) {
    const error = resourceErrors(changed)
    if (error) throw new Error(error)
    await api.register({ revision: registry.revision, resources: changed })
    await reload()
    notify("服务目录已更新，已发布主题保持原版本")
  }
  return (
    <>
      <div className="heading">
        <div className="identity">
          <span className="topic-icon">
            <Waypoints />
          </span>
          <div>
            <h1>MCP 服务</h1>
            <p>统一维护服务地址、工具清单和换票程序。主题按需授权工具。</p>
          </div>
        </div>
        <Button onClick={() => open({})}>
          <Plus />
          注册服务
        </Button>
      </div>
      <div className="flex flex-wrap items-center justify-between gap-3 py-4">
        <SearchField placeholder="搜索服务或工具" value={query} onChange={search} />
      </div>
      <div className="divide-y rounded-xl border border-border">
        {items.map((s) => {
          return (
            <div key={s.audience} className="flex items-start gap-3 p-4 hover:bg-slate-50">
              <Waypoints className="mt-1 text-primary" size={19} />
              <div className="grid min-w-0 flex-1 gap-2 [overflow-wrap:anywhere]">
                <div className="flex flex-wrap items-center gap-2">
                  <strong>{s.name}</strong>
                  <code className="text-xs text-muted-foreground">{s.audience}</code>
                </div>
                <div className="flex flex-wrap gap-x-5 gap-y-1 text-xs text-muted-foreground">
                  <span>{s.endpoint}</span>
                  <span className="flex items-center gap-1">
                    <KeyRound size={13} />
                    {resources.helpers.find((h) => h.id === s.helper)?.name ?? "未绑定换票程序"}
                  </span>
                </div>
                <div className="flex flex-wrap gap-1.5">
                  {s.tools.map((t) => (
                    <code className="rounded bg-muted px-2 py-1 text-xs" key={t}>
                      {t}
                    </code>
                  ))}
                </div>
              </div>
              <Button
                variant="ghost"
                size="icon-sm"
                aria-label={"编辑 " + s.name}
                onClick={() => open({ server: s })}
              >
                <Pencil />
              </Button>
              <Button
                variant="ghost"
                size="icon-sm"
                title="移除服务"
                aria-label={"移除 " + s.name}
                onClick={() => open({ server: s, remove: true })}
              >
                <Trash2 />
              </Button>
            </div>
          )
        })}
        {!items.length && <Empty>{query ? "没有匹配的服务" : "还没有注册 MCP 服务"}</Empty>}
      </div>
      <div className="footnote">
        在主题的「资源配置」中选择服务并授权工具。修改或移除服务后，已发布的主题仍使用原配置，请同步并重新发布。
      </div>
      {edit?.remove ? (
        <Dialog
          title="移除服务"
          danger
          submit="确认移除"
          close={close}
          save={() => save(withService(resources, edit.server!.audience))}
        >
          确认移除「{edit.server?.name}」？已发布的主题快照会保留。
        </Dialog>
      ) : (
        edit && (
          <McpEditor api={api} resources={resources} save={save} close={close} server={edit.server} />
        )
      )}
    </>
  )
}
function McpEditor({
  server,
  save,
  close,
  resources,
  api,
}: {
  api: Api
  resources: Resources
  save: (r: Resources) => Promise<void>
  close: () => void
  server?: Server
}) {
  const [name, setName] = useState(server?.name ?? "")
  const [id, setId] = useState(server?.audience ?? "")
  const [endpoint, address] = useState(server?.endpoint ?? "")
  const [tools, allow] = useState(server?.tools ?? [])
  const url = endpoint.trim()
  const [program, change] = useState(resources.helpers.find((h) => h.id === server?.helper))
  const [error, fail] = useState("")
  const [reading, wait] = useState(false)
  const otherServices = resources.servers.filter(
    (s) => s !== server && program?.id && s.helper === program.id,
  )
  const original = resources.helpers.find((h) => h.id === program?.id)
  const usingSharedFile = !!(program && otherServices.length && sameProgram(original, program))
  const [loading, busy] = useState(false)
  async function discover() {
    fail("")
    busy(true)
    try {
      const names = await api.discover(id, url)
      allow(names)
    } catch {
      fail("未能获取工具清单。请检查服务地址、服务状态和发现权限。")
    } finally {
      busy(false)
    }
  }
  async function upload(file?: File) {
    if (!file || !program) return
    fail("")
    wait(true)
    try {
      const content = await readText(file)
      change((current) => current && { ...current, filename: file.name.normalize("NFC"), content })
    } catch (e) {
      fail(message(e))
    } finally {
      wait(false)
    }
  }
  return (
    <Dialog
      drawer
      title={server ? "编辑全局 MCP 服务" : "注册 MCP 服务"}
      submit="保存服务"
      close={close}
      disabled={reading || loading || !url || !tools.length || !program}
      save={() => {
        if (!program || !url || !tools.length) return
        if (id === "disabled" || resources.servers.some((s) => s !== server && s.audience === id))
          throw new Error("服务标识重复或为保留值。")
        const next = {
          name: name.trim(),
          audience: id,
          endpoint: url,
          tools,
          helper: program.id,
        }
        return save(
          withService(resources, server?.audience, next, {
            ...program,
            name: usingSharedFile && original ? original.name : program.name.trim(),
            filename: program.filename.trim(),
          }),
        )
      }}
    >
      <Field
        label="服务名称"
        required
        value={name}
        maxLength={96}
        placeholder="例如 发票查询服务"
        onChange={(e) => setName(e.target.value)}
      />
      <Field
        label="服务标识（Audience）"
        required
        readOnly={!!server}
        disabled={loading}
        pattern={idPattern}
        maxLength={128}
        value={id}
        placeholder="例如 invoice-mcp"
        hint="全局唯一，注册后不可修改。仅支持小写字母、数字、短横线和下划线。"
        onChange={(e) => {
          setId(e.target.value)
          allow([])
          fail("")
        }}
      />
      <Field
        label="服务地址"
        disabled={loading}
        value={endpoint}
        maxLength={512}
        required
        placeholder="https://example.com/mcp"
        onChange={(e) => {
          address(e.target.value)
          allow([])
          fail("")
        }}
        hint="填写已允许发现的 HTTPS 地址。本机服务可用 http://127.0.0.1，地址不能包含凭证或查询参数。"
      />
      <section role="group" aria-label="工具清单" className="grid min-w-0 gap-2">
        <div className="flex items-center justify-between">
          <strong>
            工具清单
            {tools.length > 0 && (
              <span className="ml-2 text-xs font-normal text-muted-foreground">{tools.length} 个</span>
            )}
          </strong>
          <Button
            type="button"
            variant="outline"
            size="sm"
            disabled={!id.trim() || !url || loading}
            onClick={discover}
          >
            <RefreshCw className={loading ? "animate-spin" : ""} />
            {loading ? "获取中…" : tools.length ? "重新获取" : "获取工具清单"}
          </Button>
        </div>
        <div
          aria-live="polite"
          className="flex max-h-40 min-h-12 flex-wrap items-center gap-1.5 overflow-y-auto rounded-lg border bg-muted/30 p-2"
        >
          {tools.length ? (
            tools.map((tool) => (
              <Badge
                variant="outline"
                className="max-w-full rounded-md bg-background font-mono whitespace-normal [overflow-wrap:anywhere]"
                key={tool}
              >
                {tool}
              </Badge>
            ))
          ) : (
            <small>填写服务标识和地址后，获取工具清单。</small>
          )}
        </div>
        <small>工具由服务提供，在主题的资源配置中选择要授权的工具。</small>
      </section>
      {error && <Problem text={error} />}
      <section className="program-binding">
        <div className="line">
          <KeyRound size={17} />
          <h3>服务认证</h3>
        </div>
        <label className="field">
          <span>换票程序</span>
          <NativeSelect
            required
            disabled={reading}
            value={program ? program.id || "@new" : ""}
            onChange={(e) => {
              const value = e.target.value
              fail("")
              change(
                value === "@new"
                  ? { id: "", name: "", filename: "exchange.py", content: "" }
                  : resources.helpers.find((h) => h.id === value),
              )
            }}
          >
            <option value="" disabled>
              请选择换票程序
            </option>
            <option value="@new">新建换票程序</option>
            {resources.helpers.length > 0 && (
              <optgroup label="复用全局换票程序">
                {resources.helpers.map((h) => (
                  <option key={h.id} value={h.id}>
                    {h.name} · {h.id}
                  </option>
                ))}
              </optgroup>
            )}
          </NativeSelect>
        </label>
        {program && (
          <>
            {otherServices.length > 0 && (
              <div className="hint">
                「{otherServices.map((s) => s.name).join("、")}
                」也在使用此程序。修改脚本或文件名后，可为当前服务的独立副本命名。
              </div>
            )}
            <div className="pair">
              <Field
                label="换票程序名称"
                required
                readOnly={usingSharedFile}
                value={usingSharedFile ? original?.name : program.name}
                maxLength={96}
                placeholder="例如 企业身份换票"
                onChange={(e) => change({ ...program, name: e.target.value })}
              />
              <Field
                label="文件名"
                disabled={reading}
                required
                value={program.filename}
                maxLength={128}
                onChange={(e) => change({ ...program, filename: e.target.value })}
              />
            </div>
            <label className="upload compact">
              <input
                type="file"
                aria-label="上传程序文件"
                disabled={reading}
                onChange={(e) => {
                  void upload(e.target.files?.[0])
                  e.target.value = ""
                }}
              />
              <Upload />
              <strong>{reading ? "正在读取…" : "上传程序文件"}</strong>
              <small>UTF-8 文本</small>
            </label>

            <label className="field">
              <span>程序内容</span>
              <Textarea
                className="font-mono text-sm"
                disabled={reading}
                required
                spellCheck={false}
                rows={6}
                placeholder="粘贴换票程序，请勿包含真实密钥或令牌"
                value={program.content}
                onChange={(e) => change({ ...program, content: e.target.value })}
              />
            </label>
            <small>程序随 MCP 服务只读分发。本地演示只运行已配置的受信程序。</small>
          </>
        )}
      </section>
    </Dialog>
  )
}

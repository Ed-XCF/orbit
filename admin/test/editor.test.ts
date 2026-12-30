import { test } from "node:test"
import assert from "node:assert/strict"
import {
  newConfiguration,
  syncServices,
  changes,
  readSkill,
  resourceErrors,
  withService,
  defaultExecution,
} from "../src/model.ts"

test("目录导入保留相对路径且拒绝缺少 SKILL.md 的目录", async () => {
  const file = (name: string, path: string, text: string) =>
    Object.assign(new File([text], name), { webkitRelativePath: path })
  const script = file("verify.py", "invoice/scripts/verify.py", "print(1)")
  const skill = await readSkill([file("SKILL.md", "invoice/SKILL.md", "核对发票"), script])
  assert.deepEqual(skill.files, { "SKILL.md": "核对发票", "scripts/verify.py": "print(1)" })
  assert.equal(skill.id, "invoice")
  await assert.rejects(() => readSkill([script]), /SKILL.md/)
})
test("发布摘要区别资源和运行设置，绑定中的换票程序不可删除", () => {
  const current = newConfiguration("财务", "", "example")
  const draft = structuredClone(current)
  draft.resources.servers.push({
    name: "发票服务",
    audience: "invoice-mcp",
    helper: "corp",
    endpoint: "https://example.com/invoice",
    tools: ["read"],
  })
  assert.match(resourceErrors(draft.resources) ?? "", /换票程序/)
  draft.resources.helpers.push({
    name: "企业换票",
    id: "corp",
    filename: "helper.py",
    content: "# local",
  })
  assert.equal(resourceErrors(draft.resources), null)
  draft.max_active = 5
  assert.deepEqual(changes(current, draft), ["MCP 服务", "运行设置"])
  assert.deepEqual(changes(current, current), [])
})

test("修改某一 MCP 绑定的共享程序时保留其他服务的版本，移除最后一个引用时清理文件", () => {
  const corp = { name: "企业换票", id: "corp", filename: "helper.py", content: "# v1" }
  const service = (audience: string) => ({
    name: audience,
    audience,
    helper: "corp",
    endpoint: "https://example.com/" + audience,
    tools: ["query"],
  })
  const first = service("first")
  const other = service("other")
  const resources = { skills: [], servers: [first, other], helpers: [corp] }
  assert.throws(
    () => withService(resources, first.audience, first, { ...corp, name: "单独改名" }),
    /共享程序/,
  )
  const modified = withService(resources, first.audience, first, { ...corp, content: "# v2" })
  assert.equal(modified.helpers.length, 2)
  assert.notEqual(modified.servers[0].helper, "corp")
  assert.equal(modified.servers[1].helper, "corp")
  assert.deepEqual(
    modified.helpers.find((h) => h.id === "corp"),
    corp,
  )
  assert.equal(modified.helpers.find((h) => h.id === modified.servers[0].helper)?.content, "# v2")
  const removed = withService(modified, first.audience)
  assert.deepEqual(removed.helpers, [corp])
  assert.deepEqual(removed.servers, [other])
  assert.match(resourceErrors({ ...removed, servers: [{ ...other, helper: "" }] }) ?? "", /换票程序/)
  assert.deepEqual(withService(removed, other.audience).helpers, [])
  assert.equal(resources.servers[0].helper, "corp")
})
test("同一服务只修改换票脚本也计入 MCP 变更", () => {
  const cfg = newConfiguration("采购", "", "example")
  cfg.resources = withService(
    cfg.resources,
    undefined,
    {
      name: "查询",
      audience: "query",
      endpoint: "https://example.com/query",
      tools: ["list"],
      helper: "",
    },
    { id: "", name: "查询换票", filename: "issue.py", content: "# v1" },
  )
  const program = cfg.resources.helpers[0]
  const server = cfg.resources.servers[0]
  assert.ok(program.id && server.helper === program.id)
  const changed = withService(cfg.resources, server.audience, server, { ...program, content: "# v2" })
  assert.equal(changed.helpers.length, 1)
  assert.equal(changed.helpers[0].id, program.id)
  assert.deepEqual(changes(cfg, { ...cfg, resources: changed }), ["MCP 服务"])
})
test("主题可独立设置执行护栏", () => {
  const local = {
    network_hosts: ["ok.example.com", "other.example.com"],
    file_access: "READ_ONLY",
  } as const
  assert.deepEqual(defaultExecution, { network_hosts: [], file_access: "READ_WRITE" })
  const cfg = newConfiguration("采购", "", "example")
  assert.deepEqual(changes(cfg, { ...cfg, execution: local }), ["执行护栏"])
})

test("服务同步只保留原授权与当前目录的交集", () => {
  const s = {
    name: "订单",
    audience: "orders",
    tools: ["read", "refund"],
    helper: "",
    endpoint: "https://example.com/orders",
  }
  const previous = { servers: [s], skills: [], helpers: [] }
  const updated = syncServices(previous, { ...previous, servers: [{ ...s, tools: ["read", "create"] }] })
  assert.deepEqual(updated.resources.servers[0].tools, ["read"])
  assert.match(updated.differences[0], /refund/)
  assert.deepEqual(syncServices(previous, { ...previous, servers: [] }).resources.servers, [])
  assert.deepEqual(s.tools, ["read", "refund"])
})

test("初始文件的新增和删除计入发布范围", () => {
  const before = newConfiguration("客服", "", "example")
  const after = structuredClone(before)
  after.resources.templates = { "财务/模板.xlsx": "AP8=" }
  assert.deepEqual(changes(before, after), ["初始文件"])
  assert.deepEqual(changes(after, before), ["初始文件"])
})

test("服务范围和分档阈值随主题版本发布", () => {
  const current = newConfiguration("客服", "", "example")
  const enabled = { ...current, relevance: { scope: "查询订单", clarify_min: 0.3, allow_min: 0.8 } }
  assert.deepEqual(changes(current, enabled), ["提问相关性"])
  assert.deepEqual(changes(enabled, { ...enabled, relevance: { ...enabled.relevance, allow_min: 0.9 } }), [
    "提问相关性",
  ])
  assert.deepEqual(changes(enabled, current), ["提问相关性"])
})

test("输入和输出护栏分别计入发布范围", () => {
  const base = newConfiguration("客服", "", "example")
  assert.deepEqual(changes(base, { ...base, deny_input: "甲" }), ["输入护栏"])
  assert.deepEqual(changes(base, { ...base, deny_output: "乙" }), ["输出护栏"])
})

test("Git 初始文件与上传互斥，分支变更进入发布摘要", () => {
  const before = newConfiguration("财务", "", "image")
  const git = { url: "https://git.example.com/finance.git", branch: "release/v1" }
  const resources = { ...before.resources, git }
  assert.equal(resourceErrors(resources), null)
  assert.ok(resourceErrors({ ...resources, templates: { "a.txt": "YQ==" } }))
  for (const url of ["http://git.example.com/a", "https://x@y.example.com/a", git.url + "?t=1"])
    assert.ok(resourceErrors({ ...resources, git: { ...git, url } }))
  for (const branch of ["-x", "bad..name", "a b", "foo.lock", "a//b"])
    assert.ok(resourceErrors({ ...resources, git: { ...git, branch } }))
  const after = { ...before, resources }
  assert.deepEqual(changes(before, after), ["初始文件"])
  assert.deepEqual(
    changes(after, {
      ...after,
      resources: { ...resources, git: { ...git, branch: "main" } },
    }),
    ["初始文件"],
  )
})

test("初始文件可以超过 8 MiB", () => {
  const { resources } = newConfiguration("财务", "", "image")
  resources.templates = { "large.xlsx": Buffer.alloc(9 * 1024 * 1024).toString("base64") }
  assert.equal(resourceErrors(resources), null)
})

test("输出模式默认强制审核，旧配置不产生差异，单独切换模式计入发布范围", () => {
  const current = newConfiguration("财务", "", "example")
  assert.equal(current.output_mode, "enforce")
  const previous = { ...current, output_mode: undefined }
  assert.deepEqual(changes(previous, current), [])
  for (const output_mode of ["audit", "off"] as const) {
    assert.deepEqual(changes(previous, { ...current, output_mode }), ["输出护栏"])
  }
})

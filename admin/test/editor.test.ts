import { test } from "node:test"
import assert from "node:assert/strict"
import {
  newConfiguration,
  changes,
  readSkill,
  resourceErrors,
  withService,
  effectiveExecution,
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
  const current = newConfiguration("财务", "")
  const draft = structuredClone(current)
  draft.resources.servers.push({
    name: "发票服务",
    audience: "invoice-mcp",
    helper: "corp",
    endpoint: "mock://invoice-mcp",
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
    endpoint: "mock://" + audience,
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
  const builtin = withService(removed, other.audience, { ...other, helper: "" })
  assert.deepEqual(builtin.helpers, [])
  assert.equal(resources.servers[0].helper, "corp")
})
test("同一服务只修改换票脚本也计入 MCP 变更", () => {
  const cfg = newConfiguration("采购", "")
  cfg.resources = withService(
    cfg.resources,
    undefined,
    { name: "查询", audience: "query", endpoint: "mock://query", tools: ["list"], helper: "" },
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
test("执行护栏预览按交集、较小资源上限和较严动作计算", () => {
  const global = {
    network_hosts: ["ok.example.com", "api.example.com"],
    cpu_cores: 2,
    memory_mib: 1024,
    max_processes: 80,
    max_files: 250,
    file_access: "READ_WRITE",
    violation_action: "STOP",
  } as const
  const local = {
    network_hosts: ["ok.example.com", "other.example.com"],
    cpu_cores: 4,
    memory_mib: 512,
    max_processes: 100,
    max_files: 200,
    file_access: "READ_ONLY",
    violation_action: "DENY",
  } as const
  assert.deepEqual(effectiveExecution(global, null), global)
  assert.deepEqual(effectiveExecution(global, local), {
    ...local,
    network_hosts: ["ok.example.com"],
    cpu_cores: 2,
    max_processes: 80,
    violation_action: "STOP",
  })
  const cfg = newConfiguration("采购", "")
  assert.deepEqual(changes(cfg, { ...cfg, execution: local }), ["执行护栏"])
})

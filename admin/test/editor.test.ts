import { test } from "node:test"
import assert from "node:assert/strict"
import { newConfiguration, changes, readSkill, resourceErrors } from "../src/model.ts"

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
  assert.deepEqual(changes(current, draft), ["MCP 服务", "换票程序", "运行设置"])
  assert.deepEqual(changes(current, current), [])
})

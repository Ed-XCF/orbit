// Launched by local/check.py against the packaged console and a disposable schema.
import assert from "node:assert/strict"
import { mkdtemp, writeFile, mkdir, rm } from "node:fs/promises"
import { join } from "node:path"
import { tmpdir } from "node:os"
import { chromium } from "playwright"

const browser = await chromium.launch({ executablePath: process.env.PLAYWRIGHT_EXECUTABLE_PATH })
const folder = await mkdtemp(join(tmpdir(), "orbit-skill-"))
try {
  const page = await browser.newPage({ viewport: { width: 1320, height: 880 } })
  page.setDefaultTimeout(5500)
  const errors = []
  page.on("pageerror", (e) => errors.push(e.message))
  const button = (name) => page.getByRole("button", { name, exact: true })
  const click = (name) => button(name).click()
  const input = (name) => page.getByLabel(name, { exact: true })
  const text = (name) => page.getByText(name, { exact: true }).first().waitFor()
  const submit = async (name) => {
    await page.getByRole("dialog").getByRole("button", { name, exact: true }).click()
    await page.getByRole("dialog").waitFor({ state: "hidden" })
  }
  const add = async (name) => {
    await click("添加资源")
    await page.getByRole("button", { name: new RegExp("^" + name + " [^0-9]") }).click()
  }
  const save = () => submit("保存草稿")
  const login = async () => {
    await input("管理员令牌").fill(process.env.ORBIT_ADMIN_TOKEN)
    await click("进入控制台")
  }
  const response = await page.goto(process.env.ORBIT_URL + "/admin/")
  assert.equal(response.status(), 200)
  assert.match(response.headers()["content-security-policy"], /frame-ancestors 'none'/)
  await login()
  await text("核对发票")
  await click("新建主题")
  await input("主题名称").fill("采购管理")
  await page.getByLabel(/^主题 ID/).fill("buying")
  await submit("创建主题")
  await text("未发布")

  const dir = join(folder, "invoice")
  await mkdir(join(dir, "scripts"), { recursive: true })
  await writeFile(join(dir, "SKILL.md"), "核对采购清单")
  await writeFile(join(dir, "scripts", "check.py"), "# demo")
  await add("Skill")
  await input("导入 Skill 目录").setInputFiles(dir)
  await page.getByLabel(/^资源 ID/).waitFor()
  await page.waitForFunction(
    () => document.querySelector('input[placeholder="invoice-check"]').value === "invoice",
  )
  await input("资源名称").fill("采购核验")
  await save()
  await text("2 个文件")
  await add("换票程序")
  await input("资源名称").fill("身份服务")
  await page.getByPlaceholder("enterprise").fill("identity")
  await input("上传程序文件").setInputFiles(join(dir, "scripts", "check.py"))
  await save()
  await add("MCP 服务")
  await input("资源名称").fill("采购查询")
  await page.getByLabel(/目标服务（Audience）/).selectOption("invoice-mcp")
  await page.getByLabel(/允许的工具/).fill("read, list")
  await page.getByRole("combobox", { name: /换票程序/ }).selectOption("identity")
  await save()
  await text("已绑定 1 个服务")
  await page.reload()
  await login()
  await text("采购核验")
  await page.getByRole("button", { name: /^成员管理/ }).click()
  await click("添加成员")
  await page.getByLabel(/企业用户 ID/).fill("jane")
  await submit("确认授权")
  await text("jane")
  await click("运行设置")
  await click("编辑设置")
  await input("并发任务上限").fill("4")
  await save()
  await click("主题护栏")
  await click("编辑护栏")
  await input("输入拦截词").fill("内部禁用")
  await save()
  await click("发布版本")
  await submit("确认发布")
  await text("已启用")
  await click("资源配置")
  await click("编辑 采购核验")
  await input("资源名称").fill("采购核验新版")
  await save()
  await click("发布版本")
  await submit("确认发布")
  await text("v2")
  await click("版本记录")
  await click("回滚至此版本")
  await submit("确认切换")
  await text("v1")
  await text("采购核验")

  await page.getByRole("link", { name: "全局护栏" }).click()
  await click("新建策略")
  await input("输入拦截词").fill("模拟拒绝")
  await submit("保存策略")
  await text("策略 v3")
  await click("样本测试")
  await input("输入样本").fill("模拟拒绝")
  await click("执行测试")
  await text("拦截")
  await page.getByRole("dialog").getByRole("button", { name: "关闭", exact: true }).last().click()
  await click("开始观察")
  await submit("开始观察")
  await text("观察中")
  await click("启用策略")
  await submit("启用策略")
  await page.getByRole("link", { name: "采购管理" }).click()
  await text("采购核验")
  await page.setViewportSize({ width: 390, height: 844 })
  assert.equal(
    await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth),
    true,
  )
  await click("展开菜单")
  await click("退出登录")
  await text("管理员登录")
  assert.deepEqual(errors, [])
  console.log(
    "PASS: packaged UI, resources, draft reload, members, publish, rollback, global guardrails, mobile, logout",
  )
} finally {
  await browser.close()
  await rm(folder, { force: true, recursive: true })
}

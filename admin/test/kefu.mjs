// Run with the local --kefu preview.
import assert from "node:assert/strict"
import { chromium } from "playwright"
const browser = await chromium.launch({ executablePath: process.env.PLAYWRIGHT_EXECUTABLE_PATH })
try {
  for (const width of [1240, 390]) {
    const page = await browser.newPage({ viewport: { width, height: 810 } })
    page.setDefaultTimeout(12000)
    const errors = []
    page.on("pageerror", (e) => errors.push(e.message))
    await page.goto("http://127.0.0.1:18081/")
    assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
    await page.getByRole("button", { name: "查物流" }).click()
    await page.getByText(/杭州转运中心/).waitFor()
    await page.getByRole("textbox").fill("这个能退款吗")
    await page.getByRole("button", { name: "发送" }).click()
    await page.getByText(/拒收/).waitFor()
    await page.getByRole("button", { name: "新对话" }).click()
    await page.getByRole("button", { name: "查退款" }).click()
    await page.getByText(/已原路退回/).waitFor()
    assert.deepEqual(errors, [])
    await page.close()
  }
  console.log("PASS: desktop and mobile kefu chat")
} finally {
  await browser.close()
}

/**
 * 验收：折叠区能否展开、展开后内部表格是否正常、派单按钮是否可点。
 */
const { chromium } = require('playwright-core')
const BASE = 'http://localhost:8080'

;(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 1100 }, deviceScaleFactor: 2 })
  const errors = []
  page.on('pageerror', (e) => errors.push(String(e)))
  page.on('console', (m) => m.type() === 'error' && errors.push('CONSOLE: ' + m.text()))

  const res = await page.request.post(`${BASE}/api/auth/login`, {
    data: { username: 'wang', password: '123456' }
  })
  const data = (await res.json()).data
  await page.goto(BASE + '/login')
  await page.evaluate((p) => {
    localStorage.setItem('ylysh_token', p.token)
    localStorage.setItem('ylysh_user', JSON.stringify(p.user))
    localStorage.setItem('ylysh_elders', JSON.stringify(p.elders))
  }, data)

  await page.goto(BASE + '/effect', { waitUntil: 'networkidle' })
  await page.waitForTimeout(2000)

  // 记录首屏高度
  const shortH = await page.evaluate(() => document.body.scrollHeight)

  // 展开详细分析
  await page.locator('.more-bar').click()
  await page.waitForTimeout(900)
  const longH = await page.evaluate(() => document.body.scrollHeight)
  await page.screenshot({ path: 'D:/Medical/.shots/effect-expanded.png', fullPage: true })

  // 点「转随访工单」看确认框
  await page.locator('.verdict-actions button').first().click()
  await page.waitForTimeout(600)
  await page.screenshot({ path: 'D:/Medical/.shots/effect-dispatch.png' })

  console.log(`首屏高 ${shortH}px → 展开后 ${longH}px`)
  console.log(errors.length ? 'ERRORS: ' + errors.join(' | ') : 'ok')
  await browser.close()
})()

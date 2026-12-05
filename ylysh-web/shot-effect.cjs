/**
 * 照护效果页验收：窗口切换是否重新取数、KPI 卡能否下钻。
 */
const { chromium } = require('playwright-core')
const BASE = 'http://localhost:8080'

;(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 1100 }, deviceScaleFactor: 2 })
  const errors = []
  const reqs = []
  page.on('pageerror', (e) => errors.push(String(e)))
  page.on('console', (m) => m.type() === 'error' && errors.push('CONSOLE: ' + m.text()))
  page.on('request', (r) => {
    if (r.url().includes('/api/statistics/effect')) reqs.push(r.url().split('/api/')[1])
  })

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
  await page.waitForTimeout(2200)
  await page.screenshot({ path: 'D:/Medical/.shots/effect-default.png', fullPage: true })

  // 切到 14 天
  await page.getByText('14 天', { exact: true }).click()
  await page.waitForTimeout(2000)
  await page.screenshot({ path: 'D:/Medical/.shots/effect-14d.png', fullPage: true })

  // 点第一张 KPI 卡下钻
  await page.locator('.kpi-card').first().click()
  await page.waitForTimeout(800)
  await page.screenshot({ path: 'D:/Medical/.shots/effect-drill.png', fullPage: true })

  console.log('effect 请求:', reqs.join(' | '))
  console.log(errors.length ? 'ERRORS: ' + errors.join(' | ') : 'ok')
  await browser.close()
})()

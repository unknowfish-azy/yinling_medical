/**
 * 决策深度页截图：登录拿 token → 写 localStorage → 逐个 tab 截图。
 * 只用于本地验证交互改造效果，不进产物。
 */
const { chromium } = require('playwright-core')

const BASE = 'http://localhost:8080'

async function login(page) {
  const res = await page.request.post(`${BASE}/api/auth/login`, {
    data: { username: 'wang', password: '123456' }
  })
  const body = await res.json()
  if (body.code !== 0) throw new Error('登录失败: ' + body.message)
  return body.data
}

;(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 }, deviceScaleFactor: 2 })
  const errors = []
  page.on('pageerror', (e) => errors.push(String(e)))
  page.on('console', (msg) => {
    if (msg.type() === 'error') errors.push('CONSOLE: ' + msg.text())
  })

  const data = await login(page)
  await page.goto(BASE + '/login')
  await page.evaluate((payload) => {
    localStorage.setItem('ylysh_token', payload.token)
    localStorage.setItem('ylysh_user', JSON.stringify(payload.user))
    localStorage.setItem('ylysh_elders', JSON.stringify(payload.elders))
  }, data)

  await page.goto(BASE + '/depth', { waitUntil: 'networkidle' })
  await page.waitForTimeout(2500)
  await page.screenshot({ path: 'D:/Medical/.shots/depth-uncertainty.png', fullPage: true })

  // 因果稳健性：先截默认，再拖几下窗口让曲线长出来
  await page.getByRole('tab', { name: '因果稳健性' }).click()
  await page.waitForTimeout(1200)
  if (errors.length) console.log('ERRORS: ' + errors.join(' | '))
  await page.screenshot({ path: 'D:/Medical/.shots/depth-causal.png', fullPage: true })

  await page.getByRole('tab', { name: '最优分配' }).click()
  await page.waitForTimeout(1500)
  await page.screenshot({ path: 'D:/Medical/.shots/depth-allocation.png', fullPage: true })

  await page.getByRole('tab', { name: '策略推演' }).click()
  await page.waitForTimeout(1200)
  await page.screenshot({ path: 'D:/Medical/.shots/depth-projection.png', fullPage: true })

  console.log(errors.length ? 'ERRORS: ' + errors.join(' | ') : 'ok')
  await browser.close()
})()

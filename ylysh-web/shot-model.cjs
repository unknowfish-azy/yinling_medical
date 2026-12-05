/**
 * 模型中心改造成效验收：首屏判读、主次指标、主图、折叠展开。
 * /model 是后台页：既要有 admin token 过 requiresAdmin，也要家属 token 过全局守卫。
 */
const { chromium } = require('playwright-core')
const BASE = 'http://localhost:8080'

async function login(page, path, user) {
  const res = await page.request.post(BASE + path, { data: user })
  const body = await res.json()
  if (body.code !== 0) throw new Error(`登录失败 ${path}: ${body.message}`)
  return body.data
}

;(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 1100 }, deviceScaleFactor: 2 })
  const errors = []
  page.on('pageerror', (e) => errors.push(String(e)))
  page.on('console', (m) => m.type() === 'error' && errors.push('CONSOLE: ' + m.text()))

  const family = await login(page, '/api/auth/login', { username: 'wang', password: '123456' })
  const admin = await login(page, '/api/admin/auth/login', { username: 'admin', password: '123456' })
  await page.goto(BASE + '/login')
  await page.evaluate(({ f, a }) => {
    localStorage.setItem('ylysh_token', f.token)
    localStorage.setItem('ylysh_user', JSON.stringify(f.user))
    localStorage.setItem('ylysh_elders', JSON.stringify(f.elders || []))
    localStorage.setItem('ylysh_admin_token', a.token)
    localStorage.setItem('ylysh_admin_user', JSON.stringify(a.user))
  }, { f: family, a: admin })

  await page.goto(BASE + '/model', { waitUntil: 'networkidle' })
  await page.waitForTimeout(2500)
  await page.screenshot({ path: 'D:/Medical/.shots/model-first.png', fullPage: true })

  const hasVerdict = await page.locator('.verdict').count()
  const moreBar = await page.locator('.more-bar').count()
  console.log(`verdict=${hasVerdict} moreBar=${moreBar} url=${page.url()}`)

  if (moreBar) {
    await page.locator('.more-bar').first().click()
    await page.waitForTimeout(1200)
    await page.screenshot({ path: 'D:/Medical/.shots/model-expanded.png', fullPage: true })
    console.log('展开后 detail 可见:', await page.locator('.detail-stack').isVisible())
  }

  console.log(errors.length ? 'ERRORS: ' + errors.join(' | ') : 'ok')
  await browser.close()
})()

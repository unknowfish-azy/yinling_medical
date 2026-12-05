/**
 * 交互验证：拖动滑块让曲线长出来 + 点击行开下钻抽屉。
 * 只做本地验收，不进产物。
 */
const { chromium } = require('playwright-core')
const BASE = 'http://localhost:8080'

;(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 }, deviceScaleFactor: 2 })
  const errors = []
  const requests = []
  page.on('pageerror', (e) => errors.push(String(e)))
  page.on('console', (m) => m.type() === 'error' && errors.push('CONSOLE: ' + m.text()))
  page.on('request', (r) => {
    if (r.url().includes('/api/depth/allocation')) requests.push(r.url())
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

  await page.goto(BASE + '/depth', { waitUntil: 'networkidle' })
  await page.getByRole('tab', { name: '最优分配' }).click()
  await page.waitForTimeout(1500)

  // 人力滑块：沿轨道点五个位置，让后端多算几次
  const slider = page.locator('.el-slider').first()
  const box = await slider.boundingBox()
  for (const ratio of [0.15, 0.3, 0.5, 0.7, 0.9]) {
    await page.mouse.click(box.x + box.width * ratio, box.y + box.height / 2)
    await page.waitForTimeout(900)
  }
  await page.waitForTimeout(1200)
  await page.screenshot({ path: 'D:/Medical/.shots/depth-alloc-sweep.png', fullPage: true })

  // 点表格行开抽屉
  const row = page.locator('#pane-allocation .el-table__row').first()
  await row.scrollIntoViewIfNeeded()
  const rowBox = await row.boundingBox()
  await page.mouse.click(rowBox.x + 60, rowBox.y + rowBox.height / 2)
  await page.waitForTimeout(900)
  await page.screenshot({ path: 'D:/Medical/.shots/depth-drawer.png', fullPage: true })

  console.log('allocation 请求次数:', requests.length)
  console.log('请求样例:', requests.slice(-3).join('\n'))
  console.log(errors.length ? 'ERRORS: ' + errors.join(' | ') : 'ok')
  await browser.close()
})()

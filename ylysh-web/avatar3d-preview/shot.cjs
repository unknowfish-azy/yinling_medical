/**
 * 无头截图：playwright-core + 系统 Edge，不用下内核。
 * 产出 avatar3d-preview/shot.png（六格：正/侧/四分之三/说话/实际尺寸）。
 * 改完造型先跑这个看一眼，比起前端整套构建快得多。
 */
const { chromium } = require('playwright-core')
;(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  const page = await browser.newPage({ viewport: { width: 680, height: 980 }, deviceScaleFactor: 2 })
  const errors = []
  page.on('pageerror', (e) => errors.push(String(e)))
  await page.goto('http://localhost:5199/avatar3d-preview/preview.html', { waitUntil: 'load' })
  await page.waitForTimeout(1500)
  await page.screenshot({ path: 'D:/Medical/ylysh-web/avatar3d-preview/shot.png', fullPage: true })
  if (errors.length) console.log('ERRORS: ' + errors.join(' | '))
  else console.log('ok')
  await browser.close()
})()

/** 头部特写（3 倍像素比），看五官细节用 */
const { chromium } = require('playwright-core')
;(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  const page = await browser.newPage({ viewport: { width: 680, height: 980 }, deviceScaleFactor: 3 })
  await page.goto('http://localhost:5199/avatar3d-preview/preview.html', { waitUntil: 'load' })
  await page.waitForTimeout(1500)
  await page.screenshot({ path: 'D:/Medical/ylysh-web/avatar3d-preview/head.png', clip: { x: 24, y: 24, width: 300, height: 300 } })
  console.log('ok')
  await browser.close()
})()

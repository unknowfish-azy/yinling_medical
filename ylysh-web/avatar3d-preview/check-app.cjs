/** 用系统 Edge 打开线上页面，确认没有报错（前端产物改完必跑） */
const { chromium } = require('playwright-core')
;(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  const page = await browser.newPage({ viewport: { width: 1280, height: 800 } })
  const errors = []
  page.on('pageerror', (e) => errors.push(String(e)))
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()) })
  await page.goto('http://localhost:8080/index.html', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  console.log('title:', await page.title())
  console.log('errors:', errors.length ? errors.join(' | ') : 'none')
  await browser.close()
})()

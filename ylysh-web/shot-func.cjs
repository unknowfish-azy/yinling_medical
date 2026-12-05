/**
 * 批量截取日常功能页，用于诊断「页面单调」的具体表现。
 */
const { chromium } = require('playwright-core')
const BASE = 'http://localhost:8080'

const PAGES = [
  ['plan', '/plan'],
  ['records', '/records'],
  ['safety', '/plan/safety'],
  ['druglib', '/kg/library'],
  ['notify', '/notify-settings'],
  ['care', '/care'],
  ['tasks', '/tasks']
]

;(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 }, deviceScaleFactor: 1 })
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

  const report = []
  for (const [name, path] of PAGES) {
    await page.goto(BASE + path, { waitUntil: 'networkidle' })
    await page.waitForTimeout(1200)
    const info = await page.evaluate(() => ({
      height: document.body.scrollHeight,
      tables: document.querySelectorAll('.el-table').length,
      buttons: document.querySelectorAll('button').length,
      cards: document.querySelectorAll('.el-card').length,
      empty: document.querySelectorAll('.el-empty').length,
      text: (document.querySelector('.page')?.innerText || '').slice(0, 180).replace(/\n/g, ' | ')
    }))
    report.push(`${name.padEnd(9)} 高=${String(info.height).padStart(5)} 表=${info.tables} 钮=${info.buttons} 卡=${info.cards} 空=${info.empty}\n           ${info.text}`)
    await page.screenshot({ path: `D:/Medical/.shots/func-${name}.png`, fullPage: true })
  }

  console.log(report.join('\n'))
  console.log(errors.length ? 'ERRORS: ' + errors.slice(0, 5).join(' | ') : 'ok')
  await browser.close()
})()

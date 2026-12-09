// 交互压测：连续切换动作/表情/环境，抓取异常与帧率抖动
import { chromium } from 'file:///e:/ICT/Medical/ylysh-web/node_modules/playwright-core/index.mjs'

const EXE = 'C:\\Users\\33908\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'
const BASE = process.env.DH_BASE || 'http://localhost:5178'

const browser = await chromium.launch({
  executablePath: EXE,
  headless: true,
  args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-webgl', '--ignore-gpu-blocklist']
})
const page = await browser.newPage({ viewport: { width: 480, height: 900 } })
const errors = []
page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()) })
page.on('pageerror', (e) => errors.push('PAGEERROR ' + String(e)))

await page.goto(BASE + '/guardian-twin-showcase', { waitUntil: 'networkidle' })
await page.waitForTimeout(4000)

const labels = await page.locator('button').allInnerTexts()
console.log('BUTTONS:', JSON.stringify(labels))

for (const label of ['聆听', '思考', '回答', '提醒', '待命']) {
  const btn = page.getByRole('button', { name: label, exact: true }).first()
  if (await btn.count()) {
    await btn.click()
    await page.waitForTimeout(900)
  }
}
for (const label of ['微笑', '关切', '提醒', '平静']) {
  const btn = page.getByRole('button', { name: label, exact: true }).first()
  if (await btn.count()) {
    await btn.click()
    await page.waitForTimeout(900)
  }
}
for (const label of ['独立展示', '家庭陪伴']) {
  const btn = page.getByRole('button', { name: label, exact: true }).first()
  if (await btn.count()) {
    await btn.click()
    await page.waitForTimeout(1200)
  }
}

// 快速连点同一按钮，制造动画交叉淡入压力
const fast = page.getByRole('button', { name: '回答', exact: true }).first()
for (let i = 0; i < 12; i++) {
  await fast.click()
  await page.waitForTimeout(120)
}

const fps = await page.evaluate(() => new Promise((resolve) => {
  let frames = 0
  const start = performance.now()
  const loop = () => {
    frames += 1
    if (performance.now() - start < 2000) requestAnimationFrame(loop)
    else resolve(Math.round((frames / (performance.now() - start)) * 1000))
  }
  requestAnimationFrame(loop)
}))

console.log('FPS_AFTER_INTERACTION:', fps)
console.log('ERRORS:', errors.length ? JSON.stringify([...new Set(errors)].slice(0, 15), null, 1) : 'none')

await browser.close()

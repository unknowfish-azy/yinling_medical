// 本地自测：加载数字人预览页，验证模型渲染、状态切换与动画推进
import { chromium } from 'file:///e:/ICT/Medical/ylysh-web/node_modules/playwright-core/index.mjs'

const URL = process.env.DH_URL || 'http://localhost:5178/digital-human-preview'
const EXE = 'C:\\Users\\33908\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'

const browser = await chromium.launch({
  executablePath: EXE,
  headless: true,
  args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-webgl', '--ignore-gpu-blocklist']
})
const page = await browser.newPage({ viewport: { width: 480, height: 900 } })

const errors = []
page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()) })
page.on('pageerror', (e) => errors.push(String(e)))

await page.goto(URL, { waitUntil: 'networkidle' })
await page.waitForSelector('.dh-glb-stage canvas', { timeout: 20000 })
await page.waitForTimeout(2500)

const meta = async () => (await page.locator('.preview .meta').innerText()).replace(/\s+/g, ' ').trim()
const shot = async () => Buffer.from(await page.screenshot({ type: 'jpeg', quality: 80 }))

const a1 = await shot()
await page.waitForTimeout(2200)
const a2 = await shot()
console.log('IDLE_META:', await meta())
console.log('IDLE_ANIM_ADVANCES:', !a1.equals(a2))

const states = [
  ['听我说', 'Listen'],
  ['回答', 'Speak'],
  ['想一想', 'Think'],
  ['提醒', 'Concerned'],
  ['待命', 'Idle_Breathing']
]
for (const [label, clip] of states) {
  await page.getByRole('button', { name: label }).click()
  await page.waitForTimeout(1800)
  const text = await meta()
  const s1 = await shot()
  await page.waitForTimeout(1500)
  const s2 = await shot()
  console.log(`STATE ${label} ->`, text, '| CLIP_OK:', text.includes(clip), '| ADV:', !s1.equals(s2))
}

const glb = await page.evaluate(async () => {
  const r = await fetch('/digital-human/elder-female.glb')
  return { status: r.status, bytes: (await r.arrayBuffer()).byteLength }
})
console.log('GLB_FETCH:', JSON.stringify(glb))
console.log('CONSOLE_ERRORS:', errors.length ? JSON.stringify(errors.slice(0, 10)) : 'none')

await browser.close()

// 运行时诊断：抓取数字伙伴展示页与数字人预览页的控制台错误、模型解析结果与帧率
import { chromium } from 'file:///e:/ICT/Medical/ylysh-web/node_modules/playwright-core/index.mjs'

const EXE = 'C:\\Users\\33908\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'
const BASE = process.env.DH_BASE || 'http://localhost:5178'

const browser = await chromium.launch({
  executablePath: EXE,
  headless: true,
  args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-webgl', '--ignore-gpu-blocklist']
})

async function probe(path, label) {
  const page = await browser.newPage({ viewport: { width: 480, height: 900 } })
  const errors = []
  const warnings = []
  page.on('console', (m) => {
    if (m.type() === 'error') errors.push(m.text())
    if (m.type() === 'warning') warnings.push(m.text())
  })
  page.on('pageerror', (e) => errors.push('PAGEERROR ' + String(e)))
  await page.goto(BASE + path, { waitUntil: 'networkidle' })
  await page.waitForTimeout(6000)

  const info = await page.evaluate(() => {
    const canvas = document.querySelector('canvas')
    let webgl = false
    try {
      webgl = Boolean(canvas && (canvas.getContext('webgl2') || canvas.getContext('webgl')))
    } catch {
      webgl = false
    }
    return {
      title: document.title,
      hasCanvas: Boolean(canvas),
      canvasSize: canvas ? [canvas.width, canvas.height] : null,
      webgl,
      bodyText: document.body.innerText.replace(/\s+/g, ' ').slice(0, 600)
    }
  })

  // 帧率采样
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

  console.log(`\n===== ${label} =====`)
  console.log('INFO:', JSON.stringify(info))
  console.log('FPS:', fps)
  console.log('ERRORS:', errors.length ? JSON.stringify(errors.slice(0, 12), null, 1) : 'none')
  console.log('WARNINGS:', warnings.length ? JSON.stringify([...new Set(warnings)].slice(0, 12), null, 1) : 'none')
  await page.close()
}

await probe('/guardian-twin-showcase', 'guardian-twin-showcase')
await probe('/digital-human-preview', 'digital-human-preview')

await browser.close()

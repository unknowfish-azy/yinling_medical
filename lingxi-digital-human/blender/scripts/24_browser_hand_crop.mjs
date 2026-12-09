// 精确截图：把「手部顶点」投影到屏幕坐标，裁出左手区域对比各形态键状态。
import { chromium } from 'file:///e:/ICT/Medical/ylysh-web/node_modules/playwright-core/index.mjs'
import fs from 'node:fs'

const EXE = 'C:\\Users\\33908\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'
const BASE = process.env.DH_BASE || 'http://localhost:5178'
const OUT = 'e:/ICT/Medical/lingxi-digital-human/blender/renders'
fs.mkdirSync(OUT, { recursive: true })

const browser = await chromium.launch({
  executablePath: EXE,
  headless: true,
  args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-webgl', '--ignore-gpu-blocklist']
})
const page = await browser.newPage({ viewport: { width: 640, height: 900 } })
const errors = []
page.on('pageerror', (e) => errors.push('PAGEERROR ' + String(e)))
page.on('console', (m) => {
  if (m.type() === 'error') errors.push(m.text())
})

await page.goto(BASE + '/digital-human-preview', { waitUntil: 'networkidle' })
await page.waitForSelector('.dh-glb-stage canvas', { timeout: 60000 })
await page.waitForTimeout(2500)

// 左手（世界 x < 0）且高度在手指 / 手腕区间的顶点 → 屏幕范围
const handBox = await page.evaluate(() => {
  const comp = document.querySelector('.dh-glb').__vueParentComponent
  const model = comp.setupState.model
  const camera = comp.setupState.camera
  const canvas = comp.setupState.renderer.domElement
  const rect = canvas.getBoundingClientRect()
  const cw = rect.width
  const ch = rect.height
  const Vector3 = model.position.constructor
  const world = new Vector3()
  const ndc = new Vector3()
  let minX = Infinity
  let maxX = -Infinity
  let minY = Infinity
  let maxY = -Infinity
  let candidates = 0
  model.traverse((item) => {
    const pos = item.geometry?.attributes?.position
    if (!pos) return
    item.updateWorldMatrix(true, false)
    for (let i = 0; i < pos.count; i += 1) {
      world.fromBufferAttribute(pos, i).applyMatrix4(item.matrixWorld)
      if (world.x < -0.14 && world.x > -0.34 && world.y > 0.66 && world.y < 0.82) {
        candidates += 1
        ndc.copy(world).project(camera)
        const sx = rect.left + (ndc.x * 0.5 + 0.5) * cw
        const sy = rect.top + (-ndc.y * 0.5 + 0.5) * ch
        if (sx < minX) minX = sx
        if (sx > maxX) maxX = sx
        if (sy < minY) minY = sy
        if (sy > maxY) maxY = sy
      }
    }
  })
  return { minX, maxX, minY, maxY, candidates, canvas: { left: rect.left, top: rect.top, cw, ch } }
})
console.log('HAND_BOX:', JSON.stringify(handBox))

const pad = 26
const clip = {
  x: Math.max(0, handBox.minX - pad),
  y: Math.max(0, handBox.minY - pad),
  width: Math.min(640, handBox.maxX - handBox.minX + pad * 2),
  height: handBox.maxY - handBox.minY + pad * 2
}
console.log('CLIP:', JSON.stringify(clip))

const call = (fn, args) =>
  page.evaluate(
    ([f, a]) => {
      document.querySelector('.dh-glb').__vueParentComponent.exposed[f](...a)
    },
    [fn, args]
  )

const shot = async (name) => {
  await page.screenshot({ path: `${OUT}/${name}.png`, clip })
  console.log('SHOT', name)
}

await shot('hc_0_neutral')

await call('setFinger', ['left', 'Index', 1])
await page.waitForTimeout(900)
await shot('hc_1_index_curl')

await call('setFinger', ['left', 'Index', 0])
await call('setFinger', ['left', 'Thumb', 1])
await page.waitForTimeout(900)
await shot('hc_2_thumb_curl')

const fist = {
  fingers: {
    Thumb: { curl: 1 },
    Index: { curl: 1 },
    Middle: { curl: 1 },
    Ring: { curl: 1 },
    Pinky: { curl: 1 }
  }
}
await call('setHandPose', [{ left: fist, right: fist }])
await page.waitForTimeout(1000)
await shot('hc_3_fist')

await call('setFinger', ['left', 'Pinky', 0, 1])
await page.waitForTimeout(900)
await shot('hc_4_pinky_open')

await call('resetJoints', [])
await page.waitForTimeout(1400)
await shot('hc_5_reset')

console.log('ERRORS:', errors.length ? JSON.stringify([...new Set(errors)].slice(0, 10), null, 1) : 'none')
await browser.close()

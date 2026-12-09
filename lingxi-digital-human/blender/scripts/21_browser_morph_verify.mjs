// 浏览器验证：模型加载无报错、手指/关节形态键可驱动、变形生效、帧率无下降。
// 覆盖两条集成路径：
//   1) /digital-human-preview → DigitalHumanGLB（defineExpose 直接暴露）；
//   2) /guardian-twin-showcase → GuardianTwinScene(useGuardianTwin) 转发。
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
page.on('console', (m) => {
  if (m.type() === 'error') errors.push(m.text())
})
page.on('pageerror', (e) => errors.push('PAGEERROR ' + String(e)))

await page.goto(BASE + '/digital-human-preview', { waitUntil: 'networkidle' })
await page.waitForSelector('.dh-glb-stage canvas', { timeout: 60000 })
await page.waitForTimeout(3000)

const names = await page.evaluate(() => {
  const el = document.querySelector('.dh-glb')
  const exposed = el?.__vueParentComponent?.exposed
  return exposed ? exposed.morphNames() : null
})
console.log('MORPH_COUNT:', names ? names.length : 'N/A')
console.log(
  'FINGER_KEYS:',
  names ? names.filter((n) => n.startsWith('Finger_')).length : 'N/A'
)
console.log(
  'JOINT_KEYS:',
  names
    ? names.filter((n) => /Hand_Grip|Hand_Open|Wrist_Flex|Elbow_Flex/.test(n)).length
    : 'N/A'
)

const call = (fn, args) =>
  page.evaluate(
    ([f, a]) => {
      const el = document.querySelector('.dh-glb')
      const exposed = el?.__vueParentComponent?.exposed
      if (!exposed || typeof exposed[f] !== 'function') return false
      exposed[f](...a)
      return true
    },
    [fn, args]
  )

const fps = () =>
  page.evaluate(
    () =>
      new Promise((resolve) => {
        let frames = 0
        const start = performance.now()
        const loop = () => {
          frames += 1
          if (performance.now() - start < 2000) requestAnimationFrame(loop)
          else resolve(Math.round((frames / (performance.now() - start)) * 1000))
        }
        requestAnimationFrame(loop)
      })
  )

const shot = (n) => page.screenshot({ path: `${OUT}/${n}.png` })

console.log('FPS_BASELINE:', await fps())
await shot('bv_0_neutral')

console.log('SET index_curl_l:', await call('setFinger', ['left', 'Index', 1]))
await page.waitForTimeout(900)
await shot('bv_1_index_curl_l')

console.log('SET middle_curl_r:', await call('setFinger', ['left', 'Index', 0]))
console.log('SET middle_curl_r:', await call('setFinger', ['right', 'Middle', 1]))
await page.waitForTimeout(900)
await shot('bv_2_middle_curl_r')

const fist = (side) => ({
  fingers: {
    Thumb: { curl: 1 },
    Index: { curl: 1 },
    Middle: { curl: 1 },
    Ring: { curl: 1 },
    Pinky: { curl: 1 }
  },
  wrist: 0.3
})
console.log('SET fist_both:', await call('setHandPose', [{ left: fist('left'), right: fist('right') }]))
await page.waitForTimeout(1000)
await shot('bv_3_fist_both')

console.log('RESET:', await call('resetJoints', []))
await page.waitForTimeout(900)
console.log('SET elbow_r:', await call('setJoint', ['right', 'elbow', 1]))
await page.waitForTimeout(900)
await shot('bv_4_elbow_r')

console.log('RESET:', await call('resetJoints', []))
await page.waitForTimeout(1500)
await shot('bv_5_reset')
console.log('FPS_AFTER_MORPH:', await fps())

// 集成路径 2：展示页经 GuardianTwinScene 暴露同一套 API
await page.goto(BASE + '/guardian-twin-showcase', { waitUntil: 'networkidle' })
await page.waitForTimeout(6000)
const twinOk = await page.evaluate(() => {
  const el = document.querySelector('.twin-scene')
  const exposed = el?.__vueParentComponent?.exposed
  return Boolean(exposed && typeof exposed.setFinger === 'function')
})
console.log('SHOWCASE_SETFINGER_EXPOSED:', twinOk)
if (twinOk) {
  await page.evaluate(() => {
    document.querySelector('.twin-scene').__vueParentComponent.exposed.setFinger('left', 'Thumb', 1)
  })
  await page.waitForTimeout(900)
  await shot('bv_6_showcase_thumb')
  console.log('SHOWCASE_FPS:', await fps())
}

console.log('ERRORS:', errors.length ? JSON.stringify([...new Set(errors)].slice(0, 15), null, 1) : 'none')
await browser.close()

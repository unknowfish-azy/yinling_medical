// 数值验证：直接读 three 网格上的形态键权重，确认目标值 → 平滑 → 写回全链路生效。
import { chromium } from 'file:///e:/ICT/Medical/ylysh-web/node_modules/playwright-core/index.mjs'

const EXE = 'C:\\Users\\33908\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'
const BASE = process.env.DH_BASE || 'http://localhost:5178'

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
await page.waitForTimeout(2500)

/** 读某个形态键在网格上的实际权重（取第一条 primitive） */
const readWeight = (name) =>
  page.evaluate((n) => {
    const el = document.querySelector('.dh-glb')
    const ctl = el?.__vueParentComponent?.setupState?.morphCtl
    if (!ctl) return null
    for (const slot of ctl.slots || []) {
      const index = slot.dict[n]
      if (index !== undefined) return slot.influences[index]
    }
    return null
  }, name)

const call = (fn, args) =>
  page.evaluate(
    ([f, a]) => {
      const exposed = document.querySelector('.dh-glb').__vueParentComponent.exposed
      exposed[f](...a)
    },
    [fn, args]
  )

const KEYS = [
  'Finger_Index_Curl_L',
  'Finger_Middle_Curl_R',
  'Hand_Grip_L',
  'Wrist_Flex_L',
  'Elbow_Flex_R',
  'Mouth_Open'
]

const snapshot = async (keys) =>
  JSON.stringify(
    Object.fromEntries(await Promise.all(keys.map(async (k) => [k, await readWeight(k)])))
  )

console.log('BEFORE:', await snapshot(KEYS))

await call('setFinger', ['left', 'Index', 1])
await page.waitForTimeout(1000)
console.log('INDEX_CURL_L after set 1.0:', await readWeight('Finger_Index_Curl_L'))
console.log(
  'DETAIL:',
  await page.evaluate(() => {
    const ctl = document.querySelector('.dh-glb').__vueParentComponent.setupState.morphCtl
    const slot = ctl.slots[0]
    const index = slot.dict['Finger_Index_Curl_L']
    return JSON.stringify({
      index,
      raw: slot.influences[index],
      current: ctl.current['Finger_Index_Curl_L'],
      targets: ctl.targets,
      active: [...ctl.active],
      slots: ctl.slots.length,
      isReactive: Object.isFrozen(slot.influences)
    })
  })
)

await call('setFinger', ['left', 'Index', 0])
await call('setFinger', ['right', 'Middle', 1])
await page.waitForTimeout(1000)
console.log('INDEX back to 0:', await readWeight('Finger_Index_Curl_L'))
console.log('MIDDLE_CURL_R after set 1.0:', await readWeight('Finger_Middle_Curl_R'))

const fist = (wrist) => ({
  fingers: {
    Thumb: { curl: 1 },
    Index: { curl: 1 },
    Middle: { curl: 1 },
    Ring: { curl: 1 },
    Pinky: { curl: 1 }
  },
  wrist
})
await call('setHandPose', [{ left: fist(0.4), right: fist(0) }])
await page.waitForTimeout(1200)
console.log('FIST Hand_Grip_L (wrist):', await readWeight('Wrist_Flex_L'))
console.log('FIST Middle_Curl_R:', await readWeight('Finger_Middle_Curl_R'))

await call('setJoint', ['right', 'elbow', 1])
await page.waitForTimeout(1000)
console.log('ELBOW_FLEX_R after set 1.0:', await readWeight('Elbow_Flex_R'))

await call('resetJoints', [])
await page.waitForTimeout(1500)
console.log('AFTER RESET:', await snapshot(KEYS))

// 动画 clip 仍在跑：口型键应保持 clip/唇形驱动，不被关节控制器清零
await call('setFinger', ['left', 'Thumb', 1])
await page.waitForTimeout(800)
console.log('Mouth_Open 未被关节控制影响（仍由 clip 驱动）:', await readWeight('Mouth_Open'))

console.log('ERRORS:', errors.length ? JSON.stringify([...new Set(errors)].slice(0, 15), null, 1) : 'none')
await browser.close()

import { spawn } from 'node:child_process'
import { createHash } from 'node:crypto'
import { existsSync } from 'node:fs'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright-core'

/**
 * 视觉回归基线
 *
 * 用构建产物起一个 preview，把后端接口全部拦成桩数据，
 * 在 1440 / 1280 / 768 / 390 四档下截首页与记录页。
 *   npm run visual:baseline  写入 tests/visual/baseline
 *   npm run visual:check     与基线比对，有差异退出码 1
 *
 * 浏览器优先用本机 Edge/Chrome，也可通过 CHROME_PATH 指定。
 */
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const BASELINE_DIR = resolve(ROOT, 'tests/visual/baseline')
const PORT = 4174
const BASE_URL = `http://127.0.0.1:${PORT}`
const UPDATE = process.argv.includes('--update')

const VIEWPORTS = [
  { name: '1440', width: 1440, height: 900 },
  { name: '1280', width: 1280, height: 800 },
  { name: '768', width: 768, height: 1024 },
  { name: '390', width: 390, height: 844 }
]

const PAGES = [
  { name: 'home', path: '/home' },
  { name: 'records', path: '/records' }
]

const TODAY = new Date().toISOString().slice(0, 10)

const PLANS = [
  { id: 11, elderId: 1, medicineName: '二甲双胍缓释片', dosage: '0.5g × 1 片', remindTime: '08:00', status: 1 },
  { id: 12, elderId: 1, medicineName: '缬沙坦胶囊', dosage: '80mg × 1 粒', remindTime: '12:30', status: 1 },
  { id: 13, elderId: 1, medicineName: '阿托伐他汀钙片', dosage: '20mg × 1 片', remindTime: '20:00', status: 1 }
]

const RECORDS = [
  { id: 101, elderId: 1, elderName: '王秀兰', planId: 11, medicineName: '二甲双胍缓释片', time: `${TODAY} 08:04:00`, asrText: '吃了', status: 3 },
  { id: 102, elderId: 1, elderName: '王秀兰', planId: 12, medicineName: '缬沙坦胶囊', time: `${TODAY} 12:41:00`, asrText: '还没吃', status: 6 },
  { id: 103, elderId: 1, elderName: '王秀兰', planId: null, medicineName: null, time: `${TODAY} 14:02:00`, asrText: '血压有点高', status: 5 }
]

function apiStub(url) {
  if (url.includes('/api/home/overview')) {
    return {
      code: 0,
      data: {
        elderCount: 2,
        assessed: true,
        moduleHints: [],
        brief: {
          generatedAt: `${TODAY} 08:00:00`,
          yesterday: '昨天应服 3 剂，已确认 2 剂、漏服 1 剂，当日依从率 67%。',
          today: '王秀兰近 14 天风险分 36（中风险）；未来 24 小时预计漏服 1 次。',
          attention: '有 2 条需关注的记录，建议看看具体说了什么。',
          facts: {
            adherence: 67,
            rateAvailable: true,
            risk: 36,
            riskAvailable: true,
            riskLevel: '中风险'
          }
        }
      }
    }
  }
  if (url.includes('/api/family/context')) {
    return {
      code: 0,
      data: { elderId: 1, plans: PLANS, sosCount: 1, severeCount: 2, pendingCount: 0 }
    }
  }
  if (url.includes('/api/medication-plan/list')) {
    return { code: 0, data: PLANS }
  }
  if (url.includes('/api/record/list')) {
    return {
      code: 0,
      data: { records: RECORDS, total: RECORDS.length, stats: { severe: 2, suspected: 1 } }
    }
  }
  if (url.includes('/api/notify/unread-count')) {
    return { code: 0, data: { count: 2 } }
  }
  if (url.includes('/api/notify/inbox')) {
    return {
      code: 0,
      data: [
        {
          id: 1,
          title: '严重漏服提醒',
          content: '王秀兰 12:30 的缬沙坦胶囊尚未确认',
          severity: 'warning',
          createdAt: `${TODAY} 13:10:00`
        }
      ]
    }
  }
  if (url.includes('/api/family/elders/pending-count')) {
    return { code: 0, data: { count: 0 } }
  }
  if (url.includes('/api/emergency/list')) {
    return { code: 0, data: [] }
  }
  return { code: 0, data: [] }
}

function findBrowser() {
  const candidates = [
    process.env.CHROME_PATH,
    'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
    'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe',
    'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe'
  ].filter(Boolean)
  return candidates.find((path) => existsSync(path))
}

function startPreview() {
  const viteBin = resolve(ROOT, 'node_modules/vite/bin/vite.js')
  const child = spawn(
    process.execPath,
    [viteBin, 'preview', '--host', '127.0.0.1', '--port', String(PORT), '--strictPort'],
    { cwd: ROOT, stdio: 'ignore' }
  )
  return child
}

async function waitForServer(timeoutMs = 25000) {
  const start = Date.now()
  while (Date.now() - start < timeoutMs) {
    try {
      const response = await fetch(BASE_URL)
      if (response.ok) return
    } catch {
      // 还没起来
    }
    await new Promise((resolveWait) => setTimeout(resolveWait, 400))
  }
  throw new Error('vite preview 启动超时，请先执行 npm run build')
}

async function capture(browser) {
  const shots = []
  for (const viewport of VIEWPORTS) {
    for (const pageInfo of PAGES) {
      const context = await browser.newContext({
        viewport: { width: viewport.width, height: viewport.height },
        reducedMotion: 'reduce'
      })
      await context.addInitScript(() => {
        localStorage.setItem('ylysh_token', 'visual-token')
        localStorage.setItem('ylysh_user', JSON.stringify({ username: 'wang', nickname: '家属' }))
        localStorage.setItem('ylysh_elders', JSON.stringify([
          { id: 1, name: '王秀兰' },
          { id: 2, name: '李建国' }
        ]))
      })
      const page = await context.newPage()
      await page.route('**/backend/api/**', (route) => {
        const url = route.request().url()
        if (url.includes('/api/events/subscribe')) {
          return route.abort()
        }
        return route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify(apiStub(url))
        })
      })

      await page.goto(`${BASE_URL}${pageInfo.path}`, { waitUntil: 'networkidle' })
      await page.addStyleTag({
        content: [
          '*,*::before,*::after{animation-duration:0s!important;transition:none!important}',
          // 悬浮助手与演示引导是延迟加载的动效元素，截图时隐藏，避免等待差异被算成布局回归
          '.ai-robot,.demo-guide{display:none!important}'
        ].join('')
      })
      await page.waitForTimeout(600)

      const fileName = `${pageInfo.name}-${viewport.name}.png`
      const buffer = await page.screenshot({ fullPage: false })
      shots.push({ fileName, buffer })
      await context.close()
    }
  }
  return shots
}

function digest(buffer) {
  return createHash('sha256').update(buffer).digest('hex')
}

/**
 * 允许的像素差异比例。
 * 同一份构建在不同浏览器进程里，文字抗锯齿会产生零星差异（约 0.2%），
 * 旧版用 sha256 严格比对会因此随机失败；改成按像素比例判断：
 * 真正的布局/配色回归通常远超 0.6%，文字边缘的抖动则会被忽略。
 */
const MAX_DIFF_RATIO = 0.006

async function diffRatio(page, baselineBuffer, shotBuffer) {
  return page.evaluate(
    async ([a64, b64]) => {
      const load = (src) =>
        new Promise((resolveImage, reject) => {
          const img = new Image()
          img.onload = () => resolveImage(img)
          img.onerror = reject
          img.src = src
        })
      const [before, after] = await Promise.all([load(a64), load(b64)])
      if (before.width !== after.width || before.height !== after.height) {
        return { ratio: 1, sizeMismatch: true }
      }
      const canvas = document.createElement('canvas')
      canvas.width = before.width
      canvas.height = before.height
      const ctx = canvas.getContext('2d')
      ctx.drawImage(before, 0, 0)
      const a = ctx.getImageData(0, 0, canvas.width, canvas.height).data
      ctx.clearRect(0, 0, canvas.width, canvas.height)
      ctx.drawImage(after, 0, 0)
      const b = ctx.getImageData(0, 0, canvas.width, canvas.height).data
      let count = 0
      for (let i = 0; i < a.length; i += 4) {
        if (
          Math.abs(a[i] - b[i]) > 6 ||
          Math.abs(a[i + 1] - b[i + 1]) > 6 ||
          Math.abs(a[i + 2] - b[i + 2]) > 6
        ) {
          count += 1
        }
      }
      return { ratio: count / (canvas.width * canvas.height), sizeMismatch: false }
    },
    [`data:image/png;base64,${baselineBuffer.toString('base64')}`, `data:image/png;base64,${shotBuffer.toString('base64')}`]
  )
}

async function main() {
  const executablePath = findBrowser()
  if (!executablePath) {
    throw new Error('未找到 Edge/Chrome，请设置 CHROME_PATH 后再运行')
  }

  const preview = startPreview()
  let browser
  try {
    await waitForServer()
    browser = await chromium.launch({ executablePath, headless: true })
    const shots = await capture(browser)

    await mkdir(BASELINE_DIR, { recursive: true })
    const changed = []
    let diffPage = null
    for (const shot of shots) {
      const target = resolve(BASELINE_DIR, shot.fileName)
      if (UPDATE || !existsSync(target)) {
        await writeFile(target, shot.buffer)
        console.log(`写入基线 ${shot.fileName}`)
        continue
      }
      const baseline = await readFile(target)
      if (digest(baseline) === digest(shot.buffer)) continue
      if (!diffPage) diffPage = await browser.newPage()
      const result = await diffRatio(diffPage, baseline, shot.buffer)
      if (result.sizeMismatch || result.ratio > MAX_DIFF_RATIO) {
        changed.push(`${shot.fileName}（差异 ${(result.ratio * 100).toFixed(2)}%）`)
      }
    }
    if (diffPage) await diffPage.close()

    if (!UPDATE && changed.length) {
      console.error(`视觉差异：${changed.join('、')}`)
      process.exitCode = 1
      return
    }
    console.log(UPDATE ? '基线已更新' : '视觉基线一致')
  } finally {
    if (browser) await browser.close()
    preview.kill()
  }
}

main().catch((error) => {
  console.error(error?.message || error)
  process.exitCode = 1
})

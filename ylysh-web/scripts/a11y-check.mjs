import { spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright-core'

/**
 * U-05 无障碍门禁
 *
 * 对构建产物起 vite preview，用 axe-core 跑 WCAG 2.1 A/AA 规则。
 * 门禁标准：serious/critical 违规必须为 0，其余等级写入报告供后续整改。
 *
 *   npm run a11y:check
 *
 * 本机优先使用 Edge/Chrome（CHROME_PATH 可覆盖）；CI 由 Playwright 安装 chromium。
 */
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const PORT = 4175
const BASE_URL = process.env.A11Y_BASE_URL || `http://127.0.0.1:${PORT}`
const REPORT_PATH = resolve(ROOT, '../docs/p0-baseline/a11y-report.json')
const EXTERNAL_URL = Boolean(process.env.A11Y_BASE_URL)

const PAGES = [
  { name: 'family-home', path: '/home', identity: 'family' },
  { name: 'family-records', path: '/records', identity: 'family' },
  { name: 'elder-confirm', path: '/elderly', identity: 'elder' },
  { name: 'guardian-space', path: '/guardian', identity: 'elder' }
]

const TODAY = new Date().toISOString().slice(0, 10)

function apiStub(url) {
  if (url.includes('/api/record/pending')) {
    return {
      code: 0,
      data: {
        id: 101,
        elderId: 1,
        planId: 11,
        medicineName: '二甲双胍缓释片',
        dosage: '0.5g × 1 片',
        remindTime: '08:00',
        status: 0
      }
    }
  }
  if (url.includes('/api/elder/nurse/context')) {
    return {
      code: 0,
      data: {
        elderName: '王秀兰',
        nickname: '王奶奶',
        greeting: '早上好，该吃今天的第一次药了',
        todayTaken: 1,
        todayTotal: 3,
        nextMedicine: '二甲双胍缓释片',
        nextTime: '12:30',
        streakDays: 3,
        unreadMessages: 0,
        plans: []
      }
    }
  }
  if (url.includes('/api/elder/nurse/messages')) {
    return { code: 0, data: { unread: 0, items: [] } }
  }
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
      data: {
        elderId: 1,
        plans: [
          { id: 11, elderId: 1, medicineName: '二甲双胍缓释片', dosage: '0.5g × 1 片', remindTime: '08:00', status: 1 }
        ],
        sosCount: 1,
        severeCount: 2,
        pendingCount: 0
      }
    }
  }
  if (url.includes('/api/medication-plan/list')) {
    return { code: 0, data: [] }
  }
  if (url.includes('/api/record/list')) {
    return {
      code: 0,
      data: {
        records: [
          {
            id: 101,
            elderId: 1,
            elderName: '王秀兰',
            planId: 11,
            medicineName: '二甲双胍缓释片',
            time: `${TODAY} 08:04:00`,
            asrText: '吃了',
            status: 3
          }
        ],
        total: 1,
        stats: { severe: 0, suspected: 0 }
      }
    }
  }
  if (url.includes('/api/record/alerts')) {
    return { code: 0, data: { records: [], total: 0, elderCount: 0 } }
  }
  if (url.includes('/api/notify/unread-count')) {
    return { code: 0, data: { count: 0 } }
  }
  if (url.includes('/api/notify/inbox')) {
    return { code: 0, data: [] }
  }
  if (url.includes('/api/family/elders/pending-count')) {
    return { code: 0, data: { count: 0 } }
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
  return spawn(process.execPath, [viteBin, 'preview', '--host', '127.0.0.1',
    '--port', String(PORT), '--strictPort'], { cwd: ROOT, stdio: 'ignore' })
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

async function launchBrowser() {
  const executablePath = findBrowser()
  if (executablePath) {
    return chromium.launch({ executablePath, headless: true })
  }
  return chromium.launch({ headless: true })
}

async function checkPage(browser, axeSource, pageInfo) {
  const context = await browser.newContext({
    viewport: { width: 390, height: 844 },
    reducedMotion: 'reduce'
  })
  await context.addInitScript((identity) => {
    if (identity === 'elder') {
      localStorage.setItem('ylysh_elder_token', 'a11y-elder-token')
      localStorage.setItem('ylysh_elder_user', JSON.stringify({ id: 1, name: '王秀兰' }))
    } else {
      localStorage.setItem('ylysh_token', 'a11y-token')
      localStorage.setItem('ylysh_user', JSON.stringify({ username: 'wang', nickname: '家属' }))
      localStorage.setItem('ylysh_elders', JSON.stringify([{ id: 1, name: '王秀兰' }]))
    }
  }, pageInfo.identity)

  const page = await context.newPage()
  await page.route('**/backend/api/**', (route) => {
    if (route.request().url().includes('/api/events/subscribe')) {
      return route.abort()
    }
    return route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify(apiStub(route.request().url()))
    })
  })

  const errors = []
  page.on('pageerror', (error) => errors.push(error.message))
  await page.goto(`${BASE_URL}${pageInfo.path}`, { waitUntil: 'networkidle' })
  await page.addScriptTag({ content: axeSource })

  const result = await page.evaluate(async () => {
    return window.axe.run(document, {
      runOnly: {
        type: 'tag',
        values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']
      }
    })
  })

  const violations = result.violations.map((item) => ({
    id: item.id,
    impact: item.impact,
    help: item.help,
    description: item.description,
    nodes: item.nodes.map((node) => ({
      target: node.target,
      html: node.html,
      failureSummary: node.failureSummary
    }))
  }))
  await context.close()
  return { page: pageInfo.name, path: pageInfo.path, violations, consoleErrors: errors }
}

async function main() {
  let preview = null
  if (!EXTERNAL_URL) {
    preview = startPreview()
    await waitForServer()
  }
  const axeSource = await readFile(resolve(ROOT, 'node_modules/axe-core/axe.min.js'), 'utf8')
  const browser = await launchBrowser()
  const report = {
    generatedAt: new Date().toISOString(),
    baseUrl: BASE_URL,
    standard: 'WCAG 2.1 A/AA (axe-core)',
    gate: { serious: 0, critical: 0 },
    pages: []
  }
  try {
    for (const pageInfo of PAGES) {
      report.pages.push(await checkPage(browser, axeSource, pageInfo))
    }
  } finally {
    await browser.close()
    if (preview) preview.kill()
  }

  const blocking = report.pages.flatMap((page) =>
    page.violations
      .filter((violation) => violation.impact === 'serious' || violation.impact === 'critical')
      .map((violation) => ({ page: page.page, id: violation.id, impact: violation.impact }))
  )
  report.blocking = blocking
  report.passed = blocking.length === 0

  await mkdir(dirname(REPORT_PATH), { recursive: true })
  await writeFile(REPORT_PATH, JSON.stringify(report, null, 2), 'utf8')

  for (const page of report.pages) {
    const serious = page.violations.filter((v) => v.impact === 'serious' || v.impact === 'critical')
    console.log(`${page.page}: ${page.violations.length} 条违规，其中阻断级 ${serious.length} 条`)
    for (const violation of serious) {
      console.log(`  - [${violation.impact}] ${violation.id}: ${violation.help}`)
    }
  }
  console.log(`无障碍报告已写入 ${REPORT_PATH}`)
  if (!report.passed) {
    console.error('无障碍门禁未通过：serious/critical 违规必须为 0')
    process.exit(1)
  }
}

main().catch((error) => {
  console.error('无障碍检测失败：', error?.message || error)
  process.exit(1)
})
/**
 * E2E 冒烟：老人端登录 → 数字守护空间主任务 → 用药确认 → 卡片与结果渲染。
 *
 * 说明：
 * - /guardian 由路由守卫要求老人端令牌，故走 /elder-login（家属 token 进不去）；
 * - 页面为语音优先入口，本冒烟不触发麦克风（无权限），只覆盖「登录 + 主任务 + 用药确认 + 卡片」；
 * - 后端不可用，全部 /api/** 用路由拦截返回固定数据，保证可重复执行；
 * - 用 vite preview 起 dist（先 npm run build），不依赖 dev server 与真实数据库。
 */
import { spawn } from 'node:child_process'
import { existsSync, mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { chromium } from 'playwright-core'

const PORT = 4179
const BASE = `http://127.0.0.1:${PORT}`
const SHOT_DIR = join(process.cwd(), 'docs', 'e2e')
const steps = []

function ok(name, detail = '') {
  steps.push({ name, pass: true, detail })
  console.log(`PASS ${name}${detail ? ' · ' + detail : ''}`)
}

function fail(name, error) {
  steps.push({ name, pass: false, detail: error?.message || String(error) })
  console.error(`FAIL ${name} · ${error?.message || error}`)
}

async function waitServer(url, timeoutMs = 30000) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    try {
      const res = await fetch(url)
      if (res.ok) return
    } catch {
      /* 还没起来 */
    }
    await new Promise((r) => setTimeout(r, 300))
  }
  throw new Error('vite preview 未在超时内就绪')
}

/** playwright-core 不自带浏览器，缺失时回退到本机已缓存的 chromium */
async function launchChromium() {
  try {
    return await chromium.launch()
  } catch (error) {
    const root = join(process.env.USERPROFILE || '', 'AppData', 'Local', 'ms-playwright')
    const candidates = [
      join(root, 'chromium_headless_shell-1255', 'chrome-headless-shell-win64', 'chrome-headless-shell.exe'),
      join(root, 'chromium_headless_shell-1243', 'chrome-headless-shell-win64', 'chrome-headless-shell.exe'),
      join(root, 'chromium-1248', 'chrome-win64', 'chrome.exe'),
      join(root, 'chromium-1243', 'chrome-win64', 'chrome.exe')
    ]
    const exe = candidates.find((p) => existsSync(p))
    if (!exe) throw error
    return chromium.launch({ executablePath: exe })
  }
}

const JSON_HEADERS = { 'content-type': 'application/json' }

async function mockApi(context) {
  await context.route('**/api/**', async (route) => {
    const url = route.request().url()
    const wrap = (data) => ({ code: 0, message: 'ok', data })
    let payload = wrap(null)
    if (url.includes('/api/auth/elder/login')) {
      payload = wrap({ token: 'e2e-elder-token', user: { id: 1, name: '张阿姨' } })
    } else if (url.includes('/api/record/pending')) {
      payload = wrap({ id: 11, medicineName: '感冒清热颗粒', dosage: '1 包', remindTime: '09:00:00' })
    } else if (url.includes('/api/elder/today-plans')) {
      payload = wrap({ total: 3, taken: 1, remaining: 2 })
    } else if (url.includes('/api/voice/confirm-text')) {
      payload = { code: 0, message: '已记录', data: { id: 11 } }
    }
    await route.fulfill({ status: 200, headers: JSON_HEADERS, body: JSON.stringify(payload) })
  })
}

async function main() {
  if (!existsSync('dist')) throw new Error('缺少 dist，请先执行 npm run build')
  mkdirSync(SHOT_DIR, { recursive: true })

  // 已手动起过 preview 时直接复用，避免端口冲突
  let server = null
  try {
    await waitServer(`${BASE}/elder-login`, 2000)
  } catch {
    server = spawn(process.execPath, ['node_modules/vite/bin/vite.js', 'preview', '--port', String(PORT), '--strictPort'], {
      stdio: 'ignore'
    })
  }

  let browser
  try {
    await waitServer(`${BASE}/elder-login`)
    browser = await launchChromium()
    // 页面有常驻呼吸/浮动动画，reducedMotion 让 Playwright 等到稳定元素再点击
    const context = await browser.newContext({
      viewport: { width: 1280, height: 900 },
      reducedMotion: 'reduce'
    })
    await mockApi(context)
    const page = await context.newPage()
    const errors = []
    page.on('pageerror', (e) => errors.push(e.message))

    // 1. 登录页渲染
    await page.goto(`${BASE}/elder-login?redirect=/guardian`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('.elder-login-page', { timeout: 15000 })
    ok('老人端登录页渲染', await page.title())

    // 2. 提交登录，按 pathname 判定跳转（查询串里的 redirect 会误匹配）
    await page.locator('input[name="elder-account"]').fill('elder4')
    await page.locator('input[name="elder-password"]').fill('123456')
    await page.locator('button.submit').click()
    await page.waitForURL((u) => new URL(u).pathname === '/guardian', { timeout: 20000 })
    ok('登录后进入数字守护空间', new URL(page.url()).pathname)

    // 3. 主任务与三层卡片渲染
    await page.waitForSelector('.g-key-med', { timeout: 20000 })
    // 主任务先渲染骨架再填入待确认记录，等数据落到按钮上再断言
    await page.waitForFunction(
      () => document.querySelector('.g-key-med')?.textContent?.includes('感冒清热颗粒'),
      undefined,
      { timeout: 20000 }
    )
    const medKey = (await page.locator('.g-key-med').innerText()).trim()
    if (!medKey.includes('感冒清热颗粒')) throw new Error(`主任务未展示待确认用药：${medKey}`)
    const cards = await page.locator('.g-twin-card').count()
    if (cards < 3) throw new Error(`三层卡片数量不足：${cards}`)
    ok('主任务与三层视图卡片渲染', `${cards} 张 · ${medKey.replace(/\s+/g, ' ')}`)
    await page.screenshot({ path: join(SHOT_DIR, 'guardian-home.png'), fullPage: true })

    // 4. 打开用药确认层
    await page.locator('.g-key-med').click()
    await page.waitForSelector('.g-layer-card', { timeout: 10000 })
    const med = (await page.locator('.g-layer-med').innerText()).trim()
    if (!med.includes('感冒清热颗粒')) throw new Error(`确认层药品不符：${med}`)
    ok('用药确认层展示待确认记录', med)
    await page.screenshot({ path: join(SHOT_DIR, 'guardian-confirm.png'), fullPage: true })

    // 5. 确认服用并校验结果提示
    await page.locator('.g-layer-primary').click()
    await page.waitForSelector('.g-toast', { timeout: 15000 })
    const toast = (await page.locator('.g-toast').innerText()).trim()
    if (!toast.includes('已确认服用')) throw new Error(`确认结果提示不符：${toast}`)
    ok('确认后结果反馈', toast)
    await page.screenshot({ path: join(SHOT_DIR, 'guardian-confirmed.png'), fullPage: true })

    if (errors.length) throw new Error(`页面运行时报错：${errors[0]}`)
    ok('无页面运行时错误')
  } finally {
    await browser?.close()
    server?.kill()
  }
}

main()
  .then(() => {
    const failed = steps.filter((s) => !s.pass)
    console.log(`\nE2E SMOKE ${failed.length ? 'FAILED' : 'PASSED'} · ${steps.filter((s) => s.pass).length}/${steps.length}`)
    process.exitCode = failed.length ? 1 : 0
  })
  .catch((error) => {
    fail('冒烟流程', error)
    console.error(`\nE2E SMOKE FAILED · ${steps.filter((s) => s.pass).length}/${steps.length}`)
    process.exitCode = 1
  })
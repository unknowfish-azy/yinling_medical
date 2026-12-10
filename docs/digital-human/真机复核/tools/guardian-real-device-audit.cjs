/**
 * 第三阶段 S6 · 物理真机复核（Android + Chrome，经 CDP 驱动）
 *
 * 前置：先执行 real-device-setup.ps1（USB 连接、USB 调试、adb reverse、Chrome 远程调试就绪）
 * 用法：node guardian-real-device-audit.cjs --device D3 --android 14 --model "HUAWEI Mate 60"
 *       [--out E:/ICT/Medical/docs/digital-human/真机复核/records] [--real-tts]
 *
 * 说明：
 *  - 真机 Chrome 无法注入 --disable-webgl，degraded-2d 通过「拦截 GLB 返回 500」触发同一条降级链。
 *  - offline 通过拦截 /backend/** 触发；两条路径与设备仿真一致，结论可交叉验证。
 *  - 默认对 speechSynthesis / SpeechRecognition 注入确定性替身，保证逐状态可复现；
 *    需要验证设备真实系统 TTS 音色时加 --real-tts（此时 speaking 态在合成结束后会自行退出）。
 *  - 逐状态独立路由 + 重新导航，单状态失败不中断整体复核（失败如实记入 error 字段）。
 */
const { chromium } = require('E:/ICT/Medical/ylysh-web/node_modules/playwright-core')
const fs = require('fs')
const path = require('path')

const WEB = 'http://localhost:5174'
const API = 'http://localhost:8080'
const CDP = 'http://127.0.0.1:9222'

/* ---------------- 参数 ---------------- */
function arg(name, dft) {
  const i = process.argv.indexOf(`--${name}`)
  return i >= 0 && process.argv[i + 1] ? process.argv[i + 1] : dft
}
const DEVICE_ID = arg('device', 'D-REAL')
const ANDROID = arg('android', '')
const MODEL = arg('model', '')
const OUT = path.resolve(arg('out', 'E:/ICT/Medical/docs/digital-human/真机复核/records'))
const REAL_TTS = process.argv.includes('--real-tts')

/* ---------------- 登录态 ---------------- */
async function login() {
  const res = await fetch(`${API}/api/auth/elder/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'elder4', password: '123456' })
  })
  const body = await res.json()
  if (!body?.data?.token) throw new Error(`登录失败：${JSON.stringify(body).slice(0, 200)}`)
  return body.data
}

/* ---------------- 逐状态路由 ---------------- */
const PENDING_BODY = {
  code: 0,
  message: 'success',
  data: {
    id: 9001,
    elderId: 4,
    planId: 201,
    time: '20:00',
    status: 0,
    medicineName: '二甲双胍缓释片',
    dosage: '0.5g × 1 片',
    remindTime: '20:00'
  }
}
const PLANS_BODY = { code: 0, message: 'success', data: { total: 3, taken: 1, remaining: 2 } }
const EMPTY_PENDING_BODY = { code: 0, message: 'success', data: null }

function fulfill(body, ctype = 'application/json') {
  return async (route) => {
    await route.fulfill({ status: 200, contentType: ctype, body: typeof body === 'string' ? body : JSON.stringify(body) })
  }
}
const delayThen = (ms, handler) => async (route) => {
  await new Promise((r) => setTimeout(r, ms))
  await handler(route)
}

/** 返回 [[pattern, handler], ...] */
function routesFor(state) {
  const pend = ['**/backend/api/record/pending', fulfill(PENDING_BODY)]
  const confirm = ['**/backend/api/voice/confirm-text', fulfill({ code: 0, message: 'success', data: { id: 9001, status: 1 } })]
  const plans = ['**/backend/api/elder/today-plans', fulfill(PLANS_BODY)]
  switch (state) {
    case 'loading':
      // 首屏数据延迟 1.6s：用于捕获「正在加载」加载层
      return [
        ['**/backend/api/record/pending', delayThen(1600, fulfill(PENDING_BODY))],
        ['**/backend/api/elder/today-plans', delayThen(1600, fulfill(PLANS_BODY))],
        ['**/backend/api/elder/nurse/context', delayThen(1600, fulfill({ code: 0, message: 'success', data: { subjectName: '王秀兰', scene: '居家照护', hints: [] } }))]
      ]
    case 'pending':
    case 'confirm-layer':
      return [pend, plans]
    case 'thinking':
      return [pend, plans, ['**/backend/api/voice/confirm-text', delayThen(6000, fulfill({ code: 0, message: 'success', data: { id: 9001, status: 1 } }))]]
    case 'confirmed':
    case 'speaking':
      return [pend, plans, confirm]
    case 'listening':
      return [plans]
    case 'sos-armed':
      return [plans, ['**/backend/api/emergency/**', fulfill({ code: 0, message: 'success' })]]
    case 'offline':
      return [['**/backend/**', (route) => route.abort()]]
    case 'degraded-2d':
      // 模型下载被拦截为 500 → 触发 3D 不可用降级链（与 WebGL 关闭等效）
      return [plans, ['**/digital-human/elder-female.glb**', async (route) => { await route.fulfill({ status: 500, contentType: 'application/octet-stream', body: '' }) }]]
    case 'a11y':
    case 'reduced-motion':
    case 'idle':
      return [plans]
    default:
      return []
  }
}

/* ---------------- 页面内替身与诊断钩子 ---------------- */
function initScript() {
  window.__twinDiagLog = []
  window.__twinDiag = (p) => { window.__twinDiagLog.push(p) }
  // 语音识别替身：真机未授权麦克风时「聆听态」仍可触发
  class SR {
    constructor() { this.lang = 'zh-CN'; this.interimResults = true; this.continuous = false }
    start() { setTimeout(() => { try { this.onstart && this.onstart() } catch (e) {} }, 30) }
    stop() { setTimeout(() => { try { this.onend && this.onend() } catch (e) {} }, 30) }
    abort() {}
  }
  window.SpeechRecognition = window.webkitSpeechRecognition = SR
  if (!window.__REAL_TTS__) {
    // TTS 替身：只起不结，让「播报态」稳定可截（speechSynthesis 为只读 accessor，需 defineProperty）
    Object.defineProperty(window, 'speechSynthesis', {
      configurable: true,
      value: {
        speak(u) { setTimeout(() => { try { u.onstart && u.onstart() } catch (e) {} }, 20) },
        cancel() {}, pause() {}, resume() {}, getVoices() { return [] }
      }
    })
    window.SpeechSynthesisUtterance = class {
      constructor(t) { this.text = t; this.lang = 'zh-CN'; this.rate = 1; this.pitch = 1; this.volume = 1 }
    }
  }
}

/* ---------------- 采样与观测 ---------------- */
async function perf(page, ms = 900) {
  return page.evaluate((dur) => new Promise((resolve) => {
    const ts = []
    let n = 0
    function tick(t) {
      ts.push(t)
      if (++n < 90) requestAnimationFrame(tick)
      else {
        const d = ts.slice(1).map((v, i) => v - ts[i])
        const sum = d.reduce((a, b) => a + b, 0) || 1
        resolve({ frames: ts.length, avgFps: Math.round(1000 / (sum / d.length)), maxGap: Math.round(Math.max(...d)) })
      }
    }
    requestAnimationFrame(tick)
    setTimeout(() => resolve(null), dur + 500)
  }), ms)
}

async function summary(page) {
  return page.evaluate(() => {
    const q = (s) => document.querySelector(s)
    const txt = (s) => (q(s)?.textContent || '').replace(/\s+/g, ' ').trim()
    const cs = (s, p) => { const el = q(s); return el ? getComputedStyle(el)[p] : null }
    return {
      stageClass: q('.g-stage')?.className || '',
      stateText: txt('.g-state'),
      bubble: txt('.g-bubble').slice(0, 90),
      medSub: txt('.g-key-med .g-key-sub'),
      medDisabled: q('.g-key-med')?.disabled ?? null,
      sosTitle: txt('.g-key-sos .g-key-title'),
      sosSub: txt('.g-key-sos .g-key-sub'),
      voiceTitle: txt('.g-key-voice .g-key-title'),
      voiceSub: txt('.g-key-voice .g-key-sub'),
      status: txt('.g-status strong'),
      statusOffline: q('.g-status')?.classList.contains('offline') ?? null,
      layerVisible: !!q('.g-layer'),
      layerMed: txt('.g-layer-med'),
      layerDose: txt('.g-layer-dose'),
      toastVisible: !!q('.g-toast'),
      feedback: txt('.g-twin-feedback').slice(0, 120),
      canvas: !!q('.g-stage-3d canvas'),
      avatar2d: !!q('.guardian-avatar-wrap'),
      overflowX: document.documentElement.scrollWidth - window.innerWidth,
      fontSizeTitle: cs('.g-key-title', 'fontSize'),
      fontSizeBubble: cs('.g-bubble', 'fontSize'),
      vw: window.innerWidth,
      vh: window.innerHeight,
      dpr: window.devicePixelRatio,
      touch: navigator.maxTouchPoints,
      reducedMotion: window.matchMedia?.('(prefers-reduced-motion: reduce)')?.matches ?? null,
      ua: navigator.userAgent,
      twinStateLog: (window.__twinDiagLog || [])
        .filter((p) => p.phase === 'state')
        .map((p) => `${p.message} ${JSON.stringify(p.detail)}`)
        .slice(-8),
      twinModelLog: (window.__twinDiagLog || [])
        .filter((p) => p.phase === 'model' || p.phase === 'scene-config' || p.phase === 'scene')
        .map((p) => `${p.phase} ${p.message}`)
        .slice(-6)
    }
  })
}

/* ---------------- 触发动作（与 S6 设备仿真同一判定基准） ---------------- */
const actions = {
  async idle(page) {},
  async loading(page) {
    // 已在 goto 后立即采样，这里只等待数据落地，避免路由悬挂
    await page.waitForSelector('.g-key-med', { timeout: 10000 }).catch(() => {})
  },
  async pending(page) {
    await page.waitForFunction(() => document.querySelector('.g-key-med .g-key-sub')?.textContent.includes('待确认'), null, { timeout: 10000 })
  },
  async 'confirm-layer'(page) {
    await page.waitForFunction(() => document.querySelector('.g-key-med .g-key-sub')?.textContent.includes('待确认'), null, { timeout: 10000 })
    const t0 = Date.now()
    await page.click('.g-key-med')
    await page.waitForSelector('.g-layer', { timeout: 5000 })
    return { layerMs: Date.now() - t0 }
  },
  async thinking(page) {
    await page.waitForFunction(() => document.querySelector('.g-key-med .g-key-sub')?.textContent.includes('待确认'), null, { timeout: 10000 })
    await page.click('.g-key-med')
    await page.waitForSelector('.g-layer-primary', { timeout: 5000 })
    const t0 = Date.now()
    await page.click('.g-layer-primary')
    await page.waitForFunction(() => document.querySelector('.g-key-med')?.disabled === true, null, { timeout: 5000 })
    return { busyMs: Date.now() - t0 }
  },
  async confirmed(page) {
    await page.waitForFunction(() => document.querySelector('.g-key-med .g-key-sub')?.textContent.includes('待确认'), null, { timeout: 10000 })
    await page.click('.g-key-med')
    await page.waitForSelector('.g-layer-primary', { timeout: 5000 })
    await page.click('.g-layer-primary')
    await page.waitForSelector('.g-toast', { state: 'visible', timeout: 8000 })
    await page.waitForTimeout(300)
  },
  async listening(page) {
    const t0 = Date.now()
    await page.click('.g-key-voice')
    await page.waitForFunction(() => document.querySelector('.g-key-voice')?.classList.contains('listening'), null, { timeout: 5000 })
    return { listenMs: Date.now() - t0 }
  },
  async speaking(page) {
    await page.waitForFunction(() => document.querySelector('.g-key-med .g-key-sub')?.textContent.includes('待确认'), null, { timeout: 10000 })
    await page.click('.g-key-med')
    await page.waitForSelector('.g-layer-primary', { timeout: 5000 })
    await page.click('.g-layer-primary')
    await page.waitForFunction(() => document.querySelector('.g-state')?.textContent.includes('正在为您播报'), null, { timeout: 8000 })
    return {}
  },
  async 'sos-armed'(page) {
    const t0 = Date.now()
    await page.click('.g-key-sos')
    await page.waitForFunction(() => document.querySelector('.g-stage')?.classList.contains('is-alert'), null, { timeout: 5000 })
    return { armMs: Date.now() - t0 }
  },
  async offline(page) {
    await page.waitForFunction(() => document.querySelector('.g-status')?.classList.contains('offline'), null, { timeout: 10000 })
  },
  async 'degraded-2d'(page) {
    await page.waitForSelector('.guardian-avatar-wrap', { timeout: 15000 })
    await page.waitForTimeout(400)
  },
  async a11y(page) {
    const fontBtn = page.locator('.g-tools button').first()
    await fontBtn.click()
    await fontBtn.click()
    await page.locator('.g-tools button').nth(1).click()
    await page.waitForTimeout(400)
  },
  async 'reduced-motion'(page) {
    await page.waitForSelector('.g-stage', { timeout: 15000 })
    await page.waitForTimeout(1200)
  }
}

/* ---------------- 主流程 ---------------- */
const STATES = ['loading', 'idle', 'pending', 'confirm-layer', 'thinking', 'confirmed', 'listening', 'speaking', 'sos-armed', 'offline', 'degraded-2d', 'a11y', 'reduced-motion']

;(async () => {
  fs.mkdirSync(OUT, { recursive: true })
  const shotDir = path.join(OUT, 'screenshots')
  fs.mkdirSync(shotDir, { recursive: true })

  const auth = await login()
  console.error(`[info] 登录成功：${auth.user?.name || auth.user?.username || ''}`)

  const browser = await chromium.connectOverCDP(CDP)
  const context = browser.contexts()[0] || (await browser.newContext())
  const page = context.pages().find((p) => p.url().includes('5174')) || context.pages()[0] || (await context.newPage())
  await page.addInitScript(initScript)
  await page.addInitScript(`window.__REAL_TTS__ = ${JSON.stringify(REAL_TTS)}`)

  // 先取登录态
  await page.goto(WEB + '/', { waitUntil: 'domcontentloaded' })
  await page.evaluate((d) => {
    localStorage.setItem('ylysh_elder_token', d.token)
    localStorage.setItem('ylysh_elder_user', JSON.stringify(d.user))
  }, auth)

  const results = {
    device: DEVICE_ID,
    model: MODEL,
    android: ANDROID,
    web: WEB,
    realTts: REAL_TTS,
    startedAt: new Date().toISOString(),
    states: {}
  }

  for (const state of STATES) {
    const logs = []
    const onConsole = (m) => { if (['error', 'warning'].includes(m.type())) logs.push(`${m.type()}: ${m.text()}`) }
    const onPageError = (e) => logs.push('pageerror: ' + e.message)
    page.on('console', onConsole)
    page.on('pageerror', onPageError)
    try {
      await context.unrouteAll({ behavior: 'wait' }).catch(() => {})
      for (const [pattern, handler] of routesFor(state)) await context.route(pattern, handler)

      if (state === 'reduced-motion') await page.emulateMedia({ reducedMotion: 'reduce' }).catch(() => {})
      else await page.emulateMedia({ reducedMotion: 'no-preference' }).catch(() => {})

      if (state === 'loading') {
        await page.goto(WEB + '/guardian', { waitUntil: 'commit' })
        await page.waitForTimeout(350)
      } else {
        // 先离开再进入，确保每次都是完整冷启动流程
        await page.goto(WEB + '/', { waitUntil: 'domcontentloaded' }).catch(() => {})
        await page.goto(WEB + '/guardian', { waitUntil: 'domcontentloaded' })
        await page.waitForSelector('.g-stage', { timeout: 15000 })
        await page.waitForTimeout(state === 'offline' ? 1200 : 2000)
      }

      const extra = await actions[state](page)
      const s = await summary(page)
      const shot = path.join(shotDir, `${DEVICE_ID}-${state}.png`)
      await page.screenshot({ path: shot, fullPage: true })
      const p = state === 'loading' ? null : await perf(page)
      results.states[state] = { ...s, ...(extra || {}), perf: p, shot: path.relative(OUT, shot), logs: logs.slice(-10) }
      console.error(
        `[progress] ${DEVICE_ID} ${state} ovf=${s.overflowX} canvas=${s.canvas} 2d=${s.avatar2d} ` +
        `fps=${p?.avgFps ?? '-'} gap=${p?.maxGap ?? '-'} layer=${s.layerVisible} rm=${s.reducedMotion} state=${s.stateText}`
      )
    } catch (error) {
      results.states[state] = { error: String((error && error.stack) || error), logs: logs.slice(-10) }
      console.error(`[progress] ${DEVICE_ID} ${state} ERROR ${String(error).slice(0, 200)}`)
      // 出错后先摘掉处理器并复位路由，避免污染下一状态
      await context.unrouteAll({ behavior: 'wait' }).catch(() => {})
    } finally {
      page.off('console', onConsole)
      page.off('pageerror', onPageError)
    }
  }

  await context.unrouteAll({ behavior: 'wait' }).catch(() => {})
  results.finishedAt = new Date().toISOString()
  fs.writeFileSync(path.join(OUT, `${DEVICE_ID}.json`), JSON.stringify(results, null, 2))
  console.error(`[done] 结果写入 ${path.join(OUT, DEVICE_ID + '.json')}`)
  await browser.close()
})().catch((e) => { console.error('FATAL', e); process.exit(1) })

import { spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import { createServer } from 'node:net'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright-core'

/**
 * 错题本滚动加载浏览器验证（对应全量回归报告残余风险第 3 项）
 *
 * 目标：在真实浏览器里验证 /kg/review 的滚动翻页，而不是只靠 happy-dom 单测。
 * 覆盖：
 *   SCROLL-01 前置条件：首屏 8 条、滚动容器可滚动、初始在顶部、哨兵在视口下方
 *   SCROLL-02 滚动触发：滚动条到达阈值 → 等待滚动稳定 → 追加下一批 → 直到全部加载
 *   SCROLL-03 兜底：环境没有 IntersectionObserver 时，滚动后点「继续加载」仍可翻页
 *   SCROLL-04 异常：空列表时目标哨兵不存在，应展示空状态且不报错（预期缺失）
 *   SCROLL-05 异常：滚动被抢回顶部，可自动重试恢复
 *   SCROLL-06 异常：滚动持续被中断，必须判定 SCROLL_INTERRUPTED，不能误报成功
 *
 * 运行：
 *   npm run build            # 首次或代码更新后
 *   npm run test:scroll      # 独立运行，PASS/FAIL 与退出码
 *
 * 浏览器优先用本机 Edge/Chrome，可用 CHROME_PATH 指定；两者都存在时依次跑一遍，
 * 用来覆盖 Chromium 内核在不同发行版上的滚动行为差异。
 */

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const DIST_INDEX = resolve(ROOT, 'dist/index.html')
const REVIEW_PATH = '/kg/review'
const VIEWPORT = { width: 1280, height: 800 }
const PAGE_SIZE = 8
const TOTAL = 24
const ROOT_MARGIN = 200 // 与 KnowledgeReview.vue 的 IntersectionObserver rootMargin 保持一致
const SCROLL_RATIO_THRESHOLD = 0.9 // 每次触发滚动时，至少到达可滚动范围的 90%
const FINAL_SCROLL_RATIO = 0.98 // 全部加载后，滚动条应在 98% 以上或距底部 ≤ 2px
const SETTLE_TIMEOUT = 4000
const LOAD_TIMEOUT = 6000

const TODAY = new Date().toISOString().slice(0, 10)

function makeMistake(index) {
  return {
    key: `TIMING:测试药${index}`,
    valid: true,
    resolved: false,
    dimension: 'TIMING',
    dimensionLabel: '给药时机',
    drug: `测试药${index}`,
    wrongTimes: 2,
    answeredAt: `${TODAY}T09:${String(index).padStart(2, '0')}:00`,
    question: `「测试药${index}」一般什么时候服用？`,
    choice: '餐前',
    answer: '餐后',
    explain: `测试药${index} 建议餐后服用，减少胃部刺激。`,
    options: ['餐前', '餐后', '空腹', '睡前']
  }
}

const MISTAKES = Array.from({ length: TOTAL }, (_, index) => makeMistake(index + 1))

const PORTRAIT = {
  radar: [],
  growth: [
    { date: '11-29', attempts: 6, correct: 4 },
    { date: '11-30', attempts: 8, correct: 6 },
    { date: '12-01', attempts: 10, correct: 8 }
  ],
  weak: [],
  coverage: { ratedDrugCount: 2, drugCount: 4, rate: 0.5 },
  window: { growthDays: 14 },
  summary: {
    hasData: true,
    answerCount: 48,
    correctCount: 36,
    accuracy: 0.75,
    weakestDimension: '给药时机',
    text: '最近 14 天答了 48 题，正确率 75%。'
  }
}

function apiStub(url, empty) {
  if (url.includes('/api/kg/mistakes')) {
    if (empty) {
      return { code: 0, data: { items: [], total: 0, resolvedTotal: 0, invalidTotal: 0, note: '当前没有需要复核的错题' } }
    }
    return {
      code: 0,
      data: { items: MISTAKES, total: TOTAL, resolvedTotal: 0, invalidTotal: 0, note: '滚动验证测试数据' }
    }
  }
  if (url.includes('/api/kg/portrait')) return { code: 0, data: PORTRAIT }
  if (url.includes('/api/family/context')) {
    return { code: 0, data: { elderId: 1, plans: [], sosCount: 0, severeCount: 0, pendingCount: 0 } }
  }
  if (url.includes('/api/notify/unread-count')) return { code: 0, data: { count: 0 } }
  if (url.includes('/api/notify/inbox')) return { code: 0, data: [] }
  if (url.includes('/api/emergency/list')) return { code: 0, data: [] }
  if (url.includes('/api/family/elders/pending-count')) return { code: 0, data: { count: 0 } }
  return { code: 0, data: [] }
}

class CheckError extends Error {
  constructor(code, message, details) {
    super(message)
    this.name = 'CheckError'
    this.code = code
    this.details = details
  }
}

function assert(condition, code, message, details) {
  if (!condition) throw new CheckError(code, message, details)
}

function resolveBrowsers() {
  if (process.env.CHROME_PATH) {
    return existsSync(process.env.CHROME_PATH)
      ? [{ name: 'CHROME_PATH', path: process.env.CHROME_PATH }]
      : []
  }
  const candidates = [
    ['Microsoft Edge', 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe'],
    ['Microsoft Edge', 'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe'],
    ['Google Chrome', 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'],
    ['Google Chrome', 'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe']
  ]
  const seen = new Set()
  return candidates
    .filter(([, path]) => existsSync(path) && !seen.has(path) && seen.add(path))
    .map(([name, path]) => ({ name, path }))
}

function findFreePort(start) {
  return new Promise((resolvePort, reject) => {
    const tryPort = (port) => {
      const server = createServer()
      server.unref()
      server.once('error', () => tryPort(port + 1))
      server.listen(port, '127.0.0.1', () => {
        const { port: actual } = server.address()
        server.close(() => resolvePort(actual))
      })
    }
    tryPort(start)
  })
}

function startPreview(port) {
  const viteBin = resolve(ROOT, 'node_modules/vite/bin/vite.js')
  return spawn(
    process.execPath,
    [viteBin, 'preview', '--host', '127.0.0.1', '--port', String(port), '--strictPort'],
    { cwd: ROOT, stdio: 'ignore' }
  )
}

async function waitForServer(baseUrl, timeoutMs = 25000) {
  const start = Date.now()
  while (Date.now() - start < timeoutMs) {
    try {
      const response = await fetch(baseUrl)
      if (response.ok) return
    } catch {
      // preview 还没起来
    }
    await new Promise((resolveWait) => setTimeout(resolveWait, 400))
  }
  throw new Error('vite preview 启动超时，请先执行 npm run build')
}

/**
 * 注入页面内工具。滚动容器按「.main → 最近的 overflow-y 可滚动祖先 → document」顺序定位，
 * 这样桌面端内层滚动和移动端整页滚动都能复用同一套判定。
 */
function installPageHelpers() {
  const isDocScroller = (el) =>
    el === document.scrollingElement || el === document.documentElement || el === document.body

  const rectOf = (node) => {
    if (!node) return null
    const rect = node.getBoundingClientRect()
    return { top: rect.top, bottom: rect.bottom, height: rect.height }
  }

  const readScrollTop = (el) =>
    isDocScroller(el) ? (window.scrollY || el.scrollTop || 0) : el.scrollTop

  window.__scrollCheck = {
    scroller() {
      const main = document.querySelector('.main')
      if (main && main.scrollHeight > main.clientHeight + 2) return main
      let node = document.querySelector('.mistake-item, .mistake-sentinel, .mistake-end')
      while (node) {
        const style = getComputedStyle(node)
        if (/(auto|scroll)/.test(style.overflowY) && node.scrollHeight > node.clientHeight + 2) return node
        node = node.parentElement
      }
      return document.scrollingElement || document.documentElement
    },

    metrics() {
      const el = this.scroller()
      const doc = isDocScroller(el)
      const scrollTop = readScrollTop(el)
      const maxScroll = Math.max(0, el.scrollHeight - el.clientHeight)
      const container = doc
        ? { top: 0, bottom: window.innerHeight, height: window.innerHeight }
        : rectOf(el)
      const items = [...document.querySelectorAll('.mistake-item')]
      const sentinel = document.querySelector('.mistake-sentinel')
      const end = document.querySelector('.mistake-end')
      return {
        mode: doc ? 'document' : 'element',
        selector: doc ? 'scrollingElement' : `.${String(el.className).split(' ')[0]}`,
        scrollTop,
        maxScroll,
        scrollHeight: el.scrollHeight,
        clientHeight: el.clientHeight,
        ratio: maxScroll > 0 ? scrollTop / maxScroll : 0,
        itemCount: items.length,
        container,
        firstItem: rectOf(items[0]),
        lastItem: rectOf(items[items.length - 1]),
        sentinel: sentinel
          ? { ...rectOf(sentinel), exists: true, text: sentinel.textContent.replace(/\s+/g, ' ').trim() }
          : { exists: false },
        end: end
          ? { ...rectOf(end), exists: true, text: end.textContent.replace(/\s+/g, ' ').trim() }
          : { exists: false }
      }
    },

    scrollToBottom() {
      const el = this.scroller()
      const doc = isDocScroller(el)
      const maxBefore = Math.max(0, el.scrollHeight - el.clientHeight)
      if (doc) {
        window.scrollTo(0, maxBefore)
        if (Math.abs((window.scrollY || 0) - maxBefore) > 2) {
          document.documentElement.scrollTop = maxBefore
          document.body.scrollTop = maxBefore
        }
      } else {
        try {
          el.scrollTo({ top: maxBefore, left: el.scrollLeft, behavior: 'auto' })
        } catch {
          el.scrollTop = maxBefore
        }
        if (Math.abs(el.scrollTop - maxBefore) > 2) el.scrollTop = maxBefore
      }
      // 同步读取：此时浏览器已完成布局，拿到的是追加前的哨兵位置
      return {
        maxBefore,
        scrollTop: readScrollTop(el),
        container: doc ? { top: 0, bottom: window.innerHeight } : rectOf(el),
        sentinel: rectOf(document.querySelector('.mistake-sentinel')),
        itemCount: document.querySelectorAll('.mistake-item').length
      }
    },

    async settle(timeout) {
      const el = this.scroller()
      const deadline = performance.now() + timeout
      let last = readScrollTop(el)
      let stable = 0
      let frames = 0
      while (performance.now() < deadline) {
        await new Promise((next) => requestAnimationFrame(next))
        frames += 1
        const current = readScrollTop(el)
        if (Math.abs(current - last) <= 1) stable += 1
        else stable = 0
        last = current
        // 连续两帧位置不变即视为滚动动画完成，兼容 auto 与 smooth 两种行为
        if (stable >= 2) return { settled: true, frames, scrollTop: current }
      }
      return { settled: false, frames, scrollTop: last }
    }
  }
}

async function readMetrics(page) {
  return page.evaluate(() => window.__scrollCheck.metrics())
}

async function scrollToBottom(page) {
  return page.evaluate(() => window.__scrollCheck.scrollToBottom())
}

async function waitScrollSettled(page, timeout = SETTLE_TIMEOUT) {
  return page.evaluate((value) => window.__scrollCheck.settle(value), timeout)
}

async function waitItemCount(page, expected, timeout = LOAD_TIMEOUT) {
  await page.waitForFunction(
    (count) => document.querySelectorAll('.mistake-item').length >= count,
    expected,
    { timeout }
  )
}

async function openReview(browser, baseUrl, options, run) {
  const context = await browser.newContext({ viewport: VIEWPORT, reducedMotion: 'reduce' })
  const pageErrors = []
  try {
    await context.addInitScript(() => {
      localStorage.setItem('ylysh_token', 'scroll-check-token')
      localStorage.setItem('ylysh_user', JSON.stringify({ username: 'wang', nickname: '家属' }))
      localStorage.setItem('ylysh_elders', JSON.stringify([{ id: 1, name: '王秀兰' }]))
    })
    await context.addInitScript(installPageHelpers)
    if (options.disableObserver) {
      await context.addInitScript(() => {
        Object.defineProperty(window, 'IntersectionObserver', {
          configurable: true,
          writable: true,
          value: undefined
        })
      })
    }

    const page = await context.newPage()
    page.on('pageerror', (error) => pageErrors.push(error.message))
    await page.route('**/backend/**', (route) => {
      const url = route.request().url()
      if (url.includes('/api/events/subscribe')) return route.abort()
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify(apiStub(url, options.empty))
      })
    })

    await page.goto(`${baseUrl}${REVIEW_PATH}`, { waitUntil: 'domcontentloaded', timeout: 20000 })
    await page.waitForSelector('.review-page', { timeout: 15000 })
    assert(
      page.url().includes(REVIEW_PATH),
      'AUTH_REDIRECT',
      `未停留在 ${REVIEW_PATH}，实际地址 ${page.url()}`
    )

    if (options.empty) {
      await page.waitForSelector('.mistake-empty', { timeout: LOAD_TIMEOUT })
    } else {
      await waitItemCount(page, PAGE_SIZE)
    }

    const result = await run(page)
    assert(
      pageErrors.length === 0,
      'PAGE_ERROR',
      `页面出现未捕获异常：${pageErrors[0]}`,
      pageErrors
    )
    return result
  } finally {
    await context.close()
  }
}

async function installInterruption(page, mode, times = 1) {
  await page.evaluate(({ interruptMode, interruptTimes }) => {
    const el = document.querySelector('.main')
    if (!el) throw new Error('未找到滚动容器 .main')
    let hits = 0
    el.addEventListener(
      'scroll',
      () => {
        if (interruptMode === 'once' && hits >= interruptTimes) return
        hits += 1
        // 下一帧把位置抢回顶部，模拟用户上滑或其它脚本触发 scroll-to-top
        requestAnimationFrame(() => {
          el.scrollTop = 0
        })
      },
      { passive: true }
    )
  }, { interruptMode: mode, interruptTimes: times })
}

/**
 * 滚动到底部并等待追加。
 * - 以触发滚动时的 maxBefore 为基准判断是否到达阈值，避免追加后内容变高导致误判；
 * - 未到达或追加超时视为中断，按 retries 重试；
 * - 重试耗尽抛 SCROLL_INTERRUPTED，由调用方决定是预期异常还是失败。
 */
async function scrollAndWaitAppend(page, expected, { retries = 2 } = {}) {
  const interruptions = []
  for (let attempt = 1; attempt <= retries + 1; attempt += 1) {
    const scroll = await scrollToBottom(page)
    const settled = await waitScrollSettled(page)
    const metrics = await readMetrics(page)

    const reached = scroll.maxBefore <= 2 || metrics.scrollTop >= scroll.maxBefore * SCROLL_RATIO_THRESHOLD
    if (!reached) {
      interruptions.push({
        attempt,
        reason: 'position-regressed',
        maxBefore: Math.round(scroll.maxBefore),
        scrollTop: Math.round(metrics.scrollTop)
      })
      continue
    }
    if (!settled.settled) {
      throw new CheckError('SCROLL_ANIMATION_TIMEOUT', `滚动在 ${SETTLE_TIMEOUT}ms 内未稳定`, settled)
    }
    assert(
      scroll.sentinel && scroll.container,
      'SCROLL_TARGET_MISSING',
      '列表还未加载完，但页面底部不存在 .mistake-sentinel 滚动目标'
    )
    const zoneBottom = scroll.container.bottom + ROOT_MARGIN + 8
    assert(
      scroll.sentinel.top <= zoneBottom,
      'SCROLL_TARGET_NOT_REACHED',
      `哨兵未进入加载区：top=${Math.round(scroll.sentinel.top)}，阈值=${Math.round(zoneBottom)}`
    )

    try {
      await waitItemCount(page, expected)
    } catch {
      const current = await readMetrics(page)
      if (current.itemCount < expected && current.sentinel.exists) {
        interruptions.push({
          attempt,
          reason: 'append-timeout',
          itemCount: current.itemCount,
          expected
        })
        continue
      }
      throw new CheckError(
        'SCROLL_LOAD_TIMEOUT',
        `等待追加到 ${expected} 条超时，当前 ${current.itemCount} 条`,
        current
      )
    }

    await waitScrollSettled(page)
    return { attempts: attempt, scroll, settled, metrics: await readMetrics(page), interruptions }
  }

  const last = interruptions[interruptions.length - 1] || {}
  throw new CheckError(
    'SCROLL_INTERRUPTED',
    `滚动被中断：重试 ${retries} 次后仍无法到达底部（最后 ${last.scrollTop ?? 0}/${last.maxBefore ?? 0}）`,
    interruptions
  )
}

function pct(value) {
  return `${(value * 100).toFixed(1)}%`
}

const CASES = [
  {
    id: 'SCROLL-01',
    title: '前置条件：首屏 8/24 条、滚动容器可滚动、初始位置在顶部、哨兵在视口下方',
    run: (browser, baseUrl) => openReview(browser, baseUrl, {}, async (page) => {
      const metrics = await readMetrics(page)

      assert(metrics.itemCount === PAGE_SIZE, 'PRECONDITION_ITEM_COUNT',
        `首屏应为 ${PAGE_SIZE} 条，实际 ${metrics.itemCount} 条`, metrics)
      assert(metrics.maxScroll > 0, 'PRECONDITION_NOT_SCROLLABLE',
        '滚动容器内容高度未超过可视高度，无法进行滚动验证', metrics)
      assert(metrics.scrollTop <= 1, 'PRECONDITION_NOT_TOP',
        `初始滚动位置应为 0，实际 ${metrics.scrollTop}`, metrics)
      assert(metrics.sentinel.exists, 'SCROLL_TARGET_MISSING',
        '首屏存在更多数据，但未渲染 .mistake-sentinel 滚动目标', metrics)
      assert(metrics.sentinel.text.includes(`已显示 ${PAGE_SIZE} / ${TOTAL}`),
        'SENTINEL_TEXT_MISMATCH',
        `哨兵按钮文案未显示进度：${metrics.sentinel.text}`, metrics.sentinel)
      assert(metrics.sentinel.top > metrics.container.bottom,
        'PRECONDITION_SENTINEL_VISIBLE',
        '哨兵初始已在视口内，无法验证「滚动后才加载」；请确认测试数据量', metrics)
      assert(!metrics.end.exists, 'PRECONDITION_END_VISIBLE',
        '首屏就显示了「已加载全部」，说明增量列表未生效', metrics)

      return `容器 ${metrics.selector}（${metrics.scrollHeight}px / ${metrics.clientHeight}px），` +
        `初始 scrollTop=${metrics.scrollTop}，哨兵距视口下沿 ${Math.round(metrics.sentinel.top - metrics.container.bottom)}px`
    })
  },

  {
    id: 'SCROLL-02',
    title: '滚动到底部：滚动条达阈值、滚动稳定后自动追加，直至 24 条全部加载',
    run: (browser, baseUrl) => openReview(browser, baseUrl, {}, async (page) => {
      const first = await scrollAndWaitAppend(page, PAGE_SIZE * 2)
      assert(first.attempts === 1, 'SCROLL_RETRIED_UNEXPECTEDLY',
        `无中断场景不应重试，实际重试 ${first.attempts - 1} 次`, first.interruptions)
      assert(first.metrics.itemCount >= PAGE_SIZE * 2, 'SCROLL_APPEND_FAILED',
        `首次滚动后应至少 16 条，实际 ${first.metrics.itemCount} 条`, first.metrics)

      const ratio = first.scroll.maxBefore > 0
        ? first.scroll.scrollTop / first.scroll.maxBefore
        : 1
      assert(ratio >= SCROLL_RATIO_THRESHOLD, 'SCROLLBAR_THRESHOLD_MISSED',
        `触发滚动时仅到 ${pct(ratio)}，低于阈值 ${pct(SCROLL_RATIO_THRESHOLD)}`, first.scroll)

      let guard = 0
      while (guard < 6) {
        guard += 1
        const current = await readMetrics(page)
        if (current.itemCount >= TOTAL) break
        await scrollAndWaitAppend(page, Math.min(current.itemCount + PAGE_SIZE, TOTAL))
      }

      const finalScroll = await scrollToBottom(page)
      const finalSettle = await waitScrollSettled(page)
      assert(finalSettle.settled, 'SCROLL_ANIMATION_TIMEOUT',
        '最后一次滚动未在超时内稳定', finalSettle)
      const finalMetrics = await readMetrics(page)

      assert(finalMetrics.itemCount === TOTAL, 'SCROLL_NOT_ALL_LOADED',
        `应加载 ${TOTAL} 条，实际 ${finalMetrics.itemCount} 条`, finalMetrics)
      assert(!finalMetrics.sentinel.exists, 'SCROLL_SENTINEL_STILL_PRESENT',
        '已加载全部数据后仍残留滚动哨兵', finalMetrics)
      assert(finalMetrics.end.exists && finalMetrics.end.text.includes(`已加载全部 ${TOTAL} 条`),
        'SCROLL_END_MARKER_MISSING',
        `未显示「已加载全部 ${TOTAL} 条」：${finalMetrics.end.text || '无'}`, finalMetrics.end)

      const finalRatio = finalMetrics.maxScroll > 0
        ? finalMetrics.scrollTop / finalMetrics.maxScroll
        : 1
      assert(
        finalRatio >= FINAL_SCROLL_RATIO || finalMetrics.maxScroll - finalMetrics.scrollTop <= 2,
        'SCROLLBAR_NOT_AT_BOTTOM',
        `滚动条未到底：${pct(finalRatio)}，剩余 ${Math.round(finalMetrics.maxScroll - finalMetrics.scrollTop)}px`,
        finalMetrics
      )
      assert(
        finalMetrics.end.top < finalMetrics.container.bottom &&
          finalMetrics.end.bottom > finalMetrics.container.top,
        'SCROLL_END_OUT_OF_VIEWPORT',
        '「已加载全部」标记不在可视区域内', finalMetrics
      )
      assert(
        finalMetrics.lastItem &&
          finalMetrics.lastItem.top < finalMetrics.container.bottom &&
          finalMetrics.lastItem.bottom > finalMetrics.container.top,
        'SCROLL_LAST_ITEM_OUT_OF_VIEWPORT',
        '最后一条错题不在可视区域内', finalMetrics
      )

      return `首次触发 ${pct(ratio)} → 16 条；最终 ${finalMetrics.itemCount} 条，` +
        `滚动条 ${pct(finalRatio)}，末条与结束标记均在视口内`
    })
  },

  {
    id: 'SCROLL-03',
    title: '兼容兜底：无 IntersectionObserver 时滚动不自动追加，点击「继续加载」仍可翻页',
    run: (browser, baseUrl) => openReview(browser, baseUrl, { disableObserver: true }, async (page) => {
      const before = await scrollToBottom(page)
      const settled = await waitScrollSettled(page)
      assert(settled.settled, 'SCROLL_ANIMATION_TIMEOUT', '兜底场景滚动未稳定', settled)
      await page.waitForTimeout(600)

      const afterScroll = await readMetrics(page)
      assert(afterScroll.itemCount === PAGE_SIZE, 'OBSERVER_NOT_DISABLED',
        `无 IntersectionObserver 时不应自动追加，实际已变为 ${afterScroll.itemCount} 条`, afterScroll)

      const button = page.locator('.mistake-sentinel button').first()
      await button.scrollIntoViewIfNeeded()
      try {
        await button.click({ timeout: 3000 })
      } catch {
        await page.evaluate(() => document.querySelector('.mistake-sentinel button').click())
      }
      await waitItemCount(page, PAGE_SIZE * 2)

      const afterClick = await readMetrics(page)
      assert(afterClick.itemCount >= PAGE_SIZE * 2, 'FALLBACK_BUTTON_FAILED',
        `点击继续加载后应至少 16 条，实际 ${afterClick.itemCount} 条`, afterClick)
      assert(afterScroll.maxScroll > 0, 'SCROLL_TARGET_NOT_REACHED',
        `滚动未生效：maxScroll=${before.maxBefore}`, afterScroll)

      return `滚动后保持 ${PAGE_SIZE} 条，点击按钮后 ${afterClick.itemCount} 条`
    })
  },

  {
    id: 'SCROLL-04',
    title: '异常-目标缺失：空列表时无 .mistake-sentinel，展示空状态且无未捕获异常',
    run: (browser, baseUrl) => openReview(browser, baseUrl, { empty: true }, async (page) => {
      const metrics = await readMetrics(page)
      assert(metrics.itemCount === 0, 'EMPTY_STATE_ITEM_COUNT',
        `空数据应渲染 0 条，实际 ${metrics.itemCount} 条`, metrics)
      assert(!metrics.sentinel.exists, 'EMPTY_STATE_SENTINEL_PRESENT',
        '空数据时不应存在滚动哨兵', metrics)
      assert(metrics.end.exists && metrics.end.text.includes('已加载全部 0 条'),
        'EMPTY_STATE_END_MISSING',
        `空数据应显示「已加载全部 0 条」：${metrics.end.text || '无'}`, metrics.end)

      const emptyText = await page.locator('.mistake-empty').first().textContent()
      assert(emptyText.includes('还没有错题'), 'EMPTY_STATE_TEXT_MISMATCH',
        `空状态文案不符合预期：${emptyText}`, emptyText)

      return '哨兵缺失被识别为预期的空列表状态，没有误判为滚动失败'
    })
  },

  {
    id: 'SCROLL-05',
    title: '异常-滚动被中断一次：位置被抢回顶部后自动重试并成功追加',
    run: (browser, baseUrl) => openReview(browser, baseUrl, {}, async (page) => {
      await installInterruption(page, 'once', 1)

      const result = await scrollAndWaitAppend(page, PAGE_SIZE * 2, { retries: 2 })
      assert(result.interruptions.length >= 1, 'INTERRUPTION_NOT_DETECTED',
        '注入的滚动中断没有被检测到', result)
      assert(result.attempts >= 2, 'INTERRUPTION_NOT_RETRIED',
        `中断后应重试，实际尝试 ${result.attempts} 次`, result)
      assert(result.metrics.itemCount >= PAGE_SIZE * 2, 'INTERRUPTION_RECOVERY_FAILED',
        `重试后应至少 16 条，实际 ${result.metrics.itemCount} 条`, result.metrics)

      return `首次被拉回顶部（${result.interruptions[0].scrollTop}/${result.interruptions[0].maxBefore}），` +
        `第 ${result.attempts} 次恢复并追加到 ${result.metrics.itemCount} 条`
    })
  },

  {
    id: 'SCROLL-06',
    title: '异常-滚动持续被中断：必须判定 SCROLL_INTERRUPTED，不得误报成功',
    run: (browser, baseUrl) => openReview(browser, baseUrl, {}, async (page) => {
      await installInterruption(page, 'always')

      let caught = null
      try {
        await scrollAndWaitAppend(page, PAGE_SIZE * 2, { retries: 0 })
      } catch (error) {
        caught = error
      }
      assert(caught, 'INTERRUPTION_NOT_REPORTED',
        '滚动持续被中断，但验证逻辑仍返回成功')
      assert(caught.code === 'SCROLL_INTERRUPTED', 'INTERRUPTION_WRONG_CODE',
        `应判定 SCROLL_INTERRUPTED，实际 ${caught.code}: ${caught.message}`, caught.details)

      const metrics = await readMetrics(page)
      assert(metrics.itemCount === PAGE_SIZE, 'INTERRUPTION_FALSE_APPEND',
        `持续中断时不应追加数据，实际 ${metrics.itemCount} 条`, metrics)

      return '中断被明确归类为 SCROLL_INTERRUPTED，列表保持 8 条，未产生假成功'
    })
  }
]

async function main() {
  if (!existsSync(DIST_INDEX)) {
    console.error('未找到 dist/index.html，请先执行 npm run build')
    process.exitCode = 1
    return
  }
  const browsers = resolveBrowsers()
  if (!browsers.length) {
    console.error('未找到 Edge/Chrome，请安装浏览器或设置 CHROME_PATH 后重试')
    process.exitCode = 1
    return
  }

  const port = await findFreePort(4176)
  const baseUrl = `http://127.0.0.1:${port}`
  const preview = startPreview(port)
  let failed = 0

  try {
    await waitForServer(baseUrl)
    console.log(`错题本滚动加载浏览器验证 · ${baseUrl}`)

    for (const browserInfo of browsers) {
      console.log(`\n=== ${browserInfo.name}（${browserInfo.path}）===`)
      const browser = await chromium.launch({ executablePath: browserInfo.path, headless: true })
      try {
        for (const testCase of CASES) {
          try {
            const detail = await testCase.run(browser, baseUrl)
            console.log(`[PASS] ${testCase.id} ${testCase.title}`)
            if (detail) console.log(`       ${detail}`)
          } catch (error) {
            failed += 1
            const code = error.code || 'UNEXPECTED_ERROR'
            console.log(`[FAIL] ${testCase.id} ${testCase.title}`)
            console.log(`       ${code}: ${error.message}`)
            if (error.details) console.log(`       详情：${JSON.stringify(error.details)}`)
            if (!error.code && error.stack) console.log(error.stack)
          }
        }
      } finally {
        await browser.close()
      }
    }
  } finally {
    preview.kill()
  }

  const total = CASES.length * browsers.length
  const passed = total - failed
  console.log(`\n结果：${passed}/${total} 通过，${failed} 失败`)
  if (failed > 0) process.exitCode = 1
}

main().catch((error) => {
  console.error(error?.message || error)
  process.exitCode = 1
})
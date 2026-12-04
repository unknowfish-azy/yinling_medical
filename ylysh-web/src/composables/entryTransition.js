import { nextTick, reactive } from 'vue'

/**
 * 登录成功后的入场转场。
 *
 * 问题：点「登录」→ 路由 replace → 目标页异步 chunk 与首屏数据都要等，
 * 中间会闪一下白屏/骨架屏，观感上是「跳」过去的。
 * 做法：用遮罩衔接路由切换；简洁模式先覆盖登录页，等目标组件挂载后再淡出。
 * 业务数据仍由各页面独立加载。
 */
export const entryState = reactive({
  visible: false,
  // entered 由下一帧置真，给 CSS 一个明确的起止状态，避免首帧就跳到位
  entered: false,
  leaving: false,
  name: '',
  portal: '家属看板',
  hint: '正在载入照护数据',
  accent: 'teal',
  variant: 'default'
})

let running = null

function sleep(ms) {
  return new Promise((resolve) => window.setTimeout(resolve, ms))
}

function nextFrame() {
  return new Promise((resolve) => {
    window.requestAnimationFrame(() => window.requestAnimationFrame(resolve))
  })
}

function prefersReducedMotion() {
  return typeof window !== 'undefined'
    && typeof window.matchMedia === 'function'
    && window.matchMedia('(prefers-reduced-motion: reduce)').matches
}

/**
 * 播放一次入场转场。
 * @param {() => any} navigate 转场期间并行执行的跳转逻辑（通常是 router.replace）
 * @param {{ name?: string, portal?: string, hint?: string, accent?: string, variant?: string, minDuration?: number }} options
 * @returns {Promise<any>} 跳转本身抛出的错误（已在内部吞掉，避免影响登录流程）
 */
export function playEntryTransition(navigate, options = {}) {
  // 重复点击登录按钮时不叠加第二层遮罩
  if (running) return running

  const {
    name = '',
    portal = '家属看板',
    hint = '正在载入照护数据',
    accent = 'teal',
    variant = 'default',
    minDuration = variant === 'simple' ? 1400 : 1250
  } = options
  const reduced = prefersReducedMotion()

  entryState.name = name
  entryState.portal = portal
  entryState.hint = hint
  entryState.accent = accent
  entryState.variant = variant
  entryState.entered = false
  entryState.leaving = false
  entryState.visible = true

  // 遮罩盖着的时候页面不该跟着滚，否则离场时会看到背景已经偏移了
  const body = typeof document !== 'undefined' ? document.body : null
  const prevOverflow = body ? body.style.overflow : ''
  if (body) body.style.overflow = 'hidden'

  const task = (async () => {
    try {
      await nextFrame()
      entryState.entered = true

      // 简洁转场先覆盖登录页，再加载目标路由，避免半透明时两页重叠。
      if (variant === 'simple' && !reduced) await sleep(160)

      const startedAt = Date.now()
      let navError = null
      if (typeof navigate === 'function') {
        try {
          await navigate()
        } catch (error) {
          // 跳转失败不该把用户困在遮罩里，记下来交给调用方
          navError = error
        }
      }

      if (variant === 'simple') {
        await nextTick()
        await nextFrame()
      }

      // 页面加载得快也要把动画演完，否则遮罩一闪而过更难受
      // 简洁提示留足阅读时间；减少动态效果只关闭动画，不缩短提示停留。
      const hold = reduced && variant !== 'simple' ? 200 : minDuration
      const rest = Math.max(0, hold - (Date.now() - startedAt))
      if (rest) await sleep(rest)

      entryState.leaving = true
      // 与遮罩 CSS 离场时长保持一致，额外留一帧再卸载。
      await sleep(reduced ? 0 : variant === 'simple' ? 330 : 1310)

      entryState.visible = false
      entryState.entered = false
      entryState.leaving = false

      return navError
    } finally {
      // 无论跳转成功与否都要把滚动还回去
      if (body) body.style.overflow = prevOverflow
    }
  })()

  running = task.finally(() => {
    running = null
  })
  return running
}

export default playEntryTransition

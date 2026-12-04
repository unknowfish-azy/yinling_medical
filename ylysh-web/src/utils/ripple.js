/**
 * 按钮涟漪（Material 的 ink ripple，但只保留一次扩散）
 *
 * 为什么用事件委托而不是每个按钮写组件：
 * 全站按钮几十处，逐处包一层既容易漏，也会改变原有 flex 布局。
 * 这里只在 document 上挂一个 pointerdown，命中按钮时插入一个 span，
 * 动画结束由 animationend 自己移除 —— 不给页面留任何状态。
 *
 * 以下情况不响应：
 * - 非左键、禁用态（点不动的东西不该有反馈）；
 * - 链接/文字按钮（它们是行内基线对齐，裁切会切掉下划线）；
 * - 系统开启「减少动效」。
 */

const SKIP_SELECTOR = '.is-link, .is-text, .is-disabled, [disabled]'

function prefersReducedMotion() {
  return (
    typeof window !== 'undefined' &&
    typeof window.matchMedia === 'function' &&
    window.matchMedia('(prefers-reduced-motion: reduce)').matches
  )
}

function spawnInk(host, event) {
  const rect = host.getBoundingClientRect()
  if (!rect.width || !rect.height) return

  const size = Math.max(rect.width, rect.height) * 0.9
  const ink = document.createElement('span')
  ink.className = 'ripple-ink'
  ink.style.width = `${size}px`
  ink.style.height = `${size}px`
  ink.style.left = `${event.clientX - rect.left - size / 2}px`
  ink.style.top = `${event.clientY - rect.top - size / 2}px`

  host.appendChild(ink)
  ink.addEventListener('animationend', () => ink.remove(), { once: true })
}

/** 在 document 上安装一次即可；重复调用会被标记位挡住 */
export function installRipple(root) {
  if (typeof document === 'undefined') return
  const container = root || document
  if (container.__rippleInstalled) return
  container.__rippleInstalled = true

  container.addEventListener(
    'pointerdown',
    (event) => {
      if (event.button !== 0 || prefersReducedMotion()) return
      const el = event.target instanceof Element ? event.target : null
      if (!el) return

      const host = el.closest('.el-button, [data-ripple]')
      if (!host || host.matches(SKIP_SELECTOR)) return
      // 由内层按钮冒泡到外层容器时，只给最近的那个做反馈
      if (host.hasAttribute('aria-disabled') && host.getAttribute('aria-disabled') === 'true') return

      if (!host.classList.contains('ripple-host')) host.classList.add('ripple-host')
      spawnInk(host, event)
    },
    { passive: true }
  )
}

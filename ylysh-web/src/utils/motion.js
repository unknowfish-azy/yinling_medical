/**
 * 轻量动效指令
 * ---------------------------------------------------------------------------
 * 不引入第三方动画库：只做两件最容易被记住、也最容易做砸的事。
 *
 * v-magnetic  磁吸：指针靠近时按钮轻微跟手，离开回弹。
 *             用独立的 translate 属性，不覆盖按钮自身的 hover transform。
 * v-count-up  数字滚动：数值从 0 滚到目标值；异步数据更新时从当前值继续滚。
 *
 * 两者都尊重 prefers-reduced-motion：开启后直接落到位，不做任何位移/滚动。
 */

function prefersReducedMotion() {
  return (
    typeof window !== 'undefined' &&
    typeof window.matchMedia === 'function' &&
    window.matchMedia('(prefers-reduced-motion: reduce)').matches
  )
}

/* -------------------------------------------------------------------------- */
/* 磁吸                                                                        */
/* -------------------------------------------------------------------------- */

export const vMagnetic = {
  mounted(el, binding) {
    if (prefersReducedMotion() || typeof window === 'undefined') return
    if (window.matchMedia('(hover: none)').matches) return

    const strength = Number(binding.value) || 0.18
    const maxOffset = Number(binding.arg) || 10
    let frame = 0
    let tx = 0
    let ty = 0

    const apply = () => {
      frame = 0
      el.style.translate = `${tx.toFixed(2)}px ${ty.toFixed(2)}px`
    }

    const onMove = (event) => {
      if (el.disabled || el.getAttribute('aria-disabled') === 'true') return
      const rect = el.getBoundingClientRect()
      if (!rect.width || !rect.height) return
      const dx = (event.clientX - (rect.left + rect.width / 2)) * strength
      const dy = (event.clientY - (rect.top + rect.height / 2)) * strength
      tx = Math.max(-maxOffset, Math.min(maxOffset, dx))
      ty = Math.max(-maxOffset, Math.min(maxOffset, dy))
      if (!frame) frame = window.requestAnimationFrame(apply)
    }

    const onEnter = () => {
      el.style.willChange = 'translate'
    }

    const onLeave = () => {
      tx = 0
      ty = 0
      el.style.translate = ''
      el.style.willChange = ''
      if (frame) {
        window.cancelAnimationFrame(frame)
        frame = 0
      }
    }

    el.addEventListener('pointermove', onMove, { passive: true })
    el.addEventListener('pointerenter', onEnter, { passive: true })
    el.addEventListener('pointerleave', onLeave, { passive: true })
    el.__magneticCleanup = () => {
      el.removeEventListener('pointermove', onMove)
      el.removeEventListener('pointerenter', onEnter)
      el.removeEventListener('pointerleave', onLeave)
      if (frame) window.cancelAnimationFrame(frame)
      el.style.translate = ''
      el.style.willChange = ''
    }
  },
  unmounted(el) {
    el.__magneticCleanup?.()
    delete el.__magneticCleanup
  }
}

/* -------------------------------------------------------------------------- */
/* 光标聚光灯                                                                  */
/* -------------------------------------------------------------------------- */

export const vSpotlight = {
  mounted(el, binding) {
    if (prefersReducedMotion() || typeof window === 'undefined') return
    if (window.matchMedia('(hover: none)').matches) return

    const radius = Number(binding.value) || 320
    let frame = 0
    let x = 0
    let y = 0

    const apply = () => {
      frame = 0
      el.style.setProperty('--spot-x', `${x.toFixed(1)}px`)
      el.style.setProperty('--spot-y', `${y.toFixed(1)}px`)
    }

    const onMove = (event) => {
      const rect = el.getBoundingClientRect()
      if (!rect.width || !rect.height) return
      x = event.clientX - rect.left
      y = event.clientY - rect.top
      if (!frame) frame = window.requestAnimationFrame(apply)
    }

    const onEnter = () => {
      el.style.setProperty('--spot-r', `${radius}px`)
      el.classList.add('is-spotlit')
    }

    const onLeave = () => {
      el.classList.remove('is-spotlit')
      if (frame) {
        window.cancelAnimationFrame(frame)
        frame = 0
      }
    }

    el.addEventListener('pointermove', onMove, { passive: true })
    el.addEventListener('pointerenter', onEnter, { passive: true })
    el.addEventListener('pointerleave', onLeave, { passive: true })
    el.__spotCleanup = () => {
      el.removeEventListener('pointermove', onMove)
      el.removeEventListener('pointerenter', onEnter)
      el.removeEventListener('pointerleave', onLeave)
      if (frame) window.cancelAnimationFrame(frame)
      el.classList.remove('is-spotlit')
    }
  },
  unmounted(el) {
    el.__spotCleanup?.()
    delete el.__spotCleanup
  }
}

/* -------------------------------------------------------------------------- */
/* 数字滚动                                                                    */
/* -------------------------------------------------------------------------- */

const countStates = new WeakMap()

function readConfig(binding) {
  const raw = binding.value
  if (raw && typeof raw === 'object') {
    const value = raw.value
    return {
      value: Number(value),
      suffix: raw.suffix || '',
      decimals: Number(raw.decimals) || 0,
      empty: value === null || value === undefined || Number.isNaN(Number(value))
    }
  }
  return {
    value: Number(raw),
    suffix: '',
    decimals: 0,
    empty: raw === null || raw === undefined || Number.isNaN(Number(raw))
  }
}

function paint(el, value, suffix, decimals) {
  el.textContent = `${value.toFixed(decimals)}${suffix}`
}

function runCount(el, from, to, suffix, decimals, duration) {
  const state = countStates.get(el) || {}
  if (state.frame) window.cancelAnimationFrame(state.frame)
  const started = performance.now()
  const span = Math.abs(to - from)
  // 差值很小就快速收尾，避免「几乎没动却还在滚」的拖沓感
  const time = span < 3 ? 260 : duration

  const tick = (now) => {
    const progress = Math.min(1, (now - started) / time)
    const eased = 1 - Math.pow(1 - progress, 3)
    paint(el, from + (to - from) * eased, suffix, decimals)
    if (progress < 1) {
      state.frame = window.requestAnimationFrame(tick)
      countStates.set(el, state)
    } else {
      state.frame = 0
      paint(el, to, suffix, decimals)
    }
  }

  state.frame = window.requestAnimationFrame(tick)
  countStates.set(el, state)
}

export const vCountUp = {
  mounted(el, binding) {
    const config = readConfig(binding)
    if (config.empty) {
      el.textContent = '—'
      return
    }
    if (prefersReducedMotion() || typeof window === 'undefined') {
      paint(el, config.value, config.suffix, config.decimals)
      return
    }
    el.textContent = `${(0).toFixed(config.decimals)}${config.suffix}`
    runCount(el, 0, config.value, config.suffix, config.decimals, 900)
  },
  updated(el, binding) {
    const config = readConfig(binding)
    if (config.empty) {
      const state = countStates.get(el)
      if (state?.frame) window.cancelAnimationFrame(state.frame)
      el.textContent = '—'
      return
    }
    const current = Number(String(el.textContent).replace(/[^\d.-]/g, '')) || 0
    if (prefersReducedMotion()) {
      paint(el, config.value, config.suffix, config.decimals)
      return
    }
    runCount(el, current, config.value, config.suffix, config.decimals, 700)
  },
  unmounted(el) {
    const state = countStates.get(el)
    if (state?.frame) window.cancelAnimationFrame(state.frame)
    countStates.delete(el)
  }
}

/* -------------------------------------------------------------------------- */
/* 左滑动作                                                                    */
/* -------------------------------------------------------------------------- */

/**
 * v-ios-swipe="handler"
 * 移动端左滑把行推开，松手超过阈值触发 handler 并给一次轻触反馈；
 * 纵向滑动时完全让位给页面滚动，不抢滚动手势。
 */
export const vIosSwipe = {
  mounted(el, binding) {
    if (typeof window === 'undefined') return
    let startX = 0
    let startY = 0
    let deltaX = 0
    let tracking = false
    let horizontal = false

    const reset = () => {
      el.style.transition = 'transform .38s cubic-bezier(.32,1.28,.44,1), opacity .3s ease'
      el.style.transform = ''
      el.style.opacity = ''
    }

    const onStart = (event) => {
      if (event.touches.length !== 1) return
      startX = event.touches[0].clientX
      startY = event.touches[0].clientY
      deltaX = 0
      tracking = true
      horizontal = false
    }

    const onMove = (event) => {
      if (!tracking) return
      const dx = event.touches[0].clientX - startX
      const dy = event.touches[0].clientY - startY
      if (!horizontal) {
        if (Math.abs(dy) > Math.abs(dx)) {
          tracking = false
          return
        }
        horizontal = Math.abs(dx) > 6
      }
      if (!horizontal || dx >= 0) return
      deltaX = dx
      el.style.transition = 'none'
      el.style.transform = `translateX(${Math.max(-92, dx * 0.58)}px)`
      el.style.opacity = String(Math.max(0.55, 1 + dx / 320))
    }

    const onEnd = () => {
      if (!tracking) return
      tracking = false
      const triggered = horizontal && deltaX < -62
      reset()
      if (triggered) {
        // 左滑触发后短暂吞掉紧随其后的 click，避免同时打开详情
        el.__swipeSuppressClick = true
        window.setTimeout(() => {
          el.__swipeSuppressClick = false
        }, 360)
        if (typeof navigator !== 'undefined' && typeof navigator.vibrate === 'function') {
          try {
            navigator.vibrate(10)
          } catch {
            // 忽略权限限制
          }
        }
        if (typeof binding.value === 'function') binding.value()
      }
      deltaX = 0
      horizontal = false
    }

    const onClickCapture = (event) => {
      if (!el.__swipeSuppressClick) return
      event.stopPropagation()
      event.preventDefault()
      el.__swipeSuppressClick = false
    }

    el.__iosSwipeHandlers = { onStart, onMove, onEnd, onClickCapture }
    el.addEventListener('touchstart', onStart, { passive: true })
    el.addEventListener('touchmove', onMove, { passive: true })
    el.addEventListener('touchend', onEnd)
    el.addEventListener('touchcancel', onEnd)
    el.addEventListener('click', onClickCapture, true)
  },
  unmounted(el) {
    const handlers = el.__iosSwipeHandlers
    if (!handlers) return
    el.removeEventListener('touchstart', handlers.onStart)
    el.removeEventListener('touchmove', handlers.onMove)
    el.removeEventListener('touchend', handlers.onEnd)
    el.removeEventListener('touchcancel', handlers.onEnd)
    el.removeEventListener('click', handlers.onClickCapture, true)
    delete el.__iosSwipeHandlers
  }
}

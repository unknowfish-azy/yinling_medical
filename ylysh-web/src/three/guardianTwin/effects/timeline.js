import { twinLog } from '../twinLogger'

/**
 * 时序回放（P1 / interaction 域，统一抽象）。
 *
 * 把「快进 / 倒退 / 定点」的时序操作收敛为一个效果实例：
 * 内部只调用控制器的 `getTime()/setTime()/play()/pause()`，与数据来源解耦；
 * 同时绑定键盘快捷键（空格播放暂停、←/→ 步进、Home/End 跳转首尾），
 * 便于各场景接入统一的回放交互口径。
 *
 * 可选参数：
 * - `step`：方向键步长（秒），缺省取序列时长的 5%，最小 0.1s；
 * - `keyboard`：是否启用键盘控制，默认 true。
 *
 * 依赖：`context.runtime`（或 `context.controller`）且具备 getTime/setTime。
 */

export const TIMELINE_TYPE = 'timeline'

export function createTimelineEffect(context = {}, options = {}) {
  return new TimelineEffect(context, options)
}

export class TimelineEffect {
  /**
   * @param {{ runtime?: object, controller?: object, dom?: HTMLElement|Window }} context
   * @param {Record<string, any>} options
   */
  constructor(context = {}, options = {}) {
    this.controller = context.runtime || context.controller
    if (!this.controller || typeof this.controller.getTime !== 'function' || typeof this.controller.setTime !== 'function') {
      throw new Error('timeline 效果需要带 getTime/setTime 的控制器')
    }
    this.dom = context.dom || (typeof window !== 'undefined' ? window : null)
    this.keyboard = options.keyboard !== false
    this.step = Number.isFinite(Number(options.step)) && Number(options.step) > 0 ? Number(options.step) : null
    this.onKeyDown = this.onKeyDown.bind(this)
    if (this.keyboard && this.dom) this.dom.addEventListener('keydown', this.onKeyDown)
    twinLog('effects', 'timeline 已启用统一时序回放', {})
  }

  /** 当前时刻（秒） */
  getTime() {
    return this.controller.getTime()
  }

  /** 定点到某一时刻，非法输入返回 null */
  setTime(t) {
    return this.controller.setTime(t)
  }

  play() {
    return this.controller.play?.()
  }

  pause() {
    return this.controller.pause?.()
  }

  toggle() {
    return this.controller.playing ? this.pause() : this.play()
  }

  /** 步长：显式配置优先，其次按序列时长 5% 估算 */
  stepSize() {
    if (this.step != null) return this.step
    const status = typeof this.controller.status === 'function' ? this.controller.status() : null
    const duration = Number(status?.channel?.duration) || Number(this.controller.duration) || 0
    return Math.max(0.1, duration * 0.05)
  }

  onKeyDown(event) {
    if (event.defaultPrevented || event.repeat) return
    const tag = event.target?.tagName
    if (tag === 'INPUT' || tag === 'TEXTAREA' || event.target?.isContentEditable) return
    const step = this.stepSize()
    switch (event.key) {
      case ' ':
        event.preventDefault()
        this.toggle()
        break
      case 'ArrowLeft':
        event.preventDefault()
        this.setTime(this.getTime() - step)
        break
      case 'ArrowRight':
        event.preventDefault()
        this.setTime(this.getTime() + step)
        break
      case 'Home':
        event.preventDefault()
        this.setTime(0)
        break
      case 'End':
        event.preventDefault()
        this.setTime(Number.MAX_SAFE_INTEGER)
        break
      default:
    }
  }

  dispose() {
    if (this.keyboard && this.dom) this.dom.removeEventListener('keydown', this.onKeyDown)
  }
}

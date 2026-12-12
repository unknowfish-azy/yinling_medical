/**
 * 加载事件总线（骨架）。
 *
 * 只做「订阅 / 派发 / 隔离」三件事：
 * - 监听方抛错不影响其他监听方与主流程；
 * - 事件名限定在 LOADER_EVENTS 内，避免各处自定义字符串导致漏收。
 */
import { LOADER_EVENTS } from './types.js'
import { twinError } from '../twinLogger.js'

const VALID_EVENTS = new Set(Object.values(LOADER_EVENTS))

export class LoaderEventBus {
  constructor(options = {}) {
    /** @type {Map<string, Set<Function>>} */
    this.listeners = new Map()
    this.phase = options.phase || 'loader'
  }

  /**
   * 订阅事件
   * @param {string} event 取值为 LOADER_EVENTS 之一
   * @param {Function} handler
   * @returns {() => void} 取消订阅
   */
  on(event, handler) {
    if (!VALID_EVENTS.has(event)) {
      throw Object.assign(new Error(`未登记的事件名：${event}`), { code: 'TWIN_LOADER_EVENT_UNKNOWN' })
    }
    if (typeof handler !== 'function') {
      throw Object.assign(new Error('事件监听必须是函数'), { code: 'TWIN_LOADER_EVENT_INVALID' })
    }
    let set = this.listeners.get(event)
    if (!set) {
      set = new Set()
      this.listeners.set(event, set)
    }
    set.add(handler)
    return () => this.off(event, handler)
  }

  /** 只订阅一次 */
  once(event, handler) {
    const off = this.on(event, (payload) => {
      off()
      handler(payload)
    })
    return off
  }

  off(event, handler) {
    this.listeners.get(event)?.delete(handler)
  }

  /**
   * 派发事件。单个监听方异常被隔离，不阻断其余监听方。
   * @param {string} event
   * @param {Object} [payload]
   */
  emit(event, payload = {}) {
    if (!VALID_EVENTS.has(event)) return
    const set = this.listeners.get(event)
    if (!set) return
    for (const handler of [...set]) {
      try {
        handler(payload)
      } catch (error) {
        twinError(this.phase, `事件监听执行失败 ${event}`, { error: String(error?.message || error) })
      }
    }
  }

  /** 清空全部订阅（卸载时调用） */
  dispose() {
    this.listeners.clear()
  }
}

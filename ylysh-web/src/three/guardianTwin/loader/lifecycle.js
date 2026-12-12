/**
 * 加载扩展生命周期管理（骨架）。
 *
 * 采用「register / unregister」的插件式加载与卸载契约：
 * 扩展在 register 时登记自身能力，在 unregister 时释放自身资源，
 * LifecycleManager 只负责按依赖顺序编排，不关心扩展内部实现。
 *
 * 扩展契约（LifecycleHooks）：
 *   register(context) / unregister(context)
 *   beforeInit(context) / afterInit(context) / beforeDispose(context) / afterDispose(context)
 */
import { EXTENSION_KINDS, LOADER_EVENTS, NOT_IMPLEMENTED } from './types.js'
import { twinError, twinLog } from '../twinLogger.js'

const VALID_KINDS = new Set(Object.values(EXTENSION_KINDS))

export class LifecycleManager {
  /**
   * @param {import('./events.js').LoaderEventBus} bus
   * @param {Object} [context]
   */
  constructor(bus, context = {}) {
    this.bus = bus
    this.context = context
    /** @type {Map<string, Object>} */
    this.extensions = new Map()
    /** @type {string[]} 记录注册顺序，卸载时逆序 */
    this.order = []
    this.ready = false
  }

  /**
   * 注册扩展。重复注册同名扩展会被拒绝，避免能力覆盖产生隐性冲突。
   * @param {Object} extension
   */
  register(extension) {
    if (!extension || typeof extension !== 'object') {
      throw Object.assign(new Error('扩展必须是对象'), { code: 'TWIN_LOADER_EXT_INVALID' })
    }
    const { kind, name } = extension
    if (!VALID_KINDS.has(kind)) {
      throw Object.assign(new Error(`扩展类型非法：${kind}`), { code: 'TWIN_LOADER_EXT_KIND' })
    }
    if (!name) {
      throw Object.assign(new Error('扩展必须声明 name'), { code: 'TWIN_LOADER_EXT_NAME' })
    }
    if (this.extensions.has(name)) {
      throw Object.assign(new Error(`扩展已注册：${name}`), { code: 'TWIN_LOADER_EXT_DUP' })
    }
    this.extensions.set(name, extension)
    this.order.push(name)
    if (typeof extension.register === 'function') {
      extension.register(this.context)
    }
    twinLog('loader', `扩展已加载 ${kind}:${name}`)
    return this
  }

  /** 卸载单个扩展（逆序由 dispose 统一处理） */
  unregister(name) {
    const extension = this.extensions.get(name)
    if (!extension) return false
    if (typeof extension.unregister === 'function') {
      try {
        extension.unregister(this.context)
      } catch (error) {
        twinError('loader', `扩展卸载失败 ${name}`, { error: String(error?.message || error) })
      }
    }
    this.extensions.delete(name)
    this.order = this.order.filter((item) => item !== name)
    twinLog('loader', `扩展已卸载 ${name}`)
    return true
  }

  /** 初始化：先跑全部 beforeInit 钩子，再置就绪，最后跑 afterInit */
  async init() {
    this.bus.emit(LOADER_EVENTS.BEFORE_INIT, { manager: this })
    for (const name of this.order) {
      const hook = this.extensions.get(name)?.beforeInit
      if (typeof hook === 'function') {
        await hook(this.context)
      }
    }
    this.ready = true
    for (const name of this.order) {
      const hook = this.extensions.get(name)?.afterInit
      if (typeof hook === 'function') {
        await hook(this.context)
      }
    }
    this.bus.emit(LOADER_EVENTS.AFTER_INIT, { manager: this })
    return this
  }

  /** 卸载：逆序执行，保证后注册的先释放 */
  async dispose() {
    this.bus.emit(LOADER_EVENTS.BEFORE_DISPOSE, { manager: this })
    for (const name of [...this.order].reverse()) {
      const extension = this.extensions.get(name)
      if (!extension) continue
      if (typeof extension.beforeDispose === 'function') await extension.beforeDispose(this.context)
      if (typeof extension.afterDispose === 'function') await extension.afterDispose(this.context)
    }
    this.ready = false
    this.bus.emit(LOADER_EVENTS.AFTER_DISPOSE, { manager: this })
  }

  /** 重置：清空注册，不销毁事件总线（便于复用） */
  async reset() {
    await this.dispose()
    this.extensions.clear()
    this.order = []
  }

  isReady() {
    return this.ready
  }
}

/** 未实现占位：用于格式解析等需要后续填充的扩展点 */
export function notImplemented(what) {
  return Object.assign(new Error(`未实现：${what}`), { code: NOT_IMPLEMENTED })
}

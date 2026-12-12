/**
 * 资源加载扩展点（骨架）。
 *
 * 抽象「资源从哪里来」：网络、缓存、本地文件等来源都实现 ResourceProvider 契约。
 * 骨架只提供注册与选择，具体加载逻辑留空，后续模块按契约接入。
 */
import { EXTENSION_KINDS } from './types.js'
import { notImplemented } from './lifecycle.js'
import { twinLog } from '../twinLogger.js'

export class ResourceRegistry {
  constructor(bus) {
    this.bus = bus
    /** @type {Map<string, Object>} 按优先级排序后的提供者 */
    this.providers = new Map()
  }

  /**
   * 注册资源提供者。priority 越小越优先。
   * @param {Object} provider
   * @param {number} [priority=100]
   */
  register(provider, priority = 100) {
    if (provider?.kind !== EXTENSION_KINDS.RESOURCE) {
      throw Object.assign(new Error('资源提供者 kind 必须为 resource'), { code: 'TWIN_LOADER_RES_KIND' })
    }
    if (!provider.name || typeof provider.load !== 'function') {
      throw Object.assign(new Error('资源提供者必须声明 name 与 load'), { code: 'TWIN_LOADER_RES_SHAPE' })
    }
    if (this.providers.has(provider.name)) {
      throw Object.assign(new Error(`资源提供者已存在：${provider.name}`), { code: 'TWIN_LOADER_RES_DUP' })
    }
    this.providers.set(provider.name, { provider, priority })
    twinLog('loader', `资源提供者已登记 ${provider.name}@${priority}`)
    return this
  }

  /** 按优先级返回提供者列表 */
  ordered() {
    return [...this.providers.entries()]
      .sort((a, b) => a[1].priority - b[1].priority)
      .map(([, entry]) => entry.provider)
  }

  /** 加载资源，未登记提供者抛未实现 */
  async load(url, context = {}) {
    const list = this.ordered()
    if (!list.length) throw notImplemented('资源加载（无提供者）')
    return list[0].load(url, context)
  }

  /** 释放句柄，逐提供者尝试 */
  release(handle) {
    for (const provider of this.ordered()) {
      if (typeof provider.release === 'function') provider.release(handle)
    }
  }

  dispose() {
    this.providers.clear()
  }
}

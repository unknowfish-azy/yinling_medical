/**
 * HTTP 资源提供者（真实实现）。
 *
 * 直接复用现有 modelLoader.fetchModelBuffer，不新造下载逻辑：
 * 超时、取消、字节进度、错误码全部沿用既有约定。
 */
import { fetchModelBuffer } from '../../modelLoader.js'
import { EXTENSION_KINDS, LOADER_EVENTS } from '../types.js'

export function createHttpResourceProvider(options = {}) {
  return {
    kind: EXTENSION_KINDS.RESOURCE,
    name: 'http',
    priority: 10,
    /**
     * @param {string} url
   * @param {import('../types.js').LoaderContext} context
     */
    async load(url, context) {
      return fetchModelBuffer(url, {
        timeout: context.config.downloadTimeout,
        fetchImpl: options.fetchImpl,
        signal: options.signal,
        onProgress: (progress) => context.services.bus.emit(LOADER_EVENTS.PROGRESS, progress)
      })
    },
    release() {
      // 下载产物为 ArrayBuffer，随解析结果交由 ResourceManager 登记释放
    }
  }
}

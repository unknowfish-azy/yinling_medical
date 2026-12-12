/**
 * modelLoader 扩展骨架 · 默认配置。
 *
 * 数值沿用现有 modelLoader 的保守策略（宁可降级也不挂起），
 * 新增字段只服务于扩展点，不改变既有加载链路行为。
 */
import { DEFAULT_MODEL_TIMEOUT } from '../../modelLoader.js'
import { SUPPORTED_FORMATS } from '../types.js'

export const LOADER_MANIFEST_PATH = 'guardian-manifest.json'

export const defaultLoaderConfig = Object.freeze({
  /** 主资产地址（VRM 优先） */
  primaryModelUrl: '',
  /** 降级资产地址（GLB 兜底） */
  fallbackModelUrl: '',
  /** 支持的格式，按优先级排列 */
  formats: [...SUPPORTED_FORMATS],
  /** 下载超时 */
  downloadTimeout: DEFAULT_MODEL_TIMEOUT,
  /** 解析超时 */
  parseTimeout: DEFAULT_MODEL_TIMEOUT,
  /** manifest 探测超时，缺失很常见，没必要等满 */
  manifestTimeout: 5000,
  /** manifest 路径 */
  manifestPath: LOADER_MANIFEST_PATH,
  /** 是否启用 VRM 扩展链 */
  enableVrm: true,
  /** 加载失败后是否回退到 GLB */
  allowFallback: true,
  /** 最大重试次数 */
  maxRetries: 2
})

/**
 * 合并配置。只接受已声明字段，未知字段忽略，避免误配置影响加载。
 * @param {Object} [overrides]
 * @returns {Object}
 */
export function mergeLoaderConfig(overrides = {}) {
  const merged = { ...defaultLoaderConfig }
  for (const key of Object.keys(defaultLoaderConfig)) {
    if (overrides[key] !== undefined) merged[key] = overrides[key]
  }
  return Object.freeze(merged)
}

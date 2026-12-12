/**
 * 模型格式解析扩展点（骨架）。
 *
 * 这里只定义「格式解析器」的注册与选择机制，具体解析逻辑留空：
 * - glb：走 three 的 GLTFLoader（后续接入现有 parseModelBuffer）
 * - vrm：走 three-vrm 插件链（后续接入 @pixiv/three-vrm）
 *
 * 新增格式时只需实现 ParserAdapter 契约并注册，骨架无需改动。
 */
import { EXTENSION_KINDS } from './types.js'
import { notImplemented } from './lifecycle.js'
import { twinLog } from '../twinLogger.js'

export class ParserRegistry {
  constructor(bus) {
    this.bus = bus
    /** @type {Map<string, Object>} */
    this.parsers = new Map()
  }

  /** 注册解析器。按 format 去重，重复注册抛错 */
  register(parser) {
    if (parser?.kind !== EXTENSION_KINDS.PARSER) {
      throw Object.assign(new Error('解析器 kind 必须为 parser'), { code: 'TWIN_LOADER_PARSER_KIND' })
    }
    if (!parser.format || typeof parser.parse !== 'function') {
      throw Object.assign(new Error('解析器必须声明 format 与 parse'), { code: 'TWIN_LOADER_PARSER_SHAPE' })
    }
    if (this.parsers.has(parser.format)) {
      throw Object.assign(new Error(`解析器已存在：${parser.format}`), { code: 'TWIN_LOADER_PARSER_DUP' })
    }
    this.parsers.set(parser.format, parser)
    twinLog('loader', `解析器已登记 ${parser.format}`)
    return this
  }

  get(format) {
    return this.parsers.get(format) || null
  }

  /**
   * 按缓冲内容探测格式。
   * 占位解析器的 canParse 会抛未实现，这里跳过而不是中断，保证降级链路可用。
   * 只返回判定结果，是否命中由 loadModel 统一派发 FORMAT_DETECTED，避免重复上报。
   * @returns {string|null} 命中格式；无法识别时返回 null，由上层按 GLB 兜底
   */
  detect(buffer, context = {}) {
    for (const parser of this.parsers.values()) {
      if (typeof parser.canParse !== 'function') continue
      try {
        if (parser.canParse(buffer, context)) {
          return parser.format
        }
      } catch {
        // 未实现的解析器不参与探测
      }
    }
    return null
  }

  /** 执行解析，未登记格式直接抛未实现 */
  async parse(format, buffer, context = {}) {
    const parser = this.get(format)
    if (!parser) throw notImplemented(`格式解析 ${format}`)
    return parser.parse(buffer, context)
  }

  dispose() {
    this.parsers.clear()
  }
}

/** GLB 解析器占位：后续接入现有 parseModelBuffer */
export function createGlbParser() {
  return {
    kind: EXTENSION_KINDS.PARSER,
    format: 'glb',
    name: 'glb-parser',
    canParse() {
      throw notImplemented('glb canParse')
    },
    parse() {
      throw notImplemented('glb parse')
    }
  }
}

/** VRM 解析器占位：后续接入 @pixiv/three-vrm 插件链 */
export function createVrmParser() {
  return {
    kind: EXTENSION_KINDS.PARSER,
    format: 'vrm',
    name: 'vrm-parser',
    canParse() {
      throw notImplemented('vrm canParse')
    },
    parse() {
      throw notImplemented('vrm parse')
    }
  }
}

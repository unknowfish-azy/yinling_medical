/**
 * GLB 解析适配器（真实实现）。
 *
 * 复用现有 modelLoader.parseModelBuffer，保证解析行为与既有链路一致：
 * 超时 / 取消 / 错误码（TWIN_PARSE_*）不变。
 */
import { parseModelBuffer } from '../../modelLoader.js'
import { EXTENSION_KINDS } from '../types.js'

export function createGlbParserAdapter(options = {}) {
  return {
    kind: EXTENSION_KINDS.PARSER,
    format: 'glb',
    name: 'glb-parser',
    /** GLB 为兜底格式：无法识别 VRM 时按 GLB 处理 */
    canParse() {
      return true
    },
    /**
     * @param {ArrayBuffer} buffer
     * @param {import('../types.js').LoaderContext} context
     */
    async parse(buffer, context) {
      const gltf = await parseModelBuffer(
        buffer,
        context.url,
        context.config.parseTimeout,
        options.signal
      )
      return {
        object: gltf.scene,
        animations: gltf.animations || [],
        meta: { format: 'glb' }
      }
    }
  }
}

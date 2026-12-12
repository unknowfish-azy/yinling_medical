/**
 * modelLoader 扩展骨架 · 核心入口。
 *
 * 职责：把事件总线、生命周期、格式解析、资源提供者四个扩展点装配成一个整体，
 * 并对外提供与既有 loadGuardianModel 等价的 loadModel 流程：
 *   下载（resource）→ 格式探测（parser.detect）→ 解析（parser.parse）→ 预处理（preprocess）
 *
 * 现有 modelLoader.js 保持不动：本模块复用它的 fetchModelBuffer / parseModelBuffer，
 * 是其「可扩展外壳」，后续可由 useGuardianTwin 选择性切换，不影响既有链路。
 */
import { Box3, Vector3 } from 'three'
import { LoaderEventBus } from './events.js'
import { LifecycleManager } from './lifecycle.js'
import { ParserRegistry, createVrmParser } from './parsers.js'
import { ResourceRegistry } from './resources.js'
import { mergeLoaderConfig } from './config/loader.config.js'
import { EXTENSION_KINDS, LOADER_EVENTS, NOT_IMPLEMENTED } from './types.js'
import { createHttpResourceProvider } from './adapters/httpResourceProvider.js'
import { createGlbParserAdapter } from './adapters/glbParserAdapter.js'
import { assertRenderable } from './utils/validator.js'
import { formatBytes } from './utils/format.js'
import { twinLog, twinError } from '../twinLogger.js'

export * from './types.js'
export { LoaderEventBus } from './events.js'
export { LifecycleManager, notImplemented } from './lifecycle.js'
export { ParserRegistry, createVrmParser, createGlbParser } from './parsers.js'
export { ResourceRegistry } from './resources.js'
export { createHttpResourceProvider } from './adapters/httpResourceProvider.js'
export { createGlbParserAdapter } from './adapters/glbParserAdapter.js'
export { defaultLoaderConfig, mergeLoaderConfig, LOADER_MANIFEST_PATH } from './config/loader.config.js'
export { assertRenderable } from './utils/validator.js'
export {
  ANONYMOUS_SUBJECT_KEY,
  ROLLOUT_DEFAULTS,
  ROLLOUT_ALERT_RULES,
  buildDefaultsFromEnv,
  normalizeRollout,
  bucketOf,
  resolveSubjectKey,
  resolveRolloutFlag,
  evaluateRolloutAlert
} from './rollout.js'

export class LoaderExtension {
  constructor(options = {}) {
    this.options = options
    this.config = mergeLoaderConfig(options.config)
    this.bus = new LoaderEventBus({ phase: 'loader' })
    this.parsers = new ParserRegistry(this.bus)
    this.resources = new ResourceRegistry(this.bus)
    this.context = {
      config: this.config,
      url: options.url || this.config.primaryModelUrl,
      format: null,
      services: {
        bus: this.bus,
        parsers: this.parsers,
        resources: this.resources
      }
    }
    this.lifecycle = new LifecycleManager(this.bus, this.context)
    this.disposed = false
  }

  /** 注册默认扩展：GLB 走真实实现，VRM 为占位（待 three-vrm 依赖与资产就绪） */
  registerDefaults() {
    if (this.config.enableVrm) this.parsers.register(createVrmParser())
    this.parsers.register(createGlbParserAdapter(this.options))
    this.resources.register(createHttpResourceProvider(this.options), 10)
    this.lifecycle.register({
      kind: EXTENSION_KINDS.HOOK,
      name: 'vrm-plugins',
      register: (ctx) => twinLog('loader', 'VRM 插件钩子已挂载（占位）', { enableVrm: ctx.config.enableVrm })
    })
    return this
  }

  /** 初始化：注册默认扩展 → 跑生命周期钩子 */
  async init() {
    if (this.disposed) {
      throw Object.assign(new Error('LoaderExtension 已卸载，不能重复初始化'), {
        code: 'TWIN_LOADER_DISPOSED'
      })
    }
    this.registerDefaults()
    await this.lifecycle.init()
    this.bus.emit(LOADER_EVENTS.PROGRESS, { phase: 'init', ratio: 1 })
    return this
  }

  /** 卸载：逆序释放扩展与注册表 */
  async dispose() {
    if (this.disposed) return
    await this.lifecycle.dispose()
    this.parsers.dispose()
    this.resources.dispose()
    this.bus.dispose()
    this.disposed = true
  }

  /**
   * 完整加载流程。返回结构对齐既有 loadGuardianModel，便于平滑替换。
   * @param {string} [url]
   * @param {Object} [options]
   * @param {Object} [options.resourceManager] 资源登记器（用于整树释放）
   * @returns {Promise<{model: import('three').Object3D, clips: Object, morphs: string[], manifest: null, frame: Object, meta: Object}>}
   */
  async loadModel(url, options = {}) {
    const target = url || this.context.url || this.config.primaryModelUrl
    if (!target) {
      throw Object.assign(new Error('模型地址为空'), { code: 'TWIN_URL_EMPTY' })
    }
    this.context.url = target
    const started = Date.now()

    try {
      // 1. 下载
      const buffer = await this.resources.load(target, this.context)

      // 2. 格式探测：无法识别时按 GLB 兜底，命中与兜底都上报一次
      const format = this.parsers.detect(buffer, this.context) || 'glb'
      this.context.format = format
      this.bus.emit(LOADER_EVENTS.FORMAT_DETECTED, { format })

      // 3. 解析
      const parsed = await this.parsers.parse(format, buffer, this.context)
      if (!parsed?.object) {
        throw Object.assign(new Error('模型解析结果为空'), { code: 'TWIN_PARSE_FAILED' })
      }

      // 4. 预处理与结构化
      const result = this.preprocess(parsed, target, buffer, format, Date.now() - started)
      options.resourceManager?.trackObject?.(result.model)

      twinLog('loader', `加载完成 ${formatBytes(buffer.byteLength)} / ${Date.now() - started}ms`, {
        url: target,
        format,
        clips: Object.keys(result.clips)
      })
      return result
    } catch (error) {
      // 失败统一外发一次，供上层埋点与灰度告警；随后原样抛出，不改变既有错误语义
      this.bus.emit(LOADER_EVENTS.ERROR, { code: error?.code, message: error?.message })
      throw error
    }
  }

  /**
   * 预处理：结构校验、动画表、形态键表、自动取景。
   * @private
   */
  preprocess(parsed, url, buffer, format, elapsedMs = 0) {
    const model = parsed.object
    assertRenderable(model, url)

    const clips = {}
    ;(parsed.animations || []).forEach((clip) => {
      if (clip?.name) clips[clip.name] = clip
    })

    const morphs = {}
    model.traverse((item) => {
      const dict = item.morphTargetDictionary
      if (!dict) return
      Object.keys(dict).forEach((name) => {
        morphs[name] = true
      })
    })

    model.updateMatrixWorld(true)
    const box = new Box3().setFromObject(model)
    const center = box.getCenter(new Vector3())
    const size = box.getSize(new Vector3())

    return {
      model,
      clips,
      morphs: Object.keys(morphs),
      manifest: null,
      frame: {
        center,
        height: size.y || 1.65,
        radius: Math.max(size.x, size.z) * 0.5 || 0.4
      },
      meta: {
        url,
        format,
        bytes: buffer.byteLength,
        elapsedMs,
        clips: Object.keys(clips).length,
        manifestFound: false
      }
    }
  }

  /** 便捷方法：按格式解析（未实现格式抛 TWIN_LOADER_NOT_IMPLEMENTED） */
  parse(format, buffer) {
    return this.parsers.parse(format, buffer, this.context)
  }

  /** 便捷方法：按地址加载资源 */
  load(url) {
    return this.resources.load(url || this.context.url, this.context)
  }

  /** 上下文（供扩展读取配置与服务） */
  getContext() {
    return this.context
  }
}

/** 工厂函数 */
export function createLoaderExtension(options = {}) {
  return new LoaderExtension(options)
}

export { LOADER_EVENTS, NOT_IMPLEMENTED }

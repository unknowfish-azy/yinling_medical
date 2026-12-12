/**
 * modelLoader 扩展骨架 · 类型定义与常量契约。
 *
 * 本文件只声明「扩展点」的形状，不含任何加载实现。
 * 所有扩展（格式解析器、资源提供者、生命周期钩子）都必须符合这里的契约，
 * 后续功能模块按契约接入即可，无需改动骨架。
 */

/** 加载阶段。与 twinLogger 的 stage 字段对齐，便于埋点串联 */
export const LOADER_PHASES = Object.freeze({
  DOWNLOAD: 'download',
  PARSE: 'parse',
  RENDER: 'render',
  RUNTIME: 'runtime'
})

/** 加载事件。事件总线只认这些键，避免各处自定义字符串 */
export const LOADER_EVENTS = Object.freeze({
  BEFORE_INIT: 'loader:beforeInit',
  AFTER_INIT: 'loader:afterInit',
  BEFORE_DISPOSE: 'loader:beforeDispose',
  AFTER_DISPOSE: 'loader:afterDispose',
  PROGRESS: 'loader:progress',
  FORMAT_DETECTED: 'loader:formatDetected',
  ERROR: 'loader:error'
})

/** 骨架支持的模型格式。VRM 为主，GLB 为降级兜底 */
export const SUPPORTED_FORMATS = Object.freeze(['vrm', 'glb'])

/** 扩展类型。新增扩展类别时在此登记 */
export const EXTENSION_KINDS = Object.freeze({
  PARSER: 'parser',
  RESOURCE: 'resource',
  HOOK: 'hook'
})

/** 未实现占位抛出的统一错误码 */
export const NOT_IMPLEMENTED = 'TWIN_LOADER_NOT_IMPLEMENTED'

/**
 * @typedef {'vrm'|'glb'} LoaderFormat
 * @typedef {'parser'|'resource'|'hook'} LoaderExtensionKind
 *
 * @typedef {Object} LoaderContext
 * @property {string} url 资源地址
 * @property {LoaderFormat|null} format 探测到的格式
 * @property {Object} config 合并后的配置
 * @property {Object} services 共享服务（eventBus / lifecycle / registry）
 *
 * @typedef {Object} ParseResult
 * @property {import('three').Object3D} object 可渲染对象
 * @property {Object} animations 动画表（clip 名 → clip）
 * @property {Object} meta 附加元信息（manifest / 骨骼 / 表情等）
 *
 * @typedef {Object} ParserAdapter 模型格式解析适配器契约
 * @property {LoaderExtensionKind} kind 固定为 'parser'
 * @property {LoaderFormat} format 负责的格式
 * @property {(buffer: ArrayBuffer, context: LoaderContext) => boolean} canParse 能否解析该缓冲
 * @property {(buffer: ArrayBuffer, context: LoaderContext) => Promise<ParseResult>} parse 解析实现
 *
 * @typedef {Object} ResourceProvider 资源提供者契约
 * @property {LoaderExtensionKind} kind 固定为 'resource'
 * @property {string} name 提供者名
 * @property {(url: string, context: LoaderContext) => Promise<ArrayBuffer>} load 加载实现
 * @property {(handle: unknown) => void} release 释放实现
 *
 * @typedef {Object} LifecycleHooks 生命周期钩子契约
 * @property {LoaderExtensionKind} kind 固定为 'hook'
 * @property {(context: LoaderContext) => void|Promise<void>} [beforeInit]
 * @property {(context: LoaderContext) => void|Promise<void>} [afterInit]
 * @property {(context: LoaderContext) => void|Promise<void>} [beforeDispose]
 * @property {(context: LoaderContext) => void|Promise<void>} [afterDispose]
 *
 * @typedef {Object} LoaderManifest
 * @property {string} schema manifest 标识，当前为 'lingxi.loaderExtension.v1'
 * @property {string} version 骨架版本
 * @property {LoaderFormat[]} formats 支持的格式
 * @property {LoaderExtensionKind[]} extensions 已登记扩展类别
 */

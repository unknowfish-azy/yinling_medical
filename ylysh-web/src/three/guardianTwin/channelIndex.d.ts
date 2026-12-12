/**
 * 形态键通道索引模块类型声明（对应 channelIndex.js / channelIndex.cjs）。
 *
 * 仅描述运行时真实存在的 API；JSDoc 与本文件需保持一致。
 */

export type ResolverKind = 'name' | 'auto' | 'index'
export type IndexScope = 'perMesh' | 'global'

export const RESOLVER_KIND: { readonly NAME: 'name'; readonly AUTO: 'auto'; readonly INDEX: 'index' }
export const RESOLVER_NAMES: readonly ('name' | 'auto' | 'index')[]
export const INDEX_SCOPE: { readonly PER_MESH: 'perMesh'; readonly GLOBAL: 'global' }
/** 环境变量前缀 */
export const ENV_PREFIX: string
export const DEFAULT_INDEX_CONFIG: {
  scope: IndexScope
  strict: boolean
  allowSparse: boolean
  maxIndex: number
}

/** 具备形态键的 three.js 对象（结构化类型，避免声明文件强依赖 three） */
export interface MorphCapableObject {
  name?: string
  uuid?: string
  morphTargetDictionary?: Record<string, number>
  morphTargetInfluences?: number[]
  traverse(callback: (object: MorphCapableObject) => void): void
}

export interface MeshDescriptor {
  name: string
  /** 按 glTF targetNames 顺序排列的通道键名，数组位置即下标 */
  order: string[]
  channelCount: number
  meta: Record<string, unknown>
}

export interface AssetDescriptor {
  name: string
  meshes: MeshDescriptor[]
}

export interface ChannelEntry {
  key: string
  mesh: string
  index: number
}

export interface IndexReport {
  resolver: ResolverKind | string
  ok: boolean
  channels: ChannelEntry[]
  missing: string[]
  mismatches: string[]
  duplicates: string[]
  warnings: string[]
  fatal: string[]
  stats: { meshes: number; channels: number }
}

export interface IndexConfig {
  /** createChannelIndex / loadIndexConfig 使用的解析器选择 */
  resolver?: ResolverKind | string
  /** 固定下标解析器：键 → 期望下标，与 order 二选一 */
  map?: Record<string, number>
  /** 固定下标解析器：数组位置即下标（等价于 map） */
  order?: string[]
  scope?: IndexScope
  strict?: boolean
  allowSparse?: boolean
  maxIndex?: number
  requiredKeys?: string[]
  optionalKeys?: string[]
}

export class ChannelIndexError extends Error {
  code: string
  resolver: string
  detail: Record<string, unknown>
  constructor(
    code: string,
    message: string,
    options?: { resolver?: string; detail?: Record<string, unknown> },
  )
}

export function createAssetDescriptor(input: {
  name?: string
  meshes: Array<{ name?: string; channelCount?: number; order: string[]; meta?: Record<string, unknown> }>
}): AssetDescriptor

export function fromThreeObject(root: MorphCapableObject | null | undefined): AssetDescriptor

export class ChannelIndexRegistry {
  constructor()
  /** kind 可为 RESOLVER_KIND 之一，也可自定义扩展名 */
  register(kind: string, impl: (descriptor: AssetDescriptor, config: IndexConfig) => IndexReport): boolean
  has(kind: string): boolean
  readonly kinds: string[]
  resolve(
    kind: string,
    descriptor: AssetDescriptor,
    config?: IndexConfig,
    options?: { strict?: boolean; throwOnFatal?: boolean },
  ): IndexReport
}

export function resolveByName(descriptor: AssetDescriptor, config?: IndexConfig): IndexReport
/** 自动分配：按资产实际排布登记契约键下标，不依赖 order/map 声明 */
export function resolveAuto(descriptor: AssetDescriptor, config?: IndexConfig): IndexReport
export function resolveByIndex(descriptor: AssetDescriptor, config?: IndexConfig): IndexReport
/** 依据资产排布反推契约 order（过滤契约外键，保持资产原顺序） */
export function suggestIndexOrder(
  descriptor: AssetDescriptor,
  requiredKeys?: string[],
  optionalKeys?: string[],
): { order: string[]; missing: string[] }

/** 从环境变量读取配置；source 浏览器传 import.meta.env、Node 传 process.env */
export function loadIndexConfig(source?: Record<string, string | undefined>): IndexConfig & {
  resolver?: string
}

export const defaultRegistry: ChannelIndexRegistry

/** 通道写入槽：meshName → influences 数组 */
export type ChannelSlots = Record<string, number[]>

export class ChannelIndex {
  constructor(report: IndexReport, slots?: ChannelSlots)
  readonly report: IndexReport
  readonly kind: string
  readonly keys: string[]
  readonly size: number
  has(key: string): boolean
  /** 未命中返回 -1 */
  indexOf(key: string, meshName?: string): number
  slotsFor(key: string): Array<{ mesh: string; index: number; influences: number[] }>
  /** 写入权重（0~1），返回实际写入槽位数 */
  set(key: string, value: number): number
  apply(values: Record<string, number>): { written: string[]; ignored: string[] }
}

export function createChannelIndex(
  descriptor: AssetDescriptor,
  config?: IndexConfig & {
    resolver?: ResolverKind
    slots?: ChannelSlots
    throwOnFatal?: boolean
  },
): ChannelIndex

export { resolveByName as byName, resolveAuto as byAuto, resolveByIndex as byIndex }

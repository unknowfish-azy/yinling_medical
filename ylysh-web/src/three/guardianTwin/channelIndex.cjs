// 本文件由 scripts/build-channel-index.mjs 自动生成，请勿手工编辑。
// 源文件：src/three/guardianTwin/channelIndex.js
// 重新生成：node scripts/build-channel-index.mjs
'use strict'

/**
 * 形态键通道索引模块：把「资产里形态键的实际排布」解析成「稳定通道地址」。
 *
 * 解决四件事：
 * 1. 初始化：从 three.js 模型（或 glTF manifest / 自定义数据源）构建资产描述符；
 * 2. 注册：解析器按名注册，运行期按 `resolver` 选择，新增解析方式不改核心；
 * 3. 分配与匹配：三种解析器产出同一种 `{ key, mesh, index }` 通道表——
 *    - name  按 morphTargetDictionary 同名反查对齐（运行期最稳，推荐）；
 *    - auto  不依赖配置声明，直接从资产实际排布自动登记契约键下标；
 *    - index 按 glTF `mesh.extras.targetNames` 的顺序约定固定下标并逐项校验；
 * 4. 校验：重复占用、下标越界、跨网格漂移、必需缺失分级上报。
 *
 * 上层拿到通道表后直接写 `morphTargetInfluences[index]`；本模块只做「通道定位 +
 * 写入」，不接管平滑过渡与权重调度——平滑仍由 MorphController / AnimationMixer
 * 负责，避免两处写同一权重互相覆盖。
 *
 * 双格式分发：本文件是 ESM 源码，`channelIndex.cjs` 由
 * `scripts/build-channel-index.mjs` 机械生成（单一来源，无手写副本）。
 */

const RESOLVER_KIND = /** @type {const} */ ({ NAME: 'name', AUTO: 'auto', INDEX: 'index' })

/** 固定下标解析器的可选作用域 */
const INDEX_SCOPE = /** @type {const} */ ({ PER_MESH: 'perMesh', GLOBAL: 'global' })

const DEFAULT_INDEX_CONFIG = /** @type {const} */ ({
  scope: INDEX_SCOPE.PER_MESH,
  strict: true,
  allowSparse: true,
  maxIndex: 255,
})

class ChannelIndexError extends Error {
  /**
   * @param {string} code 机器可读错误码
   * @param {string} message 人可读说明
   * @param {{ resolver?: string, detail?: Record<string, unknown> }} [options]
   */
  constructor(code, message, options = {}) {
    super(message)
    this.name = 'ChannelIndexError'
    this.code = code
    this.resolver = options.resolver || ''
    this.detail = options.detail || {}
  }
}

const isObject = (value) => Boolean(value) && typeof value === 'object'
const clamp01 = (value) => (Number.isFinite(value) ? Math.min(1, Math.max(0, value)) : 0)

/* ------------------------------------------------------------------ *
 * 1. 资产描述符
 * ------------------------------------------------------------------ */

/**
 * 手工构造资产描述符（用于非 three.js 数据源，如 glTF 原始 JSON）。
 * @param {{ name?: string, meshes: Array<{ name?: string, channelCount: number, order: string[] }> }} input
 */
function createAssetDescriptor(input) {
  if (!isObject(input) || !Array.isArray(input.meshes)) {
    throw new ChannelIndexError('DESCRIPTOR_INVALID', '描述符必须包含 meshes 数组', { detail: input })
  }
  const meshes = input.meshes.map((mesh, position) => {
    if (!isObject(mesh) || !Array.isArray(mesh.order)) {
      throw new ChannelIndexError('MESH_INVALID', `meshes[${position}] 缺少 order 数组`, {
        detail: { position },
      })
    }
    const seen = new Map()
    mesh.order.forEach((key, index) => {
      if (typeof key !== 'string' || key.length === 0) {
        throw new ChannelIndexError('CHANNEL_NAME_INVALID', `meshes[${position}].order[${index}] 不是有效键名`)
      }
      if (seen.has(key)) {
        throw new ChannelIndexError('CHANNEL_DUPLICATE', `网格 ${mesh.name || position} 中键重复：${key}`, {
          detail: { mesh: mesh.name || position, key, first: seen.get(key), index },
        })
      }
      seen.set(key, index)
    })
    return {
      name: String(mesh.name ?? `mesh_${position}`),
      order: [...mesh.order],
      /** channelCount 缺失时以 order 长度兜底 */
      channelCount: Number.isInteger(mesh.channelCount) ? mesh.channelCount : mesh.order.length,
      meta: isObject(mesh.meta) ? mesh.meta : {},
    }
  })
  return { name: String(input.name ?? 'asset'), meshes }
}

/**
 * 从 three.js 对象树构建描述符（遍历一次，复用 morphTargetDictionary）。
 * @param {import('three').Object3D|null|undefined} root
 */
function fromThreeObject(root) {
  const meshes = []
  if (!root) return createAssetDescriptor({ name: 'empty', meshes: [] })
  root.traverse((object) => {
    const dict = object.morphTargetDictionary
    const influences = object.morphTargetInfluences
    if (!dict || !influences) return
    // 按字典里的真实下标排序，避免 Object.keys 的数值键优先规则打乱 glTF 顺序
    const order = Object.keys(dict).sort((a, b) => dict[a] - dict[b])
    meshes.push({
      name: String(object.name ?? object.uuid ?? `mesh_${meshes.length}`),
      order,
      channelCount: influences.length,
      meta: { uuid: object.uuid ?? '' },
    })
  })
  return createAssetDescriptor({ name: String(root.name ?? 'model'), meshes })
}

/* ------------------------------------------------------------------ *
 * 2. 解析器契约与内置实现
 * ------------------------------------------------------------------ */

/**
 * 解析器签名：`(descriptor, config) => Report`
 * Report 必备字段：`channels`（[{key, mesh, index}]）、`missing`、`mismatches`、`duplicates`、`warnings`。
 * `fatal` 非空表示不可用；`strict=true` 时注册表会抛 ChannelIndexError。
 */
class ChannelIndexRegistry {
  constructor() {
    /** @type {Map<string, Function>} */
    this.resolvers = new Map()
  }

  /**
   * 注册解析器（重名覆盖并给出告警语义：返回是否发生覆盖）。
   *
   * 允许注册任意非空字符串作为解析器类型：内置 name / auto / index 只是约定常量，
   * 业务可在此扩展自己的规则（如按命名空间前缀映射、按运行时骨骼槽位映射），
   * 无需改动模块主体。
   *
   * @param {string} kind 解析器类型名，`RESOLVER_KIND` 之一或自定义名称
   * @param {(descriptor: object, config: object) => object} impl 解析实现
   * @returns {boolean} 是否覆盖了已有实现
   */
  register(kind, impl) {
    if (typeof kind !== 'string' || !kind.trim()) {
      throw new ChannelIndexError('RESOLVER_UNKNOWN', `解析器类型必须是非空字符串，实际 ${String(kind)}`)
    }
    if (typeof impl !== 'function') {
      throw new ChannelIndexError('RESOLVER_INVALID', `解析器 ${kind} 必须是函数`)
    }
    const overridden = this.resolvers.has(kind)
    this.resolvers.set(kind, impl)
    return overridden
  }

  has(kind) {
    return this.resolvers.has(kind)
  }

  get kinds() {
    return [...this.resolvers.keys()]
  }

  /**
   * 执行解析。
   * @param {string} kind
   * @param {object} descriptor
   * @param {object} [config]
   * @param {{ strict?: boolean, throwOnFatal?: boolean }} [options]
   */
  resolve(kind, descriptor, config = {}, options = {}) {
    const impl = this.resolvers.get(kind)
    if (!impl) {
      throw new ChannelIndexError('RESOLVER_NOT_REGISTERED', `解析器未注册：${kind}`, {
        detail: { kind, available: this.kinds },
      })
    }
    const strict = options.strict ?? config.strict ?? true
    const report = finalizeReport(impl(descriptor, config))
    if (strict && !report.ok && options.throwOnFatal !== false) {
      throw new ChannelIndexError('CHANNEL_INDEX_FAILED', `通道索引解析失败：${report.fatal[0] || '未知原因'}`, {
        resolver: kind,
        detail: report,
      })
    }
    return report
  }
}

/** 公共报告骨架：保证不同解析器产出结构一致，便于门禁/日志消费 */
function createReport(resolver) {
  return {
    resolver,
    ok: false,
    channels: [],
    missing: [],
    mismatches: [],
    duplicates: [],
    warnings: [],
    fatal: [],
    stats: { meshes: 0, channels: 0 },
  }
}

/** 收口：任何解析器返回前调用，统一计算 ok（fatal 非空即不可用） */
function finalizeReport(report) {
  report.ok = report.fatal.length === 0
  return report
}

/**
 * 汇总 fatal：缺失 / 不一致 / 重复注册都算硬失败；
 * 已存在 report.fatal（如配置非法）的消息保留，去重后返回。
 */
function finalizeFatal(report) {
  report.fatal = [...new Set([...report.fatal, ...report.missing, ...report.mismatches, ...report.duplicates])]
  return report
}

function pushUnique(list, item) {
  const key = typeof item === 'string' ? item : JSON.stringify(item)
  if (!list.some((entry) => (typeof entry === 'string' ? entry : JSON.stringify(entry)) === key)) {
    list.push(item)
  }
}

/* ------------------------- 名称解析器 ------------------------- */

/**
 * 按名称建立通道索引（默认，与 `morphTargetDictionary` 同名反查对齐）。
 * @param {object} descriptor
 * @param {{ requiredKeys?: string[], optionalKeys?: string[], scope?: string }} [config]
 */
function resolveByName(descriptor, config = {}) {
  const report = createReport(RESOLVER_KIND.NAME)
  if (config.scope !== undefined && config.scope !== INDEX_SCOPE.PER_MESH && config.scope !== INDEX_SCOPE.GLOBAL) {
    report.fatal.push(`scope 只能是 perMesh / global，实际 ${String(config.scope)}`)
    return finalizeReport(report)
  }
  const required = config.requiredKeys || []
  const optional = config.optionalKeys || []
  const expected = new Set([...required, ...optional])
  const meshCount = new Map()

  for (const mesh of descriptor.meshes) {
    report.stats.meshes += 1
    const local = new Map()
    mesh.order.forEach((key, index) => {
      if (index >= mesh.channelCount) {
        pushUnique(report.mismatches, `${mesh.name}.${key} 下标越界：${index} >= ${mesh.channelCount}`)
        return
      }
      if (local.has(key)) {
        pushUnique(report.duplicates, `${mesh.name}.${key}`)
      }
      local.set(key, index)
      pushUnique(report.channels, { key, mesh: mesh.name, index })
      if (!expected.has(key)) {
        pushUnique(report.warnings, `契约外通道：${mesh.name}.${key}`)
      }
    })
    meshCount.set(mesh.name, local)
  }

  for (const key of required) {
    const where = descriptor.meshes.filter((mesh) => mesh.order.includes(key))
    if (where.length === 0) {
      pushUnique(report.missing, `缺少必需通道：${key}`)
      continue
    }
    if (config.scope === INDEX_SCOPE.GLOBAL) {
      const indexes = new Set(where.map((mesh) => mesh.order.indexOf(key)))
      if (indexes.size > 1) {
        pushUnique(
          report.mismatches,
          `${key} 跨网格下标不一致：${where.map((mesh) => `${mesh.name}=${mesh.order.indexOf(key)}`).join(', ')}`,
        )
      }
    }
  }
  for (const key of optional) {
    if (!descriptor.meshes.some((mesh) => mesh.order.includes(key))) {
      pushUnique(report.warnings, `可选通道未导出：${key}`)
    }
  }
  finalizeFatal(report)
  report.stats.channels = report.channels.length
  return finalizeReport(report)
}

/* ------------------------- 自动分配解析器 ------------------------- */

/**
 * 自动分配：不依赖 `order` / `map` 声明，直接从资产实际排布登记「契约键 → 下标」。
 *
 * 与固定下标解析器的分工：
 * - auto  信任资产现状（资产怎么排就怎么登记），用于开发期快速取表、反推 order；
 * - index 强制契约顺序（配置即契约），用于发布门禁，顺序漂移立即失败。
 */
function resolveAuto(descriptor, config = {}) {
  const report = createReport(RESOLVER_KIND.AUTO)
  if (config.scope !== undefined && config.scope !== INDEX_SCOPE.PER_MESH && config.scope !== INDEX_SCOPE.GLOBAL) {
    report.fatal.push(`scope 只能是 perMesh / global，实际 ${String(config.scope)}`)
    return finalizeReport(report)
  }
  if (config.maxIndex !== undefined && (!Number.isInteger(config.maxIndex) || config.maxIndex < 0)) {
    report.fatal.push(`maxIndex 必须是非负整数，实际 ${String(config.maxIndex)}`)
    return finalizeReport(report)
  }
  const required = config.requiredKeys || []
  const optional = config.optionalKeys || []
  const expected = new Set([...required, ...optional])
  const maxIndex = config.maxIndex ?? DEFAULT_INDEX_CONFIG.maxIndex

  for (const mesh of descriptor.meshes) {
    report.stats.meshes += 1
    const local = new Map()
    mesh.order.forEach((key, index) => {
      // 越界与重复都算资产缺陷：不进通道表，但计入 fatal，避免上层写到错误地址
      if (index >= mesh.channelCount) {
        pushUnique(report.mismatches, `${mesh.name}.${key} 下标越界：${index} >= ${mesh.channelCount}`)
        return
      }
      if (local.has(key)) {
        pushUnique(report.duplicates, `${mesh.name}.${key}`)
        return
      }
      local.set(key, index)
      if (index > maxIndex) {
        pushUnique(report.mismatches, `${mesh.name}.${key} 超出 maxIndex ${maxIndex}`)
        return
      }
      pushUnique(report.channels, { key, mesh: mesh.name, index })
    })
  }

  const found = new Set(report.channels.map((channel) => channel.key))
  for (const key of required) {
    if (!found.has(key)) pushUnique(report.missing, `缺少必需通道：${key}`)
  }
  for (const key of optional) {
    if (!found.has(key)) pushUnique(report.warnings, `可选通道未导出：${key}`)
  }
  for (const { key } of report.channels) {
    if (!expected.has(key)) pushUnique(report.warnings, `契约外通道：${key}`)
  }
  if (config.scope === INDEX_SCOPE.GLOBAL) {
    const positions = new Map()
    for (const { key, mesh, index } of report.channels) {
      if (!positions.has(key)) positions.set(key, [])
      positions.get(key).push(`${mesh}=${index}`)
    }
    for (const [key, hits] of positions) {
      if (new Set(hits.map((hit) => hit.split('=')[1])).size > 1) {
        pushUnique(report.mismatches, `${key} 跨网格下标不一致：${hits.join(', ')}`)
      }
    }
  }

  finalizeFatal(report)
  report.stats.channels = report.channels.length
  return finalizeReport(report)
}

/**
 * 依据资产实际排布反推契约 `order`（保持资产原顺序，过滤掉契约外键）。
 * 用途：给新模型生成 release.config.json 的 channelIndex.order 初版。
 *
 * @returns {{ order: string[], missing: string[] }} missing 为资产里确实没有的契约键
 */
function suggestIndexOrder(descriptor, requiredKeys = [], optionalKeys = []) {
  const expected = [...new Set([...requiredKeys, ...optionalKeys])]
  const expectedSet = new Set(expected)
  const base = descriptor.meshes.find((mesh) => mesh.order.length > 0)
  const order = base ? base.order.filter((key) => expectedSet.has(key)) : []
  const present = new Set(order)
  return { order, missing: expected.filter((key) => !present.has(key)) }
}

/* ----------------------------- 环境变量配置 ----------------------------- */

/** 环境变量前缀：统一命名空间，避免与其他模块冲突 */
const ENV_PREFIX = 'GUARDIAN_CHANNEL_INDEX_'

/**
 * 从环境变量读取通道索引配置（浏览器传 `import.meta.env`，Node 传 `process.env`）。
 *
 * 支持变量：
 * - `GUARDIAN_CHANNEL_INDEX_RESOLVER` = name | auto | index
 * - `GUARDIAN_CHANNEL_INDEX_ORDER`    逗号分隔的下标契约顺序
 * - `GUARDIAN_CHANNEL_INDEX_MAP`      形如 `Mouth_Open:0,Jaw_Open:1`（与 ORDER 二选一）
 * - `GUARDIAN_CHANNEL_INDEX_SCOPE`    perMesh | global
 * - `GUARDIAN_CHANNEL_INDEX_STRICT`   true | false
 * - `GUARDIAN_CHANNEL_INDEX_ALLOW_SPARSE` true | false
 * - `GUARDIAN_CHANNEL_INDEX_MAX_INDEX` 非负整数
 * - `GUARDIAN_CHANNEL_INDEX_REQUIRED` 逗号分隔的必需键
 * - `GUARDIAN_CHANNEL_INDEX_OPTIONAL` 逗号分隔的可选键
 *
 * 只回填出现过的变量，未设置的项沿用代码默认值，便于本地/CI 差异化覆盖。
 */
function loadIndexConfig(source = {}) {
  const text = (key) => {
    const value = source[`${ENV_PREFIX}${key}`]
    return typeof value === 'string' && value.trim() ? value.trim() : ''
  }
  const list = (key) =>
    text(key)
      .split(',')
      .map((item) => item.trim())
      .filter(Boolean)
  const bool = (key) => {
    const value = text(key)
    return /^(1|true|yes|on)$/i.test(value)
  }
  const int = (key, fallback) => {
    const value = text(key)
    if (!value) return fallback
    const parsed = Number(value)
    return Number.isInteger(parsed) && parsed >= 0 ? parsed : fallback
  }

  /** @type {Record<string, unknown>} */
  const config = {}
  const resolver = text('RESOLVER')
  if (resolver) config.resolver = resolver
  const scope = text('SCOPE')
  if (scope) config.scope = scope
  if (text('STRICT')) config.strict = bool('STRICT')
  if (text('ALLOW_SPARSE')) config.allowSparse = bool('ALLOW_SPARSE')
  if (text('MAX_INDEX')) config.maxIndex = int('MAX_INDEX', DEFAULT_INDEX_CONFIG.maxIndex)

  const order = list('ORDER')
  if (order.length) config.order = order
  const mapText = text('MAP')
  if (mapText) {
    /** @type {Record<string, number>} */
    const map = {}
    for (const part of mapText.split(',')) {
      const [key, rawIndex] = part.split(':').map((item) => item.trim())
      const index = Number(rawIndex)
      if (!key || !Number.isInteger(index) || index < 0) {
        throw new ChannelIndexError(
          'CHANNEL_CONFIG_INVALID',
          `GUARDIAN_CHANNEL_INDEX_MAP 格式应为 "键:下标,..."，实际项：${part}`,
          { resolver: RESOLVER_KIND.INDEX },
        )
      }
      map[key] = index
    }
    config.map = map
  }
  const required = list('REQUIRED')
  if (required.length) config.requiredKeys = required
  const optional = list('OPTIONAL')
  if (optional.length) config.optionalKeys = optional
  return config
}

/* ------------------------- 固定下标解析器 ------------------------- */

/**
 * 按下标建立通道索引：按配置声明「第 N 号通道是哪个键」，并逐网格核对实际排布。
 *
 * 配置项（config）：
 * - `map`: `Record<string, number>`，键 → 期望下标；与 `order` 二选一
 * - `order`: `string[]`，数组位置即下标（等价于 `map = {key: index}`），更贴近 targetNames 原文
 * - `scope`: `'perMesh'`（默认，各网格独立下标）| `'global'`（同名键跨网格下标必须一致）
 * - `strict`: `true`（默认，任何不一致直接抛错）| `false`（只记入报告，返回 ok=false）
 * - `allowSparse`: `true`（默认，允许下标空洞）| `false`（要求 0..n-1 连续）
 * - `maxIndex`: 下标上限，默认 255（超出即越界）
 * - `requiredKeys` / `optionalKeys`: 契约清单，缺失按必需/可选分别处理
 *
 * @param {object} descriptor
 * @param {object} config
 */
function resolveByIndex(descriptor, config = {}) {
  const report = createReport(RESOLVER_KIND.INDEX)
  if (config.scope !== undefined && config.scope !== INDEX_SCOPE.PER_MESH && config.scope !== INDEX_SCOPE.GLOBAL) {
    report.fatal.push(`scope 只能是 perMesh / global，实际 ${String(config.scope)}`)
    return finalizeReport(report)
  }
  if (config.maxIndex !== undefined && (!Number.isInteger(config.maxIndex) || config.maxIndex < 0)) {
    report.fatal.push(`maxIndex 必须是非负整数，实际 ${String(config.maxIndex)}`)
    return finalizeReport(report)
  }
  const scope = config.scope || DEFAULT_INDEX_CONFIG.scope
  const allowSparse = config.allowSparse ?? DEFAULT_INDEX_CONFIG.allowSparse
  const maxIndex = config.maxIndex ?? DEFAULT_INDEX_CONFIG.maxIndex
  const required = config.requiredKeys || []
  const optional = config.optionalKeys || []

  const map = normalizeIndexSource(config, report)
  if (!map) return finalizeReport(report)

  for (const mesh of descriptor.meshes) {
    report.stats.meshes += 1
    const indexOf = new Map(mesh.order.map((key, index) => [key, index]))
    const usedIndexes = new Set()

    for (const [key, expectedIndex] of Object.entries(map)) {
      const actualIndex = indexOf.get(key)
      if (actualIndex === undefined) {
        // 该网格没有这个键：perMesh 作用域下属正常稀疏，不告警；
        // 全局缺失由下方统一检查（避免 N 个网格刷 N 条同义告警）
        continue
      }
      if (actualIndex !== expectedIndex) {
        pushUnique(
          report.mismatches,
          `${mesh.name}.${key} 下标不符：期望 ${expectedIndex}，实际 ${actualIndex}`,
        )
        continue
      }
      if (actualIndex < 0 || actualIndex > maxIndex) {
        pushUnique(report.mismatches, `${mesh.name}.${key} 下标越界：${actualIndex}`)
        continue
      }
      if (usedIndexes.has(actualIndex)) {
        pushUnique(report.duplicates, `${mesh.name} 下标 ${actualIndex} 被多个键占用`)
        continue
      }
      usedIndexes.add(actualIndex)
      report.channels.push({ key, mesh: mesh.name, index: actualIndex })
    }

    if (!allowSparse) {
      const sorted = [...usedIndexes].sort((a, b) => a - b)
      sorted.forEach((index, position) => {
        if (index !== position) {
          pushUnique(report.mismatches, `${mesh.name} 下标不连续：${sorted.join(',')}`)
        }
      })
    }
  }

  for (const key of required) {
    const where = descriptor.meshes.filter((mesh) => mesh.order.includes(key))
    if (where.length === 0) {
      pushUnique(report.missing, `缺少必需通道：${key}`)
      continue
    }
    if (scope === INDEX_SCOPE.GLOBAL) {
      const indexes = new Set(where.map((mesh) => mesh.order.indexOf(key)))
      if (indexes.size > 1) {
        pushUnique(
          report.mismatches,
          `${key} 跨网格下标不一致：${where.map((mesh) => `${mesh.name}=${mesh.order.indexOf(key)}`).join(', ')}`,
        )
      }
    }
  }
  for (const key of optional) {
    if (!report.channels.some((channel) => channel.key === key)) {
      pushUnique(report.warnings, `可选通道未导出：${key}`)
    }
  }
  for (const key of Object.keys(map)) {
    const found = descriptor.meshes.some((mesh) => mesh.order.includes(key))
    if (!found) pushUnique(report.warnings, `配置声明但资产中不存在：${key}`)
  }
  if (Object.keys(map).length === 0) {
    report.fatal.push('固定下标解析器缺少 map/order 配置')
  }
  finalizeFatal(report)
  report.stats.channels = report.channels.length
  return finalizeReport(report)
}

/**
 * 归一化下标来源：`map` 与 `order` 只能给一个，都给了视为配置冲突。
 * @returns {Record<string, number>|null}
 */
function normalizeIndexSource(config, report) {
  const hasMap = isObject(config.map) && Object.keys(config.map).length > 0
  const hasOrder = Array.isArray(config.order) && config.order.length > 0
  if (hasMap && hasOrder) {
    report.fatal.push('map 与 order 互斥，只能配置其一')
    return null
  }
  if (!hasMap && !hasOrder) return {}
  if (hasOrder) {
    const map = {}
    config.order.forEach((key, index) => {
      if (typeof key !== 'string' || key.length === 0) {
        report.fatal.push(`order[${index}] 不是有效键名`)
        return
      }
      if (Object.prototype.hasOwnProperty.call(map, key)) {
        report.duplicates.push(`order 中键重复：${key}`)
      }
      map[key] = index
    })
    return map
  }
  const map = {}
  for (const [key, value] of Object.entries(config.map)) {
    if (!Number.isInteger(value) || value < 0) {
      report.fatal.push(`map.${key} 下标必须是非负整数，实际 ${String(value)}`)
      continue
    }
    map[key] = value
  }
  return map
}

/* ------------------------------------------------------------------ *
 * 3. 默认注册表
 * ------------------------------------------------------------------ */

const RESOLVER_NAMES = /** @type {const} */ ([RESOLVER_KIND.NAME, RESOLVER_KIND.AUTO, RESOLVER_KIND.INDEX])

const defaultRegistry = new ChannelIndexRegistry()
defaultRegistry.register(RESOLVER_KIND.NAME, resolveByName)
defaultRegistry.register(RESOLVER_KIND.AUTO, resolveAuto)
defaultRegistry.register(RESOLVER_KIND.INDEX, resolveByIndex)

/* ------------------------------------------------------------------ *
 * 4. 通道表与写入
 * ------------------------------------------------------------------ */

class ChannelIndex {
  /**
   * @param {object} report 解析报告
   * @param {object} [slots] 可选写入槽（three.js influences 数组），键为 `meshName`
   */
  constructor(report, slots = {}) {
    this.report = report
    this.kind = report.resolver
    this.slots = slots
    /** @type {Map<string, Array<{mesh: string, index: number}>>} */
    this.lookup = new Map()
    for (const channel of report.channels) {
      if (!this.lookup.has(channel.key)) this.lookup.set(channel.key, [])
      this.lookup.get(channel.key).push({ mesh: channel.mesh, index: channel.index })
    }
  }

  get keys() {
    return [...this.lookup.keys()]
  }

  /** 通道数量（含跨网格重复） */
  get size() {
    return this.report.channels.length
  }

  has(key) {
    return this.lookup.has(key)
  }

  /** 取某个键在指定网格的下标；未命中返回 -1（调用方据此降级，不抛错） */
  indexOf(key, meshName = '') {
    const hits = this.lookup.get(key)
    if (!hits || hits.length === 0) return -1
    if (meshName) {
      const hit = hits.find((item) => item.mesh === meshName)
      if (hit) return hit.index
    }
    return hits[0].index
  }

  /** 返回可直接写权重的槽位列表（已与 three.js influences 绑定） */
  slotsFor(key) {
    const hits = this.lookup.get(key) || []
    return hits.map((hit) => ({ ...hit, influences: this.slots[hit.mesh] })).filter((slot) => slot.influences)
  }

  /**
   * 写入权重（0~1，越界/NaN 归零），逐槽生效。
   * @returns {number} 实际写入的槽位数
   */
  set(key, value) {
    const weight = clamp01(value)
    const slots = this.slotsFor(key)
    for (const slot of slots) slot.influences[slot.index] = weight
    return slots.length
  }

  /**
   * 批量写入（用于表情/口型一次性下发）。
   * @param {Record<string, number>} values
   * @returns {{ written: string[], ignored: string[] }}
   */
  apply(values) {
    const written = []
    const ignored = []
    for (const [key, value] of Object.entries(values || {})) {
      if (!this.has(key)) {
        ignored.push(key)
        continue
      }
      this.set(key, value)
      written.push(key)
    }
    return { written, ignored }
  }
}

/**
 * 一步完成「解析 + 建表」的便捷入口。
 * @param {object} descriptor
 * @param {{ resolver?: string, slots?: Record<string, number[]>, throwOnFatal?: boolean } & object} [config]
 */
function createChannelIndex(descriptor, config = {}) {
  const { resolver = RESOLVER_KIND.NAME, slots, throwOnFatal, ...rest } = config
  const report = defaultRegistry.resolve(resolver, descriptor, rest, { throwOnFatal })
  return new ChannelIndex(report, slots)
}




module.exports = {
  RESOLVER_KIND,
  INDEX_SCOPE,
  DEFAULT_INDEX_CONFIG,
  ChannelIndexError,
  createAssetDescriptor,
  fromThreeObject,
  ChannelIndexRegistry,
  resolveByName,
  resolveAuto,
  suggestIndexOrder,
  ENV_PREFIX,
  loadIndexConfig,
  resolveByIndex,
  RESOLVER_NAMES,
  defaultRegistry,
  ChannelIndex,
  createChannelIndex,
  byName: resolveByName,
  byAuto: resolveAuto,
  byIndex: resolveByIndex
}

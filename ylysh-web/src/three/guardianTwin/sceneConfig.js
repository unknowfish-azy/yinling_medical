import { twinError, twinLog } from './twinLogger'

/**
 * 场景环境配置层。
 *
 * 来源：智维 Agent 的配置规范（`.env` / `application.yml` / Pydantic Settings 三载体、
 * env > .env > yml 的覆盖顺序、校验失败即降级）在 3D 场景侧的等价落地：
 *   1) 内置默认（本文件 DEFAULT_SCENE_CONFIG，由原 environmentController.js 硬编码值原样搬迁）
 *   2) 文件配置（public/digital-human/scene-config.json）
 *   3) 调用方显式注入（最高优先级）
 * 覆盖顺序：内置默认 < 文件配置 < 显式注入。
 *
 * 设计约束（对齐 DESIGN-SPEC-V2.md §0.4）：JS-only、不新增依赖、不重写渲染器；
 * 配置只描述「灯光 / 地面 / 背景 / 道具 / 相机」，不含任何医疗语义。
 */

/** 配置文件地址：与模型同目录，缺失时按内置默认降级 */
export const DEFAULT_SCENE_CONFIG_URL = '/digital-human/scene-config.json'

/** 配置读取超时：配置缺失很常见，没必要等满，超时即降级到内置默认 */
export const SCENE_CONFIG_TIMEOUT = 8000

export const SCENE_MODES = ['home', 'showcase']

const LIGHT_TYPES = ['hemisphere', 'ambient', 'directional', 'point']
const STAGE_KINDS = ['disc', 'plant', 'stool']

/**
 * 内置默认场景配置。
 *
 * 数值与原 environmentController.js 中的硬编码常量逐项一致（行为等价）：
 * - home：暖米白底 + 暖主光 + 窗光点光 + 地板/背墙/绿植/凳子
 * - showcase：暗底 + 冷轮廓光 + 地板/底座
 */
export const DEFAULT_SCENE_CONFIG = {
  version: 1,
  scenes: {
    home: {
      background: '#f3ece2',
      fog: null,
      lights: [
        { type: 'hemisphere', name: 'hemi', skyColor: '#fff4e6', groundColor: '#9fb3a8', intensity: 0.75 },
        { type: 'ambient', name: 'amb', color: '#ffffff', intensity: 0.18 },
        { type: 'directional', name: 'key', color: '#ffe8c8', intensity: 2.2, position: [2.4, 3.2, 2.6] },
        { type: 'point', name: 'window', color: '#fff0d8', intensity: 12, distance: 6, position: [-1.8, 1.6, -0.6] }
      ],
      stage: [
        { kind: 'disc', name: 'floor', radius: 3.2, segments: 48, color: '#e8ddd0', roughness: 0.95, metalness: 0, flat: true, position: [0, 0, 0] },
        { kind: 'disc', name: 'backdrop', radius: 2.6, segments: 40, color: '#f6efe6', roughness: 1, metalness: 0, side: 2, flat: false, position: [0, 1.1, -1.9] },
        {
          kind: 'plant',
          name: 'plant',
          position: [-1.15, 0, -0.9],
          pot: { radius: 0.12, color: '#b07a52', roughness: 0.9, y: 0.001 },
          crown: { radius: 0.22, color: '#5f8f6a', roughness: 0.95, y: 0.42 }
        },
        { kind: 'stool', name: 'stool', radius: 0.2, segments: 24, color: '#c8a074', roughness: 0.85, position: [1.0, 0.34, -0.7] }
      ],
      camera: { distanceHeight: 2.1, distanceRadius: 4.2, minDistance: 0.7, maxDistance: 3.6, minPolar: 0.28, maxPolarExtra: 0.12, targetYOffset: 0.06 }
    },
    showcase: {
      background: '#1d232a',
      fog: null,
      lights: [
        { type: 'hemisphere', name: 'hemi', skyColor: '#dfe9ff', groundColor: '#2a2f36', intensity: 0.45 },
        { type: 'ambient', name: 'amb', color: '#ffffff', intensity: 0.1 },
        { type: 'directional', name: 'key', color: '#ffffff', intensity: 2.6, position: [1.8, 3.0, 2.4] },
        { type: 'directional', name: 'rim', color: '#9fd8ff', intensity: 1.6, position: [-1.6, 2.6, -2.2] }
      ],
      stage: [
        { kind: 'disc', name: 'floor', radius: 3.2, segments: 48, color: '#2b3138', roughness: 0.95, metalness: 0, flat: true, position: [0, 0, 0] },
        { kind: 'disc', name: 'pedestal', radius: 0.62, segments: 40, color: '#3a424b', roughness: 0.6, metalness: 0.2, flat: true, position: [0, 0.005, 0] }
      ],
      camera: { distanceHeight: 2.1, distanceRadius: 4.2, minDistance: 0.7, maxDistance: 3.6, minPolar: 0.28, maxPolarExtra: 0.12, targetYOffset: 0.06 }
    }
  }
}

/**
 * 结构校验。返回结构化错误列表（空数组表示通过），不抛错。
 * @param {unknown} cfg
 * @returns {{ ok: boolean, errors: Array<{ path: string, message: string }> }}
 */
export function validateSceneConfig(cfg) {
  const errors = []
  if (!isPlainObject(cfg)) {
    return { ok: false, errors: [{ path: '$', message: '配置必须是对象' }] }
  }
  if (cfg.version !== 1) {
    errors.push({ path: '$.version', message: `版本必须是 1，实际为 ${JSON.stringify(cfg.version)}` })
  }
  const scenes = cfg.scenes
  if (!isPlainObject(scenes)) {
    return { ok: false, errors: [...errors, { path: '$.scenes', message: '缺少 scenes 对象' }] }
  }
  const modes = Object.keys(scenes)
  if (!modes.length) {
    errors.push({ path: '$.scenes', message: 'scenes 至少需要一个场景' })
  }
  modes.forEach((mode) => {
    const path = `$.scenes.${mode}`
    const scene = scenes[mode]
    if (!isPlainObject(scene)) {
      errors.push({ path, message: '场景必须是对象' })
      return
    }
    if (!isColorLike(scene.background)) {
      errors.push({ path: `${path}.background`, message: '缺少合法的背景色' })
    }
    if (scene.fog != null && !isPlainObject(scene.fog)) {
      errors.push({ path: `${path}.fog`, message: 'fog 必须是对象或 null' })
    }
    if (!Array.isArray(scene.lights)) {
      errors.push({ path: `${path}.lights`, message: 'lights 必须是数组' })
    } else {
      scene.lights.forEach((light, index) => {
        const lp = `${path}.lights[${index}]`
        if (!isPlainObject(light)) {
          errors.push({ path: lp, message: '灯光必须是对象' })
          return
        }
        if (!LIGHT_TYPES.includes(light.type)) {
          errors.push({ path: `${lp}.type`, message: `灯光类型非法：${JSON.stringify(light.type)}` })
          return
        }
        if (light.type === 'hemisphere') {
          if (!isColorLike(light.skyColor) || !isColorLike(light.groundColor)) {
            errors.push({ path: lp, message: 'hemisphere 需要 skyColor 与 groundColor' })
          }
        } else if (!isColorLike(light.color)) {
          errors.push({ path: `${lp}.color`, message: `${light.type} 需要 color` })
        }
        if (!isFiniteNumber(light.intensity)) {
          errors.push({ path: `${lp}.intensity`, message: 'intensity 必须是数字' })
        }
        if (light.position != null && !isVector3(light.position)) {
          errors.push({ path: `${lp}.position`, message: 'position 必须是长度 3 的数字数组' })
        }
        if (light.distance != null && !isFiniteNumber(light.distance)) {
          errors.push({ path: `${lp}.distance`, message: 'distance 必须是数字' })
        }
      })
    }
    if (!Array.isArray(scene.stage)) {
      errors.push({ path: `${path}.stage`, message: 'stage 必须是数组' })
    } else {
      scene.stage.forEach((item, index) => {
        const sp = `${path}.stage[${index}]`
        if (!isPlainObject(item)) {
          errors.push({ path: sp, message: '道具必须是对象' })
          return
        }
        if (!STAGE_KINDS.includes(item.kind)) {
          errors.push({ path: `${sp}.kind`, message: `道具类型非法：${JSON.stringify(item.kind)}` })
        }
        if (item.position != null && !isVector3(item.position)) {
          errors.push({ path: `${sp}.position`, message: 'position 必须是长度 3 的数字数组' })
        }
        if (item.radius != null && !isFiniteNumber(item.radius)) {
          errors.push({ path: `${sp}.radius`, message: 'radius 必须是数字' })
        }
      })
    }
  })
  return { ok: errors.length === 0, errors }
}

/**
 * 归一化：与内置默认深合并，补齐缺失场景与字段。
 * 数组按「整体替换」处理（灯光/道具列表不做逐项合并，避免误配出混合效果）。
 * @param {Record<string, any>} cfg 已通过校验的配置（允许为 null）
 * @returns {Record<string, any>} 新的配置对象
 */
export function normalizeSceneConfig(cfg) {
  const source = isPlainObject(cfg) ? cfg : {}
  const out = { version: 1, scenes: {} }
  SCENE_MODES.forEach((mode) => {
    const base = DEFAULT_SCENE_CONFIG.scenes[mode]
    const given = isPlainObject(source.scenes) ? source.scenes[mode] : null
    out.scenes[mode] = mergeScene(base, isPlainObject(given) ? given : {})
  })
  // 兼容未在 SCENE_MODES 中声明但确实存在的自定义场景
  if (isPlainObject(source.scenes)) {
    Object.keys(source.scenes).forEach((mode) => {
      if (!out.scenes[mode]) {
        out.scenes[mode] = mergeScene(DEFAULT_SCENE_CONFIG.scenes.showcase, source.scenes[mode])
      }
    })
  }
  return out
}

/** 单场景合并：标量覆盖、数组整体替换、缺省字段取默认 */
function mergeScene(base, given) {
  const out = {}
  Object.keys(base).forEach((key) => {
    const value = given[key]
    if (value === undefined) {
      out[key] = clone(base[key])
    } else if (Array.isArray(base[key])) {
      out[key] = Array.isArray(value) ? value.map((item) => (isPlainObject(item) ? { ...item } : item)) : clone(base[key])
    } else if (isPlainObject(base[key])) {
      out[key] = isPlainObject(value) ? { ...base[key], ...value } : clone(base[key])
    } else {
      out[key] = value
    }
  })
  // 透传基础配置里没有的扩展字段（前向兼容）
  Object.keys(given).forEach((key) => {
    if (!(key in out)) out[key] = clone(given[key])
  })
  return out
}

/**
 * 读取并校验场景配置。任何一步失败都返回 null（调用方降级到内置默认），不抛错。
 * @param {string} [url]
 * @param {{ timeout?: number, fetchImpl?: Function, signal?: AbortSignal }} [options]
 * @returns {Promise<Record<string, any> | null>}
 */
export async function loadSceneConfig(url = DEFAULT_SCENE_CONFIG_URL, options = {}) {
  const timeout = normalizeTimeout(options.timeout, SCENE_CONFIG_TIMEOUT)
  const fetchImpl = options.fetchImpl || fetch
  const controller = new AbortController()
  const onOuterAbort = () => controller.abort()
  options.signal?.addEventListener?.('abort', onOuterAbort, { once: true })
  const timer = setTimeout(() => controller.abort(), timeout)

  try {
    const res = await fetchImpl(url, { signal: controller.signal, headers: { Accept: 'application/json' } })
    if (!res.ok) {
      twinError('scene-config', `配置请求失败 HTTP ${res.status}，降级到内置默认`, { url })
      return null
    }
    const raw = await res.json()
    const check = validateSceneConfig(raw)
    if (!check.ok) {
      twinError('scene-config', '配置校验未通过，降级到内置默认', { url, errors: check.errors })
      return null
    }
    const config = normalizeSceneConfig(raw)
    twinLog('scene-config', '配置加载完成', { url, version: config.version, modes: Object.keys(config.scenes) })
    return config
  } catch (error) {
    if (controller.signal.aborted && options.signal?.aborted) throw error
    twinError('scene-config', `配置读取失败，降级到内置默认：${error?.message || error}`, { url })
    return null
  } finally {
    clearTimeout(timer)
    options.signal?.removeEventListener?.('abort', onOuterAbort)
  }
}

function isPlainObject(value) {
  return !!value && typeof value === 'object' && !Array.isArray(value)
}

function isFiniteNumber(value) {
  return typeof value === 'number' && Number.isFinite(value)
}

/** three 接受 #rrggbb / 0xrrggbb / 十进制颜色值，这里只做宽松判定 */
function isColorLike(value) {
  if (typeof value === 'number' && Number.isFinite(value)) return true
  if (typeof value !== 'string') return false
  const text = value.trim()
  return /^#[0-9a-f]{3,8}$/i.test(text) || /^0x[0-9a-f]+$/i.test(text)
}

function isVector3(value) {
  return Array.isArray(value) && value.length === 3 && value.every(isFiniteNumber)
}

function normalizeTimeout(value, fallback) {
  const numeric = Number(value)
  return Number.isFinite(numeric) && numeric > 0 ? numeric : fallback
}

function clone(value) {
  if (Array.isArray(value)) return value.map(clone)
  if (isPlainObject(value)) {
    const out = {}
    Object.keys(value).forEach((key) => {
      out[key] = clone(value[key])
    })
    return out
  }
  return value
}

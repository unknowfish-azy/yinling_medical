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
/**
 * 舞台道具类型：
 * - 基础：disc 圆板 / plant 绿植 / stool 圆凳
 * - 工作台扩展：grid 科技网格 / ring 全息环 / panel 悬浮屏 / desk 桌台 /
 *   shelf 书架 / sofa 沙发 / window 窗
 */
const STAGE_KINDS = [
  'disc',
  'plant',
  'stool',
  'grid',
  'ring',
  'panel',
  'desk',
  'shelf',
  'sofa',
  'window'
]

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
        { type: 'directional', name: 'key', color: '#ffe8c8', intensity: 2.2, position: [2.4, 3.2, 2.6], castShadow: true },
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
      camera: { distanceHeight: 1.75, distanceRadius: 3.0, minDistance: 0.7, maxDistance: 3.6, minPolar: 0.28, maxPolarExtra: 0.12, targetYOffset: 0.1 },
      lighting: {
        exposure: 1.02,
        environment: { enabled: true, intensity: 0.45, anisotropy: 4 },
        shadow: {
          enabled: true,
          mapSize: 2048,
          bias: -0.0006,
          normalBias: 0.02,
          radius: 3,
          blurSamples: 12,
          camera: { left: -2.8, right: 2.8, top: 4, bottom: -1, near: 0.5, far: 12 }
        },
        fills: [
          { type: 'directional', name: 'fill-left', color: '#ffe9d2', intensity: 0.5, position: [-2.6, 1.9, 1.4] },
          { type: 'directional', name: 'fill-top', color: '#fff6e8', intensity: 0.35, position: [0, 3.2, -1.2] }
        ]
      }
    },
    showcase: {
      background: '#1d232a',
      fog: null,
      lights: [
        { type: 'hemisphere', name: 'hemi', skyColor: '#dfe9ff', groundColor: '#2a2f36', intensity: 0.45 },
        { type: 'ambient', name: 'amb', color: '#ffffff', intensity: 0.1 },
        { type: 'directional', name: 'key', color: '#ffffff', intensity: 2.6, position: [1.8, 3.0, 2.4], castShadow: true },
        { type: 'directional', name: 'rim', color: '#9fd8ff', intensity: 1.6, position: [-1.6, 2.6, -2.2] }
      ],
      stage: [
        { kind: 'disc', name: 'floor', radius: 3.2, segments: 48, color: '#2b3138', roughness: 0.95, metalness: 0, flat: true, position: [0, 0, 0] },
        { kind: 'disc', name: 'pedestal', radius: 0.62, segments: 40, color: '#3a424b', roughness: 0.6, metalness: 0.2, flat: true, position: [0, 0.005, 0] }
      ],
      camera: { distanceHeight: 1.75, distanceRadius: 3.0, minDistance: 0.7, maxDistance: 3.6, minPolar: 0.28, maxPolarExtra: 0.12, targetYOffset: 0.1 },
      lighting: {
        exposure: 1.08,
        environment: { enabled: true, intensity: 0.65, anisotropy: 8 },
        shadow: {
          enabled: true,
          mapSize: 2048,
          bias: -0.0005,
          normalBias: 0.015,
          radius: 4,
          blurSamples: 16,
          camera: { left: -2.8, right: 2.8, top: 4, bottom: -1, near: 0.5, far: 12 }
        },
        fills: [
          { type: 'directional', name: 'fill-front', color: '#bfe6ff', intensity: 0.55, position: [0.4, 1.5, 2.8] },
          { type: 'directional', name: 'fill-side', color: '#8fc4ff', intensity: 0.4, position: [-2.8, 1.2, 0.6] }
        ]
      }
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
    if (scene.lighting != null) validateLighting(scene.lighting, `${path}.lighting`, errors)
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
    if (key === 'lighting') {
      // 光照块逐层合并：只写 shadow 的场景不应把 environment / fills 一起冲掉
      out[key] = mergeLighting(base[key], value)
    } else if (value === undefined) {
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

/** lighting 三层结构（environment / shadow / fills）的逐层合并 */
function mergeLighting(base, given) {
  if (!isPlainObject(base)) return clone(given)
  if (!isPlainObject(given)) return clone(base)
  const out = { ...clone(base), ...clone(given) }
  out.environment = isPlainObject(given.environment)
    ? { ...base.environment, ...given.environment }
    : clone(base.environment)
  out.shadow = isPlainObject(given.shadow)
    ? {
        ...base.shadow,
        ...given.shadow,
        camera: isPlainObject(given.shadow.camera)
          ? { ...base.shadow?.camera, ...given.shadow.camera }
          : clone(base.shadow?.camera)
      }
    : clone(base.shadow)
  out.fills = Array.isArray(given.fills)
    ? given.fills.map((item) => (isPlainObject(item) ? { ...item } : item))
    : clone(base.fills)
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
    // no-store：场景配置不带指纹，避免浏览器用旧缓存覆盖新配置（部署后配置改动需立即生效）
    const res = await fetchImpl(url, {
      signal: controller.signal,
      headers: { Accept: 'application/json' },
      cache: 'no-store'
    })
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

/**
 * 光照 / 阴影 / PBR 扩展块校验（lighting）。
 * 全部字段可选：缺省由内置默认补齐，这里只拦住「写了但类型不对」的配置。
 * @param {unknown} lighting
 * @param {string} path
 * @param {Array<{path: string, message: string}>} errors
 */
export function validateLighting(lighting, path = '$.lighting', errors = []) {
  if (!isPlainObject(lighting)) {
    errors.push({ path, message: 'lighting 必须是对象' })
    return errors
  }
  if (lighting.exposure != null && !isFiniteNumber(lighting.exposure)) {
    errors.push({ path: `${path}.exposure`, message: 'exposure 必须是数字' })
  }
  if (lighting.environment != null) {
    const env = lighting.environment
    if (!isPlainObject(env)) {
      errors.push({ path: `${path}.environment`, message: 'environment 必须是对象' })
    } else {
      if (env.intensity != null && !isFiniteNumber(env.intensity)) {
        errors.push({ path: `${path}.environment.intensity`, message: 'intensity 必须是数字' })
      }
      if (env.anisotropy != null && !isFiniteNumber(env.anisotropy)) {
        errors.push({ path: `${path}.environment.anisotropy`, message: 'anisotropy 必须是数字' })
      }
    }
  }
  if (lighting.shadow != null) {
    const shadow = lighting.shadow
    if (!isPlainObject(shadow)) {
      errors.push({ path: `${path}.shadow`, message: 'shadow 必须是对象' })
    } else {
      ;['mapSize', 'bias', 'normalBias', 'radius', 'blurSamples'].forEach((key) => {
        if (shadow[key] != null && !isFiniteNumber(shadow[key])) {
          errors.push({ path: `${path}.shadow.${key}`, message: `${key} 必须是数字` })
        }
      })
      if (shadow.camera != null) {
        if (!isPlainObject(shadow.camera)) {
          errors.push({ path: `${path}.shadow.camera`, message: 'shadow.camera 必须是对象' })
        } else {
          ;['left', 'right', 'top', 'bottom', 'near', 'far'].forEach((key) => {
            if (shadow.camera[key] != null && !isFiniteNumber(shadow.camera[key])) {
              errors.push({ path: `${path}.shadow.camera.${key}`, message: `${key} 必须是数字` })
            }
          })
        }
      }
    }
  }
  if (lighting.fills != null) {
    if (!Array.isArray(lighting.fills)) {
      errors.push({ path: `${path}.fills`, message: 'fills 必须是数组' })
    } else {
      lighting.fills.forEach((light, index) => {
        const lp = `${path}.fills[${index}]`
        if (!isPlainObject(light)) {
          errors.push({ path: lp, message: '补光必须是对象' })
          return
        }
        if (!LIGHT_TYPES.includes(light.type)) {
          errors.push({ path: `${lp}.type`, message: `补光类型非法：${JSON.stringify(light.type)}` })
        }
        if (!isFiniteNumber(light.intensity)) {
          errors.push({ path: `${lp}.intensity`, message: 'intensity 必须是数字' })
        }
        if (light.position != null && !isVector3(light.position)) {
          errors.push({ path: `${lp}.position`, message: 'position 必须是长度 3 的数字数组' })
        }
      })
    }
  }
  return errors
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

import { twinLog } from '../twinLogger'

/**
 * 设备档位与性能预算。
 *
 * 设计约束：不新增依赖、不读 GPU 信息（浏览器不暴露），只用 Web 标准能力做粗判定：
 * - `navigator.hardwareConcurrency`：逻辑核数；
 * - `navigator.deviceMemory`：内存 GB（仅 Chromium 系）；
 * - `matchMedia('(pointer: coarse)')`：触屏设备；
 * - `matchMedia('(prefers-reduced-motion: reduce)')`：无障碍偏好，命中即强制最低档。
 *
 * 判定只影响「效果开多少」，不影响模型是否可见：档位再低，人物与场景仍然渲染。
 */

export const DEVICE_TIERS = ['low', 'medium', 'high']

/** 各档位预算：效果层按此裁剪，环境层可复用同名字段调整阴影与像素比 */
export const QUALITY_BUDGETS = {
  low: {
    pixelRatio: 1,
    shadowMapSize: 1024,
    fog: false,
    maxParticles: 0,
    maxEffects: 2,
    maxDrawCalls: 40,
    targetFps: 30
  },
  medium: {
    pixelRatio: 1.5,
    shadowMapSize: 2048,
    fog: true,
    maxParticles: 200,
    maxEffects: 5,
    maxDrawCalls: 90,
    targetFps: 45
  },
  high: {
    pixelRatio: 2,
    shadowMapSize: 2048,
    fog: true,
    maxParticles: 800,
    maxEffects: 12,
    maxDrawCalls: 180,
    targetFps: 55
  }
}

/** 档位序号：用于「最低生效档位」比较，未知档位按 low 处理 */
export function tierRank(tier) {
  const index = DEVICE_TIERS.indexOf(tier)
  return index < 0 ? 0 : index
}

/**
 * 自动判定设备档位。
 * @param {{ hardwareConcurrency?: number, deviceMemory?: number, coarsePointer?: boolean, reduceMotion?: boolean }} [env]
 * @returns {'low'|'medium'|'high'}
 */
export function detectDeviceTier(env = {}) {
  // 无障碍优先：用户要求减少动态效果时，不因硬件好就开满
  if (env.reduceMotion) return 'low'

  const cores = Number(env.hardwareConcurrency) || 0
  const memory = Number(env.deviceMemory) || 0
  const mobile = Boolean(env.coarsePointer)

  // 触屏设备封顶 medium：手机/平板散热与续航比峰值性能更重要
  if (mobile) {
    return cores >= 6 && memory >= 4 ? 'medium' : 'low'
  }
  if (cores >= 8 && memory >= 8) return 'high'
  if (cores >= 4 && memory >= 4) return 'medium'
  if (cores === 0 && memory === 0) return 'medium'
  return 'low'
}

/**
 * 解析最终档位：显式指定优先，`auto` 走设备判定。
 * @param {'auto'|'low'|'medium'|'high'} [requested]
 * @param {object} [env]
 */
export function resolveTier(requested = 'auto', env = {}) {
  if (DEVICE_TIERS.includes(requested)) return requested
  const detected = detectDeviceTier(env)
  twinLog('effects', `设备档位自动判定为 ${detected}`, {
    hardwareConcurrency: env.hardwareConcurrency,
    deviceMemory: env.deviceMemory,
    coarsePointer: Boolean(env.coarsePointer),
    reduceMotion: Boolean(env.reduceMotion)
  })
  return detected
}

/** 取档位预算（未知档位回退 low，保证不会因为写错档位而放开预算） */
export function budgetOf(tier) {
  return QUALITY_BUDGETS[tier] || QUALITY_BUDGETS.low
}

/**
 * 从浏览器环境收集判定依据。
 * 在非浏览器环境（单测 / SSR）返回空对象，由 detectDeviceTier 的兜底逻辑处理。
 */
export function collectEnv() {
  if (typeof window === 'undefined' || typeof navigator === 'undefined') return {}
  const media = (query) => {
    try {
      return typeof window.matchMedia === 'function' && window.matchMedia(query).matches
    } catch {
      return false
    }
  }
  return {
    hardwareConcurrency: navigator.hardwareConcurrency,
    deviceMemory: navigator.deviceMemory,
    coarsePointer: media('(pointer: coarse)'),
    reduceMotion: media('(prefers-reduced-motion: reduce)')
  }
}
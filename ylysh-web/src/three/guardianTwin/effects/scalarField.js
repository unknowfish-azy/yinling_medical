import { twinError } from '../twinLogger'

/**
 * 标量场色阶映射（数据可视化域的第一个效果）。
 *
 * 用途：把仿真 / 传感器数值映射成颜色，写到场景材质的 `color` 上，
 * 例如室内温度高变红、结构应力大加深。
 *
 * 纯计算部分（`rampColor` / `normalizeValue`）不依赖 three，可直接单测；
 * 写入部分（`apply`）只调用材质现有的 `color.set()`，不创建新材质类型。
 */

/** 内置色带：低值 → 高值。可按业务新增，命名在双端（Web / 团结）保持一致 */
export const COLOR_RAMPS = {
  // 温度：深蓝 → 青 → 绿 → 黄 → 橙 → 深红
  thermal: ['#1b3b8b', '#2f8fd6', '#41c2a1', '#f2d14a', '#e8702a', '#b81f2b'],
  // 应力：浅灰 → 黄 → 橙 → 红 → 深褐
  stress: ['#f7f4ef', '#f3c969', '#e07b39', '#a02c2c', '#4a1010'],
  // 通行 / 人流：深绿 → 亮绿 → 黄 → 橙 → 红
  traffic: ['#123f2b', '#2f9e5b', '#c9d94a', '#e8a33d', '#b3382c']
}

export const DEFAULT_RAMP = 'thermal'

/** 夹到 [0, 1]；非数字返回 0，避免 NaN 扩散到颜色计算 */
export function clamp01(value) {
  const numeric = typeof value === 'number' ? value : Number(value)
  if (!Number.isFinite(numeric)) return 0
  if (numeric <= 0) return 0
  if (numeric >= 1) return 1
  return numeric
}

/**
 * 解析颜色：支持 `#rgb` / `#rrggbb`，非法返回 null。
 * @param {string} hex
 * @returns {{ r: number, g: number, b: number }|null}
 */
export function hexToRgb(hex) {
  if (typeof hex !== 'string') return null
  const text = hex.trim().replace(/^#/, '')
  if (text.length === 3) {
    const r = parseInt(text[0] + text[0], 16)
    const g = parseInt(text[1] + text[1], 16)
    const b = parseInt(text[2] + text[2], 16)
    return Number.isFinite(r) && Number.isFinite(g) && Number.isFinite(b) ? { r, g, b } : null
  }
  if (text.length === 6) {
    const numeric = parseInt(text, 16)
    if (!Number.isFinite(numeric)) return null
    return { r: (numeric >> 16) & 255, g: (numeric >> 8) & 255, b: numeric & 255 }
  }
  return null
}

/** 组装 `#rrggbb`，各通道自动取整并夹到 [0, 255] */
export function rgbToHex(rgb) {
  const channel = (value) => {
    const numeric = Math.round(Number(value) || 0)
    return Math.max(0, Math.min(255, numeric)).toString(16).padStart(2, '0')
  }
  return `#${channel(rgb?.r)}${channel(rgb?.g)}${channel(rgb?.b)}`
}

/** 两色线性插值，t 已夹到 [0,1] */
export function interpolateHex(from, to, t) {
  const a = hexToRgb(from)
  const b = hexToRgb(to)
  if (!a || !b) return from
  const k = clamp01(t)
  return rgbToHex({
    r: a.r + (b.r - a.r) * k,
    g: a.g + (b.g - a.g) * k,
    b: a.b + (b.b - a.b) * k
  })
}

/**
 * 取色带上的颜色。
 * @param {string|string[]} ramp 色带名或颜色数组
 * @param {number} t 0~1
 * @returns {string} `#rrggbb`
 */
export function rampColor(ramp, t) {
  const colors = resolveRamp(ramp)
  const k = clamp01(t)
  if (colors.length === 1) return colors[0]
  const scaled = k * (colors.length - 1)
  const index = Math.min(colors.length - 2, Math.floor(scaled))
  return interpolateHex(colors[index], colors[index + 1], scaled - index)
}

/**
 * 数值归一化。
 * @param {number} value
 * @param {{ min?: number, max?: number }} [range]
 * @returns {number|null} 数值非法或区间无效时返回 null（调用方应保持原材质色）
 */
export function normalizeValue(value, range = {}) {
  const min = Number.isFinite(range.min) ? range.min : 0
  const max = Number.isFinite(range.max) ? range.max : 100
  const numeric = typeof value === 'number' ? value : Number(value)
  if (!Number.isFinite(numeric)) return null
  if (max <= min) return null
  return clamp01((numeric - min) / (max - min))
}

function resolveRamp(ramp) {
  if (Array.isArray(ramp) && ramp.length) return ramp.filter((color) => hexToRgb(color))
  const named = COLOR_RAMPS[ramp]
  if (!named) {
    twinError('effects', `未知色带 ${JSON.stringify(ramp)}，回退 ${DEFAULT_RAMP}`, {})
    return COLOR_RAMPS[DEFAULT_RAMP]
  }
  return named
}

/**
 * 色阶效果工厂。由 EffectRegistry 在挂载时调用。
 *
 * @param {{
 *   ramp?: string|string[],
 *   min?: number,
 *   max?: number,
 *   opacity?: number|null,
 *   key?: string,
 *   getValue?: (object: any) => number|null
 * }} [options]
 * @returns {{
 *   sample: (value: number) => string|null,
 *   legend: (stops?: number) => Array<{ t: number, color: string }>,
 *   setValue: (value: number) => string|null,
 *   setData: (payload: any) => void,
 *   apply: (root: any) => number,
 *   setTime: (t: number) => void,
 *   pick: (object: any) => any|null,
 *   update: (dt: number) => void,
 *   dispose: () => void,
 *   options: Record<string, any>
 * }}
 */
export function createScalarFieldEffect(options = {}) {
  const ramp = options.ramp || DEFAULT_RAMP
  const min = Number.isFinite(options.min) ? options.min : 0
  const max = Number.isFinite(options.max) ? options.max : 100
  const opacity = Number.isFinite(options.opacity) ? Math.max(0, Math.min(1, options.opacity)) : null
  const key = typeof options.key === 'string' && options.key ? options.key : 'value'
  const getValue = typeof options.getValue === 'function' ? options.getValue : null

  /** 当前值：null 表示未注入数据，此时不修改任何材质 */
  let current = null
  /** 由本效果接管（已克隆）的材质，避免改到共享材质 */
  const owned = []

  const instance = {
    type: 'scalar-field',
    stage: 'data',
    options: { ramp, min, max, opacity, key },

    /** 数值 → 颜色，非法值返回 null */
    sample(value) {
      const t = normalizeValue(value, { min, max })
      return t == null ? null : rampColor(ramp, t)
    },

    /** 图例：给 HTML 叠加层或调试面板用 */
    legend(stops = 6) {
      const count = Math.max(2, Math.round(stops))
      return Array.from({ length: count }, (_, index) => {
        const t = index / (count - 1)
        return { t, color: rampColor(ramp, t) }
      })
    },

    /** 设置当前值，返回写入的颜色（非法值返回 null 且保持原样） */
    setValue(value) {
      const color = instance.sample(value)
      if (color == null) return null
      current = value
      return color
    },

    /**
     * 数据通道：兼容三种载荷
     * - 数字：`setData(36.5)`
     * - `{ value: 36.5 }`
     * - `{ [key]: 36.5 }`，key 由 options.key 指定
     */
    setData(payload) {
      if (payload == null) return
      const value = typeof payload === 'number'
        ? payload
        : typeof payload === 'object'
          ? (payload.value ?? payload[key])
          : null
      if (value == null) return
      instance.setValue(value)
    },

    /**
     * 把颜色写入 root 下所有带 `color` 的网格材质。
     * - 默认整批用同一个当前值着色；
     * - 配置了 `getValue(mesh)` 时按网格取不同数值，支持多对象共用一条色带。
     * 材质首次被写入时克隆，避免污染与其他场景共享的材质实例。
     * @returns {number} 实际写入的网格数
     */
    apply(root) {
      let count = 0
      eachMesh(root, (mesh) => {
        const value = getValue ? getValue(mesh) : current
        if (value == null) return
        const color = instance.sample(value)
        if (color == null) return
        const materials = Array.isArray(mesh.material) ? mesh.material : [mesh.material]
        if (!materials.some((material) => material?.color && typeof material.color.set === 'function')) return
        const next = materials.map((material) => {
          if (!material?.color || typeof material.color.set !== 'function') return material
          if (!owned.includes(material)) {
            const cloned = typeof material.clone === 'function' ? material.clone() : material
            owned.push(cloned)
            return cloned
          }
          return material
        })
        next.forEach((material) => {
          if (!material?.color || typeof material.color.set !== 'function') return
          material.color.set(color)
          // 只有显式配置透明度时才改，避免无谓地打断不透明合批
          if (opacity != null) {
            material.transparent = true
            material.opacity = opacity
          }
        })
        if (Array.isArray(mesh.material)) mesh.material = next
        else if (next[0]) mesh.material = next[0]
        count += 1
      })
      return count
    },

    /** 时序回放：离线序列由外部换算成数值后调用 setTime(t) → setValue */
    setTime(t) {
      const t2 = Number.isFinite(t) ? t : null
      if (t2 != null) instance.setValue(t2)
    },

    /** 拾取：网格上带 `userData[key]` 时返回该点的数值与颜色 */
    pick(object) {
      const value = object?.userData?.[key]
      if (value == null) return null
      const color = instance.sample(value)
      if (color == null) return null
      return { type: 'scalar-field', key, value: Number(value), color }
    },

    /** 被动效果：数值由外部注入，更新循环不做额外计算 */
    update() {},

    /** 释放克隆材质；原材质不归本效果所有，不动 */
    dispose() {
      owned.forEach((material) => {
        if (typeof material.dispose === 'function') material.dispose()
      })
      owned.length = 0
      current = null
    }
  }

  return instance
}

/** 遍历 root 下的网格（兼容单网格、Group、Array） */
function eachMesh(root, visitor) {
  const list = Array.isArray(root) ? root : root ? [root] : []
  list.forEach((node) => {
    if (!node) return
    if (node.isMesh) {
      visitor(node)
      return
    }
    node.traverse?.((child) => {
      if (child.isMesh) visitor(child)
    })
  })
}
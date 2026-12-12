import * as THREE from 'three'
import { twinLog } from '../twinLogger'

/**
 * 粒子特效（P1 / motion 域）。
 *
 * 用 three 自带的 `Points` 实现循环上升粒子，表现气流、粉尘等轻量示意。
 * 粒子数量按档位设上限：low 0 / medium 200 / high 800，请求值超过上限时夹紧。
 *
 * 可选参数：
 * - `count`：粒子数，缺省取当前档位上限；
 * - `range`：`{ x:[min,max], y:[min,max], z:[min,max] }`，缺省 2m 立方；
 * - `size`：点尺寸，默认 0.03；
 * - `color`：颜色，默认 `#bfe8ff`。
 */

export const PARTICLE_TYPE = 'particle'
export const PARTICLE_TIER_COUNTS = { low: 0, medium: 200, high: 800 }
const DEFAULT_RANGE = { x: [-1, 1], y: [0, 2], z: [-1, 1] }

export function createParticleEffect(context = {}, options = {}) {
  return new ParticleEffect(context, options)
}

export class ParticleEffect {
  /**
   * @param {{ tier?: string, scene?: object, root?: object }} context
   * @param {Record<string, any>} options
   */
  constructor(context = {}, options = {}) {
    const tier = context.tier || context.quality?.tier || 'high'
    const cap = PARTICLE_TIER_COUNTS[tier] ?? PARTICLE_TIER_COUNTS.high
    const requested = Number(options.count)
    this.count = Math.min(cap, Number.isFinite(requested) && requested > 0 ? Math.floor(requested) : cap)
    this.range = normalizeRange(options.range)
    this.size = Number.isFinite(Number(options.size)) ? Number(options.size) : 0.03
    this.color = options.color || '#bfe8ff'
    this.speedScale = Number.isFinite(Number(options.speed)) ? Number(options.speed) : 1
    /** @type {THREE.Points|null} */
    this.points = null
    this.positions = null
    this.speeds = null

    if (this.count > 0) {
      this.geometry = new THREE.BufferGeometry()
      this.positions = new Float32Array(this.count * 3)
      this.speeds = new Float32Array(this.count)
      for (let i = 0; i < this.count; i += 1) this.resetParticle(i, true)
      this.geometry.setAttribute('position', new THREE.BufferAttribute(this.positions, 3))
      this.material = new THREE.PointsMaterial({
        size: this.size,
        color: this.color,
        map: createSpriteTexture(),
        transparent: true,
        depthWrite: false,
        blending: THREE.AdditiveBlending
      })
      this.points = new THREE.Points(this.geometry, this.material)
      this.points.frustumCulled = false
      const holder = context.root || context.scene
      holder?.add?.(this.points)
    }
    twinLog('effects', `particle 已生成 ${this.count} 个粒子（档位上限 ${cap}）`, {})
  }

  /** 重置单个粒子：y 取随机高度，x/z 在范围内随机 */
  resetParticle(i, randomHeight = false) {
    const [xMin, xMax] = this.range.x
    const [yMin, yMax] = this.range.y
    const [zMin, zMax] = this.range.z
    this.positions[i * 3] = xMin + Math.random() * (xMax - xMin)
    this.positions[i * 3 + 1] = randomHeight ? yMin + Math.random() * (yMax - yMin) : yMin
    this.positions[i * 3 + 2] = zMin + Math.random() * (zMax - zMin)
    this.speeds[i] = 0.2 + Math.random() * 0.6
  }

  update(dt) {
    if (!this.points) return
    const step = Number.isFinite(dt) && dt > 0 ? dt : 0
    const [, yMax] = this.range.y
    for (let i = 0; i < this.count; i += 1) {
      let y = this.positions[i * 3 + 1] + this.speeds[i] * this.speedScale * step
      if (y > yMax) {
        this.resetParticle(i)
      } else {
        this.positions[i * 3 + 1] = y
      }
    }
    this.geometry.attributes.position.needsUpdate = true
  }

  dispose() {
    const holder = this.points?.parent
    if (this.points && holder) holder.remove(this.points)
    this.geometry?.dispose()
    this.material?.map?.dispose()
    this.material?.dispose()
    this.points = null
  }
}

function normalizeRange(range) {
  const source = range && typeof range === 'object' ? range : {}
  const pick = (key) => {
    const value = source[key]
    return Array.isArray(value) && value.length === 2 && value.every(Number.isFinite)
      ? [value[0], value[1]]
      : DEFAULT_RANGE[key]
  }
  return { x: pick('x'), y: pick('y'), z: pick('z') }
}

/** 程序化生成圆形软点贴图；环境不支持 canvas 时返回 null，退化为方形点 */
function createSpriteTexture() {
  if (typeof document === 'undefined') return null
  try {
    const canvas = document.createElement('canvas')
    canvas.width = 32
    canvas.height = 32
    const ctx = canvas.getContext('2d')
    if (!ctx) return null
    const gradient = ctx.createRadialGradient(16, 16, 0, 16, 16, 16)
    gradient.addColorStop(0, 'rgba(255,255,255,1)')
    gradient.addColorStop(1, 'rgba(255,255,255,0)')
    ctx.fillStyle = gradient
    ctx.fillRect(0, 0, 32, 32)
    const texture = new THREE.CanvasTexture(canvas)
    return texture
  } catch {
    return null
  }
}

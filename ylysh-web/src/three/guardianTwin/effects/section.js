import * as THREE from 'three'
import { twinLog } from '../twinLogger'

/**
 * 剖切效果（P1 / render 域，单平面）。
 *
 * 在 Web 端先落地单平面裁剪：开启渲染器局部裁剪，把一个 `THREE.Plane`
 * 挂到全局裁剪面列表上，任意角度查看内部结构。
 *
 * 可选参数：
 * - `normal`：平面法线 `[x,y,z]`，默认 `[0,-1,0]`（保留下半部分）；
 * - `constant`：平面常数，默认 0（过原点）。
 *
 * 依赖：`context.renderer`（缺则初始化失败，由注册表降级为 failed）。
 */

export const SECTION_TYPE = 'section'
const DEFAULT_NORMAL = [0, -1, 0]
const DEFAULT_CONSTANT = 0

export function createSectionEffect(context = {}, options = {}) {
  return new SectionEffect(context, options)
}

export class SectionEffect {
  /**
   * @param {{ renderer?: object }} context
   * @param {Record<string, any>} options
   */
  constructor(context = {}, options = {}) {
    if (!context.renderer) throw new Error('section 效果需要 context.renderer')
    this.renderer = context.renderer
    const normal = normalizeNormal(options.normal)
    const constant = Number.isFinite(Number(options.constant)) ? Number(options.constant) : DEFAULT_CONSTANT
    this.plane = new THREE.Plane(new THREE.Vector3(normal[0], normal[1], normal[2]), constant)
    /** 保存渲染器原裁剪配置，释放时恢复 */
    this.previousPlanes = Array.isArray(this.renderer.clippingPlanes) ? this.renderer.clippingPlanes : null
    this.previousLocalClippingEnabled = this.renderer.localClippingEnabled
    this.renderer.localClippingEnabled = true
    this.renderer.clippingPlanes = [this.plane]
    twinLog('effects', 'section 已启用单平面剖切', { normal, constant })
  }

  /** 交互调整剖切面 */
  setPlane(normal, constant = this.plane.constant) {
    const next = normalizeNormal(normal)
    this.plane.normal.set(next[0], next[1], next[2])
    this.plane.constant = Number.isFinite(Number(constant)) ? Number(constant) : this.plane.constant
    return this.plane
  }

  getPlane() {
    return { normal: this.plane.normal.toArray(), constant: this.plane.constant }
  }

  dispose() {
    // 精确恢复渲染器原有配置（clippingPlanes 缺省为 null）
    this.renderer.clippingPlanes = this.previousPlanes ?? null
    this.renderer.localClippingEnabled = this.previousLocalClippingEnabled
  }
}

function normalizeNormal(normal) {
  if (Array.isArray(normal) && normal.length === 3 && normal.every(Number.isFinite)) {
    const vector = new THREE.Vector3(normal[0], normal[1], normal[2])
    if (vector.lengthSq() === 0) return DEFAULT_NORMAL.slice()
    vector.normalize()
    return vector.toArray()
  }
  return DEFAULT_NORMAL.slice()
}

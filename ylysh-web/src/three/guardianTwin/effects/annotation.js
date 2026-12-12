import * as THREE from 'three'
import { twinLog } from '../twinLogger'

/**
 * 标注效果（P1 / data 域）。
 *
 * 在三维场景上叠加 HTML 标注层：每条标注由世界坐标 + 文本构成，
 * 每帧把世界坐标投影到屏幕并更新标签位置，实现数据标签与三维对象的贴合。
 * 时间轴/回放均为毫秒口径，标注本身不感知单位，仅承载文本与位置。
 *
 * 可选参数：
 * - `annotations`（或 `items`）：`[{ id?, position: [x,y,z], text }]`；
 * - `className`：标签样式类名，默认 `annotation-label`；
 * - `pickRadius`：拾取半径（米），默认 0.15。
 *
 * 依赖：`context.camera`、`context.container`（缺一则初始化失败，由注册表降级为 failed）。
 */

export const ANNOTATION_TYPE = 'annotation'
const DEFAULTS = { className: 'annotation-label', pickRadius: 0.15 }

export function createAnnotationEffect(context = {}, options = {}) {
  return new AnnotationEffect(context, options)
}

export class AnnotationEffect {
  /**
   * @param {{ camera?: object, container?: HTMLElement }} context
   * @param {Record<string, any>} options
   */
  constructor(context = {}, options = {}) {
    if (!context.camera) throw new Error('annotation 效果需要 context.camera')
    if (!context.container) throw new Error('annotation 效果需要 context.container')
    this.camera = context.camera
    this.container = context.container
    this.className = options.className || DEFAULTS.className
    this.pickRadius = Number.isFinite(Number(options.pickRadius)) ? Number(options.pickRadius) : DEFAULTS.pickRadius
    /** @type {Array<{ id: string, position: number[], text: string, el: HTMLElement }>} */
    this.items = []
    this.overlay = document.createElement('div')
    this.overlay.style.cssText = 'position:absolute;inset:0;overflow:hidden;pointer-events:none;'
    this.container.appendChild(this.overlay)
    this.setAnnotations(options.annotations || options.items || [])
    twinLog('effects', `annotation 已挂载 ${this.items.length} 条标注`, {})
  }

  /** 全量设置标注 */
  setAnnotations(list) {
    if (!Array.isArray(list)) return this.items.length
    this.clear()
    list.forEach((item) => this.add(item))
    return this.items.length
  }

  /** 追加一条标注 */
  add(item) {
    if (!item || !Array.isArray(item.position) || item.position.length !== 3) return null
    const id = item.id != null ? String(item.id) : `annotation-${this.items.length}`
    const el = document.createElement('div')
    el.className = this.className
    el.textContent = item.text == null ? '' : String(item.text)
    el.style.cssText = 'position:absolute;transform:translate(-50%,-130%);padding:2px 6px;border-radius:4px;background:rgba(15,32,64,.82);color:#fff;font-size:12px;line-height:1.4;white-space:nowrap;pointer-events:none;'
    this.overlay.appendChild(el)
    const entry = { id, position: item.position.map(Number), text: el.textContent, el }
    this.items.push(entry)
    return entry
  }

  clear() {
    this.items.forEach((item) => item.el.remove())
    this.items = []
  }

  /** 数据通道入口：接受 `{ annotations: [...] }` 增量/全量更新 */
  setData(payload) {
    if (!payload || !Array.isArray(payload.annotations)) return false
    this.setAnnotations(payload.annotations)
    return true
  }

  update() {
    const width = this.container.clientWidth || 0
    const height = this.container.clientHeight || 0
    if (!width || !height) return
    const vector = new THREE.Vector3()
    this.items.forEach((item) => {
      vector.set(item.position[0], item.position[1], item.position[2]).project(this.camera)
      const behind = vector.z > 1
      const x = (vector.x * 0.5 + 0.5) * width
      const y = (-vector.y * 0.5 + 0.5) * height
      item.el.style.display = behind ? 'none' : ''
      item.el.style.left = `${x}px`
      item.el.style.top = `${y}px`
    })
  }

  /**
   * 拾取：命中判定为世界坐标邻近匹配，返回标注负载；未命中返回 null。
   * @param {any} _object
   * @param {THREE.Vector3|number[]} point
   */
  pick(_object, point) {
    if (!point) return null
    const [px, py, pz] = Array.isArray(point) ? point : [point.x, point.y, point.z]
    const hit = this.items.find((item) => {
      const dx = item.position[0] - px
      const dy = item.position[1] - py
      const dz = item.position[2] - pz
      return Math.hypot(dx, dy, dz) <= this.pickRadius
    })
    return hit ? { id: hit.id, text: hit.text, position: hit.position.slice() } : null
  }

  dispose() {
    this.clear()
    this.overlay.remove()
  }
}

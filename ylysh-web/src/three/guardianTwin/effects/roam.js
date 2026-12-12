import * as THREE from 'three'
import { twinLog } from '../twinLogger'

/**
 * 自由漫游（P1 / interaction 域）。
 *
 * 在展示场景内用键盘进行自由移动：WASD/方向键水平移动，Q/E 升降。
 * 优先复用既有 `OrbitCamera` 的 target 机制（只平移 target，角度仍由环绕镜头决定），
 * 未注入环绕镜头时退化为直接平移相机位置。移动结果经碰撞盒与可通行函数双重过滤。
 *
 * 可选参数：
 * - `speed`：移动速度（米/秒），默认 0.6；
 * - `bounds`：`THREE.Box3` 或 `{ min:[x,y,z], max:[x,y,z] }` 包围盒，缺省不限制；
 * - `isWalkable(point)`：可通行判定，返回 false 时丢弃该步位移。
 *
 * 依赖：`context.camera`（缺则初始化失败，由注册表降级为 failed）。
 */

export const ROAM_TYPE = 'roam'
const DEFAULT_SPEED = 0.6
const MOVE_KEYS = new Set([
  'KeyW', 'KeyA', 'KeyS', 'KeyD',
  'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight',
  'KeyQ', 'KeyE'
])

export function createRoamEffect(context = {}, options = {}) {
  return new RoamEffect(context, options)
}

export class RoamEffect {
  /**
   * @param {{ camera?: object, orbit?: object, dom?: HTMLElement|Window }} context
   * @param {Record<string, any>} options
   */
  constructor(context = {}, options = {}) {
    if (!context.camera) throw new Error('roam 效果需要 context.camera')
    this.camera = context.camera
    this.orbit = context.orbit || null
    this.dom = context.dom || (typeof window !== 'undefined' ? window : null)
    this.speed = Number.isFinite(Number(options.speed)) && Number(options.speed) > 0 ? Number(options.speed) : DEFAULT_SPEED
    this.bounds = normalizeBounds(options.bounds)
    this.isWalkable = typeof options.isWalkable === 'function' ? options.isWalkable : null
    this.keys = new Set()
    /** 初始位姿，reset 时恢复 */
    this.initial = {
      position: this.camera.position.clone(),
      target: this.orbit?.target?.clone() || this.camera.position.clone()
    }
    this.onKeyDown = this.onKeyDown.bind(this)
    this.onKeyUp = this.onKeyUp.bind(this)
    if (this.dom) {
      this.dom.addEventListener('keydown', this.onKeyDown)
      this.dom.addEventListener('keyup', this.onKeyUp)
    }
    twinLog('effects', 'roam 已启用键盘漫游', {})
  }

  onKeyDown(event) {
    if (event.defaultPrevented) return
    const tag = event.target?.tagName
    if (tag === 'INPUT' || tag === 'TEXTAREA' || event.target?.isContentEditable) return
    if (MOVE_KEYS.has(event.code)) {
      event.preventDefault()
      this.keys.add(event.code)
    }
  }

  onKeyUp(event) {
    this.keys.delete(event.code)
  }

  update(dt) {
    if (this.keys.size === 0) return
    const step = Number.isFinite(dt) && dt > 0 ? dt : 0
    if (step === 0) return
    const delta = this.buildDelta(step)
    if (delta.lengthSq() === 0) return
    const candidate = this.currentCenter().clone().add(delta)
    if (!this.passable(candidate)) return
    if (this.orbit?.target) {
      this.orbit.target.copy(candidate)
    } else {
      this.camera.position.copy(candidate)
    }
  }

  /** 当前参考中心：优先 orbit.target，其次相机位置 */
  currentCenter() {
    return (this.orbit?.target || this.camera.position).clone()
  }

  passable(point) {
    if (this.bounds && !this.bounds.containsPoint(point)) return false
    if (this.isWalkable && this.isWalkable(point) === false) return false
    return true
  }

  /** 由按键集合构造位移向量（水平方向按相机朝向，Q/E 走垂直分量） */
  buildDelta(step) {
    const vector = new THREE.Vector3()
    const forward = new THREE.Vector3()
    this.camera.getWorldDirection(forward)
    forward.y = 0
    if (forward.lengthSq() === 0) forward.set(0, 0, -1)
    forward.normalize()
    const right = new THREE.Vector3().crossVectors(forward, new THREE.Vector3(0, 1, 0)).normalize()
    if (this.keys.has('KeyW') || this.keys.has('ArrowUp')) vector.add(forward)
    if (this.keys.has('KeyS') || this.keys.has('ArrowDown')) vector.sub(forward)
    if (this.keys.has('KeyD') || this.keys.has('ArrowRight')) vector.add(right)
    if (this.keys.has('KeyA') || this.keys.has('ArrowLeft')) vector.sub(right)
    if (vector.lengthSq() > 0) vector.normalize().multiplyScalar(this.speed * step)
    if (this.keys.has('KeyE')) vector.y += this.speed * step
    if (this.keys.has('KeyQ')) vector.y -= this.speed * step
    return vector
  }

  /** 回到初始位姿并清空按键 */
  reset() {
    this.keys.clear()
    this.camera.position.copy(this.initial.position)
    if (this.orbit?.target) this.orbit.target.copy(this.initial.target)
  }

  dispose() {
    if (this.dom) {
      this.dom.removeEventListener('keydown', this.onKeyDown)
      this.dom.removeEventListener('keyup', this.onKeyUp)
    }
    this.keys.clear()
  }
}

function normalizeBounds(bounds) {
  if (!bounds) return null
  if (bounds.isBox3) return bounds
  if (Array.isArray(bounds.min) && Array.isArray(bounds.max)) {
    return new THREE.Box3(
      new THREE.Vector3(bounds.min[0], bounds.min[1], bounds.min[2]),
      new THREE.Vector3(bounds.max[0], bounds.max[1], bounds.max[2])
    )
  }
  return null
}

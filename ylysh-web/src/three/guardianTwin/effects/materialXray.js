import * as THREE from 'three'
import { twinLog } from '../twinLogger'

/**
 * 技术示意材质（P1 / material 域）。
 *
 * 把目标网格的材质替换为半透明 X 光示意材质，用于表达结构内部关系；
 * 原材质被缓存并在 `dispose()` 时逐一恢复，除目标网格材质槽外不触碰场景状态。
 *
 * 可选参数：
 * - `opacity`：不透明度，默认 0.35，超出 [0,1] 夹紧；
 * - `color`：示意色，默认 `#7fd4ff`；
 * - `targets`：Mesh 数组；缺省时遍历 `context.root` 下的全部 Mesh。
 */

export const MATERIAL_XRAY_TYPE = 'material-xray'
export const DEFAULT_MATERIAL_XRAY_OPTIONS = { opacity: 0.35, color: '#7fd4ff', targets: null }

export function createMaterialXrayEffect(context = {}, options = {}) {
  const effect = new MaterialXrayEffect(context, options)
  // 注册表契约：create 返回即可用实例，替换动作在创建时一次完成
  effect.mount()
  return effect
}

export class MaterialXrayEffect {
  /**
   * @param {{ root?: object }} context
   * @param {Record<string, any>} options
   */
  constructor(context = {}, options = {}) {
    this.opacity = clampOpacity(options.opacity ?? DEFAULT_MATERIAL_XRAY_OPTIONS.opacity)
    this.color = options.color || DEFAULT_MATERIAL_XRAY_OPTIONS.color
    this.targets = collectMeshes(options.targets, context.root)
    this.material = new THREE.MeshBasicMaterial({
      color: this.color,
      transparent: true,
      opacity: this.opacity,
      depthWrite: false
    })
    /** @type {Array<{ object: object, material: object }>} */
    this.swapped = []
  }

  /** 挂载：缓存原材质并替换为示意材质 */
  mount() {
    this.targets.forEach((object) => {
      if (!object || !('material' in object)) return
      this.swapped.push({ object, material: object.material })
      object.material = this.material
    })
    twinLog('effects', `material-xray 已替换 ${this.swapped.length} 个网格材质`, {})
    return this.swapped.length
  }

  update() {}

  /** 释放：恢复原材质并销毁共享示意材质 */
  dispose() {
    this.swapped.forEach(({ object, material }) => {
      object.material = material
    })
    this.swapped = []
    this.material.dispose()
  }
}

function clampOpacity(value) {
  const numeric = Number(value)
  if (!Number.isFinite(numeric)) return DEFAULT_MATERIAL_XRAY_OPTIONS.opacity
  return Math.min(1, Math.max(0, numeric))
}

function collectMeshes(targets, root) {
  if (Array.isArray(targets)) return targets.filter(Boolean)
  const meshes = []
  root?.traverse?.((object) => {
    if (object.isMesh) meshes.push(object)
  })
  return meshes
}

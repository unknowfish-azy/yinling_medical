/**
 * 3D 资源登记与释放。
 *
 * GLB 加载会带出 geometry / material / texture，重试或卸载页面时
 * 必须逐个 dispose，否则移动端很容易攒出一堆 WebGL 资源。
 * 这里只做登记 + 统一释放，不缓存模型（模型由调用方持有）。
 */
export class ResourceManager {
  constructor() {
    this.tracked = []
    this.disposed = false
    /** 已释放对象集合：防止与调用方的 disposeObject 重复释放同一资源 */
    this.released = new Set()
  }

  /** 登记任意带 dispose 的对象（几何体、材质、贴图、渲染目标…） */
  track(item) {
    if (item && typeof item.dispose === 'function') this.tracked.push(item)
    return item
  }

  /**
   * 登记整棵模型树（geometry / material / texture）。
   * 只 dispose 材质会漏掉贴图，整树登记才能保证重试后显存回落。
   */
  trackObject(root) {
    if (!root) return
    root.traverse?.((item) => {
      if (item.geometry) this.track(item.geometry)
      const material = item.material
      const list = Array.isArray(material) ? material : material ? [material] : []
      list.forEach((materialItem) => {
        this.track(materialItem)
        Object.values(materialItem || {}).forEach((value) => {
          if (value && value.isTexture) this.track(value)
        })
      })
    })
  }

  /** 已登记数量，给加载进度/内存观测用 */
  get size() {
    return this.tracked.length
  }

  dispose() {
    if (this.disposed) return
    this.disposed = true
    this.tracked.forEach((item) => {
      if (this.released.has(item)) return
      this.released.add(item)
      try {
        item.dispose()
      } catch {
        // 单个资源释放失败不应影响其余资源释放
      }
    })
    this.tracked = []
  }
}

/** 释放一个 three 对象树（含材质数组与贴图） */
export function disposeObject(root, released = new Set()) {
  if (!root) return
  root.traverse?.((item) => {
    if (item.geometry && !released.has(item.geometry)) {
      released.add(item.geometry)
      item.geometry.dispose?.()
    }
    const material = item.material
    const list = Array.isArray(material) ? material : material ? [material] : []
    list.forEach((m) => {
      Object.values(m || {}).forEach((value) => {
        if (value && value.isTexture && !released.has(value)) {
          released.add(value)
          value.dispose?.()
        }
      })
      if (!released.has(m)) {
        released.add(m)
        m.dispose?.()
      }
    })
  })
  return released
}

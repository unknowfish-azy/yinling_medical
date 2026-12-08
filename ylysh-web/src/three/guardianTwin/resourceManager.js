/**
 * 3D 资源登记与释放。
 *
 * GLB 加载会带出 geometry / material / texture，切场景或卸载页面时
 * 必须逐个 dispose，否则移动端很容易攒出一堆 WebGL 上下文。
 * 这里只做登记 + 统一释放，不缓存模型（模型由调用方持有）。
 */
export class ResourceManager {
  constructor() {
    this.tracked = []
    this.disposed = false
  }

  /** 登记任意带 dispose 的对象（几何体、材质、贴图、渲染目标…） */
  track(item) {
    if (item && typeof item.dispose === 'function') this.tracked.push(item)
    return item
  }

  /** 已释放数量，给加载进度/内存观测用 */
  get size() {
    return this.tracked.length
  }

  dispose() {
    if (this.disposed) return
    this.disposed = true
    this.tracked.forEach((item) => {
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
export function disposeObject(root) {
  if (!root) return
  root.traverse?.((item) => {
    item.geometry?.dispose?.()
    const material = item.material
    const list = Array.isArray(material) ? material : material ? [material] : []
    list.forEach((m) => {
      Object.values(m).forEach((value) => {
        if (value && value.isTexture) value.dispose?.()
      })
      m.dispose?.()
    })
  })
}

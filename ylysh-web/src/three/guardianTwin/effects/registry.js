import { twinError, twinLog } from '../twinLogger'
import { budgetOf, resolveTier, tierRank } from './quality'
import { normalizeEffectsConfig } from './config'

/**
 * 效果注册表：把「配置里的效果类型」装配成「有生命周期的实例」。
 *
 * 三条硬约束：
 * 1. **失败隔离**：任一效果初始化或更新抛错，只把该效果标记为 failed 并释放，
 *    场景其余部分继续渲染（与 EnvironmentController 环境贴图失败的容错口径一致）；
 * 2. **档位裁决**：`minTier` 高于当前档位时直接 skipped，不创建实例、不占预算；
 * 3. **幂等**：同一 type 重复 mount 会先卸载旧实例，避免切换场景时叠加对象。
 *
 * 效果实例的接口约定（全部可选）：
 * - `update(dt)`：每帧调用，dt 为秒；
 * - `setData(payload)`：数据通道注入；
 * - `pick(object, point)`：拾取命中时返回业务负载，未命中返回 null；
 * - `setTime(t)` / `getTime()`：时序交互效果用于读写控制器时刻（可选，默认不实现）；
 * - `dispose()`：释放几何、材质、贴图与事件监听。
 */

export const EFFECT_STATES = ['registered', 'active', 'skipped', 'failed']

export class EffectRegistry {
  /**
   * @param {{ tier?: 'auto'|'low'|'medium'|'high', env?: object, context?: object, maxEffects?: number }} [options]
   */
  constructor(options = {}) {
    this.env = options.env || {}
    this.tier = resolveTier(options.tier || 'auto', this.env)
    this.budget = budgetOf(this.tier)
    this.maxEffects = Number.isFinite(options.maxEffects) ? options.maxEffects : this.budget.maxEffects
    /** @type {Map<string, Record<string, any>>} 描述符登记表 */
    this.descriptors = new Map()
    /** @type {Map<string, Record<string, any>>} 运行状态表 */
    this.entries = new Map()
    /** 效果上下文：场景、相机、渲染器、根节点等，由调用方注入 */
    this.context = options.context || {}
  }

  /**
   * 登记效果描述符。
   * @param {{ type: string, stage?: string, minTier?: string, create: Function }} descriptor
   */
  register(descriptor) {
    if (!descriptor || typeof descriptor.type !== 'string' || !descriptor.type.trim()) {
      throw new Error('效果描述符缺少 type')
    }
    if (typeof descriptor.create !== 'function') {
      throw new Error(`效果 ${descriptor.type} 缺少 create(context, options)`)
    }
    const type = descriptor.type.trim()
    if (this.descriptors.has(type)) {
      twinLog('effects', `效果 ${type} 重复登记，后登记的实现生效`, {})
    }
    this.descriptors.set(type, {
      type,
      stage: descriptor.stage || 'data',
      minTier: descriptor.minTier || 'low',
      create: descriptor.create
    })
    if (!this.entries.has(type)) {
      this.entries.set(type, { type, state: 'registered', instance: null, error: null })
    }
    return this
  }

  /** 是否已登记某效果 */
  has(type) {
    return this.descriptors.has(type)
  }

  /** 切换档位：已挂载的效果按新档位重新裁决 */
  setTier(tier, env = this.env) {
    this.tier = resolveTier(tier, env)
    this.budget = budgetOf(this.tier)
    this.maxEffects = this.budget.maxEffects
    this.entries.forEach((entry, type) => {
      if (entry.state === 'active' && tierRank(this.descriptors.get(type)?.minTier) > tierRank(this.tier)) {
        this.unmount(type, '档位下调')
        entry.state = 'skipped'
      }
    })
    return this.tier
  }

  /** 合并上下文（场景加载完成后再注入 renderer / camera 是常见顺序） */
  setContext(patch = {}) {
    this.context = { ...this.context, ...patch }
    return this.context
  }

  /**
   * 挂载单个效果。
   * @param {string} type
   * @param {Record<string, any>} [options]
   * @returns {'active'|'skipped'|'failed'}
   */
  mount(type, options = {}) {
    const descriptor = this.descriptors.get(type)
    if (!descriptor) {
      twinError('effects', `未登记的效果类型：${type}`, {})
      return 'failed'
    }
    if (tierRank(descriptor.minTier) > tierRank(this.tier)) {
      this.entries.set(type, { type, state: 'skipped', instance: null, error: null })
      twinLog('effects', `效果 ${type} 需要 ${descriptor.minTier} 档，当前 ${this.tier}，已跳过`, {})
      return 'skipped'
    }
    const activeCount = [...this.entries.values()].filter((entry) => entry.state === 'active').length
    if (activeCount >= this.maxEffects && this.entries.get(type)?.state !== 'active') {
      this.entries.set(type, { type, state: 'skipped', instance: null, error: '超出档位效果数预算' })
      twinLog('effects', `效果 ${type} 超出预算（${this.maxEffects} 个），已跳过`, {})
      return 'skipped'
    }
    // 幂等：先卸载旧实例，再创建新实例
    this.unmount(type, '重新挂载')
    try {
      const instance = descriptor.create(this.context, options)
      this.entries.set(type, { type, state: 'active', instance, error: null })
      twinLog('effects', `效果 ${type} 已启用`, { tier: this.tier, stage: descriptor.stage })
      return 'active'
    } catch (error) {
      this.entries.set(type, { type, state: 'failed', instance: null, error: messageOf(error) })
      twinError('effects', `效果 ${type} 初始化失败，已降级：${messageOf(error)}`, {})
      return 'failed'
    }
  }

  /**
   * 按配置批量挂载。配置非法时只跳过效果层，不抛错。
   * @param {Record<string, any>|null} effectsConfig scenes[mode].effects
   * @returns {{ mounted: string[], skipped: string[], failed: string[] }}
   */
  mountAll(effectsConfig) {
    const config = normalizeEffectsConfig(effectsConfig)
    const result = { mounted: [], skipped: [], failed: [] }
    if (!config.enabled) return result
    if (config.tier !== 'auto') this.setTier(config.tier)
    config.items.forEach((item) => {
      if (!item.enabled) return
      const state = this.mount(item.type, item.options)
      if (state === 'active') result.mounted.push(item.type)
      else if (state === 'skipped') result.skipped.push(item.type)
      else result.failed.push(item.type)
    })
    return result
  }

  /** 卸载并释放某个效果；不存在时静默返回 */
  unmount(type, reason = '') {
    const entry = this.entries.get(type)
    if (!entry || !entry.instance) {
      if (entry) entry.instance = null
      return
    }
    try {
      entry.instance.dispose?.()
    } catch (error) {
      twinError('effects', `效果 ${type} 释放异常：${messageOf(error)}`, { reason })
    }
    entry.instance = null
    if (entry.state === 'active') entry.state = 'registered'
  }

  /** 每帧更新：仅遍历 active 实例，单实例异常即摘除 */
  update(dt) {
    this.entries.forEach((entry) => {
      if (entry.state !== 'active' || !entry.instance?.update) return
      try {
        entry.instance.update(dt)
      } catch (error) {
        entry.error = messageOf(error)
        entry.state = 'failed'
        this.unmount(entry.type, '更新异常')
        twinError('effects', `效果 ${entry.type} 更新异常，已摘除：${entry.error}`, {})
      }
    })
  }

  /**
   * 拾取：按挂载顺序询问各效果，返回第一个非空负载。
   * @returns {any|null}
   */
  pick(object, point) {
    for (const entry of this.entries.values()) {
      if (entry.state !== 'active' || !entry.instance?.pick) continue
      try {
        const payload = entry.instance.pick(object, point)
        if (payload != null) return payload
      } catch (error) {
        twinError('effects', `效果 ${entry.type} 拾取异常：${messageOf(error)}`, {})
      }
    }
    return null
  }

  /** 向所有 active 效果派发数据 */
  setData(payload) {
    this.entries.forEach((entry) => {
      if (entry.state !== 'active' || !entry.instance?.setData) return
      try {
        entry.instance.setData(payload)
      } catch (error) {
        twinError('effects', `效果 ${entry.type} 数据注入异常：${messageOf(error)}`, {})
      }
    })
  }

  /** 状态快照：只列已挂载过的效果，便于页面「效果诊断」面板直接展示 */
  status() {
    return [...this.entries.values()]
      .filter((entry) => entry.state !== 'registered')
      .map((entry) => ({
        type: entry.type,
        stage: this.descriptors.get(entry.type)?.stage || '',
        minTier: this.descriptors.get(entry.type)?.minTier || '',
        state: entry.state,
        error: entry.error
      }))
  }

  /** 逆序释放全部效果 */
  dispose() {
    const types = [...this.entries.keys()].reverse()
    types.forEach((type) => this.unmount(type, '注册表销毁'))
    this.entries.clear()
    this.descriptors.clear()
    this.context = {}
  }
}

function messageOf(error) {
  return error?.message || String(error)
}
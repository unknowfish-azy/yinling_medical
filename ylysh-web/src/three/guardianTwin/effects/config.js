import { DEVICE_TIERS } from './quality'

/**
 * `scenes[mode].effects` 配置节点的校验与归一化。
 *
 * 与 sceneConfig.js 的关系：
 * - sceneConfig 只负责「灯光 / 地面 / 背景 / 道具 / 相机」，不认识 effects；
 * - mergeScene 对基础配置里没有的键原样透传，因此 effects 可以作为扩展字段存在；
 * - 本文件独立校验，写错时只跳过效果层，不会让整个场景配置被判为非法。
 */

/** 效果所属域：与设计文档 §3 的六类一一对应 */
export const EFFECT_STAGES = ['geometry', 'material', 'environment', 'motion', 'data', 'render', 'interaction', 'ui', 'annotation']

/** 缺省效果配置：关闭时等价于改造前行为 */
export const DEFAULT_EFFECTS_CONFIG = {
  enabled: true,
  tier: 'auto',
  items: []
}

/**
 * 结构校验，不抛错。
 * @param {unknown} cfg
 * @returns {{ ok: boolean, errors: Array<{ path: string, message: string }> }}
 */
export function validateEffectsConfig(cfg) {
  const errors = []
  if (!isPlainObject(cfg)) {
    return { ok: false, errors: [{ path: '$', message: 'effects 必须是对象' }] }
  }
  if (cfg.enabled != null && typeof cfg.enabled !== 'boolean') {
    errors.push({ path: '$.enabled', message: 'enabled 必须是布尔值' })
  }
  if (cfg.tier != null && cfg.tier !== 'auto' && !DEVICE_TIERS.includes(cfg.tier)) {
    errors.push({ path: '$.tier', message: `tier 取值非法：${JSON.stringify(cfg.tier)}` })
  }
  if (cfg.items != null && !Array.isArray(cfg.items)) {
    errors.push({ path: '$.items', message: 'items 必须是数组' })
    return { ok: errors.length === 0, errors }
  }
  ;(cfg.items || []).forEach((item, index) => {
    const path = `$.items[${index}]`
    if (!isPlainObject(item)) {
      errors.push({ path, message: '效果必须是对象' })
      return
    }
    if (typeof item.type !== 'string' || !item.type.trim()) {
      errors.push({ path: `${path}.type`, message: 'type 必填且为非空字符串' })
    }
    if (item.stage != null && !EFFECT_STAGES.includes(item.stage)) {
      errors.push({ path: `${path}.stage`, message: `stage 取值非法：${JSON.stringify(item.stage)}` })
    }
    if (item.minTier != null && !DEVICE_TIERS.includes(item.minTier)) {
      errors.push({ path: `${path}.minTier`, message: `minTier 取值非法：${JSON.stringify(item.minTier)}` })
    }
    if (item.enabled != null && typeof item.enabled !== 'boolean') {
      errors.push({ path: `${path}.enabled`, message: 'enabled 必须是布尔值' })
    }
    if (item.options != null && !isPlainObject(item.options)) {
      errors.push({ path: `${path}.options`, message: 'options 必须是对象' })
    }
  })
  return { ok: errors.length === 0, errors }
}

/**
 * 归一化：补齐默认值，丢弃非法字段（校验已通过时等价于深拷贝 + 补默认）。
 * @param {Record<string, any>|null|undefined} cfg
 * @returns {{ enabled: boolean, tier: string, items: Array<Record<string, any>> }}
 */
export function normalizeEffectsConfig(cfg) {
  const source = isPlainObject(cfg) ? cfg : {}
  const tier = source.tier === 'auto' || DEVICE_TIERS.includes(source.tier) ? source.tier : 'auto'
  const items = Array.isArray(source.items) ? source.items.filter(isPlainObject) : []
  return {
    enabled: source.enabled !== false,
    tier: tier || 'auto',
    items: items.map((item) => ({
      type: String(item.type || '').trim(),
      stage: EFFECT_STAGES.includes(item.stage) ? item.stage : 'data',
      enabled: item.enabled !== false,
      minTier: DEVICE_TIERS.includes(item.minTier) ? item.minTier : 'low',
      options: isPlainObject(item.options) ? { ...item.options } : {}
    }))
  }
}

function isPlainObject(value) {
  return !!value && typeof value === 'object' && !Array.isArray(value)
}
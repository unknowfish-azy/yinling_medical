// @vitest-environment happy-dom
/**
 * 效果层单测。
 *
 * 覆盖：
 *   1. 设备档位判定与预算；
 *   2. effects 配置的校验与归一化；
 *   3. 注册表的档位裁决、失败隔离、预算裁剪、幂等挂载；
 *   4. 标量场色阶的端点色、归一化、按网格取值与材质写入。
 */
import { describe, it, expect, vi } from 'vitest'
import {
  EffectRegistry,
  budgetOf,
  createScalarFieldEffect,
  detectDeviceTier,
  installDefaultEffects,
  normalizeEffectsConfig,
  normalizeValue,
  rampColor,
  resolveTier,
  tierRank,
  validateEffectsConfig
} from '../src/three/guardianTwin/effects'

function makeMaterial(color = '#000000') {
  return {
    color: {
      value: color,
      set(next) {
        this.value = next
      }
    },
    clone() {
      const copy = makeMaterial(this.color.value)
      copy.disposed = false
      copy.dispose = () => {
        copy.disposed = true
      }
      return copy
    }
  }
}

function makeMesh(color = '#000000', userData = {}) {
  return { isMesh: true, material: makeMaterial(color), userData, children: [] }
}

describe('设备档位', () => {
  it('无障碍偏好命中时强制最低档', () => {
    expect(detectDeviceTier({ hardwareConcurrency: 16, deviceMemory: 32, reduceMotion: true })).toBe('low')
  })

  it('按核数与内存判定桌面档位', () => {
    expect(detectDeviceTier({ hardwareConcurrency: 16, deviceMemory: 16 })).toBe('high')
    expect(detectDeviceTier({ hardwareConcurrency: 4, deviceMemory: 8 })).toBe('medium')
    expect(detectDeviceTier({ hardwareConcurrency: 2, deviceMemory: 2 })).toBe('low')
  })

  it('触屏设备封顶 medium', () => {
    expect(detectDeviceTier({ hardwareConcurrency: 16, deviceMemory: 16, coarsePointer: true })).toBe('medium')
    expect(detectDeviceTier({ hardwareConcurrency: 4, deviceMemory: 4, coarsePointer: true })).toBe('low')
  })

  it('显式档位优先于自动判定', () => {
    expect(resolveTier('high', { reduceMotion: true })).toBe('high')
    expect(resolveTier('auto', { hardwareConcurrency: 2, deviceMemory: 2 })).toBe('low')
  })

  it('未知档位按 low 取预算，档位序号可比较', () => {
    expect(tierRank('high')).toBeGreaterThan(tierRank('low'))
    expect(budgetOf('unknown')).toEqual(budgetOf('low'))
  })
})

describe('effects 配置', () => {
  it('缺省值补齐为启用、auto、空列表', () => {
    expect(normalizeEffectsConfig(null)).toEqual({ enabled: true, tier: 'auto', items: [] })
  })

  it('拦住非法 stage / tier / minTier', () => {
    // stage 合法集已按「虚拟仿真效果能力设计与优化方案」5.1 扩展，'ui' 等现为合法值
    const check = validateEffectsConfig({
      tier: 'ultra',
      items: [{ type: '', stage: 'unknown-stage', minTier: 'max' }]
    })
    expect(check.ok).toBe(false)
    expect(check.errors.map((item) => item.path)).toEqual(
      expect.arrayContaining(['$.tier', '$.items[0].type', '$.items[0].stage', '$.items[0].minTier'])
    )
  })

  it('合法配置原样归一化，缺省项补 data / low / 启用', () => {
    const config = normalizeEffectsConfig({ items: [{ type: 'scalar-field', options: { ramp: 'stress' } }] })
    expect(config.items[0]).toEqual({
      type: 'scalar-field',
      stage: 'data',
      enabled: true,
      minTier: 'low',
      options: { ramp: 'stress' }
    })
  })
})

describe('效果注册表', () => {
  it('登记后可挂载为 active', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    installDefaultEffects(registry)
    expect(registry.mount('scalar-field', { ramp: 'thermal' })).toBe('active')
    expect(registry.status()[0]).toMatchObject({ type: 'scalar-field', stage: 'data', state: 'active' })
  })

  it('未登记类型直接失败，不抛错', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    expect(registry.mount('not-exist')).toBe('failed')
  })

  it('档位不足时跳过且不创建实例', () => {
    const registry = new EffectRegistry({ tier: 'low' })
    const create = vi.fn(() => ({}))
    registry.register({ type: 'heavy', stage: 'environment', minTier: 'high', create })
    expect(registry.mount('heavy')).toBe('skipped')
    expect(create).not.toHaveBeenCalled()
  })

  it('单个效果初始化异常不影响其他效果', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    registry.register({ type: 'boom', create: () => { throw new Error('初始化失败') } })
    installDefaultEffects(registry)
    expect(registry.mount('boom')).toBe('failed')
    expect(registry.mount('scalar-field')).toBe('active')
    const states = Object.fromEntries(registry.status().map((item) => [item.type, item.state]))
    expect(states).toEqual({ boom: 'failed', 'scalar-field': 'active' })
  })

  it('更新异常时摘除该效果', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    registry.register({ type: 'boom', create: () => ({ update() { throw new Error('帧异常') } }) })
    registry.mount('boom')
    registry.update(0.016)
    expect(registry.status()[0]).toMatchObject({ type: 'boom', state: 'failed' })
  })

  it('超出档位预算时跳过后续效果', () => {
    const registry = new EffectRegistry({ tier: 'low', maxEffects: 1 })
    registry.register({ type: 'a', create: () => ({}) })
    registry.register({ type: 'b', create: () => ({}) })
    expect(registry.mount('a')).toBe('active')
    expect(registry.mount('b')).toBe('skipped')
  })

  it('重复挂载保持幂等，旧实例被释放', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    const dispose = vi.fn()
    let seq = 0
    registry.register({ type: 'solo', create: () => ({ id: ++seq, dispose }) })
    registry.mount('solo')
    registry.mount('solo')
    expect(dispose).toHaveBeenCalledTimes(1)
    registry.dispose()
    expect(dispose).toHaveBeenCalledTimes(2)
  })

  it('mountAll 汇总挂载 / 跳过 / 失败三类结果', () => {
    const registry = new EffectRegistry({ tier: 'low' })
    registry.register({ type: 'heavy', minTier: 'high', create: () => ({}) })
    registry.register({ type: 'boom', create: () => { throw new Error('x') } })
    installDefaultEffects(registry)
    const result = registry.mountAll({
      items: [
        { type: 'scalar-field' },
        { type: 'heavy' },
        { type: 'boom' },
        { type: 'scalar-field', enabled: false }
      ]
    })
    expect(result).toEqual({ mounted: ['scalar-field'], skipped: ['heavy'], failed: ['boom'] })
  })

  it('总开关关闭时不做任何挂载', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    installDefaultEffects(registry)
    expect(registry.mountAll({ enabled: false, items: [{ type: 'scalar-field' }] })).toEqual({
      mounted: [],
      skipped: [],
      failed: []
    })
    expect(registry.status()).toEqual([])
  })
})

describe('标量场色阶', () => {
  it('归一化夹到 0~1，非法值返回 null', () => {
    expect(normalizeValue(30, { min: 20, max: 40 })).toBeCloseTo(0.5)
    expect(normalizeValue(0, { min: 20, max: 40 })).toBe(0)
    expect(normalizeValue(99, { min: 20, max: 40 })).toBe(1)
    expect(normalizeValue('abc', { min: 0, max: 1 })).toBeNull()
    expect(normalizeValue(1, { min: 5, max: 5 })).toBeNull()
  })

  it('色带端点与中点取色正确', () => {
    const ramp = ['#000000', '#ffffff']
    expect(rampColor(ramp, 0)).toBe('#000000')
    expect(rampColor(ramp, 1)).toBe('#ffffff')
    expect(rampColor(ramp, 0.5)).toBe('#808080')
  })

  it('未知色带回退 thermal 而不抛错', () => {
    expect(rampColor('not-a-ramp', 0)).toBe(rampColor('thermal', 0))
  })

  it('按网格取不同数值着色，并克隆材质避免污染', () => {
    const cold = makeMesh('#000000', { temp: 20 })
    const hot = makeMesh('#000000', { temp: 42 })
    const effect = createScalarFieldEffect({
      ramp: 'thermal',
      min: 20,
      max: 42,
      getValue: (mesh) => mesh.userData.temp
    })
    expect(effect.apply([cold, hot])).toBe(2)
    expect(cold.material.color.value).toBe(rampColor('thermal', 0))
    expect(hot.material.color.value).toBe(rampColor('thermal', 1))
  })

  it('未注入数据时不修改材质', () => {
    const mesh = makeMesh('#123456')
    const effect = createScalarFieldEffect({ ramp: 'thermal', min: 0, max: 100 })
    expect(effect.apply(mesh)).toBe(0)
    expect(mesh.material.color.value).toBe('#123456')
  })

  it('数据通道支持数字与对象两种载荷，非法值不改色', () => {
    const effect = createScalarFieldEffect({ min: 0, max: 100, key: 'stress' })
    expect(effect.setData(50)).toBeUndefined()
    expect(effect.sample(50)).toBe(rampColor('thermal', 0.5))
    effect.setData({ stress: 100 })
    expect(effect.sample(100)).toBe(rampColor('thermal', 1))
    expect(effect.setValue('abc')).toBeNull()
  })

  it('图例按档位数给出等距颜色', () => {
    const legend = createScalarFieldEffect({ ramp: 'stress' }).legend(5)
    expect(legend).toHaveLength(5)
    expect(legend[0].t).toBe(0)
    expect(legend[4].t).toBe(1)
  })

  it('拾取返回带数值与颜色的负载', () => {
    const effect = createScalarFieldEffect({ min: 0, max: 100 })
    expect(effect.pick({ userData: { value: 80 } })).toMatchObject({ type: 'scalar-field', value: 80 })
    expect(effect.pick({ userData: {} })).toBeNull()
  })
})
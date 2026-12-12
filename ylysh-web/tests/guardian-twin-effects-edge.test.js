// @vitest-environment happy-dom
/**
 * 效果层边界场景单测（补齐分支覆盖）。
 *
 * 覆盖：档位判定的兜底分支、配置校验的非法类型、注册表的异常路径、
 * 色阶的非法输入与材质兼容性。
 */
import { describe, it, expect, vi, afterEach } from 'vitest'
import {
  EffectRegistry,
  budgetOf,
  clamp01,
  collectEnv,
  createScalarFieldEffect,
  detectDeviceTier,
  hexToRgb,
  interpolateHex,
  normalizeEffectsConfig,
  rampColor,
  rgbToHex,
  tierRank,
  validateEffectsConfig
} from '../src/three/guardianTwin/effects'

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('档位判定兜底', () => {
  it('无法读取硬件信息时按 medium 兜底', () => {
    expect(detectDeviceTier({})).toBe('medium')
  })

  it('高核数但内存不足时降为 low', () => {
    expect(detectDeviceTier({ hardwareConcurrency: 8, deviceMemory: 2 })).toBe('low')
  })

  it('未知档位序号为 0', () => {
    expect(tierRank('unknown')).toBe(0)
    expect(budgetOf('medium').maxEffects).toBe(5)
  })
})

describe('设备信息采集', () => {
  it('浏览器环境返回四项判定依据', () => {
    const env = collectEnv()
    expect(Object.keys(env).sort()).toEqual(
      ['coarsePointer', 'deviceMemory', 'hardwareConcurrency', 'reduceMotion'].sort()
    )
  })

  it('matchMedia 抛错时降级为 false', () => {
    vi.stubGlobal('matchMedia', () => {
      throw new Error('不支持')
    })
    const env = collectEnv()
    expect(env.coarsePointer).toBe(false)
    expect(env.reduceMotion).toBe(false)
  })

  it('无 window 环境返回空对象', () => {
    vi.stubGlobal('window', undefined)
    expect(collectEnv()).toEqual({})
  })
})

describe('配置校验边界', () => {
  it('非对象直接判非法', () => {
    expect(validateEffectsConfig(null).ok).toBe(false)
    expect(validateEffectsConfig([]).ok).toBe(false)
  })

  it('enabled 非布尔、items 非数组时给出对应错误', () => {
    const check = validateEffectsConfig({ enabled: 'yes', items: {} })
    expect(check.errors.map((item) => item.path)).toEqual(['$.enabled', '$.items'])
  })

  it('数组元素不是对象时只报该元素', () => {
    const check = validateEffectsConfig({ items: [1] })
    expect(check.errors[0]).toMatchObject({ path: '$.items[0]' })
  })

  it('options 非对象时报错', () => {
    const check = validateEffectsConfig({ items: [{ type: 'scalar-field', options: 1 }] })
    expect(check.errors[0].path).toBe('$.items[0].options')
  })

  it('归一化会丢弃非对象元素并把非法 tier 归为 auto', () => {
    const config = normalizeEffectsConfig({ tier: 'ultra', items: [1, { type: 'a' }] })
    expect(config.tier).toBe('auto')
    expect(config.items).toHaveLength(1)
    expect(config.items[0]).toMatchObject({ type: 'a', stage: 'data', minTier: 'low', enabled: true })
  })

  it('enabled=false 原样保留', () => {
    expect(normalizeEffectsConfig({ enabled: false }).enabled).toBe(false)
  })
})

describe('注册表异常路径', () => {
  it('描述符缺少 type 或 create 时抛错', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    expect(() => registry.register({})).toThrow()
    expect(() => registry.register({ type: 'x' })).toThrow()
  })

  it('has 能判断登记状态', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    registry.register({ type: 'x', create: () => ({}) })
    expect(registry.has('x')).toBe(true)
    expect(registry.has('y')).toBe(false)
  })

  it('档位下调会卸载超出档位的活动效果', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    const dispose = vi.fn()
    registry.register({ type: 'heavy', minTier: 'high', create: () => ({ dispose }) })
    registry.mount('heavy')
    expect(registry.setTier('low')).toBe('low')
    expect(dispose).toHaveBeenCalledTimes(1)
    expect(registry.status()[0].state).toBe('skipped')
  })

  it('setContext 合并上下文', () => {
    const registry = new EffectRegistry({ tier: 'high', context: { scene: 1 } })
    expect(registry.setContext({ camera: 2 })).toEqual({ scene: 1, camera: 2 })
  })

  it('同一效果在预算已满时仍可重复挂载', () => {
    const registry = new EffectRegistry({ tier: 'low', maxEffects: 1 })
    registry.register({ type: 'solo', create: () => ({}) })
    registry.mount('solo')
    expect(registry.mount('solo')).toBe('active')
  })

  it('卸载未挂载的效果不报错', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    expect(() => registry.unmount('nothing')).not.toThrow()
  })

  it('释放异常被吞掉，效果退回未挂载状态', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    registry.register({ type: 'bad', create: () => ({ dispose() { throw new Error('释放失败') } }) })
    registry.mount('bad')
    expect(() => registry.unmount('bad')).not.toThrow()
    expect(registry.status()).toEqual([])
  })

  it('拾取逐个询问效果，异常不影响后续', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    registry.register({ type: 'bad', create: () => ({ pick() { throw new Error('拾取失败') } }) })
    registry.register({ type: 'good', create: () => ({ pick: () => ({ hit: true }) }) })
    registry.mount('bad')
    registry.mount('good')
    expect(registry.pick({}, {})).toEqual({ hit: true })
  })

  it('数据派发异常不影响其他效果', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    const received = []
    registry.register({ type: 'bad', create: () => ({ setData() { throw new Error('注入失败') } }) })
    registry.register({ type: 'good', create: () => ({ setData: (payload) => received.push(payload) }) })
    registry.mount('bad')
    registry.mount('good')
    expect(() => registry.setData({ value: 1 })).not.toThrow()
    expect(received).toEqual([{ value: 1 }])
  })

  it('重复登记同一类型时后登记的实现生效', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    const first = vi.fn(() => ({}))
    const second = vi.fn(() => ({}))
    registry.register({ type: 'dup', create: first })
    registry.register({ type: 'dup', create: second })
    registry.mount('dup')
    expect(first).not.toHaveBeenCalled()
    expect(second).toHaveBeenCalledTimes(1)
  })
})

describe('色阶边界', () => {
  it('clamp01 处理字符串与非有限值', () => {
    expect(clamp01('0.5')).toBe(0.5)
    expect(clamp01('abc')).toBe(0)
    expect(clamp01(Number.POSITIVE_INFINITY)).toBe(0)
    expect(clamp01(-2)).toBe(0)
  })

  it('hexToRgb 支持三位简写，非法值返回 null', () => {
    expect(hexToRgb('#fff')).toEqual({ r: 255, g: 255, b: 255 })
    expect(hexToRgb(123)).toBeNull()
    expect(hexToRgb('#12')).toBeNull()
    expect(hexToRgb('#zzzzzz')).toBeNull()
  })

  it('rgbToHex 取整并夹到通道范围', () => {
    expect(rgbToHex({ r: -5, g: 300, b: 12.6 })).toBe('#00ff0d')
    expect(rgbToHex(null)).toBe('#000000')
  })

  it('插值色非法时返回原色', () => {
    expect(interpolateHex('bad-color', '#ffffff', 0.5)).toBe('bad-color')
  })

  it('色带数组中的非法色会被过滤，单色带直接返回该色', () => {
    expect(rampColor(['#000000', 'zzz', '#ffffff'], 0.5)).toBe('#808080')
    expect(rampColor(['#123456'], 0.9)).toBe('#123456')
  })

  it('材质没有 color 时跳过，不报错', () => {
    const effect = createScalarFieldEffect({ min: 0, max: 10 })
    effect.setValue(5)
    const plain = { isMesh: true, material: {} }
    expect(effect.apply(plain)).toBe(0)
  })

  it('材质数组逐个克隆并着色', () => {
    const make = () => ({
      color: { value: '#000000', set(next) { this.value = next } },
      clone() {
        return {
          color: { value: this.color.value, set(next) { this.value = next } },
          dispose() {}
        }
      }
    })
    const mesh = { isMesh: true, material: [make(), make()] }
    const effect = createScalarFieldEffect({ ramp: 'stress', min: 0, max: 10 })
    effect.setValue(10)
    expect(effect.apply(mesh)).toBe(1)
    expect(Array.isArray(mesh.material)).toBe(true)
    expect(mesh.material[0].color.value).toBe(rampColor('stress', 1))
  })

  it('getValue 返回 null 的网格不着色', () => {
    const mesh = {
      isMesh: true,
      material: { color: { value: '#000000', set(next) { this.value = next } } },
      userData: {}
    }
    const effect = createScalarFieldEffect({ min: 0, max: 10, getValue: (item) => item.userData.temp })
    expect(effect.apply(mesh)).toBe(0)
  })

  it('遍历 Group 时只处理网格子节点', () => {
    const child = {
      isMesh: true,
      material: { color: { value: '#000000', set(next) { this.value = next } }, clone() { return this } }
    }
    const group = { traverse: (visitor) => visitor(child) }
    const effect = createScalarFieldEffect({ min: 0, max: 10 })
    effect.setValue(10)
    expect(effect.apply(group)).toBe(1)
  })

  it('空载荷与非法数据不改色', () => {
    const effect = createScalarFieldEffect({ min: 0, max: 10 })
    expect(effect.setData(null)).toBeUndefined()
    expect(effect.setData({})).toBeUndefined()
    expect(effect.setData({ other: 1 })).toBeUndefined()
    expect(effect.setTime(Number.NaN)).toBeUndefined()
  })

  it('setTime 与 update 可直接调用', () => {
    const effect = createScalarFieldEffect({ min: 0, max: 10 })
    effect.setTime(4)
    expect(effect.sample(4)).toBe(rampColor('thermal', 0.4))
    expect(effect.update(0.016)).toBeUndefined()
  })

  it('释放后克隆材质被销毁且可重复调用', () => {
    const disposed = []
    const mesh = {
      isMesh: true,
      material: {
        color: { value: '#000000', set(next) { this.value = next } },
        clone() {
          return { color: { value: '#000000', set(next) { this.value = next } }, dispose: () => disposed.push(1) }
        }
      }
    }
    const effect = createScalarFieldEffect({ min: 0, max: 10 })
    effect.setValue(5)
    effect.apply(mesh)
    effect.dispose()
    effect.dispose()
    expect(disposed).toHaveLength(1)
  })

  it('透明度配置会写入材质', () => {
    const mesh = {
      isMesh: true,
      material: {
        color: { value: '#000000', set(next) { this.value = next } },
        clone() {
          return {
            color: { value: '#000000', set(next) { this.value = next } },
            transparent: false,
            opacity: 1,
            dispose() {}
          }
        }
      }
    }
    const effect = createScalarFieldEffect({ min: 0, max: 10, opacity: 0.6 })
    effect.setValue(5)
    effect.apply(mesh)
    expect(mesh.material.transparent).toBe(true)
    expect(mesh.material.opacity).toBe(0.6)
  })
})
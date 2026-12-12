// @vitest-environment happy-dom
/**
 * 运行时（EffectRuntime）单测：验证五层串接后的行为。
 *
 * 覆盖：效果装载、实时推送、离线回放（推进 / 到末尾暂停 / 定位 / 倍速）、
 * 非法参数兜底、状态快照与释放。
 */
import { describe, it, expect } from 'vitest'
import { EffectRuntime } from '../src/three/guardianTwin/effects'

const SCENE_EFFECTS = {
  enabled: true,
  tier: 'high',
  items: [{ type: 'scalar-field', options: { ramp: 'thermal', min: 0, max: 100 } }]
}

const FRAMES = [
  { t: 0, value: 0 },
  { t: 10, value: 100 }
]

describe('效果运行时', () => {
  it('装载配置后效果为 active，档位可读', () => {
    const runtime = new EffectRuntime({ tier: 'high' })
    const result = runtime.load(SCENE_EFFECTS)
    expect(result.mounted).toEqual(['scalar-field'])
    expect(runtime.tier).toBe('high')
    expect(runtime.status().effects[0]).toMatchObject({ type: 'scalar-field', state: 'active' })
  })

  it('实时推送把数值派发给效果并记录时间戳', () => {
    const runtime = new EffectRuntime({ tier: 'high' })
    runtime.load(SCENE_EFFECTS)
    expect(runtime.pushData({ value: 42 }, 1)).toBe(true)
    const status = runtime.status()
    expect(status.channel).toMatchObject({ mode: 'realtime', value: 42, lastTs: 1 })
    expect(status.channel.duration).toBe(0)
  })

  it('离线序列载入后时钟复位到起点', () => {
    const runtime = new EffectRuntime({ tier: 'high' })
    runtime.load(SCENE_EFFECTS)
    expect(runtime.loadFrames(FRAMES)).toBe(2)
    expect(runtime.status()).toMatchObject({ clock: 0, playing: false })
    expect(runtime.status().channel).toMatchObject({ mode: 'offline', frames: 2, duration: 10 })
  })

  it('播放推进时钟，到末尾自动暂停', () => {
    const runtime = new EffectRuntime({ tier: 'high' })
    runtime.load(SCENE_EFFECTS)
    runtime.loadFrames(FRAMES)
    expect(runtime.play()).toBe(true)
    runtime.update(4)
    expect(runtime.status().clock).toBeCloseTo(4)
    expect(runtime.status().playing).toBe(true)
    runtime.update(10)
    expect(runtime.status().clock).toBe(10)
    expect(runtime.status().playing).toBe(false)
  })

  it('无离线序列时 play 无效', () => {
    const runtime = new EffectRuntime({ tier: 'high' })
    expect(runtime.play()).toBe(false)
  })

  it('暂停后时钟不再推进', () => {
    const runtime = new EffectRuntime({ tier: 'high' })
    runtime.load(SCENE_EFFECTS)
    runtime.loadFrames(FRAMES)
    runtime.play()
    runtime.update(2)
    runtime.pause()
    runtime.update(10)
    expect(runtime.status().clock).toBeCloseTo(2)
  })

  it('seek 夹到序列范围，非法时间返回 null', () => {
    const runtime = new EffectRuntime({ tier: 'high' })
    runtime.load(SCENE_EFFECTS)
    runtime.loadFrames(FRAMES)
    expect(runtime.seek(5)).toEqual({ t: 5, value: 50 })
    expect(runtime.seek(99)).toEqual({ t: 10, value: 100 })
    expect(runtime.seek(-3)).toEqual({ t: 0, value: 0 })
    expect(runtime.seek('x')).toBeNull()
  })

  it('倍速为 0 时不推进，非法倍速保持原值', () => {
    const runtime = new EffectRuntime({ tier: 'high' })
    runtime.load(SCENE_EFFECTS)
    runtime.loadFrames(FRAMES)
    runtime.play()
    expect(runtime.setSpeed(0)).toBe(0)
    runtime.update(5)
    expect(runtime.status().clock).toBe(0)
    expect(runtime.setSpeed(-1)).toBe(0)
    expect(runtime.setSpeed('fast')).toBe(0)
    expect(runtime.setSpeed(2)).toBe(2)
  })

  it('dt 非法或为负按 0 处理', () => {
    const runtime = new EffectRuntime({ tier: 'high' })
    runtime.load(SCENE_EFFECTS)
    runtime.loadFrames(FRAMES)
    runtime.play()
    runtime.update(-1)
    runtime.update(Number.NaN)
    expect(runtime.status().clock).toBe(0)
  })

  it('播放到末尾后再次 play 会从头开始', () => {
    const runtime = new EffectRuntime({ tier: 'high' })
    runtime.load(SCENE_EFFECTS)
    runtime.loadFrames(FRAMES)
    runtime.play()
    runtime.update(10)
    expect(runtime.status().playing).toBe(false)
    expect(runtime.play()).toBe(true)
    expect(runtime.status().clock).toBe(0)
  })

  it('从离线切到实时会清空序列', () => {
    const runtime = new EffectRuntime({ tier: 'high' })
    runtime.load(SCENE_EFFECTS)
    runtime.loadFrames(FRAMES)
    runtime.pushData(12, 1)
    expect(runtime.status().channel).toMatchObject({ mode: 'realtime', frames: 0, value: 12 })
  })

  it('释放后状态复位', () => {
    const runtime = new EffectRuntime({ tier: 'high' })
    runtime.load(SCENE_EFFECTS)
    runtime.pushData(1, 1)
    runtime.dispose()
    const status = runtime.status()
    expect(status).toMatchObject({ clock: 0, playing: false, speed: 1 })
    expect(status.effects).toEqual([])
    expect(status.channel.frames).toBe(0)
  })
})
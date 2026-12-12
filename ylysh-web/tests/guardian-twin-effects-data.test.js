// @vitest-environment happy-dom
/**
 * 数据层（DataChannel）单测。
 *
 * 覆盖：样本解析、离线插值与边界夹取、实时乱序丢弃、模式切换清空、异常输入忽略。
 */
import { describe, it, expect } from 'vitest'
import { DataChannel, interpolateFrames, readSample } from '../src/three/guardianTwin/effects'

describe('样本解析', () => {
  it('支持数字、value、自定义 key 与 values 嵌套三种写法', () => {
    expect(readSample(12.5)).toBe(12.5)
    expect(readSample({ value: 3 })).toBe(3)
    expect(readSample({ temp: 36.5 }, 'temp')).toBe(36.5)
    expect(readSample({ values: { stress: 8 } }, 'stress')).toBe(8)
  })

  it('非法输入返回 null 而不是 NaN', () => {
    expect(readSample(null)).toBeNull()
    expect(readSample('abc')).toBeNull()
    expect(readSample({})).toBeNull()
    expect(readSample({ value: Number.NaN })).toBeNull()
    expect(readSample({ value: null })).toBeNull()
  })
})

describe('离线插值', () => {
  const frames = [
    { t: 0, value: 0 },
    { t: 10, value: 100 },
    { t: 20, value: 40 }
  ]

  it('空序列或非法时间返回 null', () => {
    expect(interpolateFrames([], 1)).toBeNull()
    expect(interpolateFrames(null, 1)).toBeNull()
    expect(interpolateFrames(frames, 'x')).toBeNull()
  })

  it('命中帧值时直接返回该帧', () => {
    expect(interpolateFrames(frames, 10)).toEqual({ t: 10, value: 100 })
  })

  it('帧之间线性插值', () => {
    expect(interpolateFrames(frames, 5)).toEqual({ t: 5, value: 50 })
    expect(interpolateFrames(frames, 15)).toEqual({ t: 15, value: 70 })
  })

  it('超出范围时夹到首尾帧', () => {
    expect(interpolateFrames(frames, -5)).toEqual({ t: 0, value: 0 })
    expect(interpolateFrames(frames, 99)).toEqual({ t: 20, value: 40 })
  })

  it('时间戳重复时取后一帧，不会除零', () => {
    const same = [{ t: 1, value: 5 }, { t: 1, value: 9 }]
    expect(interpolateFrames(same, 1)).toEqual({ t: 1, value: 9 })
  })
})

describe('数据通道', () => {
  it('缺省为实时模式，非法模式回退实时', () => {
    expect(new DataChannel().mode).toBe('realtime')
    expect(new DataChannel({ mode: 'stream' }).mode).toBe('realtime')
  })

  it('载入离线序列会排序并丢弃非法帧', () => {
    const channel = new DataChannel({ mode: 'offline' })
    const count = channel.loadFrames([
      { t: 10, value: 100 },
      { t: 0, value: 0 },
      { t: 'x', value: 1 },
      { t: 5, value: 'bad' }
    ])
    expect(count).toBe(2)
    expect(channel.frames.map((frame) => frame.t)).toEqual([0, 10])
    expect(channel.start).toBe(0)
    expect(channel.end).toBe(10)
    expect(channel.duration).toBe(10)
    expect(channel.ready).toBe(true)
  })

  it('空序列时 ready 为 false、时长为 0', () => {
    const channel = new DataChannel({ mode: 'offline' })
    expect(channel.loadFrames()).toBe(0)
    expect(channel.ready).toBe(false)
    expect(channel.duration).toBe(0)
    expect(channel.seek(1)).toBeNull()
  })

  it('实时模式下 seek 无效，离线模式下 push 无效', () => {
    const realtime = new DataChannel()
    expect(realtime.seek(1)).toBeNull()
    const offline = new DataChannel({ mode: 'offline' })
    expect(offline.push({ value: 1 })).toBe(false)
  })

  it('实时推送按时间戳递增，迟到样本被丢弃', () => {
    const channel = new DataChannel()
    expect(channel.push({ value: 10 })).toBe(true)      // 缺省 ts=0
    expect(channel.push({ value: 20 })).toBe(true)      // 缺省 ts=1
    expect(channel.push({ value: 30 }, 1)).toBe(false)  // 迟到
    expect(channel.push({ value: 40 }, 5)).toBe(true)
    expect(channel.latest()).toEqual({ t: 5, value: 40 })
    expect(channel.push({ value: 'bad' }, 6)).toBe(false)
  })

  it('无样本时 latest 为 null', () => {
    expect(new DataChannel().latest()).toBeNull()
  })

  it('切换模式会清空状态，非法模式保持不变', () => {
    const channel = new DataChannel()
    channel.push({ value: 5 }, 1)
    expect(channel.setMode('offline')).toBe('offline')
    expect(channel.latest()).toBeNull()
    expect(channel.setMode('offline')).toBe('offline')
    expect(channel.setMode('nope')).toBe('offline')
  })

  it('reset 清空序列与时间戳', () => {
    const channel = new DataChannel({ mode: 'offline' })
    channel.loadFrames([{ t: 0, value: 1 }])
    channel.reset()
    expect(channel.frames).toEqual([])
    expect(channel.start).toBe(0)
    expect(channel.end).toBe(0)
    expect(channel.value).toBeNull()
    expect(channel.lastTs).toBeNull()
  })
})
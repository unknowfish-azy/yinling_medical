/**
 * Spring 动画系统测试
 * 锁住弹簧最终收敛、过冲幅度与关键帧数量，避免动效回归成线性位移。
 */
import { describe, expect, it, vi } from 'vitest'
import { SPRING_PRESETS, animateSpring, simulateSpring, springFrames } from '../src/utils/spring'

describe('spring 动画', () => {
  it('阻尼弹簧会收敛到目标值', () => {
    const values = simulateSpring({ from: 0, to: 1 })
    expect(values.length).toBeGreaterThan(4)
    expect(values.at(-1)).toBeCloseTo(1, 1)
  })

  it('bouncy 预设会产生过冲，snappy 更克制', () => {
    const bouncy = springFrames(0, 1, 'bouncy', 48)
    const snappy = springFrames(0, 1, 'snappy', 48)
    expect(Math.max(...bouncy)).toBeGreaterThan(1.02)
    expect(Math.max(...snappy)).toBeLessThan(Math.max(...bouncy))
  })

  it('关键帧数量固定，offset 从 0 到 1', () => {
    const frames = springFrames(0, 1, 'snappy', 24)
    expect(frames).toHaveLength(24)
    expect(frames[0]).toBeCloseTo(0, 2)
    expect(frames.at(-1)).toBeCloseTo(1, 1)
  })

  it('没有 WAAPI 时安全降级，不抛异常', () => {
    expect(animateSpring(null, 0, 1, { buildFrame: () => ({}) })).toBeNull()
    expect(animateSpring({}, 0, 1, { buildFrame: () => ({}) })).toBeNull()
  })

  it('有 WAAPI 时按 buildFrame 映射属性', () => {
    const animate = vi.fn(() => ({ cancel: vi.fn() }))
    const element = { animate }
    animateSpring(element, 0, 1, {
      preset: 'snappy',
      duration: 500,
      buildFrame: (value) => ({ opacity: value })
    })
    expect(animate).toHaveBeenCalledTimes(1)
    const [frames, options] = animate.mock.calls[0]
    expect(frames[0].offset).toBe(0)
    expect(frames.at(-1).offset).toBe(1)
    expect(options.duration).toBe(500)
    expect(SPRING_PRESETS.bouncy.damping).toBeLessThan(SPRING_PRESETS.snappy.damping)
  })
})

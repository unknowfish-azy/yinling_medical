/**
 * 日期距今天数：老人报平安用「11-13 09:08」短格式，
 * new Date() 会把它猜成两千年前，页面会显示「9137 天没报平安」这种荒谬结论。
 * 这里的用例把这个坑钉死。
 */
import { describe, expect, it } from 'vitest'
import { daysSince } from '../src/utils/dateGap'

// 固定参考时刻：2026-11-19 20:00 本地时间
const NOW = new Date(2026, 10, 19, 20, 0, 0).getTime()

describe('daysSince', () => {
  it('短格式 MM-DD HH:mm 按今年补年份，不会算出九千多天', () => {
    expect(daysSince('11-13 09:08', NOW)).toBe(6)
  })

  it('短格式当天的记录返回 0', () => {
    expect(daysSince('11-19 09:08', NOW)).toBe(0)
  })

  it('ISO 全时间正常解析', () => {
    expect(daysSince('2026-11-12T09:08:00', NOW)).toBe(7)
  })

  it('无法解析时返回 null，而不是 0（0 会伪装成「今天」）', () => {
    expect(daysSince('不知道什么时候', NOW)).toBeNull()
    expect(daysSince('', NOW)).toBeNull()
    expect(daysSince(null, NOW)).toBeNull()
  })

  it('跨年时短格式被补成未来日期，钳到 0 不显示负数', () => {
    expect(daysSince('12-31 09:08', NOW)).toBe(0)
  })
})

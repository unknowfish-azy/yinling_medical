import { describe, expect, it } from 'vitest'
import { isWeakNetwork } from '../src/utils/network'

describe('弱网判定：只把确实慢的网络当成弱网', () => {
  it('省流量模式、2G/3G、下行低于 0.5Mbps 算弱网', () => {
    expect(isWeakNetwork({ saveData: true })).toBe(true)
    expect(isWeakNetwork({ effectiveType: 'slow-2g' })).toBe(true)
    expect(isWeakNetwork({ effectiveType: '3g' })).toBe(true)
    expect(isWeakNetwork({ downlink: 0.32 })).toBe(true)
  })

  it('4G/Wi-Fi 与拿不到网络信息时按正常网络走云端音色', () => {
    expect(isWeakNetwork({ effectiveType: '4g', downlink: 10 })).toBe(false)
    expect(isWeakNetwork(null)).toBe(false)
    expect(isWeakNetwork(undefined)).toBe(false)
    // 测不出下行（0/NaN）不能当成弱网，否则会把正常网络也降级
    expect(isWeakNetwork({ downlink: 0 })).toBe(false)
    expect(isWeakNetwork({ downlink: 'unknown' })).toBe(false)
  })
})

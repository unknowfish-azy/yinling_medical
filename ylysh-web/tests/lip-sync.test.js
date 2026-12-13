// @vitest-environment happy-dom
import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import AgentAvatar from '../src/components/AgentAvatar.vue'
import {
  estimateViseme,
  gateLevel,
  mouthShape,
  planDuration,
  planLevelAt,
  rawRms,
  rmsToLevel,
  smoothLevel,
  spectrumToWide,
  syllablePlan
} from '../src/composables/useLipSync'

describe('口型驱动：从声音到张嘴量', () => {
  it('静音采样得到闭嘴，满幅采样张到最大，中间单调', () => {
    expect(rmsToLevel(new Uint8Array([128, 128, 128, 128]))).toBe(0)
    expect(rmsToLevel(new Uint8Array([255, 0, 255, 0]))).toBe(1)

    const quiet = rmsToLevel(new Uint8Array([138, 118, 138, 118]))
    const loud = rmsToLevel(new Uint8Array([180, 76, 180, 76]))
    expect(quiet).toBeGreaterThan(0)
    expect(loud).toBeGreaterThan(quiet)
    expect(rmsToLevel(new Uint8Array([]))).toBe(0)
  })

  it('张嘴量映射成椭圆半径：闭口留缝，张口变高，展唇变宽', () => {
    const closed = mouthShape(0, 0)
    const open = mouthShape(1, 0)
    const rounded = mouthShape(1, 1)

    expect(closed.ry).toBeLessThan(1.2)
    expect(open.ry).toBeGreaterThan(closed.ry * 3)
    expect(rounded.rx).toBeGreaterThan(open.rx)
    // 越界输入不外抛，直接夹到 0..1
    expect(mouthShape(-1, 3)).toEqual(mouthShape(0, 1))
  })

  it('张嘴比收嘴快：起音跟得上，收音不抽搐', () => {
    const up = smoothLevel(0, 1, 16)
    const down = smoothLevel(1, 0, 16)

    expect(up).toBeGreaterThan(0.3)
    expect(1 - down).toBeLessThan(up)
  })

  it('频谱分元音：低频重的「哦/乌」收窄，高频重的「啊/衣」展唇，静音不瞎猜', () => {
    const bins = ({ low = 0, high = 0 } = {}) => {
      const arr = new Uint8Array(256)
      for (let i = 1; i < arr.length; i += 1) {
        const hz = (i * 48000) / 512
        if (hz >= 250 && hz <= 900) arr[i] = low
        else if (hz >= 1400 && hz <= 3400) arr[i] = high
      }
      return arr
    }

    expect(spectrumToWide(bins({ low: 220, high: 16 }))).toBeLessThan(0.4)
    expect(spectrumToWide(bins({ low: 60, high: 220 }))).toBeGreaterThan(0.6)
    // 静音、空数组都返回 null，让调用方沿用上一帧，不要凭空改嘴宽
    expect(spectrumToWide(bins())).toBeNull()
    expect(spectrumToWide([])).toBeNull()
    // 极值夹在 0..1
    expect(spectrumToWide(bins({ low: 255 }))).toBe(0)
    expect(spectrumToWide(bins({ high: 255 }))).toBe(1)
  })

  it('文本排成音节表：标点留停顿，长英文按拍切', () => {
    const plan = syllablePlan('你好。再见')
    expect(plan.length).toBe(4)
    // 「好」之后有 320ms 句号停顿
    expect(plan[2].at - plan[1].at).toBeGreaterThanOrEqual(210 + 320 - 1)

    const latin = syllablePlan('hello')
    expect(latin.length).toBe(2)
    expect(latin[1].at).toBe(latin[0].at + latin[0].dur)
  })

  it('音节表取值得分：起始为 0，音节中段张开，音节点回落', () => {
    const plan = syllablePlan('药')
    expect(planLevelAt(plan, -1)).toBe(0)
    expect(planLevelAt(plan, 0)).toBe(0)
    expect(planLevelAt(plan, 105)).toBeGreaterThan(0.3)
    expect(planDuration(plan)).toBe(210)
    expect(planLevelAt(plan, 210)).toBe(0)
    expect(planLevelAt([], 10)).toBe(0)
  })

  it('同一句话每次排出来的口型一致，不会随机抖', () => {
    expect(syllablePlan('今天记得吃药')).toEqual(syllablePlan('今天记得吃药'))
  })
})

describe('口型驱动：动态静音门限与 Viseme 估算', () => {
  it('原始 RMS：静音为 0，满幅接近 1', () => {
    expect(rawRms(new Uint8Array([128, 128, 128, 128]))).toBe(0)
    expect(rawRms(new Uint8Array([255, 0, 255, 0]))).toBeCloseTo(1, 2)
    expect(rawRms([])).toBe(0)
  })

  it('动态门限：底噪被扣掉，环境噪声不再把嘴顶开', () => {
    // 底噪 0.03 时，0.03 的输入必须判为 0（旧版固定阈值会给出非零张口量）
    expect(gateLevel(0.03, 0.03)).toBe(0)
    // 明显高于底噪的语音要给到接近满张
    expect(gateLevel(0.2, 0.02)).toBeGreaterThan(0.8)
    // 低于绝对静音下限一律 0
    expect(gateLevel(0.008, 0)).toBe(0)
    // 非法输入不抛错
    expect(gateLevel(NaN, 0)).toBe(0)
  })

  it('Viseme 估算：低频重判圆唇，高频重判展唇，静音判 REST', () => {
    const bins = ({ low = 0, mid = 0, high = 0 } = {}) => {
      const arr = new Uint8Array(256)
      for (let i = 1; i < arr.length; i += 1) {
        const hz = (i * 48000) / 512
        if (hz < 120 || hz > 4000) continue
        if (hz <= 500) arr[i] = low
        else if (hz < 1200) arr[i] = mid
        else arr[i] = high
      }
      return arr
    }

    expect(estimateViseme(bins()).viseme).toBe('REST')
    expect(estimateViseme(bins({ low: 240, mid: 40, high: 30 })).viseme).toBe('U')
    expect(estimateViseme(bins({ low: 40, mid: 60, high: 240 })).viseme).toBe('I')
    expect(estimateViseme(bins({ low: 90, mid: 220, high: 80 })).viseme).toBe('A')
    expect(estimateViseme([]).viseme).toBe('REST')
  })
})

describe('形象接上真实口型', () => {
  it('朗读时嘴的尺寸绑定张嘴量，且没音频时也看得出张着嘴', () => {
    const wrapper = mount(AgentAvatar, { props: { state: 'speaking' } })
    const mouth = wrapper.find('.av-mouth-talk')

    expect(mouth.exists()).toBe(true)
    const ry = Number(mouth.attributes('ry'))
    expect(ry).toBeGreaterThanOrEqual(1.35)
    expect(Number(mouth.attributes('rx'))).toBeGreaterThan(2)
  })

  it('待机时是微笑弧，没有说话的嘴', () => {
    const wrapper = mount(AgentAvatar, { props: { state: 'idle' } })

    expect(wrapper.find('.av-mouth-talk').exists()).toBe(false)
    expect(wrapper.find('.av-mouth').exists()).toBe(true)
  })

  it('眉毛带音量位移绑定，说话时才会抬', () => {
    const wrapper = mount(AgentAvatar, { props: { state: 'speaking' } })
    const brow = wrapper.find('.av-brow')

    expect(brow.exists()).toBe(true)
    expect(brow.attributes('style')).toContain('translateY')
  })
})

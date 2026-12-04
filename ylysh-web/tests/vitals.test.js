import { describe, expect, it } from 'vitest'
import {
  buildVitalPayload,
  deltaText,
  emptyDraft,
  formatVital,
  nowText,
  shortTime,
  typeMeta,
  validateDraft
} from '../src/utils/vitals'

describe('体征工具', () => {
  it('数字补零并输出接口需要的测量时间格式', () => {
    expect(nowText(new Date(2026, 0, 5, 8, 7))).toBe('2026-01-05 08:07:00')
  })

  it('血压必须同时填写收缩压与舒张压', () => {
    const draft = { type: 'bp', systolic: 128, diastolic: null, value: null }
    expect(validateDraft(draft)).toContain('收缩压和舒张压')
  })

  it('收缩压不高于舒张压时拒绝提交', () => {
    const draft = { type: 'bp', systolic: 80, diastolic: 90 }
    expect(validateDraft(draft)).toContain('收缩压应高于舒张压')
  })

  it('识别血糖与血氧的合理范围', () => {
    expect(validateDraft({ type: 'glucose', value: 6.2 })).toBeNull()
    expect(validateDraft({ type: 'glucose', value: 40 })).toContain('血糖')
    expect(validateDraft({ type: 'spo2', value: 97 })).toBeNull()
    expect(validateDraft({ type: 'spo2', value: 120 })).toContain('血氧')
  })

  it('按类型组装 payload，不把无关字段带给后端', () => {
    const bp = buildVitalPayload(3, {
      type: 'bp', systolic: 130, diastolic: 85, value: 99, measuredAt: '2026-11-20 08:00:00', note: '晨起'
    })
    expect(bp).toMatchObject({ elderId: 3, type: 'bp', systolic: 130, diastolic: 85 })
    expect(bp.value).toBeUndefined()

    const glucose = buildVitalPayload(3, {
      type: 'glucose', systolic: 130, diastolic: 85, value: 6.2, measuredAt: '2026-11-20 08:00:00'
    })
    expect(glucose.value).toBe(6.2)
    expect(glucose.systolic).toBeUndefined()
  })

  it('格式化血压与单值体征', () => {
    expect(formatVital({ type: 'bp', systolic: 128, diastolic: 82, unit: 'mmHg' })).toBe('128/82 mmHg')
    expect(formatVital({ type: 'glucose', value: 6.2, unit: 'mmol/L' })).toBe('6.2 mmol/L')
  })

  it('差值提示使用收缩压或单值，并与上次比较', () => {
    expect(deltaText(
      { type: 'bp', systolic: 130 },
      { type: 'bp', systolic: 126 }
    )).toBe('比上次 +4 mmHg')
    expect(deltaText(
      { type: 'heart', value: 72, unit: '次/分' },
      { type: 'heart', value: 72, unit: '次/分' }
    )).toBe('与上次持平')
    expect(deltaText({ type: 'heart', value: 72 }, null)).toBe('')
  })

  it('时间轴只保留月日与时分', () => {
    expect(shortTime('2026-11-20 08:30:00')).toBe('11-20 08:30')
    expect(shortTime('')).toBe('')
  })

  it('类型元信息缺失时回退到血压，避免页面空白', () => {
    expect(typeMeta('unknown').value).toBe('bp')
    expect(emptyDraft().type).toBe('bp')
  })
})

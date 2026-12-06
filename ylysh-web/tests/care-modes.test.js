// @vitest-environment happy-dom
/**
 * 多人群守护模式配置（config/careModes.js）单元测试
 *
 * 这里守住三件事：
 *   1. 四种模式配置完整，老人端与家属端都能直接取到文案与策略；
 *   2. 地址栏 / 本地缓存里的旧称、中文、未知值都能安全收敛，不会白屏；
 *   3. 长者守护的文案与现有老人端完全一致，避免重构时误改回归。
 */
import { describe, it, expect, beforeEach } from 'vitest'
import {
  CARE_MODE_KEYS,
  DEFAULT_CARE_MODE,
  careModeOptions,
  careModeStorageKey,
  getCareMode,
  normalizeCareMode,
  readCareMode,
  saveCareMode
} from '../src/config/careModes'

describe('守护模式 · 配置完整性', () => {
  it('提供四种人群模式，默认长者守护', () => {
    expect(CARE_MODE_KEYS).toEqual(['elder', 'child', 'youth', 'support'])
    expect(DEFAULT_CARE_MODE).toBe('elder')
    expect(careModeOptions).toHaveLength(4)
    expect(careModeOptions.map((item) => item.key)).toEqual(CARE_MODE_KEYS)
  })

  it('每种模式都有完整的展示、动作与照护策略字段', () => {
    for (const option of careModeOptions) {
      expect(option.label).toBeTruthy()
      expect(option.audience).toBeTruthy()
      expect(option.eyebrow).toBeTruthy()
      expect(option.themeClass).toMatch(/^mode-/)
      expect(option.greeting).toBeTruthy()
      expect(option.careChannelLabel).toBeTruthy()
      expect(option.safetyNote).toBeTruthy()
      expect(Array.isArray(option.policies)).toBe(true)
      expect(option.policies.length).toBeGreaterThanOrEqual(4)
      expect(option.actions.medication.title).toBeTruthy()
      expect(option.actions.medication.empty).toBeTruthy()
      expect(option.actions.sos.title).toBeTruthy()
      expect(option.actions.sos.hint).toBeTruthy()
      expect(option.actions.voice.hint).toBeTruthy()
      expect(option.actions.confirm.primary).toBeTruthy()
      expect(option.actions.confirm.command).toBeTruthy()
    }
  })

  it('儿童模式确认指令与长者不同，便于后续按人群下发', () => {
    expect(getCareMode('child').actions.confirm.command).toBe('我吃好了')
    expect(getCareMode('elder').actions.confirm.command).toBe('我吃药了')
  })
})

describe('守护模式 · 容错归一', () => {
  it('兼容英文旧称、大小写与中文别名', () => {
    expect(normalizeCareMode('elderly')).toBe('elder')
    expect(normalizeCareMode('  ELDER  ')).toBe('elder')
    expect(normalizeCareMode('长者')).toBe('elder')
    expect(normalizeCareMode('小孩')).toBe('child')
    expect(normalizeCareMode('青少年')).toBe('youth')
    expect(normalizeCareMode('特殊支持')).toBe('support')
  })

  it('空值与未知值统一回落到长者守护', () => {
    expect(normalizeCareMode('')).toBe('elder')
    expect(normalizeCareMode(null)).toBe('elder')
    expect(normalizeCareMode(undefined)).toBe('elder')
    expect(normalizeCareMode('某个不存在的模式')).toBe('elder')
  })

  it('getCareMode 对任意输入都返回完整配置', () => {
    expect(getCareMode('child').key).toBe('child')
    expect(getCareMode('unknown').key).toBe('elder')
    expect(getCareMode(undefined).key).toBe('elder')
  })
})

describe('守护模式 · 本地读写', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it('按老人 id 隔离存储键，未登录用 guest', () => {
    expect(careModeStorageKey(1)).toBe('guardian-care-mode:1')
    expect(careModeStorageKey('8')).toBe('guardian-care-mode:8')
    expect(careModeStorageKey(null)).toBe('guardian-care-mode:guest')
    expect(careModeStorageKey(0)).toBe('guardian-care-mode:guest')
  })

  it('保存后能按同一位老人读回，且值已规范化', () => {
    expect(saveCareMode(1, 'child')).toBe('child')
    expect(localStorage.getItem('guardian-care-mode:1')).toBe('child')
    expect(readCareMode(1)).toBe('child')

    expect(saveCareMode(2, '青少年')).toBe('youth')
    expect(localStorage.getItem('guardian-care-mode:2')).toBe('youth')
    expect(readCareMode(2)).toBe('youth')
  })

  it('没有保存过、或保存了脏值时回落长者守护', () => {
    expect(readCareMode(9)).toBe('elder')

    localStorage.setItem('guardian-care-mode:9', '坏数据')
    expect(readCareMode(9)).toBe('elder')
  })

  it('不同老人互不影响', () => {
    saveCareMode(1, 'child')
    saveCareMode(2, 'support')
    expect(readCareMode(1)).toBe('child')
    expect(readCareMode(2)).toBe('support')
  })
})

describe('守护模式 · 长者文案回归', () => {
  it('长者守护保持现有三键文案与确认指令', () => {
    const elder = getCareMode('elder')

    expect(elder.label).toBe('长者守护')
    expect(elder.eyebrow).toBe('数字守护空间')
    expect(elder.careChannelLabel).toBe('家属')

    expect(elder.actions.medication.title).toBe('用药确认')
    expect(elder.actions.medication.loading).toBe('正在读取今天的用药安排…')
    expect(elder.actions.medication.pendingPrefix).toBe('待确认：')
    expect(elder.actions.medication.empty).toBe('现在没有待确认的用药提醒')

    expect(elder.actions.sos.title).toBe('紧急呼救')
    expect(elder.actions.sos.armedTitle).toBe('再按一次，立即呼救')
    expect(elder.actions.sos.hint).toBe('有危险时按这里，马上通知家属')
    expect(elder.actions.sos.armedHint).toBe('6 秒内再按一次生效，其他时间不会误发')

    expect(elder.actions.voice.title).toBe('语音问答')
    expect(elder.actions.voice.listeningTitle).toBe('正在听，说完自动发送')
    expect(elder.actions.voice.hint).toBe('点一下，直接问我问题')

    expect(elder.actions.confirm.title).toBe('请确认您已经服药')
    expect(elder.actions.confirm.primary).toBe('我吃了')
    expect(elder.actions.confirm.ghost).toBe('先等一下')
    expect(elder.actions.confirm.command).toBe('我吃药了')
  })
})
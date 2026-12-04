// @vitest-environment happy-dom
import { beforeEach, describe, expect, it } from 'vitest'
import {
  buildEmergencyDialTargets,
  cacheFamilyContacts,
  getCachedFamilyContacts,
  getOfflineSosQueue,
  offlineSosSize,
  queueOfflineSos,
  removeOfflineSos,
  toBackendDateTime
} from '../src/utils/offlineSos'

describe('离线 SOS 兜底', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it('缓存家属电话，断网时仍能读到可拨打联系人', () => {
    cacheFamilyContacts(1, [
      { nickname: '小李', relation: '女儿', phone: '138-0000-0001' },
      { nickname: '空号', phone: '' }
    ])

    expect(getCachedFamilyContacts(1)).toEqual([
      { nickname: '小李', relation: '女儿', phone: '13800000001' }
    ])
  })

  it('10 秒内重复点击只记录一条呼救', () => {
    const first = queueOfflineSos({ elderId: 1, elderlyName: '王秀兰' })
    const second = queueOfflineSos({ elderId: 1, elderlyName: '王秀兰' })

    expect(first.duplicated).toBe(false)
    expect(second.duplicated).toBe(true)
    expect(offlineSosSize()).toBe(1)
  })

  it('离线队列最多保留 3 条，旧的自动淘汰', () => {
    queueOfflineSos({ elderId: 1, elderlyName: '王秀兰' })
    queueOfflineSos({ elderId: 2, elderlyName: '李建国' })
    queueOfflineSos({ elderId: 3, elderlyName: '张桂英' })
    queueOfflineSos({ elderId: 4, elderlyName: '赵大爷' })

    expect(getOfflineSosQueue().map((item) => item.elderId)).toEqual([2, 3, 4])
  })

  it('拨号目标固定把 120 放第一位，并对家属电话去重', () => {
    const targets = buildEmergencyDialTargets([
      { nickname: '小李', phone: '13800000001' },
      { nickname: '重复', phone: '13800000001' },
      { nickname: '小王', phone: '13900000002' }
    ])

    expect(targets[0]).toEqual({ label: '120 急救', phone: '120', kind: 'emergency' })
    expect(targets.filter((item) => item.kind === 'family')).toHaveLength(2)
  })

  it('补发时保留原始呼救时间', () => {
    expect(toBackendDateTime('2026-12-04T08:05:06.000Z')).toMatch(/^2026-12-04 \d{2}:05:06$/)
  })

  it('补发成功后可从队列移除', () => {
    const { item } = queueOfflineSos({ elderId: 1 })
    removeOfflineSos(item.id)
    expect(offlineSosSize()).toBe(0)
  })
})
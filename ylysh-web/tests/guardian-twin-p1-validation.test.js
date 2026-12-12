// @vitest-environment happy-dom
/**
 * P1 阶段验证：灰度规则配置、分流比例、路由策略与告警触发。
 *
 * 只验证纯函数与埋点契约，不触碰云端：
 * 1. 分流比例：各梯度命中率与配置比例一致，同主体判定稳定；
 * 2. 路由策略：query > whitelist > percentage，percentage>=100 全量放行；
 * 3. 告警触发：阈值边界、严重错误码升级、非法规则不抛异常。
 */
import { describe, expect, it, vi } from 'vitest'
import {
  ROLLOUT_ALERT_RULES,
  bucketOf,
  evaluateRolloutAlert,
  resolveRolloutFlag
} from '../src/three/guardianTwin/loader/rollout.js'
import { twinError, twinLog, twinStage } from '../src/three/guardianTwin/twinLogger.js'

/** 统计百分比梯度下命中外壳轨的比例（%） */
function hitRatio(percentage, count = 1000) {
  let hit = 0
  for (let i = 0; i < count; i += 1) {
    const result = resolveRolloutFlag(
      { enabled: true, percentage },
      { subjectId: `user-${i}`, query: '' }
    )
    if (result.enabled && result.reason === 'percentage') hit += 1
  }
  return (hit / count) * 100
}

describe('P1 · 灰度分流比例校验', () => {
  it('各梯度命中率与配置比例一致（100% 精确，其余 ±3pp）', () => {
    expect(hitRatio(1)).toBeGreaterThanOrEqual(0)
    expect(Math.abs(hitRatio(1) - 1)).toBeLessThanOrEqual(3)
    expect(Math.abs(hitRatio(5) - 5)).toBeLessThanOrEqual(3)
    expect(Math.abs(hitRatio(20) - 20)).toBeLessThanOrEqual(3)
    expect(Math.abs(hitRatio(50) - 50)).toBeLessThanOrEqual(3)
    expect(hitRatio(100)).toBe(100)
  })

  it('百分比为 0 时全量不命中', () => {
    expect(hitRatio(0)).toBe(0)
  })

  it('同一 subjectId 多次判定结果稳定', () => {
    const a = resolveRolloutFlag({ enabled: true, percentage: 20 }, { subjectId: 'elder-1', query: '' })
    const b = resolveRolloutFlag({ enabled: true, percentage: 20 }, { subjectId: 'elder-1', query: '' })
    expect(a).toEqual(b)
  })

  it('分桶覆盖 0~99，分布不过度集中', () => {
    const buckets = new Set(Array.from({ length: 200 }, (_, i) => bucketOf(`user-${i}`)))
    expect(buckets.size).toBeGreaterThan(80)
  })
})

describe('P1 · 路由策略', () => {
  it('URL 参数优先级最高（query > whitelist / percentage）', () => {
    expect(
      resolveRolloutFlag({ enabled: true, percentage: 0 }, { subjectId: 'a', query: '?twinLoader=1' })
    ).toMatchObject({ enabled: true, reason: 'query' })
  })

  it('白名单优先于百分比', () => {
    expect(
      resolveRolloutFlag({ enabled: true, percentage: 0, whitelist: ['a'] }, { subjectId: 'a', query: '' })
    ).toMatchObject({ enabled: true, reason: 'whitelist' })
  })

  it('percentage>=100 全量放行（不依赖 subjectId）', () => {
    expect(resolveRolloutFlag({ enabled: true, percentage: 100 }, {})).toMatchObject({
      enabled: true,
      reason: 'percentage'
    })
  })

  it('未命中任何规则保持关闭', () => {
    expect(resolveRolloutFlag({ enabled: true, percentage: 0 }, { subjectId: 'a', query: '' })).toMatchObject({
      enabled: false,
      reason: 'off'
    })
  })

  it('总开关关闭时忽略全部规则', () => {
    expect(
      resolveRolloutFlag({ enabled: false, percentage: 100, whitelist: ['a'] }, { subjectId: 'a', query: '?twinLoader=1' })
    ).toMatchObject({ enabled: false, reason: 'off' })
  })

  it('queryKey 可配置，只认取值为 1', () => {
    expect(resolveRolloutFlag({ enabled: true, queryKey: 'twinV2' }, { query: '?twinV2=1' })).toMatchObject({
      enabled: true,
      reason: 'query'
    })
    expect(resolveRolloutFlag({ enabled: true, queryKey: 'twinV2' }, { query: '?twinLoader=1' }).enabled).toBe(false)
    expect(resolveRolloutFlag({ enabled: true }, { query: '?twinLoader=0' }).enabled).toBe(false)
  })
})

describe('P1 · 监控采集字段完整性', () => {
  it('twin-diag 事件与 __twinDiag 回调字段齐全', () => {
    const received = []
    const listener = (event) => received.push(event.detail)
    const reporter = vi.fn()
    window.addEventListener('twin-diag', listener)
    window.__twinDiag = reporter
    try {
      twinLog('rollout', '普通埋点', { track: 'loader' })
      twinError('rollout', '错误埋点', { code: 'TWIN_TIMEOUT' })
      twinStage('download', 'ok', { attempt: 1 })
    } finally {
      window.removeEventListener('twin-diag', listener)
      delete window.__twinDiag
    }

    expect(received).toHaveLength(3)
    for (const payload of received) {
      expect(payload.phase).toBeTypeOf('string')
      expect(payload.level).toBeTypeOf('string')
      expect(payload.message).toBeTypeOf('string')
      expect(payload.at).toBeTypeOf('number')
      expect(payload.detail).toBeTypeOf('object')
    }
    expect(received[1].level).toBe('error')
    expect(reporter).toHaveBeenCalledTimes(3)
  })
})

describe('P1 · 异常告警触发逻辑', () => {
  it('耗时等于阈值不告警，超过阈值判慢加载', () => {
    expect(evaluateRolloutAlert({ ok: true, elapsedMs: ROLLOUT_ALERT_RULES.slowLoadMs })).toBeNull()
    expect(evaluateRolloutAlert({ ok: true, elapsedMs: ROLLOUT_ALERT_RULES.slowLoadMs + 1 })).toMatchObject({
      level: 'warn',
      rule: 'slowLoad'
    })
  })

  it('严重错误码升级 error，其余失败为 warn', () => {
    expect(evaluateRolloutAlert({ ok: false, code: 'TWIN_TIMEOUT' })).toMatchObject({ level: 'error', rule: 'severeCode' })
    expect(evaluateRolloutAlert({ ok: false, code: 'TWIN_ABORTED' })).toMatchObject({ level: 'warn', rule: 'loadFailed' })
    expect(evaluateRolloutAlert({ ok: false })).toMatchObject({ level: 'warn', rule: 'loadFailed' })
  })

  it('非法规则与空指标不抛异常', () => {
    expect(evaluateRolloutAlert(null)).toMatchObject({ level: 'warn' })
    expect(
      evaluateRolloutAlert({ ok: false, code: 'TWIN_TIMEOUT' }, { slowLoadMs: 8000, severeCodes: 'not-array' })
    ).toMatchObject({ level: 'warn', rule: 'loadFailed' })
    expect(evaluateRolloutAlert({ ok: true, elapsedMs: 99999 }, { slowLoadMs: NaN, severeCodes: [] })).toBeNull()
  })
})

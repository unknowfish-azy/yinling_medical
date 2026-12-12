/**
 * 外壳轨灰度规则与告警阈值（纯函数）。
 * 默认关闭是硬约束：任何未命中规则的输入都必须返回 off。
 */
import { afterEach, describe, expect, it } from 'vitest'
import {
  ANONYMOUS_SUBJECT_KEY,
  ROLLOUT_ALERT_RULES,
  bucketOf,
  buildDefaultsFromEnv,
  evaluateRolloutAlert,
  normalizeRollout,
  resolveRolloutFlag,
  resolveSubjectKey
} from '../src/three/guardianTwin/loader/rollout.js'

describe('灰度配置归一化', () => {
  it('未声明字段回落默认值，百分比被夹到 0~100', () => {
    expect(normalizeRollout()).toMatchObject({ enabled: false, percentage: 0, whitelist: [] })
    expect(normalizeRollout({ percentage: 150 })).toMatchObject({ percentage: 100 })
    expect(normalizeRollout({ percentage: -5 })).toMatchObject({ percentage: 0 })
    expect(normalizeRollout({ whitelist: 'x' }).whitelist).toEqual([])
    expect(normalizeRollout({ extra: 1 })).not.toHaveProperty('extra')
  })
})

describe('稳定分桶', () => {
  it('同一 subjectId 多次结果一致，不同 id 分布相对均匀', () => {
    expect(bucketOf('elder-1')).toBe(bucketOf('elder-1'))
    expect(bucketOf('elder-1')).toBeGreaterThanOrEqual(0)
    expect(bucketOf('elder-1')).toBeLessThan(100)
    const buckets = new Set(Array.from({ length: 20 }, (_, i) => bucketOf(`elder-${i}`)))
    expect(buckets.size).toBeGreaterThan(1)
  })
})

describe('规则判定：默认关闭', () => {
  it('总开关关闭时忽略全部规则', () => {
    expect(
      resolveRolloutFlag({ enabled: false, percentage: 100, whitelist: ['a'] }, { subjectId: 'a', query: '?twinLoader=1' })
    ).toMatchObject({ enabled: false, reason: 'off' })
  })

  it('开启后按 query / whitelist / percentage 命中', () => {
    expect(resolveRolloutFlag({ enabled: true }, { query: '?twinLoader=1' })).toMatchObject({
      enabled: true,
      reason: 'query'
    })
    expect(resolveRolloutFlag({ enabled: true, whitelist: ['a'] }, { subjectId: 'a', query: '' })).toMatchObject({
      enabled: true,
      reason: 'whitelist'
    })
    expect(resolveRolloutFlag({ enabled: true, percentage: 100 }, { subjectId: 'a', query: '' })).toMatchObject({
      enabled: true,
      reason: 'percentage'
    })
  })

  it('开启但百分比为 0 且未命中白名单时保持关闭', () => {
    expect(resolveRolloutFlag({ enabled: true, percentage: 0 }, { subjectId: 'a', query: '' })).toMatchObject({
      enabled: false,
      reason: 'off'
    })
    expect(resolveRolloutFlag({ enabled: true, percentage: 0 }, {})).toMatchObject({ enabled: false, reason: 'off' })
  })

  it('查询参数只认取值为 1', () => {
    expect(resolveRolloutFlag({ enabled: true }, { query: '?twinLoader=0' }).enabled).toBe(false)
    expect(resolveRolloutFlag({ enabled: true }, { query: '?other=1' }).enabled).toBe(false)
  })
})

describe('构建期注入与参数合法性', () => {
  it('未设置环境变量时与全关默认值一致', () => {
    expect(buildDefaultsFromEnv({})).toMatchObject({ enabled: false, percentage: 0, whitelist: [] })
  })

  it('从 Vite 环境变量注入 enabled / percentage / whitelist / queryKey', () => {
    const defaults = buildDefaultsFromEnv({
      VITE_TWIN_ROLLOUT_ENABLED: 'true',
      VITE_TWIN_ROLLOUT_PERCENT: '5',
      VITE_TWIN_ROLLOUT_WHITELIST: 'elder-1, elder-2 ,,elder-1',
      VITE_TWIN_ROLLOUT_QUERY_KEY: 'twinV2'
    })
    expect(defaults).toMatchObject({
      enabled: true,
      percentage: 5,
      whitelist: ['elder-1', 'elder-2'],
      queryKey: 'twinV2'
    })
  })

  it('非法百分比/开关/白名单回落默认值，不抛异常', () => {
    expect(buildDefaultsFromEnv({ VITE_TWIN_ROLLOUT_PERCENT: 'abc' }).percentage).toBe(0)
    expect(buildDefaultsFromEnv({ VITE_TWIN_ROLLOUT_PERCENT: '150' }).percentage).toBe(100)
    expect(buildDefaultsFromEnv({ VITE_TWIN_ROLLOUT_PERCENT: '-3' }).percentage).toBe(0)
    expect(buildDefaultsFromEnv({ VITE_TWIN_ROLLOUT_PERCENT: '3.7' }).percentage).toBe(4)
    // 只有字符串 'true' 或布尔 true 才开启
    expect(buildDefaultsFromEnv({ VITE_TWIN_ROLLOUT_ENABLED: '1' }).enabled).toBe(false)
    expect(buildDefaultsFromEnv({ VITE_TWIN_ROLLOUT_ENABLED: true }).enabled).toBe(true)
    expect(normalizeRollout({ whitelist: 'not-array' }).whitelist).toEqual([])
    expect(normalizeRollout(null)).toMatchObject({ enabled: false, percentage: 0 })
    expect(normalizeRollout({ queryKey: '   ' }).queryKey).toBe('twinLoader')
  })

  it('运行时 config 覆盖构建期默认值，未知字段被忽略', () => {
    const merged = normalizeRollout({ enabled: true, percentage: 20, extra: 1 })
    expect(merged).toMatchObject({ enabled: true, percentage: 20 })
    expect(merged).not.toHaveProperty('extra')
  })
})

describe('分桶主体：显式 subjectId 与匿名兜底', () => {
  const originalWindow = globalThis.window

  function stubLocalStorage(initial = null) {
    const store = new Map(initial ? [[ANONYMOUS_SUBJECT_KEY, initial]] : [])
    globalThis.window = {
      localStorage: {
        getItem: (k) => (store.has(k) ? store.get(k) : null),
        setItem: (k, v) => store.set(k, String(v))
      }
    }
    return store
  }

  afterEach(() => {
    globalThis.window = originalWindow
  })

  it('优先使用显式 subjectId', () => {
    expect(resolveSubjectKey('elder-1')).toBe('elder-1')
    expect(resolveSubjectKey(123)).toBe('123')
  })

  it('缺失时写入并复用稳定匿名标识', () => {
    const store = stubLocalStorage()
    const first = resolveSubjectKey('')
    const second = resolveSubjectKey(undefined)
    expect(first).toMatch(/^anon-/)
    expect(second).toBe(first)
    expect(store.get(ANONYMOUS_SUBJECT_KEY)).toBe(first)
  })

  it('存储不可用时返回空串，不抛异常', () => {
    globalThis.window = { localStorage: { getItem() { throw new Error('denied') }, setItem() { throw new Error('denied') } } }
    expect(resolveSubjectKey('')).toBe('')
  })

  it('percentage=100 时即使无 subjectId 也全量放行', () => {
    delete globalThis.window
    expect(resolveRolloutFlag({ enabled: true, percentage: 100 }, {})).toMatchObject({
      enabled: true,
      reason: 'percentage'
    })
  })

  it('percentage<100 时按匿名标识稳定命中/不命中', () => {
    stubLocalStorage()
    const context = { query: '' }
    const a = resolveRolloutFlag({ enabled: true, percentage: 50 }, context)
    const b = resolveRolloutFlag({ enabled: true, percentage: 50 }, context)
    expect(a.enabled).toBe(b.enabled)
    expect(a.reason).toBe(b.reason)
  })

  it('非字符串 query 不抛异常', () => {
    expect(resolveRolloutFlag({ enabled: true, percentage: 100 }, { query: null })).toMatchObject({ enabled: true })
    expect(resolveRolloutFlag({ enabled: true, percentage: 100 }, { query: 123 })).toMatchObject({ enabled: true })
  })
})

describe('告警阈值', () => {
  it('成功且不慢不告警', () => {
    expect(evaluateRolloutAlert({ ok: true, elapsedMs: 1000, code: null })).toBeNull()
  })

  it('慢加载告警', () => {
    expect(evaluateRolloutAlert({ ok: true, elapsedMs: ROLLOUT_ALERT_RULES.slowLoadMs + 1 })).toMatchObject({
      level: 'warn',
      rule: 'slowLoad'
    })
  })

  it('严重错误码升级为 error，其余为 warn', () => {
    expect(evaluateRolloutAlert({ ok: false, code: 'TWIN_TIMEOUT' })).toMatchObject({ level: 'error' })
    expect(evaluateRolloutAlert({ ok: false, code: 'TWIN_ABORTED' })).toMatchObject({ level: 'warn' })
  })
})

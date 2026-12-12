/**
 * 外壳轨道（LoaderExtension）灰度规则与告警阈值。
 *
 * 原则：默认关闭。只有显式命中规则（URL 参数 / 白名单 / 百分比）才启用外壳轨，
 * 未命中一律走既有 loadGuardianModel，保证新功能默认不对外暴露。
 *
 * 参数来源（优先级由低到高）：
 *   1) 构建期环境变量（Vite import.meta.env）：VITE_TWIN_ROLLOUT_ENABLED / _PERCENT / _WHITELIST / _QUERY_KEY；
 *   2) 运行时传入的 config（useGuardianTwin 的 options.rollout）。
 * 所有入参都经归一化与合法性校验，非法值回落默认值，不抛异常、不影响既有链路。
 */

/** 匿名用户分桶标识存储键 */
export const ANONYMOUS_SUBJECT_KEY = 'twin_subject_id'

/** 默认灰度配置：全关 */
export const ROLLOUT_DEFAULTS = Object.freeze({
  /** 总开关：false 时任何规则都不生效 */
  enabled: false,
  /** 放量百分比 0~100，按 subjectId 稳定哈希分桶 */
  percentage: 0,
  /** 白名单：命中即启用（优先级高于百分比） */
  whitelist: [],
  /** URL 查询参数名，取 '1' 时强制启用 */
  queryKey: 'twinLoader',
  /** 灰度轨道标识，供埋点区分 */
  track: 'loader'
})

/** 告警阈值：命中即上报，具体处置（继续观察 / 回退开关）由发布流程决定 */
export const ROLLOUT_ALERT_RULES = Object.freeze({
  /** 单次加载耗时超过该值判为慢加载（毫秒） */
  slowLoadMs: 8000,
  /** 视为严重失败的错误码（降级类） */
  severeCodes: ['TWIN_TIMEOUT', 'TWIN_NETWORK', 'TWIN_HTTP_STATUS', 'TWIN_PARSE_FAILED', 'TWIN_PARSE_TIMEOUT', 'TWIN_MODEL_EMPTY']
})

/** 读取构建期环境变量（Vite 注入）；非 Vite 环境返回空对象 */
function readBuildEnv() {
  try {
    return (typeof import.meta !== 'undefined' && import.meta.env) || {}
  } catch {
    return {}
  }
}

/** 仅接受字符串 'true' 作为开启，其余（含 '1'/true 之外的脏值）一律关闭 */
function toEnabled(value) {
  return value === 'true' || value === true
}

/** 百分比归一化：非有限数回落 0，超界夹到 [0,100]，保留两位小数内的整数语义 */
function toPercentage(value) {
  const num = Number(value)
  if (!Number.isFinite(num)) return 0
  return Math.min(100, Math.max(0, Math.round(num)))
}

/** 白名单归一化：仅数组有效，元素转字符串并去空、去重 */
function toWhitelist(value) {
  if (!Array.isArray(value)) return []
  const seen = new Set()
  const list = []
  for (const item of value) {
    if (item === undefined || item === null) continue
    const text = String(item).trim()
    if (!text || seen.has(text)) continue
    seen.add(text)
    list.push(text)
  }
  return list
}

/** 解析构建期环境变量中的白名单：逗号分隔字符串或数组均可 */
function whitelistFromEnv(env) {
  const raw = env.VITE_TWIN_ROLLOUT_WHITELIST
  if (Array.isArray(raw)) return toWhitelist(raw)
  if (typeof raw !== 'string') return []
  return toWhitelist(raw.split(','))
}

/** 查询参数名归一化：非空字符串且去空格，超长回落默认 */
function toQueryKey(value, fallback = ROLLOUT_DEFAULTS.queryKey) {
  if (typeof value !== 'string') return fallback
  const text = value.trim()
  return text && text.length <= 64 ? text : fallback
}

/**
 * 构建期默认配置：由环境变量驱动，字段与 ROLLOUT_DEFAULTS 对齐。
 * 未设置任何变量时与「全关」默认值完全一致。
 */
export function buildDefaultsFromEnv(env = readBuildEnv()) {
  return Object.freeze({
    enabled: toEnabled(env.VITE_TWIN_ROLLOUT_ENABLED),
    percentage: toPercentage(env.VITE_TWIN_ROLLOUT_PERCENT),
    whitelist: whitelistFromEnv(env),
    queryKey: toQueryKey(env.VITE_TWIN_ROLLOUT_QUERY_KEY),
    track: ROLLOUT_DEFAULTS.track
  })
}

/**
 * 归一化灰度配置：以构建期环境变量为底，叠加运行时 config，忽略未声明字段。
 * @param {Object} [config]
 */
export function normalizeRollout(config = {}) {
  const base = buildDefaultsFromEnv()
  const merged = { ...base }
  if (config && typeof config === 'object') {
    for (const key of Object.keys(base)) {
      if (config[key] !== undefined) merged[key] = config[key]
    }
  }
  merged.enabled = toEnabled(merged.enabled)
  merged.percentage = toPercentage(merged.percentage)
  merged.whitelist = toWhitelist(merged.whitelist)
  merged.queryKey = toQueryKey(merged.queryKey, base.queryKey)
  merged.track = typeof merged.track === 'string' && merged.track.trim() ? merged.track.trim() : base.track
  return Object.freeze(merged)
}

/**
 * 稳定哈希：同一 subjectId 多次访问落入同一桶，避免刷新反复切换轨道。
 * @param {string|number} value
 * @returns {number} 0~99
 */
export function bucketOf(value) {
  const text = String(value ?? '')
  let hash = 0
  for (let i = 0; i < text.length; i += 1) {
    hash = (hash * 31 + text.charCodeAt(i)) % 100000
  }
  return hash % 100
}

/**
 * 解析分桶主体：优先显式 subjectId；缺失时使用本地稳定匿名标识，
 * 保证百分比分桶对所有用户生效（否则未登录用户永不命中，全量梯度失效）。
 * @param {string|number} [subjectId]
 * @returns {string} 分桶主体；无法取得时返回空串
 */
export function resolveSubjectKey(subjectId) {
  if (subjectId !== undefined && subjectId !== null && subjectId !== '') {
    return String(subjectId)
  }
  try {
    const store = typeof window !== 'undefined' ? window.localStorage : undefined
    if (!store) return ''
    let id = store.getItem(ANONYMOUS_SUBJECT_KEY)
    if (!id) {
      id = `anon-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`
      store.setItem(ANONYMOUS_SUBJECT_KEY, id)
    }
    return id
  } catch {
    // 隐私模式 / 禁用存储时无法稳定分桶，本次不参与百分比
    return ''
  }
}

/**
 * 解析判定是否启用外壳轨。
 * @param {Object} [rollout] 灰度配置（未归一化也可）
 * @param {Object} [context] { subjectId, query }；query 为 URL 查询串（含 ?）
 * @returns {{enabled: boolean, reason: string, track: string}}
 */
export function resolveRolloutFlag(rollout, context = {}) {
  const config = normalizeRollout(rollout)
  const base = { enabled: false, reason: 'off', track: config.track }
  if (!config.enabled) return base

  // 1. URL 参数强制命中（验收/演示用），优先级最高
  const query = typeof context.query === 'string' ? context.query : ''
  if (query) {
    try {
      if (new URLSearchParams(query.replace(/^\?/, '')).get(config.queryKey) === '1') {
        return { enabled: true, reason: 'query', track: config.track }
      }
    } catch {
      // 查询串非法时忽略该规则，继续后续判定
    }
  }

  const subjectKey = resolveSubjectKey(context.subjectId)
  if (subjectKey && config.whitelist.includes(subjectKey)) {
    return { enabled: true, reason: 'whitelist', track: config.track }
  }

  // 2. 百分比放量：100 直接全量放行；否则按分桶主体稳定命中
  if (config.percentage >= 100) {
    return { enabled: true, reason: 'percentage', track: config.track }
  }
  if (config.percentage > 0 && subjectKey && bucketOf(subjectKey) < config.percentage) {
    return { enabled: true, reason: 'percentage', track: config.track }
  }

  return base
}

/**
 * 依据加载结果评估告警。
 * @param {Object} metric { ok, elapsedMs, code }
 * @param {Object} [rules]
 * @returns {{level: 'warn'|'error', rule: string, message: string}|null}
 */
export function evaluateRolloutAlert(metric, rules = ROLLOUT_ALERT_RULES) {
  if (!metric?.ok) {
    const code = metric?.code || 'UNKNOWN'
    if (Array.isArray(rules.severeCodes) && rules.severeCodes.includes(code)) {
      return {
        level: 'error',
        rule: 'severeCode',
        message: `外壳轨加载失败（${code}），需评估是否回退开关`
      }
    }
    return { level: 'warn', rule: 'loadFailed', message: `外壳轨加载失败（${code}）` }
  }
  const threshold = Number(rules.slowLoadMs)
  if (Number.isFinite(threshold) && Number(metric.elapsedMs) > threshold) {
    return {
      level: 'warn',
      rule: 'slowLoad',
      message: `外壳轨加载耗时 ${metric.elapsedMs}ms，超过阈值 ${threshold}ms`
    }
  }
  return null
}

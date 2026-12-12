import { twinError, twinLog } from '../twinLogger'

/**
 * 数据层：统一「离线预计算序列」与「实时推送」两条通道。
 *
 * 虚拟仿真与数字孪生的差别只在数据来源，效果层不需要感知：
 * - offline：`loadFrames([{ t, value }])` 后按时间 `seek(t)` 取值，支持插值、暂停、倒放；
 * - realtime：`push({ value }, ts)` 增量更新，时间戳更旧的样本直接丢弃（防乱序）。
 *
 * 边界约定：
 * - 非数字、非有限值的样本一律忽略，不写入 NaN；
 * - `seek(t)` 会夹到 `[start, end]`，空序列返回 null；
 * - 两条通道切换时清空状态，避免把仿真时间轴与实时流混在一起。
 */

export const DATA_MODES = ['offline', 'realtime']

export const DEFAULT_DATA_KEY = 'value'

/**
 * 从一帧 / 一条样本里取数值。
 * 兼容三种写法：`{ value }`、`{ [key]: v }`、`{ values: { [key]: v } }`。
 * @returns {number|null}
 */
export function readSample(payload, key = DEFAULT_DATA_KEY) {
  if (payload == null) return null
  if (typeof payload === 'number') return Number.isFinite(payload) ? payload : null
  if (typeof payload !== 'object') return null
  const raw = payload.value ?? payload[key] ?? payload.values?.[key]
  const numeric = typeof raw === 'number' ? raw : Number(raw)
  return Number.isFinite(numeric) ? numeric : null
}

/**
 * 离线序列插值。
 * @param {Array<{ t: number, value: number }>} frames 已按 t 升序
 * @param {number} t
 * @returns {{ t: number, value: number }|null}
 */
export function interpolateFrames(frames, t) {
  if (!Array.isArray(frames) || !frames.length) return null
  const time = Number(t)
  if (!Number.isFinite(time)) return null
  const start = frames[0].t
  const end = frames[frames.length - 1].t
  const clamped = Math.min(Math.max(time, start), end)

  // 二分查找最后一个 t <= clamped 的帧
  let low = 0
  let high = frames.length - 1
  while (low < high) {
    const mid = Math.ceil((low + high) / 2)
    if (frames[mid].t <= clamped) low = mid
    else high = mid - 1
  }
  const left = frames[low]
  if (left.t === clamped || low === frames.length - 1) return { t: clamped, value: left.value }
  const right = frames[low + 1]
  const span = right.t - left.t
  const ratio = span > 0 ? (clamped - left.t) / span : 0
  const value = left.value + (right.value - left.value) * ratio
  return { t: clamped, value }
}

export class DataChannel {
  /**
   * @param {{ mode?: 'offline'|'realtime', key?: string }} [options]
   */
  constructor(options = {}) {
    this.mode = DATA_MODES.includes(options.mode) ? options.mode : 'realtime'
    if (options.mode != null && !DATA_MODES.includes(options.mode)) {
      twinError('effects', `数据通道模式非法：${JSON.stringify(options.mode)}，回退 realtime`, {})
    }
    this.key = typeof options.key === 'string' && options.key ? options.key : DEFAULT_DATA_KEY
    this.frames = []
    this.start = 0
    this.end = 0
    this.value = null
    this.lastTs = null
  }

  /** 时长（秒）：离线序列的 end - start，实时流恒为 0 */
  get duration() {
    return Math.max(0, this.end - this.start)
  }

  /** 是否有可回放的数据 */
  get ready() {
    return this.mode === 'offline' ? this.frames.length > 0 : this.value != null
  }

  /**
   * 切换模式：模式变化时清空状态，避免两类时间语义混用。
   * @param {'offline'|'realtime'} mode
   */
  setMode(mode) {
    if (!DATA_MODES.includes(mode)) {
      twinError('effects', `数据通道模式非法：${JSON.stringify(mode)}，保持 ${this.mode}`, {})
      return this.mode
    }
    if (mode === this.mode) return this.mode
    this.reset()
    this.mode = mode
    twinLog('effects', `数据通道切换为 ${mode}`, {})
    return this.mode
  }

  /**
   * 载入离线序列。非法帧（缺 t 或数值无效）被丢弃，序列按 t 升序排列。
   * @param {Array<{ t: number, value?: number, values?: Record<string, number> }>} [frames]
   * @returns {number} 有效帧数
   */
  loadFrames(frames = []) {
    const list = Array.isArray(frames) ? frames : []
    const normalized = []
    list.forEach((frame) => {
      const t = Number(frame?.t)
      const value = readSample(frame, this.key)
      if (!Number.isFinite(t) || value == null) return
      normalized.push({ t, value })
    })
    normalized.sort((a, b) => a.t - b.t)
    this.frames = normalized
    this.start = normalized.length ? normalized[0].t : 0
    this.end = normalized.length ? normalized[normalized.length - 1].t : 0
    this.value = null
    this.lastTs = null
    if (list.length !== normalized.length) {
      twinError('effects', `离线序列丢弃 ${list.length - normalized.length} 个非法帧`, {
        total: list.length,
        valid: normalized.length
      })
    }
    twinLog('effects', `离线序列已载入 ${normalized.length} 帧`, { start: this.start, end: this.end })
    return normalized.length
  }

  /**
   * 离线取值：夹到序列时间范围内并线性插值。
   * @param {number} t
   * @returns {{ t: number, value: number }|null}
   */
  seek(t) {
    if (this.mode !== 'offline') {
      twinError('effects', 'realtime 模式不支持 seek，请改用 push', {})
      return null
    }
    return interpolateFrames(this.frames, t)
  }

  /**
   * 实时推送：时间戳不递增的样本被丢弃。
   * @param {number|{ value?: number, values?: Record<string, number> }} payload
   * @param {number} [ts] 缺省时按上一次时间戳 +1 递增
   * @returns {boolean} 是否被接受
   */
  push(payload, ts) {
    if (this.mode !== 'realtime') {
      twinError('effects', 'offline 模式不支持 push，请改用 seek', {})
      return false
    }
    const value = readSample(payload, this.key)
    if (value == null) {
      twinError('effects', '实时样本缺少有效数值，已忽略', { payload })
      return false
    }
    const numericTs = Number(ts)
    const nextTs = Number.isFinite(numericTs) ? numericTs : this.lastTs == null ? 0 : this.lastTs + 1
    if (this.lastTs != null && nextTs <= this.lastTs) {
      twinLog('effects', '迟到样本已丢弃', { ts: nextTs, lastTs: this.lastTs })
      return false
    }
    this.value = value
    this.lastTs = nextTs
    return true
  }

  /** 最近一次有效样本；无数据返回 null */
  latest() {
    if (this.lastTs == null) return null
    return { t: this.lastTs, value: this.value }
  }

  /** 清空序列、数值与时间戳 */
  reset() {
    this.frames = []
    this.start = 0
    this.end = 0
    this.value = null
    this.lastTs = null
  }
}
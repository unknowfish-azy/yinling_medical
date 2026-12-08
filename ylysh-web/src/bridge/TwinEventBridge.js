/**
 * 孪生状态唯一入口（V1.0 §6.3）。
 *
 * 红线：组件里禁止直接 `setState('confirmed' | 'emergency')`。
 * 所有状态必须经过这里校验后再交给场景：
 * 1. schema 与枚举校验；
 * 2. confirmed / emergency 必须带 `verified_by_backend=true` 与 `event_id`；
 * 3. 同 `event_id` 去重，避免重复播放同一条事件。
 */

export const TWIN_SCHEMA = 'lingxi.twinState.v1'

export const TWIN_STATES = [
  'idle',
  'listening',
  'thinking',
  'speaking',
  'alert',
  'reminding',
  'confirmed',
  'concerned',
  'emergency'
]

export const TWIN_EXPRESSIONS = ['neutral', 'smile', 'happy', 'concerned', 'alert']

export const TWIN_SCENES = ['home', 'showcase']

const BACKED_STATES = ['confirmed', 'emergency']

export function validateTwinState(next) {
  if (!next || typeof next !== 'object') return { ok: false, reason: '状态为空' }
  if (next.schema && next.schema !== TWIN_SCHEMA) {
    return { ok: false, reason: `schema 不匹配：${next.schema}` }
  }

  const character = next.character
  if (character) {
    if (character.state && !TWIN_STATES.includes(character.state)) {
      return { ok: false, reason: `未知状态：${character.state}` }
    }
    if (character.expression && !TWIN_EXPRESSIONS.includes(character.expression)) {
      return { ok: false, reason: `未知表情：${character.expression}` }
    }
    if (BACKED_STATES.includes(character.state)) {
      if (!character.verified_by_backend) {
        return { ok: false, reason: `${character.state} 缺少 verified_by_backend` }
      }
      if (!next.event_id) {
        return { ok: false, reason: `${character.state} 缺少 event_id` }
      }
    }
  }

  const environment = next.environment
  if (environment?.mode && !TWIN_SCENES.includes(environment.mode)) {
    return { ok: false, reason: `未知场景：${environment.mode}` }
  }

  return { ok: true }
}

/**
 * 校验并提交状态。返回是否被接受；拒绝时给出原因，不抛异常。
 */
export function applyTwinState(next, { seen = null, onValid } = {}) {
  const result = validateTwinState(next)
  if (!result.ok) {
    console.warn('[twin] 状态被拒绝：', result.reason)
    return false
  }
  if (next.event_id && seen instanceof Set) {
    if (seen.has(next.event_id)) return false
    seen.add(next.event_id)
  }
  onValid?.(next)
  return true
}

/**
 * 订阅后端状态流。后端尚未提供 `/api/twin/state/stream` 时返回空关闭函数，
 * 调用方按「无推送」处理，不要阻塞场景初始化。
 */
export function openTwinStream(subjectId, onState) {
  if (typeof EventSource === 'undefined') return () => {}
  const source = new EventSource(`/api/twin/state/stream?subjectId=${encodeURIComponent(subjectId)}`)
  source.onmessage = (event) => {
    try {
      applyTwinState(JSON.parse(event.data), { onValid: onState })
    } catch {
      console.warn('[twin] 状态流数据解析失败')
    }
  }
  return () => source.close()
}

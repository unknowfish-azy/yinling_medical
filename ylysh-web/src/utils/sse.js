import { AGENT_STREAM_EVENT } from '../constants/agentStream'

/**
 * 解析单个 SSE 事件块（事件之间以空行分隔）。
 * @param {string} chunk 形如 "event: delta\ndata: {\"text\":\"你\"}"
 * @returns {{ event: string, data: object } | null} 无 data 行时返回 null
 */
export function parseSseChunk(chunk) {
  let event = 'message'
  const dataLines = []
  String(chunk ?? '')
    .split('\n')
    .forEach((line) => {
      if (line.startsWith('event:')) {
        event = line.slice(6).trim()
      } else if (line.startsWith('data:')) {
        dataLines.push(line.slice(5).trim())
      }
    })
  if (!dataLines.length) return null
  let data = {}
  try {
    data = JSON.parse(dataLines.join('\n'))
  } catch {
    data = {}
  }
  return { event, data }
}

/**
 * 把 SSE 事件分发给页面回调；error 事件抛错交给调用方提示。
 * 未登记的事件直接忽略，与后端 AgentStreamProtocol 的协议门禁保持一致。
 */
export function dispatchSseEvent({ event, data }, handlers = {}) {
  if (event === AGENT_STREAM_EVENT.DELTA) {
    handlers.onDelta?.(data.text || '')
  } else if (event === AGENT_STREAM_EVENT.META) {
    handlers.onMeta?.(data)
  } else if (event === AGENT_STREAM_EVENT.RESET) {
    handlers.onReset?.()
  } else if (event === AGENT_STREAM_EVENT.STEP) {
    handlers.onStep?.(data)
  } else if (event === AGENT_STREAM_EVENT.DONE) {
    handlers.onDone?.(data)
  } else if (event === AGENT_STREAM_EVENT.ERROR) {
    const message = data.message || '智能体暂时不可用'
    const error = new Error(message)
    error.friendlyMessage = message
    throw error
  }
}

/**
 * 智能体流式事件协议 v1（迭代4 I4-001 冻结）。
 * 与后端 com.example.ylysh.agent.stream.AgentStreamProtocol 一一对应：
 * 新增或改名必须两边同时修改，前端只认这里的事件名，不再散落字符串字面量。
 *
 * 事件顺序：meta → (reset → delta* | step*) → evidence? → done；异常时以 error 结束。
 * 终态：done/finishReason=completed、error/finishReason=failed；
 * 客户端 abort 或 60 秒超时视为 cancelled，以连接关闭为结束信号。
 *
 * @typedef {'meta'|'delta'|'reset'|'step'|'evidence'|'done'|'error'} AgentStreamEventName
 * @typedef {'success'|'failed'} AgentStepStatus
 * @typedef {{
 *   tool: string,
 *   title: string,
 *   status: AgentStepStatus,
 *   summary: string,
 *   durationMs: number,
 *   output?: object,
 *   cached?: boolean
 * }} AgentStepRecord
 * @typedef {{ protocol?: string, finishReason?: 'completed'|'failed'|'cancelled' }} AgentStreamEnvelope
 */

/** 协议版本，后端随 meta/done/error 下发 */
export const AGENT_STREAM_PROTOCOL_VERSION = 'v1'

/** 事件名常量 */
export const AGENT_STREAM_EVENT = Object.freeze({
  META: 'meta',
  DELTA: 'delta',
  RESET: 'reset',
  STEP: 'step',
  EVIDENCE: 'evidence',
  DONE: 'done',
  ERROR: 'error'
})

/** 终态事件集合 */
export const AGENT_STREAM_TERMINAL_EVENTS = Object.freeze([
  AGENT_STREAM_EVENT.DONE,
  AGENT_STREAM_EVENT.ERROR
])

/** 是否为本协议登记的事件 */
export function isAgentStreamEvent(event) {
  return Object.values(AGENT_STREAM_EVENT).includes(event)
}

/** 是否为终态事件 */
export function isAgentStreamTerminal(event) {
  return AGENT_STREAM_TERMINAL_EVENTS.includes(event)
}
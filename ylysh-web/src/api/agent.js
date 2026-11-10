import request from './request'

/** 统一解析后端 Result：code!=0 时抛错，交给页面提示 */
function unwrap(response) {
  const body = response?.data ?? {}
  if (body.code !== 0) {
    const error = new Error(body.message || '智能体暂时不可用')
    error.friendlyMessage = body.message
    throw error
  }
  return body.data ?? {}
}

/**
 * 家属端 AI 照护助手：一次问答会返回答复、工具调用轨迹与待确认动作。
 * sessionId 用于多轮记忆，首次可不传，后端会生成并返回。
 */
export async function chatWithAgent({ message, elderId = null, confirmAction = false, sessionId = null }) {
  const response = await request.post('/api/agent/chat', { message, elderId, confirmAction, sessionId })
  return unwrap(response)
}

/** 智能体可用工具清单，用于展示能力边界 */
export async function getAgentTools() {
  const response = await request.get('/api/agent/tools')
  const body = response?.data ?? {}
  return Array.isArray(body.data) ? body.data : []
}

/** 大模型接入状态：供应商、模型、调用次数与最近错误 */
export async function getLlmStatus() {
  const response = await request.get('/api/agent/llm/status')
  return unwrap(response)
}

/** 一键检测大模型接入，返回真实耗时与回复片段 */
export async function testLlm() {
  const response = await request.post('/api/agent/llm/test')
  return unwrap(response)
}

/** 家属端巡检预警列表（近 7 天，待确认优先） */
export async function listAgentAlerts() {
  const response = await request.get('/api/agent/alerts')
  const body = response?.data ?? {}
  return Array.isArray(body.data) ? body.data : []
}

/** 立即巡检：只扫描当前家庭绑定的老人 */
export async function scanAgentAlerts() {
  const response = await request.post('/api/agent/alerts/scan')
  return unwrap(response)
}

/** 确认预警并转社区工单 */
export async function confirmAgentAlert(id) {
  const response = await request.post(`/api/agent/alerts/${id}/confirm`)
  return unwrap(response)
}

/** 忽略预警 */
export async function dismissAgentAlert(id) {
  const response = await request.post(`/api/agent/alerts/${id}/dismiss`)
  return unwrap(response)
}

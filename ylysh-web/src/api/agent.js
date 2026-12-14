import request from './request'
import { API_BASE } from '../config'
import { getToken } from '../utils/auth'
import { dispatchSseEvent, parseSseChunk } from '../utils/sse'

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
 * 家属端照护决策智能体：一次问答会返回答复、工具调用轨迹与待确认动作。
 * sessionId 用于多轮记忆，首次可不传，后端会生成并返回。
 */
export async function chatWithAgent({
  message,
  elderId = null,
  confirmAction = false,
  sessionId = null,
  page = '',
  pageTitle = '',
  role = '',
  pageContext = null,
  signal = null
}) {
  // page/pageTitle 为前端附带的页面上下文，后端据此优先编排当前页面相关的数据工具；
  // pageContext 是当前页面打开的对象 id（planId/caseId/taskId…），支持「把这条改到 8 点」这类指代；
  // role 是智能体角色（safety/adherence/communicate/brief），只影响工具收窄与口吻，不影响数据范围
  const response = await request.post('/api/agent/chat', {
    message,
    elderId,
    confirmAction,
    sessionId,
    page,
    pageTitle,
    role,
    pageContext: pageContext || {}
  }, { signal })
  return unwrap(response)
}

/**
 * 语音指令：浏览器识别出文本后交给服务端统一理解与执行。
 * 返回结构与 /chat 对齐，额外带 kind / spoken / voice（命中意图）与 navigation（语音导航）。
 */
export async function voiceCommand({
  text,
  elderId = null,
  confirm = false,
  sessionId = null,
  page = '',
  pageTitle = '',
  role = '',
  pageContext = null,
  signal = null
}) {
  const response = await request.post('/api/agent/voice/command', {
    text,
    elderId,
    confirm,
    sessionId,
    page,
    pageTitle,
    role,
    pageContext: pageContext || {}
  }, { signal })
  return unwrap(response)
}

/** 语音目录：页面导航 + 各业务域示例句 + 全部已注册工具的通用说法 */
export async function getVoiceCatalog() {
  const response = await request.get('/api/agent/voice/catalog')
  return unwrap(response)
}

/** 语音能力状态：云端 ASR/TTS 是否配置、唤醒词与当前降级模式 */
export async function getVoiceStatus() {
  const response = await request.get('/api/agent/voice/status')
  return unwrap(response)
}

/**
 * 对话内图片识别：kind=box 药盒 / report 检查报告。
 * 只做识别与指标整理，不落病例；云端 OCR 不可用时后端返回 degraded=true 的提示。
 */
export async function recognizeAgentImage(form) {
  const response = await request.post('/api/agent/image', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 30000
  })
  return unwrap(response)
}

/** 角色清单：模式切换条用，带每个角色的名称、说明与快捷问题 */
export async function getAgentRoles() {
  const response = await request.get('/api/agent/roles')
  return unwrap(response)
}

/**
 * 数字人形象配置：名称、形象、音色、唤醒词与欢迎语模板。
 * 前端启动时读一次，避免名称与唤醒词前后端各写一份。
 */
export async function getAgentPersona() {
  const response = await request.get('/api/agent/persona')
  return unwrap(response)
}

/**
 * 流式问答：使用 fetch 读取 text/event-stream，逐段回调。
 * 事件：meta / delta / reset / done / error。
 * 返回 { abort } 便于页面在卸载或重新提问时中断连接。
 */
export function streamChatWithAgent(payload, handlers = {}) {
  const controller = new AbortController()
  const token = getToken()
  const run = async () => {
    const response = await fetch(`${API_BASE}/api/agent/chat/stream`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream',
        ...(token ? { Authorization: `Bearer ${token}` } : {})
      },
      body: JSON.stringify(payload),
      signal: controller.signal
    })
    if (!response.ok) {
      const error = new Error('流式问答请求失败')
      error.friendlyMessage = response.status === 401
        ? '登录已过期，请重新登录'
        : '智能助手暂时不可用'
      throw error
    }
    if (!response.body) {
      throw new Error('当前浏览器不支持流式响应')
    }
    const reader = response.body.getReader()
    const decoder = new TextDecoder('utf-8')
    let buffer = ''
    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n')
      let boundary = buffer.indexOf('\n\n')
      while (boundary >= 0) {
        const chunk = buffer.slice(0, boundary)
        buffer = buffer.slice(boundary + 2)
        const parsed = parseSseChunk(chunk)
        if (parsed) dispatchSseEvent(parsed, handlers)
        boundary = buffer.indexOf('\n\n')
      }
    }
  }
  return { abort: () => controller.abort(), done: run() }
}

/** 短文本语音合成：优先复用后端缓存，失败时前端降级浏览器语音 */
export async function synthesizeSpeech(text) {
  const response = await request.post('/api/agent/tts', { text }, { timeout: 20000 })
  const body = response?.data ?? {}
  return body?.data ?? {}
}

/** 回答反馈：连同回答通道与工具轨迹一起落库，作为智能体评测与回归样本 */
export async function submitAgentFeedback({
  rating,
  elderId = null,
  question = '',
  answer = '',
  sessionId = '',
  provider = '',
  steps = []
}) {
  const response = await request.post('/api/agent/feedback', {
    rating,
    elderId,
    question,
    answer,
    sessionId,
    provider,
    steps
  })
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

/** 家属端巡检预警列表（近 7 天，待确认优先），可按老人过滤 */
export async function listAgentAlerts(elderId = null) {
  const response = await request.get('/api/agent/alerts', {
    params: elderId ? { elderId } : undefined
  })
  const body = response?.data ?? {}
  return Array.isArray(body.data) ? body.data : []
}

/** 立即巡检：只扫描当前家庭绑定的老人，可按 elderId 限定范围 */
export async function scanAgentAlerts(elderId = null) {
  const response = await request.post('/api/agent/alerts/scan', { elderId })
  return unwrap(response)
}

/** 待确认操作列表：刷新页面后仍可继续处理 */
export async function listPendingActions() {
  const response = await request.get('/api/agent/pending')
  const body = response?.data ?? {}
  return Array.isArray(body.data) ? body.data : []
}

/** 确认并执行待办写操作，服务端按 id 原子领取，重复调用只执行一次 */
export async function confirmPendingAction(id, secondConfirm = false) {
  const response = await request.post(`/api/agent/pending/${id}/confirm`, { secondConfirm })
  return unwrap(response)
}

/** 忽略待办写操作 */
export async function dismissPendingAction(id) {
  const response = await request.post(`/api/agent/pending/${id}/dismiss`)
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

/**
 * 主动对话：巡检命中风险后，系统先开口的那几句。
 * 返回 { unread: [...], count }，unread 里每条都带 content、facts 与快捷回复 suggestions。
 */
export async function listProactiveDialogs() {
  const response = await request.get('/api/agent/proactive')
  const body = response?.data ?? {}
  const data = body.data ?? {}
  return {
    unread: Array.isArray(data.unread) ? data.unread : [],
    count: data.count ?? 0
  }
}

/** 主动对话历史（含已读/已回复），用于回看系统什么时候找过你 */
export async function listProactiveHistory(limit = 10) {
  const response = await request.get('/api/agent/proactive/recent', { params: { limit } })
  const body = response?.data ?? {}
  return Array.isArray(body.data) ? body.data : []
}

/** 已读：家属看到开场白后调用，避免同一句话反复弹 */
export async function markProactiveRead(id) {
  const response = await request.post(`/api/agent/proactive/${id}/read`)
  return unwrap(response)
}

/** 已回复：点了快捷回复或自己打字后调用，答案仍由 /chat 正常生成 */
export async function markProactiveReplied(id) {
  const response = await request.post(`/api/agent/proactive/${id}/reply`)
  return unwrap(response)
}

/** 忽略这条主动提醒 */
export async function dismissProactiveDialog(id) {
  const response = await request.post(`/api/agent/proactive/${id}/dismiss`)
  return unwrap(response)
}

/**
 * 智能体轨迹质量报告：计划覆盖率、漏查、事实通过率、超长率、越界断言、P95 耗时。
 * 指标由后端 AgentTrajectoryScorer 自评，不依赖金标问法，因此任何历史轨迹都能算。
 */
export async function getTrajectoryReport(days = 7) {
  const response = await request.get('/api/agent/trajectory/report', { params: { days } })
  return unwrap(response)
}

/** 轨迹明细：人工抽检时对照「问了什么、调了哪些工具、答复多长」 */
export async function getTrajectoryRecent(limit = 20) {
  const response = await request.get('/api/agent/trajectory/recent', { params: { limit } })
  const body = response?.data ?? {}
  return Array.isArray(body.data) ? body.data : []
}

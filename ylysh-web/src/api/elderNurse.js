import request from './request'

// GET /api/elder/nurse/context
// 数字健康助手首屏情境：问候、今日进度、下一顿、连续天数、未读留言与快捷指令
export async function getNurseContext() {
  const response = await request.get('/api/elder/nurse/context')
  return response?.data?.data ?? {}
}

// POST /api/elder/nurse/chat
// 一次对话：后端按本地意图规则识别，返回 { intent, reply, escalateLevel, actions, interactionId }
export async function nurseChat(message, sessionId) {
  const response = await request.post('/api/elder/nurse/chat', { message, sessionId })
  return response?.data?.data ?? {}
}

// POST /api/elder/nurse/snooze
export async function snoozeNurseReminder(recordId, minutes = 10) {
  const response = await request.post('/api/elder/nurse/snooze', { recordId, minutes })
  return response?.data?.data ?? {}
}

// POST /api/elder/nurse/skip
export async function skipNurseReminder(recordId, reason, idempotencyKey = '') {
  const response = await request.post('/api/elder/nurse/skip', { recordId, reason, idempotencyKey })
  return response?.data?.data ?? {}
}

// POST /api/elder/nurse/follow-up
// 用药后随访：uncomfortable=true 时后端会通知家属
export async function followUpNurse(recordId, uncomfortable, feeling) {
  const response = await request.post('/api/elder/nurse/follow-up', {
    recordId,
    uncomfortable,
    feeling
  })
  return response?.data?.data ?? {}
}

// POST /api/elder/nurse/feedback
export async function nurseFeedback(interactionId, rating) {
  await request.post('/api/elder/nurse/feedback', { interactionId, rating })
}

// GET /api/elder/nurse/messages
// 亲情留言：读取最近 5 条并标记已读
export async function getElderMessages() {
  const response = await request.get('/api/elder/nurse/messages')
  return response?.data?.data ?? { items: [], count: 0 }
}

// GET /api/family/messages
export async function getFamilyMessages(elderId) {
  const response = await request.get('/api/family/messages', {
    params: elderId ? { elderId } : {}
  })
  return response?.data?.data ?? []
}

// POST /api/family/messages
export async function leaveFamilyMessage(elderId, content) {
  await request.post('/api/family/messages', { elderId, content })
}

// GET /api/statistics/nurse
export async function getNurseStats(days = 30) {
  const response = await request.get('/api/statistics/nurse', { params: { days } })
  return response?.data?.data ?? {}
}

import request from './request'

/**
 * 家属主动照护扩展接口：提醒、体征、复诊、照护者负担、就医随身包。
 * 统一在这里解包 Result，页面只关心业务数据与错误文案。
 */
function unwrap(response) {
  const body = response?.data ?? {}
  if (body.code !== 0) {
    const error = new Error(body.message || '请求失败')
    error.friendlyMessage = body.message
    throw error
  }
  return body.data
}

/** 发起「提醒吃药」：老人端数字健康助手朗读，确认后回执 */
export async function createReminder(payload) {
  return unwrap(await request.post('/api/family/reminders', payload))
}

/** 提醒记录（含待确认与已确认） */
export async function getReminders(elderId, limit = 20) {
  return unwrap(await request.get('/api/family/reminders', {
    params: { elderId, limit }
  })) ?? []
}

/** 录入体征 */
export async function createVital(payload) {
  return unwrap(await request.post('/api/family/vitals', payload))
}

/** 体征明细 */
export async function getVitals(elderId, { type = null, days = 30 } = {}) {
  const params = { elderId, days }
  if (type) params.type = type
  return unwrap(await request.get('/api/family/vitals', { params })) ?? []
}

/** 体征汇总与趋势点 */
export async function getVitalSummary(elderId, days = 30) {
  return unwrap(await request.get('/api/family/vitals/summary', {
    params: { elderId, days }
  })) ?? { types: [] }
}

/** 删除一条体征 */
export async function deleteVital(id) {
  return unwrap(await request.delete(`/api/family/vitals/${id}`))
}

/** 新建复诊日程 */
export async function createFollowUp(payload) {
  return unwrap(await request.post('/api/family/follow-ups', payload))
}

/** 复诊日程列表 */
export async function getFollowUps(elderId) {
  return unwrap(await request.get('/api/family/follow-ups', { params: { elderId } })) ?? []
}

/** 更新复诊日程：改期、完成、取消 */
export async function updateFollowUp(id, payload) {
  return unwrap(await request.put(`/api/family/follow-ups/${id}`, payload))
}

/** 删除复诊日程 */
export async function deleteFollowUp(id) {
  return unwrap(await request.delete(`/api/family/follow-ups/${id}`))
}

/** 照护者负担量表题目与选项 */
export async function getCaregiverQuestions() {
  return unwrap(await request.get('/api/family/caregiver-assessments/questions')) ?? {}
}

/** 提交照护者负担评估 */
export async function submitCaregiverAssessment(payload) {
  return unwrap(await request.post('/api/family/caregiver-assessments', payload))
}

/** 当前账号的历史评估 */
export async function getCaregiverHistory({ elderId = null, limit = 10 } = {}) {
  const params = { limit }
  if (elderId) params.elderId = elderId
  return unwrap(await request.get('/api/family/caregiver-assessments', { params })) ?? []
}

/** 就医随身包聚合数据 */
export async function getTravelPack(elderId) {
  return unwrap(await request.get('/api/family/travel-pack', { params: { elderId } })) ?? {}
}

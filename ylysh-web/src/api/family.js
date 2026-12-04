import request from './request'

function unwrap(response) {
  const body = response?.data ?? {}
  if (body.code !== 0) {
    const error = new Error(body.message || '请求失败')
    error.friendlyMessage = body.message
    throw error
  }
  return body.data
}

/** 我已绑定的老人 */
export async function getMyElders() {
  return unwrap(await request.get('/api/family/elders')) ?? []
}

/** 凭绑定码申请绑定老人，返回 { status, message, elderId, elderName } */
export async function bindByCode(bindCode, relation = '家属') {
  return unwrap(await request.post('/api/family/elders/bind-by-code', { bindCode, relation }))
}

/** 老人家庭成员（含待确认与解绑冷静期） */
export async function getMembers(elderId) {
  return unwrap(await request.get(`/api/family/elders/${elderId}/members`)) ?? []
}

/** 待主联系人确认的申请 */
export async function getPendingBindings(elderId) {
  return unwrap(await request.get(`/api/family/elders/${elderId}/pending`)) ?? []
}

export async function approveBinding(elderId, userId) {
  return unwrap(await request.post(`/api/family/elders/${elderId}/pending/${userId}/approve`))
}

export async function rejectBinding(elderId, userId) {
  return unwrap(await request.delete(`/api/family/elders/${elderId}/pending/${userId}`))
}

/** 调整成员角色、紧急联系人优先级、值班状态 */
export async function updateMember(elderId, userId, payload) {
  return unwrap(await request.put(`/api/family/elders/${elderId}/members/${userId}`, payload))
}

export async function removeMember(elderId, userId) {
  return unwrap(await request.delete(`/api/family/elders/${elderId}/members/${userId}`))
}

export async function transferPrimary(elderId, userId) {
  return unwrap(await request.post(`/api/family/elders/${elderId}/transfer-primary`, { userId }))
}

/** 申请解绑：进入 24 小时冷静期 */
export async function requestUnbind(elderId) {
  return unwrap(await request.post(`/api/family/elders/${elderId}/unbind-request`))
}

/** 撤销解绑申请 */
export async function cancelUnbind(elderId) {
  return unwrap(await request.delete(`/api/family/elders/${elderId}/unbind-request`))
}

/** 主联系人查看绑定码，用于邀请其他家属 */
export async function getBindCode(elderId) {
  return unwrap(await request.get(`/api/family/elders/${elderId}/bind-code`))
}

/** 待我确认的绑定申请总数 */
export async function getPendingCount() {
  const data = unwrap(await request.get('/api/family/elders/pending-count'))
  return Number(data?.count) || 0
}

/**
 * 家属端上下文聚合：计划 / 呼救 / 漏服 / 待审批一次取齐。
 * signal 用于组件卸载或切换老人时取消上一次请求，避免旧数据回写。
 */
export async function getFamilyContext(elderId, { signal } = {}) {
  const params = elderId ? { elderId } : {}
  const data = unwrap(await request.get('/api/family/context', { params, signal, silentError: true }))
  return {
    elderId: data?.elderId ?? null,
    plans: Array.isArray(data?.plans) ? data.plans : [],
    sosCount: Number(data?.sosCount) || 0,
    severeCount: Number(data?.severeCount) || 0,
    pendingCount: Number(data?.pendingCount) || 0
  }
}

/** 绑定老人的社区关怀工单 */
export async function getFamilyCommunityOrders(limit = 30) {
  return unwrap(await request.get('/api/family/community-orders', { params: { limit } })) ?? []
}

/** 社区工单处理时间线 */
export async function getFamilyCommunityOrderTimeline(id) {
  return unwrap(await request.get(`/api/family/community-orders/${id}/timeline`)) ?? []
}

/** 回访确认：confirmStatus 1-已确认，2-有异议 */
export async function confirmCommunityOrder(id, confirmStatus, remark) {
  return unwrap(await request.post(`/api/family/community-orders/${id}/confirm`, { confirmStatus, remark }))
}

/** 与社区的沟通会话 */
export async function getFamilyCareMessages(elderId, limit = 100) {
  return unwrap(await request.get(`/api/family/care/elders/${elderId}/messages`, {
    params: { limit }
  })) ?? {}
}

/** 家属回复社区 */
export async function sendFamilyCareMessage(elderId, content, orderId = null) {
  return unwrap(await request.post(`/api/family/care/elders/${elderId}/messages`, {
    content,
    orderId
  }))
}

/** 家属侧已读 */
export async function readFamilyCareMessages(elderId) {
  return unwrap(await request.post(`/api/family/care/elders/${elderId}/messages/read`)) ?? {}
}

/** 社区上门留痕（含照片 id，照片另行走 blob 拉取） */
export async function getFamilyVisitEvidence(elderId, limit = 20) {
  return unwrap(await request.get(`/api/family/care/elders/${elderId}/evidence`, {
    params: { limit }
  })) ?? []
}

/** 上门照片：需带家属 token，用 blob */
export async function getFamilyVisitPhoto(evidenceId) {
  const response = await request.get(`/api/family/care/evidence/${evidenceId}/file`, {
    responseType: 'blob'
  })
  return response?.data
}

import request from './request'

/** 安全审计日志：最近敏感操作记录，可按动作关键字过滤 */
export async function getAuditLogs({ action = '', limit = 50 } = {}) {
  const response = await request.get('/api/audit/list', {
    params: { action: action || undefined, limit }
  })
  const body = response?.data ?? {}
  if (body?.code !== 0) {
    throw new Error(body?.message || '查询审计日志失败')
  }
  return body?.data ?? []
}

/** 谁访问过我父母的数据：他人对已绑定老人发起的敏感操作 */
export async function getElderAccessLogs({ elderId, limit = 50 } = {}) {
  const response = await request.get('/api/audit/elder-access', {
    params: { ...(elderId ? { elderId } : {}), limit }
  })
  const body = response?.data ?? {}
  if (body?.code !== 0) {
    throw new Error(body?.message || '查询家人访问记录失败')
  }
  return body?.data ?? []
}

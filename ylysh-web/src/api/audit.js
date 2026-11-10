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

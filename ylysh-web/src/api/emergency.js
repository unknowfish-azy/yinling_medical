import request from './request'

// POST /api/emergency/sos
// 老人端 / 设备端触发呼救，后端已放行，无需 token；返回新事件 id
// extra.clientEventId：离线补发幂等 id；extra.occurredAt：原始呼救时间（yyyy-MM-dd HH:mm:ss）
export async function triggerSos(elderlyName, elderId, extra = {}) {
  const payload = {
    elderlyName,
    elderId,
    eventType: 'SOS'
  }
  if (extra.clientEventId) payload.clientEventId = extra.clientEventId
  if (extra.occurredAt) payload.createTime = extra.occurredAt
  const response = await request.post('/api/emergency/sos', payload)
  return response?.data ?? {}
}

// GET /api/emergency/list?status=
// 家属端呼救事件列表，status 为空时返回全部；silent 用于轮询时静默失败
export async function getEmergencyList(status, { silent = false } = {}) {
  const params = status === undefined || status === null || status === '' ? {} : { status }
  const response = await request.get('/api/emergency/list', { params, silentError: silent })
  const body = response?.data ?? {}
  const data = body?.data ?? body
  return Array.isArray(data) ? data : []
}

// POST /api/emergency/{id}/handle
// 家属端把事件标记为已处理，可附带处理备注，后端写入处理人与处理时间
export async function handleEmergency(id, remark = '') {
  const response = await request.post(`/api/emergency/${id}/handle`, { remark })
  return response?.data ?? {}
}

// POST /api/emergency/{id}/ack
// 家属端点击「我已知晓」：记录已读时间，3 分钟内未处理会自动升级第二联系人
export async function ackEmergency(id) {
  const response = await request.post(`/api/emergency/${id}/ack`)
  return response?.data ?? {}
}

import request from './request'

function unwrap(response) {
  const body = response?.data ?? {}
  if (body.code !== 0) {
    const error = new Error(body.message || '通知服务暂时不可用')
    error.friendlyMessage = body.message
    throw error
  }
  return body.data
}

/** 当前家属的通知偏好 */
export async function getNotifyPreference() {
  return unwrap(await request.get('/api/notify/preference'))
}

/** 保存通知偏好，channels 由页面数组拼成逗号分隔字符串 */
export async function saveNotifyPreference(payload) {
  return unwrap(await request.put('/api/notify/preference', payload))
}

/** 立即发送一条测试通知，返回各通道结果 */
export async function testNotify() {
  const data = unwrap(await request.post('/api/notify/test'))
  return Array.isArray(data) ? data : []
}

/** 最近通知发送记录 */
export async function getNotifyLogs(limit = 20) {
  const data = unwrap(await request.get('/api/notify/logs', { params: { limit } }))
  return Array.isArray(data) ? data : []
}

/** 通知收件箱：按业务键聚合，带家属回执状态 */
export async function getNotifyInbox({ limit = 30, unread = false } = {}) {
  const data = unwrap(await request.get('/api/notify/inbox', { params: { limit, unread } }))
  return Array.isArray(data) ? data : []
}

/** 未回执通知数量 */
export async function getUnreadNotifyCount() {
  const data = unwrap(await request.get('/api/notify/unread-count'))
  return Number(data?.count) || 0
}

/** 确认某条通知已知晓 */
export async function ackNotify(id) {
  return unwrap(await request.post(`/api/notify/${id}/ack`))
}

/** 一键确认全部未读通知 */
export async function ackAllNotify() {
  return unwrap(await request.post('/api/notify/ack-all'))
}

/** 当前家属的通知路由：首次访问后端会自动补齐默认路由 */
export async function getNotifyRoutes() {
  const data = unwrap(await request.get('/api/notify/routes'))
  return Array.isArray(data) ? data : []
}

/** 新增（不传 id）或修改（传 id）通知路由 */
export async function saveNotifyRoute(payload) {
  return unwrap(await request.post('/api/notify/routes', payload))
}

/** 删除通知路由 */
export async function deleteNotifyRoute(id) {
  return unwrap(await request.delete(`/api/notify/routes/${id}`))
}

/** 路由诊断预览：只读，不会真正发送 */
export async function previewNotifyRouting(payload) {
  const data = unwrap(await request.post('/api/notify/preview', payload))
  return data || {}
}

/** 近 7 天通知链路诊断 */
export async function getNotifyDiagnose() {
  const data = unwrap(await request.get('/api/notify/diagnose'))
  return data || {}
}

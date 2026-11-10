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

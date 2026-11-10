import request from './request'

// POST /api/avatar/broadcast
// 老人端数字人播报：type=remind（用药提醒）/ comfort（紧急安抚）/ custom（自定义文案）
// 返回 { text, audioBase64, mime, fallback }，audioBase64 为空时前端降级浏览器 TTS
export async function broadcastAvatar(type = 'remind', text = '') {
  const response = await request.post(
    '/api/avatar/broadcast',
    { type, text },
    { timeout: 30000 }
  )
  const body = response?.data ?? {}
  return body?.data ?? {}
}

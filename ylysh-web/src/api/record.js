import request from './request'
import { USE_MOCK } from '../config'
import { mockApi } from '../mock'

// GET http://localhost:8080/api/record/alerts?page=&size=
// 家属端异常预警列表：服务端分页，返回 { list, total, elderCount }
export async function getAlertList({ page = 1, size = 10 } = {}) {
  const response = USE_MOCK
    ? await mockApi.listAlerts()
    : await request.get('/api/record/alerts', { params: { page, size } })
  const body = response?.data ?? {}
  const data = body?.data ?? {}
  // mock 直接返回数组，真实接口返回分页对象
  if (Array.isArray(data)) {
    return { list: data, total: data.length, elderCount: new Set(data.map((item) => item.elderId)).size }
  }
  return {
    list: Array.isArray(data.records) ? data.records : [],
    total: Number(data.total) || 0,
    elderCount: Number(data.elderCount) || 0
  }
}

// GET http://localhost:8080/api/record/list?page=&size=&status=&keyword=
// 家属端用药记录列表：服务端分页，返回 { list, total, stats }
export async function getRecordList({ page = 1, size = 10, status = '', keyword = '', elderId } = {}) {
  const params = { page, size }
  if (status !== '' && status !== null && status !== undefined) params.status = status
  if (keyword) params.keyword = keyword
  if (elderId) params.elderId = elderId
  const response = await request.get('/api/record/list', { params })
  const body = response?.data ?? {}
  const data = body?.data ?? {}
  return {
    list: Array.isArray(data.records) ? data.records : [],
    total: Number(data.total) || 0,
    stats: data.stats || { severe: 0, suspected: 0 }
  }
}

// GET http://localhost:8080/api/record/pending
// 老人身份取自老人端 token，返回该老人最近一条"待确认"的语音记录，没有则返回 null
export async function getPendingRecord(silent = false) {
  const response = await request.get('/api/record/pending', { silentError: silent })
  const body = response?.data ?? {}
  return body?.data ?? null
}

// POST http://localhost:8080/api/voice/confirm
// 上传老人确认录音（可选同时上传服药照片），后端返回 { code, message, data }，code=0 表示确认成功
export async function confirmVoice(voiceRecordId, audioBlob, photoBlob, silent = false, idempotencyKey = '') {
  const form = new FormData()
  form.append('voiceRecordId', voiceRecordId)
  form.append('file', audioBlob, 'confirm.wav')
  if (photoBlob) {
    form.append('photo', photoBlob, 'evidence.jpg')
  }
  if (idempotencyKey) {
    form.append('idempotencyKey', idempotencyKey)
  }
  const response = await request.post('/api/voice/confirm', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 30000,
    silentError: silent
  })
  return response?.data ?? {}
}

// POST http://localhost:8080/api/voice/confirm-text
// 浏览器语音指令识别到「吃了 / 吃药了 / 服了」后直接提交文本，后端复用同一套确认判定
export async function confirmVoiceText(voiceRecordId, text, silent = false, idempotencyKey = '') {
  const response = await request.post(
    '/api/voice/confirm-text',
    { voiceRecordId, text, idempotencyKey },
    { silentError: silent }
  )
  return response?.data ?? {}
}

// POST /api/voice/undo
// 确认后 2 分钟内、未被家属核验时撤销本次打卡；重复调用返回一致结果
export async function undoVoiceConfirm(voiceRecordId) {
  const response = await request.post('/api/voice/undo', { voiceRecordId })
  return response?.data ?? {}
}

// POST /api/voice/asr
// 不支持 Web Speech API 的浏览器按住说话：上传 WAV，后端用华为云 SIS 转成文本
export async function recognizeSpeech(audioBlob) {
  const form = new FormData()
  form.append('file', audioBlob, 'speech.wav')
  const response = await request.post('/api/voice/asr', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 30000
  })
  const body = response?.data ?? {}
  const data = body?.data ?? {}
  return String(data.text || '').trim()
}

// GET /api/record/{id}/photo
// 家属端查看服药现场照片，返回 Blob（需带家属 token，故用 blob 请求）
export async function getRecordPhoto(id) {
  const response = await request.get(`/api/record/${id}/photo`, {
    responseType: 'blob'
  })
  return response?.data
}

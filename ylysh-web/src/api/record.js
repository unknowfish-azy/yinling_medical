import request from './request'
import { USE_MOCK } from '../config'
import { mockApi } from '../mock'

function toList(response) {
  const body = response?.data ?? response
  const data = body?.data ?? body
  if (Array.isArray(data)) return data
  if (Array.isArray(data?.records)) return data.records
  if (Array.isArray(data?.list)) return data.list
  return []
}

// GET http://localhost:8080/api/record/alerts
export async function getAlertList() {
  const response = USE_MOCK
    ? await mockApi.listAlerts()
    : await request.get('/api/record/alerts')
  return toList(response)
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
export async function getPendingRecord() {
  const response = await request.get('/api/record/pending')
  const body = response?.data ?? {}
  return body?.data ?? null
}

// POST http://localhost:8080/api/voice/confirm
// 上传老人确认录音（可选同时上传服药照片），后端返回 { code, message, data }，code=0 表示确认成功
export async function confirmVoice(voiceRecordId, audioBlob, photoBlob, silent = false) {
  const form = new FormData()
  form.append('voiceRecordId', voiceRecordId)
  form.append('file', audioBlob, 'confirm.wav')
  if (photoBlob) {
    form.append('photo', photoBlob, 'evidence.jpg')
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
export async function confirmVoiceText(voiceRecordId, text, silent = false) {
  const response = await request.post(
    '/api/voice/confirm-text',
    { voiceRecordId, text },
    { silentError: silent }
  )
  return response?.data ?? {}
}

// GET /api/record/{id}/photo
// 家属端查看服药现场照片，返回 Blob（需带家属 token，故用 blob 请求）
export async function getRecordPhoto(id) {
  const response = await request.get(`/api/record/${id}/photo`, {
    responseType: 'blob'
  })
  return response?.data
}

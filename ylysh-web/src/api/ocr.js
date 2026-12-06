import request from './request'

/** 上传药盒图片，后端落库识别任务并返回字段确认明细 */
export async function recognizeDrugBox(file, elderId) {
  const formData = new FormData()
  formData.append('file', file)
  const response = await request.post('/api/ocr/recognize', formData, {
    params: { elderId },
    timeout: 30000
  })
  return response?.data?.data ?? null
}

/** 识别任务详情 */
export async function getOcrRecognition(recognitionId) {
  const response = await request.get(`/api/ocr/recognitions/${recognitionId}`)
  return response?.data?.data ?? null
}

/** 待人工确认队列 */
export async function getPendingOcrRecognitions(elderId) {
  const response = await request.get('/api/ocr/recognitions/pending', { params: { elderId } })
  const data = response?.data?.data
  return Array.isArray(data) ? data : []
}

/** 逐字段确认：correctedValue 为空表示接受 OCR 值，reject 表示驳回 */
export async function confirmOcrRecognition(recognitionId, decisions) {
  const response = await request.post(
    `/api/ocr/recognitions/${recognitionId}/confirm`,
    decisions
  )
  return response?.data?.data ?? null
}

/** 药名标准化：返回 STANDARDIZED / UNSTANDARDIZED 与来源 */
export async function normalizeMedication(name) {
  const response = await request.post('/api/medications/normalize', { name })
  return response?.data?.data ?? null
}
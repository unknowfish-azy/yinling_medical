import request from './request'

// POST /api/evidence/verify
// 上传服药照片，OCR 识别药名并与用药计划比对，返回核验结论
export async function verifyEvidence(voiceRecordId, photo, silent = false) {
  const form = new FormData()
  form.append('voiceRecordId', voiceRecordId)
  form.append('photo', photo, `evidence-${Date.now()}.jpg`)
  const response = await request.post('/api/evidence/verify', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 30000,
    silentError: silent
  })
  return response?.data?.data ?? {}
}

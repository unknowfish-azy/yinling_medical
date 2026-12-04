import request from '../api/request'

/** 兼容后端可能的返回结构：纯字符串 / { data: '文本' } / { text: '文本' } */
function extractOcrText(payload, depth = 0) {
  if (!payload || depth > 3) return ''
  if (typeof payload === 'string') return payload.trim()
  if (typeof payload.text === 'string') return payload.text.trim()
  if (typeof payload.medicineName === 'string') return payload.medicineName.trim()
  return extractOcrText(payload.data, depth + 1)
}

/** 上传药盒图片到 /api/ocr，返回识别出的文字 */
export async function recognizeMedicineBox(file) {
  const formData = new FormData()
  formData.append('file', file)
  const response = await request.post('/api/ocr', formData, { timeout: 30000 })
  return extractOcrText(response?.data)
}

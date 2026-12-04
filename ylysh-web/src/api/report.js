import request from './request'

// GET /api/report/weekly?elderId=
// 家属端近 7 天健康周报：用药统计、风险解读、用药计划与社区干预
export async function getWeeklyReport(elderId) {
  const response = await request.get('/api/report/weekly', {
    params: elderId ? { elderId } : {}
  })
  const body = response?.data ?? {}
  if (body?.code !== 0) {
    throw new Error(body?.message || '周报生成失败')
  }
  return body?.data ?? {}
}

// GET /api/report/medical?elderId=&days=30
// 就诊报告：用药清单、依从率、异常事件与风险提示，可打印或另存 PDF
export async function getMedicalReport(elderId, days = 30) {
  const response = await request.get('/api/report/medical', {
    params: { ...(elderId ? { elderId } : {}), days }
  })
  const body = response?.data ?? {}
  if (body?.code !== 0) {
    throw new Error(body?.message || '就诊报告生成失败')
  }
  return body?.data ?? {}
}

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

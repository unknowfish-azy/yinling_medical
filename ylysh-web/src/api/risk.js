import request from './request'

// GET /api/risk/prediction
// 家属端 AI 用药风险预测：返回 overall（风险最高的老人）与 elders 明细
export async function getRiskPrediction() {
  const response = await request.get('/api/risk/prediction')
  const body = response?.data ?? {}
  return body?.data ?? {}
}

// POST /api/risk/elder/{elderId}/work-order
// 高风险老人一键转社区工单，复用自动派单与 SLA
export async function createRiskWorkOrder(elderId) {
  const response = await request.post(`/api/risk/elder/${elderId}/work-order`)
  const body = response?.data ?? {}
  if (body?.code !== 0) {
    throw new Error(body?.message || '转工单失败')
  }
  return body?.data ?? {}
}

import request from './request'
import { USE_MOCK } from '../config'
import { mockApi } from '../mock'

// 兼容后端常见返回结构：{ data: [] } / { data: { records: [] } } / { data: { list: [] } } / []
function toList(response) {
  const body = response?.data ?? response
  const data = body?.data ?? body
  if (Array.isArray(data)) return data
  if (Array.isArray(data?.records)) return data.records
  if (Array.isArray(data?.list)) return data.list
  return []
}

// GET http://localhost:8080/api/medication-plan/list
export async function getPlanList() {
  const response = USE_MOCK
    ? await mockApi.listPlans()
    : await request.get('/api/medication-plan/list')
  return toList(response)
}

// POST http://localhost:8080/api/medication-plan
export function savePlan(payload) {
  return USE_MOCK ? mockApi.savePlan(payload) : request.post('/api/medication-plan', payload)
}

// GET /api/medication-plan/conflict-check?elderId=&medicineName=
// 用药冲突检测：返回拟新增药品与该老人已有计划的相互作用提示
export async function checkPlanConflict(elderId, medicineName) {
  const response = await request.get('/api/medication-plan/conflict-check', {
    params: { elderId, medicineName }
  })
  const body = response?.data ?? {}
  const data = body?.data ?? {}
  return Array.isArray(data.conflicts) ? data.conflicts : []
}

// GET /api/medication-plan/safety-view?elderId=
// 在服药物安全视图：在服清单 + 两两冲突 + 错开建议
export async function getSafetyView(elderId) {
  const response = await request.get('/api/medication-plan/safety-view', { params: { elderId } })
  const body = response?.data ?? {}
  return body?.data ?? null
}

// GET /api/medication-plan/conflict-overview
// 全部在用药品的安全体检：每位老人启用计划两两比对
export async function getConflictOverview() {
  const response = await request.get('/api/medication-plan/conflict-overview')
  const body = response?.data ?? {}
  const data = body?.data ?? []
  return Array.isArray(data) ? data : []
}

// GET /api/medication-plan/stock-alerts?threshold=5
// 低库存药品列表，按剩余库存与每日用量预测可用天数
export async function getStockAlerts(threshold = 5) {
  const response = await request.get('/api/medication-plan/stock-alerts', {
    params: { threshold }
  })
  const body = response?.data ?? {}
  const data = body?.data ?? []
  return Array.isArray(data) ? data : []
}

// POST /api/medication-plan/stock-alert/work-order
// 低库存药品一键转社区补药工单
export async function createRefillWorkOrder(elderId, medicineName) {
  const response = await request.post('/api/medication-plan/stock-alert/work-order', null, {
    params: { elderId, medicineName }
  })
  const body = response?.data ?? {}
  if (body?.code !== 0) {
    throw new Error(body?.message || '创建补药工单失败')
  }
  return body?.data ?? {}
}

// GET /api/dose-task/board?elderId=&days=7
// 应服剂次台账：每天的应服/已服/漏服与明细，分母口径以台账为准
export async function getDoseBoard(elderId, days = 7) {
  if (!elderId) return null
  if (USE_MOCK) return { due: 0, taken: 0, missed: 0, ledgerDays: 0, items: [] }
  const response = await request.get('/api/dose-task/board', { params: { elderId, days } })
  const body = response?.data ?? {}
  return body?.data ?? null
}

// POST /api/dose-task/{id}/mark?status=1|3
// 人工补记：1 已服，3 跳过
export async function markDoseTask(id, status) {
  if (USE_MOCK) return { id, status }
  const response = await request.post(`/api/dose-task/${id}/mark`, null, { params: { status } })
  const body = response?.data ?? {}
  if (body?.code !== 0) {
    throw new Error(body?.message || '补记失败')
  }
  return body?.data ?? {}
}

// POST /api/dose-task/materialize?elderId=&days=8
// 换药/改时间后立刻重排未来剂次，唯一键去重可重复调用
export async function materializeDoseTasks(elderId, days = 8) {
  if (USE_MOCK) return { created: 0 }
  const response = await request.post('/api/dose-task/materialize', null, {
    params: { elderId, days }
  })
  const body = response?.data ?? {}
  if (body?.code !== 0) {
    throw new Error(body?.message || '生成应服记录失败')
  }
  return body?.data ?? {}
}

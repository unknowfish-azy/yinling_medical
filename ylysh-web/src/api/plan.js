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

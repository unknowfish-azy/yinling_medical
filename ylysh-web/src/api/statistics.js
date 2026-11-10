import request from './request'
import { USE_MOCK } from '../config'
import { mockApi } from '../mock'

// GET http://localhost:8080/api/statistics/dashboard
// 返回 { today, trend, alert } 三段聚合数据，供看板图表使用
export async function getDashboard() {
  const response = USE_MOCK
    ? await mockApi.statisticsDashboard()
    : await request.get('/api/statistics/dashboard')
  const body = response?.data ?? {}
  return body?.data ?? {}
}

// GET http://localhost:8080/api/statistics/bigboard
// 全屏驾驶舱聚合数据：summary / trend / statusDist / ranking / events
// silent 为 true 时（轮询刷新）失败不弹提示
export async function getBigBoard(silent = false) {
  const response = await request.get('/api/statistics/bigboard', { silentError: silent })
  const body = response?.data ?? {}
  return body?.data ?? {}
}

// GET /api/statistics/effect
// 效果评估中心：近 30 天 vs 前 30 天核心指标对比、6 个月趋势与结论
export async function getEffectReport() {
  const response = await request.get('/api/statistics/effect')
  return response?.data?.data ?? {}
}

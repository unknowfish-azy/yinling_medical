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
// 效果评估中心：近 N 天 vs 前 N 天核心指标对比、6 个月趋势与结论
// windowDays 为单个周期天数（默认 30，后端限定 7~90），两个周期始终等长
export async function getEffectReport(windowDays = 30) {
  const response = await request.get('/api/statistics/effect', { params: { windowDays } })
  return response?.data?.data ?? {}
}

// GET /api/statistics/intervention
// 干预前后闭环对比：以已完成社区工单为干预点，对比同一老人前 7 天与后 7 天依从率
export async function getInterventionEffect() {
  const response = await request.get('/api/statistics/intervention')
  return response?.data?.data ?? {}
}

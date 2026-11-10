import request from './request'

/** 社区工作台登录，返回 { token, user } */
export async function communityLogin(username, password) {
  const response = await request.post('/api/community/auth/login', { username, password })
  return response.data
}

/** 当前社区工作人员信息 */
export async function getCommunityMe() {
  const response = await request.get('/api/community/auth/me')
  return response.data?.data ?? {}
}

/** 社区看板：工单、设备、今日危险事件 */
export async function getCommunityDashboard() {
  const response = await request.get('/api/community/dashboard')
  return response.data?.data ?? {}
}

/** 工单列表，status 为空查全部，mine 只看自己的 */
export async function getCommunityOrders({ status, mine } = {}) {
  const params = {}
  if (status !== undefined && status !== null && status !== '') params.status = status
  if (mine) params.mine = true
  const response = await request.get('/api/community/orders', { params })
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 接单 */
export async function acceptCommunityOrder(id) {
  const response = await request.post(`/api/community/orders/${id}/accept`)
  return response.data
}

/** 完成工单 */
export async function finishCommunityOrder(id, remark) {
  const response = await request.post(`/api/community/orders/${id}/finish`, { remark })
  return response.data
}

/** 手工创建关怀工单 */
export async function createCommunityOrder(payload) {
  const response = await request.post('/api/community/orders', payload)
  return response.data
}

/** 社区老人档案 */
export async function getCommunityElders() {
  const response = await request.get('/api/community/elders')
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 社区设备总览 */
export async function getCommunityDevices() {
  const response = await request.get('/api/community/devices')
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 本社区老人实时位置分布（含是否走出围栏） */
export async function getCommunityLocations() {
  const response = await request.get('/api/community/locations')
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

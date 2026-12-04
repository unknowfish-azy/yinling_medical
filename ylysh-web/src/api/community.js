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

/** 今日工作台：待接单 / 我在办 / 临期 / 超时 + 重点老人 + 设备异常 */
export async function getCommunityToday() {
  const response = await request.get('/api/community/today')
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

/** 工单分页列表：支持关键词、来源、时间范围筛选 */
export async function getCommunityOrdersPage(params = {}) {
  const query = {}
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== null && value !== '') query[key] = value
  })
  const response = await request.get('/api/community/orders/page', { params: query })
  return response.data?.data ?? { records: [], total: 0, page: 1, size: 10 }
}

/** 工单处理时间线 */
export async function getCommunityOrderTimeline(id) {
  const response = await request.get(`/api/community/orders/${id}/timeline`)
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 升级上报工单 */
export async function escalateCommunityOrder(id, payload) {
  const response = await request.post(`/api/community/orders/${id}/escalate`, payload)
  return response.data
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

/** 代登记家属回访：confirmStatus 1-已确认，2-有异议 */
export async function confirmCommunityOrder(id, confirmStatus, remark = '') {
  const response = await request.post(`/api/community/orders/${id}/confirm`, { confirmStatus, remark })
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

/** 重点关怀名单：AI 风险分从高到低 */
export async function getCommunityRiskElders() {
  const response = await request.get('/api/community/elders/risk')
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 老人健康档案：风险评分、趋势、用药计划、位置、设备与最近工单 */
export async function getCommunityElderProfile(elderId) {
  const response = await request.get(`/api/community/elders/${elderId}/profile`)
  return response.data?.data ?? {}
}

/** 本社区工作人员列表，用于工单转派 */
export async function getCommunityStaff() {
  const response = await request.get('/api/community/staff')
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 转派工单 */
export async function transferCommunityOrder(id, targetUserId) {
  const response = await request.post(`/api/community/orders/${id}/transfer`, { targetUserId })
  return response.data
}

/** 社区协同考核：days 支持 7 / 30 */
export async function getCommunityPerformance(days = 7) {
  const response = await request.get('/api/community/performance', { params: { days } })
  return response.data?.data ?? {}
}

/** 今日风险事件：本社区设备近 24 小时 warning/danger 事件 */
export async function getCommunityRecentEvents(limit = 20) {
  const response = await request.get('/api/community/events/recent', { params: { limit } })
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 老人当天轨迹摘要 */
export async function getCommunityElderTrack(elderId, date) {
  const params = date ? { date } : {}
  const response = await request.get(`/api/community/elders/${elderId}/track`, { params })
  return response.data?.data ?? {}
}

/** 设备异常清单：离线、低电量、长时间无数据与危险事件 */
export async function getCommunityDeviceAlerts() {
  const response = await request.get('/api/community/devices/alerts')
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 向家属推送设备异常提醒 */
export async function notifyCommunityDevice(sn, message) {
  const response = await request.post(`/api/community/devices/${sn}/notify`, { message })
  return response.data
}

/** 站内消息列表 */
export async function getCommunityNotifications({ unreadOnly = false, limit = 30 } = {}) {
  const response = await request.get('/api/community/notifications', { params: { unreadOnly, limit } })
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 站内未读消息数 */
export async function getCommunityUnreadCount() {
  const response = await request.get('/api/community/notifications/unread-count')
  return Number(response.data?.data?.count) || 0
}

/** 标记单条消息已读 */
export async function readCommunityNotification(id) {
  const response = await request.post(`/api/community/notifications/${id}/read`)
  return response.data
}

/** 全部标记已读 */
export async function readAllCommunityNotifications() {
  const response = await request.post('/api/community/notifications/read-all')
  return response.data
}

/** 修改密码 */
export async function changeCommunityPassword(oldPassword, newPassword) {
  const response = await request.post('/api/community/auth/password', { oldPassword, newPassword })
  return response.data
}

/** 团队账号列表（管理员） */
export async function getCommunityAdminUsers() {
  const response = await request.get('/api/community/admin/users')
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 新增团队账号（管理员） */
export async function createCommunityAdminUser(payload) {
  const response = await request.post('/api/community/admin/users', payload)
  return response.data
}

/** 启用/停用账号（管理员） */
export async function updateCommunityUserStatus(id, status) {
  const response = await request.post(`/api/community/admin/users/${id}/status`, { status })
  return response.data
}

/** 重置账号密码（管理员） */
export async function resetCommunityUserPassword(id) {
  const response = await request.post(`/api/community/admin/users/${id}/reset-password`)
  return response.data
}

/** 现场存证：上传照片或处置说明（multipart，定位由浏览器上报，取不到就不传） */
export async function uploadVisitEvidence(orderId, { photo, note, latitude, longitude, address } = {}) {
  const form = new FormData()
  if (photo) form.append('photo', photo)
  if (note) form.append('note', note)
  if (latitude != null) form.append('latitude', String(latitude))
  if (longitude != null) form.append('longitude', String(longitude))
  if (address) form.append('address', address)
  const response = await request.post(`/api/community/orders/${orderId}/evidence`, form)
  return response.data
}

/** 某张工单的现场存证列表 */
export async function getVisitEvidence(orderId) {
  const response = await request.get(`/api/community/orders/${orderId}/evidence`)
  return Array.isArray(response.data?.data) ? response.data.data : []
}

/** 存证照片：必须带社区 token，所以走 blob 而不是直接给 img src */
export async function getVisitPhoto(orderId, evidenceId) {
  const response = await request.get(
    `/api/community/orders/${orderId}/evidence/${evidenceId}/file`,
    { responseType: 'blob' }
  )
  return response?.data
}

/** 与家属的沟通会话 */
export async function getCareMessages(elderId, limit = 100) {
  const response = await request.get(`/api/community/elders/${elderId}/messages`, {
    params: { limit }
  })
  return response.data?.data ?? {}
}

/** 给家属留言，可挂到某张工单上 */
export async function sendCareMessage(elderId, content, orderId = null) {
  const response = await request.post(`/api/community/elders/${elderId}/messages`, {
    content,
    orderId
  })
  return response.data
}

/** 社区侧已读 */
export async function readCareMessages(elderId) {
  const response = await request.post(`/api/community/elders/${elderId}/messages/read`)
  return response.data?.data ?? {}
}

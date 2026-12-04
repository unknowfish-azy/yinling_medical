import request from './request'

/** 管理后台登录，返回 { token, user } */
export async function adminLogin(username, password) {
  const response = await request.post('/api/admin/auth/login', { username, password })
  return response.data
}

/** 当前管理员信息 */
export async function getAdminMe() {
  const response = await request.get('/api/admin/auth/me')
  return response.data?.data ?? {}
}

/** 修改当前管理员密码 */
export async function changeAdminPassword(oldPassword, newPassword) {
  const response = await request.put('/api/admin/auth/password', { oldPassword, newPassword })
  return response.data
}

/** 管理后台概览 */
export async function getAdminOverview() {
  const response = await request.get('/api/admin/overview')
  return response.data?.data ?? {}
}

/** 社区人员列表 */
export async function getAdminStaff({ community, keyword, status } = {}) {
  const params = {}
  if (community) params.community = community
  if (keyword) params.keyword = keyword
  if (status !== undefined && status !== null && status !== '') params.status = status
  const response = await request.get('/api/admin/staff', { params })
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 新增社区人员 */
export async function createAdminStaff(payload) {
  const response = await request.post('/api/admin/staff', payload)
  return response.data
}

/** 启用 / 停用社区人员 */
export async function updateStaffStatus(id, status) {
  const response = await request.put(`/api/admin/staff/${id}/status`, { status })
  return response.data
}

/** 编辑社区人员资料 */
export async function updateAdminStaff(id, payload) {
  const response = await request.put(`/api/admin/staff/${id}`, payload)
  return response.data
}

/** 批量启用 / 停用社区人员 */
export async function batchStaffStatus(ids, status) {
  const response = await request.post('/api/admin/staff/batch-status', { ids, status })
  return response.data
}

/** 离职交接：停用并把未完成工单转给同社区人员 */
export async function offboardStaff(id, targetUserId) {
  const response = await request.post(`/api/admin/staff/${id}/offboard`, { targetUserId })
  return response.data
}

/** 重置社区人员密码 */
export async function resetStaffPassword(id, password) {
  const response = await request.post(`/api/admin/staff/${id}/reset-password`, { password })
  return response.data
}

/** 全量审计日志（分页） */
export async function getAdminAudit({ keyword, role, from, to, page = 1, size = 20 } = {}) {
  const params = { page, size }
  if (keyword) params.keyword = keyword
  if (role) params.role = role
  if (from) params.from = from
  if (to) params.to = to
  const response = await request.get('/api/admin/audit', { params })
  const data = response.data?.data ?? {}
  return { items: data.items ?? [], total: data.total ?? 0, page: data.page ?? page, size: data.size ?? size }
}

/** 运营趋势：工单与审计按天聚合 */
export async function getAdminTrend(days = 7) {
  const response = await request.get('/api/admin/trend', { params: { days } })
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 社区维度对比 */
export async function getAdminCommunities(days = 30) {
  const response = await request.get('/api/admin/communities', { params: { days } })
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 系统观测：迁移历史、JVM、连接池、模型 */
export async function getAdminSystem() {
  const response = await request.get('/api/admin/system')
  return response.data?.data ?? {}
}

/** 干预效果看板：全区 DID + PSM 双口径、优先干预名单与社区分层 */
export async function getAdminEffect({ windowDays = 7, upliftDays = 14 } = {}) {
  const response = await request.get('/api/admin/effect', { params: { windowDays, upliftDays } })
  return response.data?.data ?? {}
}

/** 区域驾驶舱：全区 KPI、风险分档、按社区分层 */
export async function getAdminCockpit(days = 14) {
  const response = await request.get('/api/admin/cockpit', { params: { days } })
  return unwrap(response, '驾驶舱数据加载失败') ?? {}
}

/** 社区下钻：该社区的老人风险名单，与社区端风险列表同源 */
export async function getAdminCockpitCommunity(name, days = 14) {
  const response = await request.get('/api/admin/cockpit/community', { params: { name, days } })
  return unwrap(response, '社区名单加载失败') ?? {}
}

/** 质量治理：超时归因、首响分档、回访闭环与整改建议 */
export async function getAdminQuality(days = 30) {
  const response = await request.get('/api/admin/quality', { params: { days } })
  return unwrap(response, '质量数据加载失败') ?? {}
}

/** 质量趋势：按创建周看每一批工单的最终结果，用来判断整改有没有用 */
export async function getAdminQualityTrend(weeks = 12) {
  const response = await request.get('/api/admin/quality/trend', { params: { weeks } })
  return unwrap(response, '质量趋势加载失败') ?? {}
}

/** 资源配置：按社区测算人力缺口与调配方案 */
export async function getAdminResourcePlan(days = 30) {
  const response = await request.get('/api/admin/resource-plan', { params: { days } })
  return unwrap(response, '资源配置测算失败') ?? {}
}

// ---------------- 药品主数据（可运营覆盖层） ----------------
// 业务错误仍以 HTTP 200 + code=1 返回，这里统一抛出去，页面好提示。

function unwrap(response, fallback) {
  const body = response?.data ?? {}
  if (body.code !== 0) {
    throw new Error(body.message || fallback)
  }
  return body.data ?? null
}

/** 药品主数据列表：keyword / category / page / size */
export async function getAdminDrugs({ keyword = '', category = '', page = 1, size = 20 } = {}) {
  const response = await request.get('/api/admin/drugs', { params: { keyword, category, page, size } })
  return unwrap(response, '药品列表加载失败') ?? { total: 0, items: [], categories: [] }
}

/** 新增（不传 id）或修改（传 id）药品主数据 */
export async function saveAdminDrug(payload, id) {
  const response = id
    ? await request.put(`/api/admin/drugs/${id}`, payload)
    : await request.post('/api/admin/drugs', payload)
  return unwrap(response, id ? '保存药品失败' : '新增药品失败')
}

/** 删除药品主数据；被启用中的用药计划引用时后端会拒绝 */
export async function deleteAdminDrug(id) {
  const response = await request.delete(`/api/admin/drugs/${id}`)
  unwrap(response, '删除药品失败')
}

// ---------------- 通知治理：统一屏蔽规则与跨源去重诊断 ----------------

/** 屏蔽规则列表 */
export async function getNotifyRules() {
  const response = await request.get('/api/admin/notify/rules')
  const data = unwrap(response, '屏蔽规则加载失败')
  return Array.isArray(data) ? data : []
}

/** 新增（不传 id）或修改（传 id）屏蔽规则 */
export async function saveNotifyRule(payload) {
  const response = await request.post('/api/admin/notify/rules', payload)
  return unwrap(response, '保存屏蔽规则失败')
}

/** 删除屏蔽规则 */
export async function deleteNotifyRule(id) {
  const response = await request.delete(`/api/admin/notify/rules/${id}`)
  unwrap(response, '删除屏蔽规则失败')
}

/** 常用规则模板 */
export async function getNotifyRulePresets() {
  const response = await request.get('/api/admin/notify/rules/presets')
  const data = unwrap(response, '规则模板加载失败')
  return Array.isArray(data) ? data : []
}

/** 一键导入常用规则模板 */
export async function importNotifyRulePresets() {
  const response = await request.post('/api/admin/notify/rules/presets/import')
  return unwrap(response, '导入规则模板失败')
}

/** 通知治理诊断：规则命中、跨源去重、设备可信度与路由分布 */
export async function getNotifyGovernanceDiagnose() {
  const response = await request.get('/api/admin/notify/diagnose')
  return unwrap(response, '通知治理诊断加载失败') ?? {}
}

// ---------------- 告警规则：设备阈值与联动动作 ----------------

/** 告警规则列表 */
export async function getAlertRules() {
  const response = await request.get('/api/admin/notify/alert-rules')
  const data = unwrap(response, '告警规则加载失败')
  return Array.isArray(data) ? data : []
}

/** 新增（不传 id）或修改（传 id）告警规则 */
export async function saveAlertRule(payload) {
  const response = await request.post('/api/admin/notify/alert-rules', payload)
  return unwrap(response, '保存告警规则失败')
}

/** 删除告警规则 */
export async function deleteAlertRule(id) {
  const response = await request.delete(`/api/admin/notify/alert-rules/${id}`)
  unwrap(response, '删除告警规则失败')
}

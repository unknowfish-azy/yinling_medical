import request from './request'

function unwrap(response, fallback) {
  const body = response?.data ?? {}
  if (body.code !== 0) {
    throw new Error(body.message || fallback)
  }
  return body.data
}

// ---------------- KPI 目标考核 ----------------

export async function getKpiOverview(period) {
  const params = period ? { period } : {}
  return unwrap(await request.get('/api/admin/ext/kpi', { params }), 'KPI 加载失败') ?? {}
}

export async function saveKpiTarget(payload) {
  return unwrap(await request.post('/api/admin/ext/kpi/targets', payload), '保存目标失败')
}

// ---------------- 服务结算 ----------------

export async function getSettlement(month) {
  const params = month ? { month } : {}
  return unwrap(await request.get('/api/admin/ext/settlement', { params }), '结算数据加载失败') ?? {}
}

export async function saveServicePrice(payload) {
  return unwrap(await request.post('/api/admin/ext/service-prices', payload), '保存单价失败')
}

// ---------------- 数据质量 ----------------

export async function getDataQuality() {
  return unwrap(await request.get('/api/admin/ext/quality'), '数据质量加载失败') ?? {}
}

// ---------------- 规则中心 ----------------

export async function getRuleCenter() {
  return unwrap(await request.get('/api/admin/ext/rules'), '规则加载失败') ?? []
}

export async function toggleRule(id, enabled) {
  return unwrap(await request.post(`/api/admin/ext/rules/${id}/toggle`, { enabled }), '规则启停失败')
}

export async function publishRuleVersion(id) {
  return unwrap(await request.post(`/api/admin/ext/rules/${id}/versions`), '记录版本失败')
}

export async function getRuleVersions(id) {
  return unwrap(await request.get(`/api/admin/ext/rules/${id}/versions`), '版本加载失败') ?? []
}

export async function rollbackRule(id, versionId) {
  return unwrap(await request.post(`/api/admin/ext/rules/${id}/rollback/${versionId}`), '回滚失败')
}

export async function testRule(payload) {
  return unwrap(await request.post('/api/admin/ext/rules/test', payload), '试算失败')
}

// ---------------- 灰度开关 ----------------

export async function getFeatureFlags() {
  return unwrap(await request.get('/api/admin/ext/flags'), '灰度开关加载失败') ?? []
}

export async function saveFeatureFlag(payload) {
  return unwrap(await request.post('/api/admin/ext/flags', payload), '保存开关失败')
}

export async function toggleFeatureFlag(id, enabled) {
  return unwrap(await request.post(`/api/admin/ext/flags/${id}/toggle`, { enabled }), '开关切换失败')
}

export async function evaluateFeatureFlags(community) {
  return unwrap(await request.get('/api/admin/ext/flags/evaluate', { params: { community } }),
    '开关命中判断失败') ?? {}
}

// ---------------- AI 成本 ----------------

export async function getAiCost(days = 30) {
  return unwrap(await request.get('/api/admin/ext/ai-cost', { params: { days } }), '成本数据加载失败') ?? {}
}

// ---------------- 模型影子发布 ----------------

export async function getShadowRuns() {
  return unwrap(await request.get('/api/admin/ext/shadow-runs'), '影子记录加载失败') ?? []
}

export async function runShadow(candidateVersion) {
  return unwrap(await request.post('/api/admin/ext/shadow-runs', { candidateVersion }), '影子对比失败')
}

// ---------------- 审计异常 ----------------

export async function getAuditAnomalies(days = 7) {
  return unwrap(await request.get('/api/admin/ext/audit-anomalies', { params: { days } }),
    '审计异常加载失败') ?? {}
}

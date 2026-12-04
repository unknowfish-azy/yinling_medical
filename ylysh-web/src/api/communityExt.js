import request from './request'

function unwrap(response, fallback) {
  const body = response?.data ?? {}
  if (body.code !== 0) {
    throw new Error(body.message || fallback)
  }
  return body.data
}

// ---------------- 上门走访 ----------------

export async function getVisitTasks({ status, date } = {}) {
  const params = {}
  if (status !== undefined && status !== null && status !== '') params.status = status
  if (date) params.date = date
  return unwrap(await request.get('/api/community/ext/visits', { params }), '走访任务加载失败') ?? []
}

export async function createVisitTask(payload) {
  return unwrap(await request.post('/api/community/ext/visits', payload), '创建走访任务失败')
}

export async function generateVisitTasks() {
  return unwrap(await request.post('/api/community/ext/visits/generate'), '生成随访任务失败')
}

export async function checkinVisitTask(id, payload) {
  return unwrap(await request.post(`/api/community/ext/visits/${id}/checkin`, payload), '签到失败')
}

export async function finishVisitTask(id, payload) {
  return unwrap(await request.post(`/api/community/ext/visits/${id}/finish`, payload), '完成走访失败')
}

export async function cancelVisitTask(id) {
  return unwrap(await request.post(`/api/community/ext/visits/${id}/cancel`), '取消失败')
}

export async function getCareSops(source) {
  const params = source ? { source } : {}
  return unwrap(await request.get('/api/community/ext/sops', { params }), 'SOP 加载失败') ?? []
}

// ---------------- 交接班 ----------------

export async function getHandovers() {
  return unwrap(await request.get('/api/community/ext/handovers'), '交接班加载失败') ?? []
}

export async function createHandover(payload) {
  return unwrap(await request.post('/api/community/ext/handovers', payload), '交班失败')
}

export async function acceptHandover(id) {
  return unwrap(await request.post(`/api/community/ext/handovers/${id}/accept`), '接班失败')
}

// ---------------- 邻里志愿者 ----------------

export async function getVolunteers() {
  return unwrap(await request.get('/api/community/ext/volunteers'), '志愿者加载失败') ?? []
}

export async function saveVolunteer(payload) {
  return unwrap(await request.post('/api/community/ext/volunteers', payload), '保存志愿者失败')
}

export async function toggleVolunteer(id, status) {
  return unwrap(await request.post(`/api/community/ext/volunteers/${id}/status`, { status }), '更新失败')
}

export async function recommendVolunteers(elderId) {
  return unwrap(await request.get('/api/community/ext/volunteers/recommend', { params: { elderId } }),
    '推荐失败') ?? []
}

// ---------------- 辖区地图与优先名单 ----------------

export async function getGridMap() {
  return unwrap(await request.get('/api/community/ext/grid'), '辖区地图加载失败') ?? {}
}

export async function getPriorityList(limit = 12) {
  return unwrap(await request.get('/api/community/ext/priority', { params: { limit } }),
    '优先名单加载失败') ?? []
}

// ---------------- 公告与家属回访 ----------------

export async function getAnnouncements() {
  return unwrap(await request.get('/api/community/ext/announcements'), '公告加载失败') ?? []
}

export async function createAnnouncement(payload) {
  return unwrap(await request.post('/api/community/ext/announcements', payload), '发布公告失败')
}

export async function deleteAnnouncement(id) {
  return unwrap(await request.delete(`/api/community/ext/announcements/${id}`), '删除公告失败')
}

export async function getFollowups(days = 30) {
  return unwrap(await request.get('/api/community/ext/followups', { params: { days } }),
    '回访评分加载失败') ?? {}
}

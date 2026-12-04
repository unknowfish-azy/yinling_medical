import request from './request'

function unwrap(response) {
  const body = response?.data ?? {}
  if (body.code !== 0) {
    const error = new Error(body.message || '请求失败')
    error.friendlyMessage = body.message
    throw error
  }
  return body.data
}

/** 家庭协作总览：成员、待审批、紧急联系人、报平安与交班记录 */
export async function getCareOverview(elderId) {
  return unwrap(await request.get('/api/family/care/overview', { params: { elderId } })) ?? {}
}

/** 新增交班备注 */
export async function addCareNote(elderId, content, type = 'handover') {
  return unwrap(await request.post('/api/family/care/notes', { elderId, content, type }))
}

/** 老人近 N 天报平安记录 */
export async function getCheckins(elderId, days = 7) {
  return unwrap(await request.get('/api/family/care/checkins', { params: { elderId, days } })) ?? []
}

/** 老人端：一键报平安 */
export async function submitCheckin(mood = 'good', note = '') {
  return unwrap(await request.post('/api/elder/checkin', { mood, note }))
}

/** 老人端：查看自己的家属绑定码 */
export async function getMyBindCode() {
  return unwrap(await request.get('/api/elder/bind-code'))
}

/** 老人端：今日是否已报平安 */
export async function getLatestCheckin() {
  return unwrap(await request.get('/api/elder/checkin/latest')) ?? {}
}

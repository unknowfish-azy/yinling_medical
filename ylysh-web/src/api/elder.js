import request from './request'

/** 老人端：守护自己的家属列表（用于展示亲人头像，phone 为完整号码供一键拨号） */
export async function getElderFamily() {
  const response = await request.get('/api/elder/family')
  return response.data?.data ?? []
}

/** 老人端：今日用药时间轴（已吃 / 待确认 / 已漏服 / 待吃 + 剩余次数） */
export async function getTodayPlans() {
  const response = await request.get('/api/elder/today-plans')
  return response.data?.data ?? { items: [], total: 0, taken: 0, remaining: 0 }
}

/** 老人端：最近一条家属主动提醒，没有时返回空对象 */
export async function getFamilyReminder() {
  const response = await request.get('/api/elder/reminders/pending', { silentError: true })
  return response.data?.data ?? {}
}

/** 老人端：确认收到家属提醒 */
export async function ackFamilyReminder(id) {
  const response = await request.post(`/api/elder/reminders/${id}/ack`)
  return response.data?.data ?? {}
}

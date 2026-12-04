import request from './request'

/** 家属端：绑定老人最新位置汇总 */
export async function getLocationOverview() {
  const response = await request.get('/api/location/overview')
  return response.data?.data || []
}

/** 家属端：单个老人最新定位 */
export async function getLatestLocation(elderId) {
  const response = await request.get('/api/location/latest', { params: { elderId } })
  return response.data?.data || null
}

/** 家属端：某一天轨迹 */
export async function getLocationTrack(elderId, date) {
  const params = { elderId }
  if (date) params.date = date
  const response = await request.get('/api/location/track', { params })
  return response.data?.data || null
}

/** 家属端：最近有轨迹的日期 */
export async function getLocationDays(elderId, days = 14) {
  const response = await request.get('/api/location/days', { params: { elderId, days } })
  return response.data?.data || []
}

export async function getGeofences(elderId) {
  const response = await request.get('/api/location/geofences', { params: { elderId } })
  return response.data?.data || []
}

export async function saveGeofence(elderId, payload) {
  const response = await request.post('/api/location/geofences', payload, { params: { elderId } })
  return response.data
}

export async function deleteGeofence(elderId, id) {
  const response = await request.delete(`/api/location/geofences/${id}`, { params: { elderId } })
  return response.data
}

/** 老人端：查看自己的位置与隐私开关 */
export async function getMyLocation() {
  const response = await request.get('/api/elder/location/me')
  return response.data?.data || null
}

/** 老人端：用手机浏览器上报一次当前位置 */
export async function reportMyLocation(payload) {
  const response = await request.post('/api/elder/location/report', payload)
  return response.data
}

/** 老人端：开启 / 关闭定位上报 */
export async function updateMyLocationSetting(enabled) {
  const response = await request.put('/api/elder/location/setting', { enabled })
  return response.data
}

/** 演示：一键生成一天生活轨迹（指定老人，未指定时后端取第一位可写老人） */
export async function simulateLocationTrail(date, elderId) {
  const params = {}
  if (date) params.date = date
  if (elderId != null) params.elderId = elderId
  const response = await request.post('/api/demo/location-trail', null, { params })
  return response.data
}

/** 演示：模拟走出电子围栏（越界告警） */
export async function simulateLocationAway() {
  const response = await request.post('/api/demo/location-away')
  return response.data
}

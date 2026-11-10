import request from './request'

/** 我已绑定的老人 */
export async function getMyElders() {
  const response = await request.get('/api/family/elders')
  return response.data?.data ?? []
}

/** 系统内全部老人 */
export async function getAllElders() {
  const response = await request.get('/api/family/elders/all')
  return response.data?.data ?? []
}

/** 绑定老人 */
export function bindElder(elderId, relation = '家属') {
  return request.post('/api/family/elders/bind', { elderId, relation })
}

/** 解绑老人 */
export function unbindElder(elderId) {
  return request.delete(`/api/family/elders/bind/${elderId}`)
}

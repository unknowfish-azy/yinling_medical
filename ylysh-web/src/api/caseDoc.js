import request from './request'

/**
 * 病例档案三端接口。三套账号用不同前缀，请求拦截器按前缀自动选令牌：
 * family 家属令牌 / community 社区令牌 / admin 管理员令牌。
 */
const PREFIX = {
  family: '/api/family/cases',
  community: '/api/community/cases',
  admin: '/api/admin/cases'
}

function base(mode) {
  return PREFIX[mode] || PREFIX.family
}

/** 分页列表 */
export async function getCaseList(mode, params = {}) {
  const response = await request.get(base(mode), { params })
  return response.data?.data ?? { records: [], total: 0, page: 1, size: 10 }
}

/** 概览统计；社区端不带参数，管理端可按社区收窄 */
export async function getCaseOverview(mode, params = {}) {
  const url = mode === 'family' ? base(mode) : `${base(mode)}/overview`
  const response = await request.get(url, { params })
  return response.data?.data ?? {}
}

/** 详情：社区端会按角色决定是否带识别全文 */
export async function getCaseDetail(mode, id) {
  const response = await request.get(`${base(mode)}/${id}`)
  return response.data?.data ?? null
}

/** 上传（仅家属端），formData 里带 elderId 与 file */
export async function uploadCase(formData) {
  const response = await request.post(PREFIX.family, formData, { timeout: 60000 })
  return response.data
}

/** 核验：decision = verified | returned，note 退回时必填 */
export async function reviewCase(mode, id, decision, note) {
  const response = await request.post(`${base(mode)}/${id}/review`, { decision, note })
  return response.data
}

/** 社区护理参考意见 */
export async function writeCareNote(id, note) {
  const response = await request.post(`${PREFIX.community}/${id}/care-note`, { note })
  return response.data
}

/** 删除（家属端）/ 下架（管理端），均为逻辑删除 */
export async function deleteCase(mode, id) {
  const response = await request.delete(`${base(mode)}/${id}`)
  return response.data
}

/**
 * 取原件二进制。用 axios 而不是直接拼 URL，避免把令牌写进地址栏与浏览器历史。
 */
export async function fetchCaseBlob(mode, id) {
  const response = await request.get(`${base(mode)}/${id}/file`, {
    responseType: 'blob',
    timeout: 60000,
    // 原件打不开时由页面给出「权限/文件缺失」的准确提示，拦截器不再重复弹一次
    silentError: true
  })
  return response.data
}

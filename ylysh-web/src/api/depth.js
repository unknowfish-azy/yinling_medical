import request from './request'

function unwrap(response) {
  const body = response?.data ?? {}
  if (body.code !== 0) {
    const error = new Error(body.message || '请求失败')
    error.friendlyMessage = body.message
    throw error
  }
  return body.data ?? {}
}

/** 不确定性：风险分区间 + 是否弃权 */
export async function getUncertainty() {
  return unwrap(await request.get('/api/depth/uncertainty'))
}

/** 因果稳健性：E-value、显著性、可选负对照 */
export async function getCausal(params = {}) {
  return unwrap(await request.get('/api/depth/causal', { params }))
}

/** 最优资源分配：按风险 vs 按总收益最优 */
export async function getAllocation(params = {}) {
  return unwrap(await request.get('/api/depth/allocation', { params }))
}

/** 知识多跳推理：路径、冲突与知识缺口 */
export async function getKnowledge(elderId) {
  return unwrap(await request.get('/api/depth/knowledge', { params: { elderId } }))
}

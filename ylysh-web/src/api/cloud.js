import request from './request'

/** 华为云能力状态：配置信息 + 每项能力最近一次自检结果 */
export async function getCloudStatus() {
  const response = await request.get('/api/cloud/status')
  return response.data?.data ?? {}
}

/** 触发真实调用自检，返回最新的四项能力结果 */
export async function probeCloudCapabilities() {
  const response = await request.post('/api/cloud/probe', null, { timeout: 60000 })
  return response.data?.data ?? {}
}

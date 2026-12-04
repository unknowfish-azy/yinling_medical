import request from './request'

// GET /api/model/card
// AI 风险模型卡：训练状态、测试集指标、ROC、特征重要度与训练配置
export async function getModelCard() {
  const response = await request.get('/api/model/card')
  return response?.data?.data ?? {}
}

// POST /api/model/train
// 使用最近 90 天真实用药记录离线训练，返回最新模型卡
export async function trainModel() {
  const response = await request.post('/api/model/train')
  return response?.data?.data ?? {}
}

// POST /api/model/train-async
// 异步训练：立即返回任务号，前端轮询 /api/model/train-status
export async function startModelTrain() {
  const response = await request.post('/api/model/train-async')
  return response?.data?.data ?? {}
}

// GET /api/model/train-status
// 查询异步训练任务进度
export async function getModelTrainStatus() {
  const response = await request.get('/api/model/train-status')
  return response?.data?.data ?? {}
}

// GET /api/model/drift/history
// 漂移历史趋势：按周回看最大 SMD/PSI，用于观察是否持续恶化
export async function getDriftHistory(weeks = 8) {
  const response = await request.get('/api/model/drift/history', { params: { weeks } })
  return response?.data?.data ?? {}
}

// GET /api/model/versions
// 模型版本列表（含门禁结论与历史版本）
export async function getModelVersions() {
  const response = await request.get('/api/model/versions')
  const data = response?.data?.data
  return Array.isArray(data) ? data : []
}

// POST /api/model/versions/{id}/activate
// 切换/回滚到指定模型版本
export async function activateModelVersion(id) {
  const response = await request.post(`/api/model/versions/${id}/activate`)
  return response?.data ?? {}
}

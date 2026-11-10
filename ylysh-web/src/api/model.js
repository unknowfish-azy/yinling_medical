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

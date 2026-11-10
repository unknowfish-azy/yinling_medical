import request from './request'

// 演示工具：模拟一次老人 SOS 呼救
export function simulateSos() {
  return request.post('/api/demo/sos')
}

// 演示工具：重置今日演示数据并重新生成一条待确认提醒
export function resetDemo() {
  return request.post('/api/demo/reset')
}

// 演示工具：一键重建近 60 天完整演示数据（记录 + 历史呼救 + 社区工单）
export function resetAllDemo() {
  return request.post('/api/demo/reset-all')
}

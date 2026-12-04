import request from './request'

/** 统一解析后端 Result：code!=0 时抛错，交给页面提示 */
function unwrap(response) {
  const body = response?.data ?? {}
  if (body.code !== 0) {
    const error = new Error(body.message || '任务服务暂时不可用')
    error.friendlyMessage = body.message
    throw error
  }
  return body.data
}

/**
 * 提交任务：接口只入队，不做执行，所以响应时间与工具/模型耗时无关。
 * idempotencyKey 由页面为同一次提交生成，连点两次不会产生两条任务。
 */
export async function createEdaTask({ question, scene = 'care.qa', elderId = null, idempotencyKey = '' }) {
  const response = await request.post('/api/eda/tasks', {
    question,
    scene,
    elderId,
    idempotencyKey: idempotencyKey || undefined
  })
  return unwrap(response)
}

/** 我的任务列表（只含当前账号提交的，管理员走 /api/admin/eda） */
export async function listEdaTasks(limit = 20) {
  const response = await request.get('/api/eda/tasks', { params: { limit } })
  const body = response?.data ?? {}
  return Array.isArray(body.data) ? body.data : []
}

/** 任务详情：计划快照 + 每次尝试 + 逐步输入输出 + 状态事件，用于回放 */
export async function getEdaTask(taskNo) {
  const response = await request.get(`/api/eda/tasks/${taskNo}`, { silentError: true })
  return unwrap(response)
}

/** 取消：仅 CREATED/QUEUED/RUNNING/WAITING_CONFIRMATION 可取消，终态会被后端拒绝 */
export async function cancelEdaTask(taskNo) {
  const response = await request.post(`/api/eda/tasks/${taskNo}/cancel`)
  return unwrap(response)
}

/** 确认：高风险步骤（写数据、对外通知）必须人工确认后才会继续执行 */
export async function confirmEdaTask(taskNo) {
  const response = await request.post(`/api/eda/tasks/${taskNo}/confirm`)
  return unwrap(response)
}

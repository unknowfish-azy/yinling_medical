import request from './request'
import { CARE_MODE_KEYS, readCareMode, saveCareMode } from '../config/careModes'

export const CARE_MODE_API = '/api/care-mode'

function toServerMode(value) {
  return CARE_MODE_KEYS.includes(value) ? value : undefined
}

/**
 * 尝试读取服务端守护模式；未就绪 / 404 / 非法值时返回 undefined，由调用方回落本地。
 * 当前后端尚未提供该端点，这里只做 Phase 2 的读取通道，不改变现有行为。
 */
export async function fetchCareMode(subjectId) {
  try {
    const response = await request.get(CARE_MODE_API, {
      params: { subjectId },
      silentError: true
    })
    const payload = response?.data?.data ?? response?.data
    return toServerMode(payload?.modeKey ?? payload?.mode)
  } catch {
    return undefined
  }
}

/** 服务端优先、本地兜底；无服务端时与 readCareMode(subjectId) 等价。 */
export async function loadCareMode(subjectId) {
  const serverMode = await fetchCareMode(subjectId)
  return readCareMode(subjectId, serverMode)
}

/** 本地立即写入，服务端可用时尽力同步；服务端失败不影响本地结果。 */
export async function persistCareMode(subjectId, modeKey) {
  const saved = saveCareMode(subjectId, modeKey)
  try {
    await request.post(CARE_MODE_API, { subjectId, modeKey: saved }, { silentError: true })
  } catch {
    // 服务端未就绪：保留本地配置，Phase 2 再双写
  }
  return saved
}

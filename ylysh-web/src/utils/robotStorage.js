/**
 * 小机器人本地存储：统一加 7 天有效期，退出登录时整体清理。
 * <p>
 * 旧版本直接写入裸 JSON/字符串，这里读取时兼容旧格式并顺手迁移为
 * { at, value } 结构，避免升级后历史对话丢失。
 */
const PREFIX = 'yinling_ai_robot'
const TTL_MILLIS = 7 * 24 * 60 * 60 * 1000

export function getRobotItem(key, fallback = null) {
  try {
    const raw = localStorage.getItem(key)
    if (!raw) return fallback
    const parsed = JSON.parse(raw)
    if (parsed && typeof parsed === 'object' && 'at' in parsed && 'value' in parsed) {
      if (Date.now() - Number(parsed.at) > TTL_MILLIS) {
        localStorage.removeItem(key)
        return fallback
      }
      return parsed.value
    }
    // 旧格式：直接使用，并迁移为带时间戳的新格式
    setRobotItem(key, parsed)
    return parsed
  } catch {
    return fallback
  }
}

export function setRobotItem(key, value) {
  try {
    localStorage.setItem(key, JSON.stringify({ at: Date.now(), value }))
  } catch {
    // 本地存储写满时忽略，不影响对话
  }
}

export function removeRobotItem(key) {
  try {
    localStorage.removeItem(key)
  } catch {
    // 忽略
  }
}

/** 退出登录时清理机器人的历史、会话、位置与偏好 */
export function clearRobotStorage() {
  try {
    const keys = []
    for (let index = 0; index < localStorage.length; index++) {
      const key = localStorage.key(index)
      if (key && key.startsWith(PREFIX)) keys.push(key)
    }
    keys.forEach((key) => localStorage.removeItem(key))
  } catch {
    // 忽略
  }
}

/** 手机号脱敏：界面与朗读文本中只保留前三后四位 */
export function maskPhone(text) {
  return String(text ?? '').replace(/(^|\D)(1[3-9]\d)\d{4}(\d{4})(?!\d)/g, '$1$2****$3')
}

export { PREFIX as ROBOT_STORAGE_PREFIX, TTL_MILLIS as ROBOT_STORAGE_TTL }

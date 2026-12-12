/** 格式化工具（骨架占位）。 */

/** 字节数转可读字符串 */
export function formatBytes(bytes) {
  if (!bytes) return '0B'
  if (bytes < 1024) return `${bytes}B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)}KB`
  return `${(bytes / 1024 / 1024).toFixed(1)}MB`
}

/** 统一归一化超时值 */
export function normalizeTimeout(value, fallback) {
  const numeric = Number(value)
  return Number.isFinite(numeric) && numeric > 0 ? numeric : fallback
}

/** 由资源地址推导 baseUrl */
export function baseUrlOf(url) {
  const index = url.lastIndexOf('/')
  return index >= 0 ? url.slice(0, index + 1) : ''
}

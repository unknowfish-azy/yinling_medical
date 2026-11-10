/**
 * 老人端离线打卡队列。
 * 网络不可用时把确认内容（文字或录音）暂存在本地，恢复联网后自动补传，
 * 避免老人以为打完卡、实际却没记录。
 */
const STORAGE_KEY = 'elder-offline-confirms'
const MAX_ENTRIES = 5

export function getOfflineQueue() {
  try {
    const raw = JSON.parse(localStorage.getItem(STORAGE_KEY) || '[]')
    return Array.isArray(raw) ? raw : []
  } catch {
    return []
  }
}

export function offlineQueueSize() {
  return getOfflineQueue().length
}

function save(list) {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(list))
  } catch {
    // 本地存储已满时静默丢弃，页面仍有在线重试入口
  }
}

export function queueOfflineConfirm(entry) {
  const list = getOfflineQueue()
  list.push({
    id: `${Date.now()}-${Math.random().toString(16).slice(2, 8)}`,
    createdAt: Date.now(),
    ...entry
  })
  while (list.length > MAX_ENTRIES) list.shift()
  save(list)
  return list.length
}

export function removeOfflineConfirm(id) {
  save(getOfflineQueue().filter((item) => item.id !== id))
}

export function blobToDataUrl(blob) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(reader.result)
    reader.onerror = () => reject(new Error('读取录音失败'))
    reader.readAsDataURL(blob)
  })
}

export function dataUrlToBlob(dataUrl) {
  const [header, base64] = String(dataUrl).split(',')
  const mime = /data:(.*?);base64/.exec(header)?.[1] || 'application/octet-stream'
  const binary = atob(base64 || '')
  const bytes = new Uint8Array(binary.length)
  for (let i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i)
  return new Blob([bytes], { type: mime })
}

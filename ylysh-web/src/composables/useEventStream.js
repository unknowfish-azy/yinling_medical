import { onBeforeUnmount, onMounted, ref } from 'vue'
import { API_BASE } from '../config'
import { getToken } from '../utils/auth'

/**
 * 家属端实时事件流（SSE）。
 * 全局只维持一条 EventSource，多个页面/组件通过 useEventStream 注册各自的处理函数。
 * 断线后按指数退避重连（2s → 4s → ... → 30s），页面仍保留低频轮询兜底。
 */
const listeners = new Set()
const connected = ref(false)

let source = null
let retryTimer = null
let retryDelay = 2000
let refCount = 0

function emit(event) {
  listeners.forEach((listener) => {
    try {
      listener(event)
    } catch (error) {
      // 单个监听器异常不影响其他监听器
    }
  })
}

function parseEvent(raw, type) {
  try {
    return { type, ...JSON.parse(raw.data || '{}') }
  } catch (error) {
    return { type }
  }
}

function closeSource() {
  if (retryTimer) {
    window.clearTimeout(retryTimer)
    retryTimer = null
  }
  if (source) {
    source.close()
    source = null
  }
  connected.value = false
}

function scheduleReconnect() {
  if (refCount <= 0 || retryTimer) return
  // 未登录/被登出时没有 token，重连必然失败，直接停止退避，等重新 acquire 再连
  if (!getToken()) {
    connected.value = false
    return
  }
  retryTimer = window.setTimeout(() => {
    retryTimer = null
    connect()
  }, retryDelay)
  retryDelay = Math.min(retryDelay * 2, 30000)
}

async function fetchTicket() {
  const res = await fetch(`${API_BASE}/api/events/ticket`, {
    headers: { Authorization: `Bearer ${getToken()}` },
  })
  if (!res.ok) {
    throw new Error(`获取订阅票据失败：${res.status}`)
  }
  const body = await res.json()
  return body?.data?.ticket || body?.ticket || null
}

async function connect() {
  const token = getToken()
  if (!token || typeof EventSource === 'undefined') {
    connected.value = false
    return
  }
  if (source) return

  // 长时效 JWT 不再进入 URL：先用 Authorization 头换取 60 秒有效的一次性票据
  let ticket = null
  try {
    ticket = await fetchTicket()
  } catch (error) {
    connected.value = false
    return
  }
  if (!ticket) {
    connected.value = false
    return
  }

  const url = `${API_BASE}/api/events/subscribe?ticket=${encodeURIComponent(ticket)}`
  source = new EventSource(url)
  source.addEventListener('connected', () => {
    connected.value = true
    retryDelay = 2000
  })
  source.addEventListener('sos', (event) => emit(parseEvent(event, 'sos')))
  source.addEventListener('record', (event) => emit(parseEvent(event, 'record')))
  // 家属主动提醒：created 多端同步，acked 表示老人已确认
  source.addEventListener('reminder', (event) => emit(parseEvent(event, 'reminder')))
  source.onerror = () => {
    connected.value = false
    // EventSource 自带重连会绕过退避策略，这里统一关闭后自行重连
    closeSource()
    scheduleReconnect()
  }
}

function acquire() {
  refCount += 1
  if (refCount === 1) {
    retryDelay = 2000
    connect()
  }
}

function release() {
  refCount = Math.max(0, refCount - 1)
  if (refCount === 0) {
    closeSource()
  }
}

/**
 * 在组件中使用事件流：挂载时注册监听并确保连接，卸载时自动注销。
 * @param {(event: { type: string }) => void} handler
 */
export function useEventStream(handler) {
  onMounted(() => {
    listeners.add(handler)
    acquire()
  })
  onBeforeUnmount(() => {
    listeners.delete(handler)
    release()
  })
  return { connected }
}

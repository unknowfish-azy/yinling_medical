import request from './request'

/** 设备上报签名算法与后端 IotSignatureService 保持一致 */
const CANONICAL_FIELDS = ['deviceSn', 'timestamp', 'nonce', 'eventType', 'valueInt', 'valueText']
const secretCache = new Map()

/** 当前家属绑定老人的设备列表 */
export async function getIotDevices() {
  const response = await request.get('/api/iot/devices')
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 设备事件流水 */
export async function getIotEvents({ deviceSn, limit = 20 } = {}) {
  const params = { limit }
  if (deviceSn) params.deviceSn = deviceSn
  const response = await request.get('/api/iot/events', { params })
  const data = response.data?.data
  return Array.isArray(data) ? data : []
}

/** 家属端为绑定设备下发/获取 HMAC 密钥（真实设备在产线烧录） */
async function getDeviceSecret(deviceSn) {
  if (secretCache.has(deviceSn)) return secretCache.get(deviceSn)
  const cached = sessionStorage.getItem(`iot_secret_${deviceSn}`)
  if (cached) {
    secretCache.set(deviceSn, cached)
    return cached
  }
  const response = await request.post(`/api/iot/devices/${encodeURIComponent(deviceSn)}/secret`)
  const body = response.data ?? {}
  if (body.code !== 0 || !body.data?.secret) {
    throw new Error(body.message || '设备密钥下发失败')
  }
  secretCache.set(deviceSn, body.data.secret)
  sessionStorage.setItem(`iot_secret_${deviceSn}`, body.data.secret)
  return body.data.secret
}

function canonicalString(payload, timestamp, nonce) {
  const values = {
    deviceSn: payload.deviceSn,
    timestamp,
    nonce,
    eventType: payload.eventType,
    valueInt: payload.valueInt ?? '',
    valueText: payload.valueText ?? ''
  }
  return CANONICAL_FIELDS.map((field) => values[field]).join('\n')
}

async function hmacHex(secret, message) {
  const key = await crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(secret),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign']
  )
  const signature = await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(message))
  return Array.from(new Uint8Array(signature))
    .map((byte) => byte.toString(16).padStart(2, '0'))
    .join('')
}

/**
 * 设备上报，真实设备与模拟器共用。
 * 模拟器自动完成 HMAC-SHA256 签名、时间戳与一次性 nonce，后端据此拦截伪造与重放。
 * @param {{deviceSn: string, eventType: string, valueInt?: number, valueText?: string}} payload
 */
export async function reportIotEvent(payload) {
  const secret = await getDeviceSecret(payload.deviceSn)
  const timestamp = Math.floor(Date.now() / 1000)
  const nonce = crypto.randomUUID()
  const signature = await hmacHex(secret, canonicalString(payload, timestamp, nonce))
  const response = await request.post('/api/iot/report', payload, {
    headers: {
      'X-IoT-Timestamp': String(timestamp),
      'X-IoT-Nonce': nonce,
      'X-IoT-Signature': signature
    }
  })
  return response.data
}

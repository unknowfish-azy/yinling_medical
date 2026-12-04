const SOS_QUEUE_KEY = 'elder-offline-sos-queue'
const FAMILY_CONTACT_KEY = 'elder-family-contact-cache'
const MAX_QUEUE = 3
const MAX_CONTACTS = 5
const DEDUPE_WINDOW_MS = 10000

function readJson(key, fallback) {
  try {
    const raw = localStorage.getItem(key)
    return raw ? JSON.parse(raw) : fallback
  } catch {
    return fallback
  }
}

function writeJson(key, value) {
  try {
    localStorage.setItem(key, JSON.stringify(value))
  } catch {
    // 本地存储不可用时不影响在线呼救
  }
}

function contactKey(elderId) {
  return String(elderId ?? 'unknown')
}

function normalizePhone(value) {
  return String(value || '').replace(/[^\d+]/g, '')
}

/** 缓存家属电话：老人端断网时仍能显示可拨打的联系人 */
export function cacheFamilyContacts(elderId, contacts) {
  const list = Array.isArray(contacts) ? contacts : []
  const cleaned = list
    .map((item) => ({
      nickname: String(item?.nickname || item?.name || '').trim(),
      relation: String(item?.relation || '').trim(),
      phone: normalizePhone(item?.phone)
    }))
    .filter((item) => item.phone)
    .slice(0, MAX_CONTACTS)
  const all = readJson(FAMILY_CONTACT_KEY, {})
  if (cleaned.length) {
    all[contactKey(elderId)] = cleaned
    writeJson(FAMILY_CONTACT_KEY, all)
  }
  return cleaned
}

/** 读取缓存家属电话；没有缓存时返回空数组 */
export function getCachedFamilyContacts(elderId) {
  const all = readJson(FAMILY_CONTACT_KEY, {})
  const list = all[contactKey(elderId)]
  return Array.isArray(list) ? list : []
}

/** 离线 SOS 入队；10 秒内同一老人的重复点击只记录一次 */
export function queueOfflineSos({ elderId, elderlyName, occurredAt } = {}) {
  const queue = getOfflineSosQueue()
  const now = Date.now()
  const recent = queue.find(
    (item) => String(item.elderId ?? '') === String(elderId ?? '') && now - item.createdAt < DEDUPE_WINDOW_MS
  )
  if (recent) {
    return { item: recent, duplicated: true, queue }
  }
  const item = {
    id: `sos-${now}-${Math.random().toString(36).slice(2, 8)}`,
    elderId: elderId ?? null,
    elderlyName: String(elderlyName || '').trim(),
    occurredAt: occurredAt || new Date(now).toISOString(),
    createdAt: now
  }
  const next = [...queue, item].slice(-MAX_QUEUE)
  writeJson(SOS_QUEUE_KEY, next)
  return { item, duplicated: false, queue: next }
}

export function getOfflineSosQueue() {
  const queue = readJson(SOS_QUEUE_KEY, [])
  return Array.isArray(queue) ? queue.filter((item) => item && item.id) : []
}

export function offlineSosSize() {
  return getOfflineSosQueue().length
}

export function removeOfflineSos(id) {
  const next = getOfflineSosQueue().filter((item) => item.id !== id)
  writeJson(SOS_QUEUE_KEY, next)
  return next
}

/** 拨号目标：120 永远排第一，家属电话按缓存顺序排列且去重 */
export function buildEmergencyDialTargets(contacts) {
  const targets = [{ label: '120 急救', phone: '120', kind: 'emergency' }]
  const seen = new Set(['120'])
  for (const item of Array.isArray(contacts) ? contacts : []) {
    const phone = normalizePhone(item?.phone)
    if (!phone || seen.has(phone)) continue
    seen.add(phone)
    targets.push({
      label: [item.nickname, item.relation].filter(Boolean).join(' · ') || '家人',
      phone,
      kind: 'family'
    })
  }
  return targets
}

/** 后端 createTime 使用 yyyy-MM-dd HH:mm:ss；离线补发时保留原始呼救时间 */
export function toBackendDateTime(value) {
  const date = value ? new Date(value) : new Date()
  if (Number.isNaN(date.getTime())) return ''
  const pad = (n) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(
    date.getMinutes()
  )}:${pad(date.getSeconds())}`
}
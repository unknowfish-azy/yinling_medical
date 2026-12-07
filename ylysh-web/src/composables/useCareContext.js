import { computed, ref } from 'vue'
import { getFamilyContext, getPendingBindings, getPendingCount } from '../api/family'
import { getPlanList } from '../api/plan'
import { getEmergencyList } from '../api/emergency'
import { getRecordList } from '../api/record'
import { getToken } from '../utils/auth'
import { useCareSubjectStore } from '../stores/careSubject'

/**
 * 「待关注」统一数据源（模块级单例）
 *
 * 顶栏消息中心与首页右侧上下文栏都展示呼救 / 严重漏服 / 待确认申请。
 * 之前两处各调一次接口，且一处按当前老人过滤、一处按全账号统计，
 * 导致同一屏的两个「待关注」数字不一致；切换账号后也没有统一失效。
 *
 * 这里收敛为唯一状态源：
 * - 首选聚合接口 /api/family/context（与当前老人同一 scope）；
 * - 聚合接口不可用时按相同口径回退到分接口；
 * - 单项失败标记 unknown，界面显示「—」而不是把未知当 0。
 */
const plans = ref([])
const sosCount = ref(0)
const severeCount = ref(0)
const pendingCount = ref(0)
const loading = ref(false)
const loaded = ref(false)
const failed = ref(false)
/** 单项数据是否未知：未知时展示「—」，避免把请求失败误报成 0 */
const unknown = ref({ sos: false, severe: false, pending: false })

const hasAttention = computed(
  () => sosCount.value > 0 || severeCount.value > 0 || pendingCount.value > 0
)

let controller = null
let inflight = null
let inflightKey = ''
let scopeKey = ''

function isCanceled(error) {
  return error?.code === 'ERR_CANCELED' || error?.name === 'AbortError'
}

function normalizePlans(list, elderId) {
  const seen = new Set()
  const result = []
  for (const plan of Array.isArray(list) ? list : []) {
    if (!plan) continue
    if (plan.status !== undefined && Number(plan.status) !== 1) continue
    if (
      elderId != null &&
      plan.elderId !== undefined &&
      plan.elderId !== null &&
      Number(plan.elderId) !== Number(elderId)
    ) {
      continue
    }
    const key = plan.id ?? `${plan.elderId}|${plan.medicineName}|${plan.remindTime}`
    if (seen.has(key)) continue
    seen.add(key)
    result.push(plan)
    if (result.length >= 60) break
  }
  return result
}

function countUnique(list, elderId) {
  const seen = new Set()
  let total = 0
  for (const item of Array.isArray(list) ? list : []) {
    if (!item) continue
    if (
      elderId != null &&
      item.elderId !== undefined &&
      item.elderId !== null &&
      Number(item.elderId) !== Number(elderId)
    ) {
      continue
    }
    const key = item.id ?? `${item.elderId}|${item.createTime}|${item.eventType}`
    if (seen.has(key)) continue
    seen.add(key)
    total += 1
  }
  return total
}

function applyContext(data, elderId) {
  plans.value = normalizePlans(data?.plans, elderId)
  sosCount.value = Math.max(0, Number(data?.sosCount) || 0)
  severeCount.value = Math.max(0, Number(data?.severeCount) || 0)
  pendingCount.value = Math.max(0, Number(data?.pendingCount) || 0)
}

/** 聚合接口异常时的降级：四个分接口并行取，口径与 context 保持一致 */
async function loadLegacy(elderId, key, signal) {
  const pendingTask = elderId != null
    ? getPendingBindings(elderId)
    : getPendingCount()
  const results = await Promise.allSettled([
    getPlanList(),
    getEmergencyList(0, { silent: true }),
    getRecordList({ page: 1, size: 1, status: 7, elderId: elderId || undefined }),
    pendingTask
  ])
  if (signal.aborted || scopeKey !== key) return
  const [planResult, sosResult, recordResult, pendingResult] = results
  const nextUnknown = { sos: false, severe: false, pending: false }

  if (planResult.status === 'fulfilled') {
    plans.value = normalizePlans(planResult.value, elderId)
  }
  if (sosResult.status === 'fulfilled') {
    sosCount.value = countUnique(sosResult.value, elderId)
  } else {
    nextUnknown.sos = true
  }
  if (recordResult.status === 'fulfilled') {
    severeCount.value = Math.max(0, Number(recordResult.value?.stats?.severe) || 0)
  } else {
    nextUnknown.severe = true
  }
  if (pendingResult.status === 'fulfilled') {
    const value = pendingResult.value
    pendingCount.value = Array.isArray(value)
      ? value.length
      : Math.max(0, Number(value) || 0)
  } else if (String(pendingResult.reason?.message || '').includes('主联系人')) {
    // 非主联系人没有可审批的申请，聚合接口同样返回 0，这里保持同一语义
    pendingCount.value = 0
  } else {
    nextUnknown.pending = true
  }

  unknown.value = nextUnknown
  failed.value = results.every((result) => result.status === 'rejected')
}

async function refreshContext({ force = false } = {}) {
  if (!getToken()) {
    resetCareContext()
    return
  }
  const { subjectId } = useCareSubjectStore()
  const elderId = subjectId.value || null
  const key = elderId == null ? 'all' : String(elderId)
  if (inflight && inflightKey === key && !force) return inflight

  controller?.abort()
  const current = new AbortController()
  controller = current
  inflightKey = key
  scopeKey = key
  loading.value = true
  failed.value = false

  const task = (async () => {
    try {
      const data = await getFamilyContext(elderId, { signal: current.signal })
      if (current.signal.aborted || scopeKey !== key) return
      applyContext(data, elderId)
      unknown.value = { sos: false, severe: false, pending: false }
      failed.value = false
    } catch (error) {
      if (isCanceled(error) || current.signal.aborted) return
      await loadLegacy(elderId, key, current.signal)
    } finally {
      if (controller === current) {
        loading.value = false
        loaded.value = true
        inflight = null
      }
    }
  })()
  inflight = task
  return task
}

/** 退出登录 / 切换账号：清空共享状态，避免下个账号沿用上一个账号的数字 */
function resetCareContext() {
  controller?.abort()
  controller = null
  inflight = null
  inflightKey = ''
  scopeKey = ''
  plans.value = []
  sosCount.value = 0
  severeCount.value = 0
  pendingCount.value = 0
  loading.value = false
  loaded.value = false
  failed.value = false
  unknown.value = { sos: false, severe: false, pending: false }
}

export function useCareContext() {
  return {
    plans,
    sosCount,
    severeCount,
    pendingCount,
    loading,
    loaded,
    failed,
    unknown,
    hasAttention,
    refreshContext,
    resetCareContext
  }
}
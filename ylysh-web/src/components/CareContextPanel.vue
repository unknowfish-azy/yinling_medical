<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { AlarmClock, ArrowRight, Bell, ChatDotRound, List, UserFilled } from '@element-plus/icons-vue'
import { getPlanList } from '../api/plan'
import { getEmergencyList } from '../api/emergency'
import { getRecordList } from '../api/record'
import { getFamilyContext, getPendingCount } from '../api/family'
import { useEventStream } from '../composables/useEventStream'
import { useElderStore } from '../stores/elder'
import { getToken } from '../utils/auth'

/**
 * 右侧照护上下文栏
 *
 * 工作台式布局的核心：不管当前在看哪个功能页，右侧始终能看到
 * 「正在照看谁、今天吃什么药、有什么没处理」，减少来回跳页。
 * 数据优先走聚合接口 /api/family/context；老后端没有该接口时回退到分接口。
 */
const props = defineProps({
  compact: { type: Boolean, default: false }
})

const router = useRouter()
const { activeElder, activeElderId } = useElderStore()
const elder = computed(() => activeElder.value)
const avatarText = computed(() => (elder.value?.name || '老').slice(0, 1))

const plans = ref([])
const sosCount = ref(0)
const severeCount = ref(0)
const pendingCount = ref(0)
const loading = ref(true)
const failed = ref(false)

// 右栏迷你趋势：用现有记录接口按天聚合，近 7 天没有确认也没有漏服时整块隐藏
const trend = ref([])
const trendMax = computed(() => Math.max(1, ...trend.value.map((day) => day.confirmed)))
const trendTotal = computed(() => trend.value.reduce((sum, day) => sum + day.confirmed, 0))
const trendHasData = computed(() => trend.value.some((day) => day.confirmed > 0 || day.missed > 0))

function buildTrend(list) {
  const pad = (value) => String(value).padStart(2, '0')
  const buckets = new Map()
  ;(list || []).forEach((row) => {
    const key = row?.time ? String(row.time).slice(0, 10) : ''
    if (!key) return
    if (!buckets.has(key)) buckets.set(key, { confirmed: 0, missed: 0 })
    const bucket = buckets.get(key)
    if (Number(row.status) === 3) bucket.confirmed += 1
    else if (Number(row.status) === 6 || Number(row.status) === 7) bucket.missed += 1
  })
  const now = new Date()
  const weekdays = ['日', '一', '二', '三', '四', '五', '六']
  const days = []
  for (let offset = 6; offset >= 0; offset -= 1) {
    const date = new Date(now.getFullYear(), now.getMonth(), now.getDate() - offset)
    const key = `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
    const bucket = buckets.get(key) || { confirmed: 0, missed: 0 }
    days.push({
      key,
      weekday: weekdays[date.getDay()],
      ...bucket,
      today: offset === 0
    })
  }
  return days
}

let trendSeq = 0

async function loadTrend() {
  if (!getToken()) {
    trend.value = []
    return
  }
  const seq = ++trendSeq
  try {
    // 7 天最多约 21 剂，50 条足够覆盖；接口固定按时间倒序
    const result = await getRecordList({ page: 1, size: 50, elderId: activeElderId.value || undefined })
    if (seq !== trendSeq) return
    trend.value = buildTrend(result.list || [])
  } catch {
    if (seq === trendSeq) trend.value = []
  }
}

const todayPlans = computed(() => {
  const elderId = elder.value?.id
  return plans.value
    .filter((plan) => {
      if (plan.status !== undefined && Number(plan.status) !== 1) return false
      if (elderId === undefined || plan.elderId === undefined || plan.elderId === null) return true
      return Number(plan.elderId) === Number(elderId)
    })
    .slice()
    .sort((a, b) => String(a.remindTime || '').localeCompare(String(b.remindTime || '')))
    .slice(0, props.compact ? 3 : 4)
})

const actions = [
  { label: '用药记录', path: '/records', icon: List },
  { label: '用药计划', path: '/plan', icon: AlarmClock },
  { label: '紧急呼救', path: '/emergency', icon: Bell },
  { label: '问智能体', path: '/agent', icon: ChatDotRound }
]

async function load() {
  // 管理员登录但未登录家属端（如 /model、/cloud、/device 平台能力页）时没有家属令牌，
  // 请求必然 401 并触发跳回家属登录页，这里直接跳过，右栏保持空态
  if (!getToken()) {
    plans.value = []
    sosCount.value = 0
    severeCount.value = 0
    pendingCount.value = 0
    trend.value = []
    failed.value = false
    loading.value = false
    return
  }
  // 趋势与聚合数据并行拉取，慢一点不影响右栏主体
  loadTrend()
  // 切换老人或组件卸载时取消上一次请求，避免旧数据回写到新对象上
  controller?.abort()
  const current = new AbortController()
  controller = current
  loading.value = true
  failed.value = false
  try {
    const data = await getFamilyContext(activeElderId.value, { signal: current.signal })
    plans.value = data.plans
    sosCount.value = data.sosCount
    severeCount.value = data.severeCount
    pendingCount.value = data.pendingCount
    failed.value = false
  } catch (error) {
    if (isCanceled(error)) return
    // 后端未升级 / 聚合接口异常时回退到原有分接口，右栏不至于整块空掉
    await loadLegacy(current.signal)
  } finally {
    if (controller === current) loading.value = false
  }
}

function isCanceled(error) {
  return error?.code === 'ERR_CANCELED' || error?.name === 'AbortError'
}

async function loadLegacy(signal) {
  const results = await Promise.allSettled([
    getPlanList(),
    getEmergencyList(0, { silent: true }),
    getRecordList({ page: 1, size: 1, status: 7, elderId: activeElderId.value || undefined }),
    getPendingCount()
  ])
  if (signal.aborted) return
  const [planResult, sosResult, recordResult, pendingResult] = results
  plans.value = planResult.status === 'fulfilled' ? planResult.value : []
  sosCount.value = sosResult.status === 'fulfilled' ? sosResult.value.length : 0
  severeCount.value = recordResult.status === 'fulfilled'
    ? Number(recordResult.value?.stats?.severe) || 0
    : 0
  pendingCount.value = pendingResult.status === 'fulfilled' ? pendingResult.value : 0
  // 全部接口都失败时，不能把「0 条呼救」当成真的没事
  failed.value = results.every((result) => result.status === 'rejected')
}

function go(path) {
  router.push(path)
}

/** 「去处理」按当前真实待办跳转：呼救优先，其次漏服记录，最后才是预警页 */
function goAttention() {
  if (sosCount.value > 0) {
    go('/emergency')
    return
  }
  if (severeCount.value > 0) {
    go('/records?status=7')
    return
  }
  if (pendingCount.value > 0) {
    go('/care')
    return
  }
  go('/alerts')
}

let controller = null
let refreshTimer = null
let debounceTimer = null

// 顶栏切换老人后，右栏立即跟着换；趋势先清空，避免短暂显示上一位老人的柱子
watch(activeElderId, () => {
  trend.value = []
  load()
})

useEventStream(() => {
  if (debounceTimer) return
  debounceTimer = window.setTimeout(() => {
    debounceTimer = null
    load()
  }, 900)
})

onMounted(() => {
  load()
  refreshTimer = window.setInterval(() => {
    if (typeof document !== 'undefined' && document.hidden) return
    load()
  }, 60000)
})

onBeforeUnmount(() => {
  controller?.abort()
  if (refreshTimer) window.clearInterval(refreshTimer)
  if (debounceTimer) window.clearTimeout(debounceTimer)
})
</script>

<template>
  <div class="ctx" :class="{ compact }">
    <section class="ctx-profile">
      <span class="ctx-avatar">{{ avatarText }}</span>
      <div class="ctx-identity">
        <span class="ctx-name">{{ elder?.name || '未绑定老人' }}</span>
        <span class="ctx-meta">
          <i class="ctx-live"></i>
          {{ elder ? '居家守护中' : '去绑定老人后同步数据' }}
        </span>
      </div>
      <button type="button" class="ctx-link" @click="go('/elders')">
        档案
        <el-icon><ArrowRight /></el-icon>
      </button>
    </section>

    <section class="ctx-block">
      <header class="ctx-head">
        <span>今日用药</span>
        <button type="button" class="ctx-more" @click="go('/plan')">全部计划</button>
      </header>
      <ul class="plan-list">
        <li v-for="plan in todayPlans" :key="plan.id ?? `${plan.medicineName}-${plan.remindTime}`" class="plan-row">
          <span class="plan-time">{{ (plan.remindTime || '--:--').slice(0, 5) }}</span>
          <span class="plan-body">
            <b>{{ plan.medicineName || '未命名药品' }}</b>
            <em>{{ plan.dosage || '按计划服用' }}</em>
          </span>
        </li>
        <li v-if="!todayPlans.length" class="ctx-empty">
          {{ loading ? '正在同步用药计划…' : '暂无启用中的用药计划' }}
        </li>
      </ul>
    </section>

    <section class="ctx-block">
      <header class="ctx-head">
        <span>待关注</span>
        <button type="button" class="ctx-more" @click="goAttention">去处理</button>
      </header>
      <button type="button" class="alert-row" @click="go('/emergency')">
        <span class="alert-dot danger"></span>
        <span class="alert-label">待处理紧急呼救</span>
        <b class="alert-count" :class="{ hot: sosCount > 0 }">{{ failed ? '—' : sosCount }}</b>
      </button>
      <button type="button" class="alert-row" @click="go('/records?status=7')">
        <span class="alert-dot warn"></span>
        <span class="alert-label">严重漏服记录</span>
        <b class="alert-count" :class="{ hot: severeCount > 0 }">{{ failed ? '—' : severeCount }}</b>
      </button>
      <button v-if="pendingCount" type="button" class="alert-row" @click="go('/care')">
        <span class="alert-dot info"></span>
        <span class="alert-label">待确认家属申请</span>
        <b class="alert-count">{{ pendingCount }}</b>
      </button>
      <p v-if="failed && !loading" class="ctx-empty">关注数据加载失败，稍后会自动重试</p>
      <p v-else-if="!sosCount && !severeCount && !pendingCount" class="ctx-empty">暂无需要立即处理的事项</p>
    </section>

    <section v-if="trendHasData" class="ctx-block">
      <header class="ctx-head">
        <span>近 7 天服药确认</span>
        <button type="button" class="ctx-more" @click="go('/records')">明细</button>
      </header>
      <div class="ctx-trend" role="img" :aria-label="`近 7 天共确认服药 ${trendTotal} 次`">
        <div v-for="day in trend" :key="day.key" class="trend-col">
          <span
            class="trend-bar"
            :class="{ zero: !day.confirmed, today: day.today }"
            :style="{ height: `${Math.max(4, Math.round((day.confirmed / trendMax) * 100))}%` }"
            :title="`周${day.weekday} 确认 ${day.confirmed} 次${day.missed ? ` · 漏服 ${day.missed} 次` : ''}`"
          ></span>
          <span class="trend-day" :class="{ today: day.today }">{{ day.weekday }}</span>
        </div>
      </div>
      <p class="trend-summary">近 7 天共确认 {{ trendTotal }} 次</p>
    </section>

    <section class="ctx-block">
      <header class="ctx-head">
        <span>快捷操作</span>
        <button type="button" class="ctx-more" @click="go('/cases')">
          <el-icon><UserFilled /></el-icon>
          病例档案
        </button>
      </header>
      <div class="quick-grid">
        <button
          v-for="action in actions"
          :key="action.path"
          type="button"
          class="quick-btn"
          @click="go(action.path)"
        >
          <el-icon><component :is="action.icon" /></el-icon>
          {{ action.label }}
        </button>
      </div>
    </section>
  </div>
</template>

<style scoped>
.ctx {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.ctx.compact {
  gap: 14px;
}

.ctx-profile {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 14px;
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border);
  border-radius: 18px;
  box-shadow: var(--app-shadow-sm);
}

.ctx-avatar {
  flex: none;
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  font-size: 17px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, var(--page-accent-light, #5eead4), var(--page-accent, #0f766e));
  border-radius: 14px;
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.35);
}

.ctx-identity {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.ctx-name {
  font-size: 15px;
  font-weight: 650;
  color: var(--app-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ctx-meta {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11.5px;
  color: var(--app-text-muted);
}

.ctx-live {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #3dd6bf;
  box-shadow: 0 0 0 3px rgba(61, 214, 191, 0.16);
}

.ctx-link {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 5px 8px;
  font-size: 11.5px;
  color: var(--app-primary);
  background: var(--app-primary-soft);
  border: 1px solid transparent;
  border-radius: 999px;
  cursor: pointer;
  transition: background-color var(--app-transition);
}

.ctx-link:hover {
  background: #d9f2ee;
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
}

.ctx-block {
  display: flex;
  flex-direction: column;
  gap: 9px;
  padding: 14px;
  background: rgba(255, 253, 248, 0.92);
  border: 1px solid var(--app-border);
  border-radius: 18px;
  box-shadow: var(--app-shadow-sm);
}

.ctx.compact .ctx-block {
  padding: 12px;
}

.ctx-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--app-text-sub);
}

.ctx-more {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 4px;
  font-size: 11px;
  color: var(--app-text-muted);
  background: transparent;
  border: none;
  border-radius: 6px;
  cursor: pointer;
  transition: color var(--app-transition);
}

.ctx-more:hover {
  color: var(--page-accent, #0d9488);
}

.plan-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
}

.plan-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 7px 0;
  border-top: 1px dashed var(--app-border);
}

.plan-row:first-child {
  padding-top: 0;
  border-top: none;
}

.plan-time {
  flex: none;
  min-width: 42px;
  font-size: 12px;
  font-weight: 650;
  color: var(--page-primary, #0d9488);
  font-variant-numeric: tabular-nums;
}

.plan-body {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.plan-body b {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.plan-body em {
  font-style: normal;
  font-size: 11px;
  color: var(--app-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.alert-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 7px 0;
  text-align: left;
  background: transparent;
  border: none;
  border-top: 1px dashed var(--app-border);
  cursor: pointer;
}

.alert-row:first-of-type {
  border-top: none;
  padding-top: 0;
}

.alert-dot {
  flex: none;
  width: 7px;
  height: 7px;
  border-radius: 50%;
}

.alert-dot.danger {
  background: #ef4444;
}

.alert-dot.warn {
  background: #f59e0b;
}

.alert-dot.info {
  background: #3b82f6;
}

.alert-label {
  flex: 1;
  font-size: 12.5px;
  color: var(--app-text-sub);
}

.alert-count {
  font-size: 14px;
  font-weight: 700;
  color: var(--app-text-muted);
  font-variant-numeric: tabular-nums;
}

.alert-count.hot {
  color: var(--app-danger, #d95563);
}

.quick-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.quick-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  padding: 8px 6px;
  font-size: 12px;
  color: var(--app-text-sub);
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border);
  border-radius: 11px;
  cursor: pointer;
  transition:
    color var(--app-transition),
    border-color var(--app-transition),
    background-color var(--app-transition);
}

.quick-btn:hover {
  color: var(--page-primary, #0f766e);
  background: var(--app-surface, #fffdf8);
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
}

.ctx-empty {
  margin: 0;
  padding: 4px 0 2px;
  font-size: 11.5px;
  color: var(--app-text-muted);
}

/* 近 7 天迷你柱：只做趋势提示，不引入图表库 */
.ctx-trend {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 6px;
  height: 58px;
  padding: 4px 2px 0;
}

.trend-col {
  display: flex;
  flex: 1;
  flex-direction: column;
  align-items: center;
  justify-content: flex-end;
  gap: 5px;
  height: 100%;
  min-width: 0;
}

.trend-bar {
  width: 100%;
  max-width: 18px;
  min-height: 4px;
  background: linear-gradient(180deg, var(--page-accent-light, #5eead4), var(--page-accent, #0f766e));
  border-radius: 6px 6px 3px 3px;
  transition: height 0.3s ease;
}

.trend-bar.zero {
  background: rgba(120, 120, 128, 0.18);
}

.trend-bar.today {
  box-shadow: 0 0 0 2px var(--page-accent-soft, rgba(15, 118, 110, 0.16));
}

.trend-day {
  font-size: 10px;
  line-height: 1;
  color: var(--app-text-muted);
}

.trend-day.today {
  font-weight: 700;
  color: var(--page-primary, #0f766e);
}

.trend-summary {
  margin: 8px 0 0;
  font-size: 11.5px;
  color: var(--app-text-muted);
}
</style>

<style scoped>
/* iOS 26 分组列表风：白色玻璃小卡 + 发丝分割线 + 系统蓝操作色 */
.ctx {
  gap: 12px;
}

.ctx-profile,
.ctx-block {
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(255, 255, 255, 0.76);
  border-radius: 20px;
  box-shadow:
    0 1px 1px rgba(15, 23, 42, 0.03),
    0 12px 28px -24px rgba(15, 23, 42, 0.4);
  backdrop-filter: blur(20px) saturate(180%);
  -webkit-backdrop-filter: blur(20px) saturate(180%);
}

.ctx-profile {
  padding: 13px;
}

.ctx-avatar {
  border-radius: 14px;
  background: linear-gradient(135deg, #5e5ce6, #0a84ff);
}

.ctx-live {
  background: #34c759;
  box-shadow: 0 0 0 3px rgba(52, 199, 89, 0.16);
}

.ctx-link {
  color: #007aff;
  background: rgba(0, 122, 255, 0.1);
}

.ctx-link:hover {
  background: rgba(0, 122, 255, 0.16);
  border-color: transparent;
}

.ctx-head {
  font-size: 12px;
  letter-spacing: 0.02em;
  color: var(--app-text-muted);
}

.ctx-more {
  color: #007aff;
}

.ctx-more:hover {
  color: #0062cc;
}

.plan-row,
.alert-row {
  border-top: 1px solid rgba(60, 60, 67, 0.1);
}

.plan-time {
  color: #007aff;
}

.plan-body b {
  color: var(--app-text);
}

.plan-body em {
  color: var(--app-text-muted);
}

.alert-dot.danger {
  background: #ff3b30;
}

.alert-dot.warn {
  background: #ff9500;
}

.alert-dot.info {
  background: #007aff;
}

.alert-label {
  color: var(--app-text-sub);
}

.alert-count.hot {
  color: #ff3b30;
}

.quick-btn {
  color: var(--app-text-sub);
  background: var(--app-border);
  border-color: transparent;
  border-radius: 12px;
}

.quick-btn:hover {
  color: #007aff;
  background: rgba(0, 122, 255, 0.1);
  border-color: transparent;
}

.ctx-empty {
  color: rgba(60, 60, 67, 0.5);
}
</style>

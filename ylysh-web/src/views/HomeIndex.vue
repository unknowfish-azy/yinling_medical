<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  AlarmClock,
  ArrowRight,
  Bell,
  ChatDotRound,
  ChatLineSquare,
  DataBoard,
  Document,
  EditPen,
  Headset,
  List,
  Location,
  Lock,
  Microphone,
  MoreFilled,
  Notebook,
  OfficeBuilding,
  Promotion,
  Setting,
  TrendCharts,
  User,
  UserFilled,
  Warning
} from '@element-plus/icons-vue'
import {
  confirmPendingAction,
  dismissPendingAction,
  streamChatWithAgent,
  submitAgentFeedback
} from '../api/agent'
import { getHomeOverview } from '../api/home'
import { getPlanList } from '../api/plan'
import { getRecordList } from '../api/record'
import { getToken, getUser } from '../utils/auth'
import { renderMarkdown } from '../utils/markdown'
import { useSpeech } from '../composables/useSpeech'
import { useElderStore } from '../stores/elder'
import { VOICE_STATUS } from '../constants/status'
import { vCountUp, vIosSwipe, vMagnetic, vSpotlight } from '../utils/motion'
import { animateSpring } from '../utils/spring'
import CareContextPanel from '../components/CareContextPanel.vue'

const router = useRouter()
const SESSION_KEY = 'home-agent-session-id'

const { elders, activeElderId, activeElder, eldersLoaded, eldersLoading, eldersError, setActiveElder, ensureEldersLoaded } = useElderStore()
const nickname = getUser()?.nickname || getUser()?.username || '家属'
const showElderPicker = computed(() => (elders.value?.length || 0) > 1)
// 绑定状态三种态：已绑定 / 正在同步 / 同步失败（可重试），避免先闪一下「未绑定老人」
const bindingFailed = computed(
  () => eldersError.value && !elders.value.length && !eldersLoading.value
)
const bindingName = computed(() => {
  if (activeElder.value) return activeElder.value.name
  if (eldersLoading.value && !eldersLoaded.value) return '正在同步绑定信息…'
  if (bindingFailed.value) return '绑定信息同步失败'
  if (elders.value.length) return '请选择老人'
  return '未绑定老人'
})
const bindingMeta = computed(() => {
  if (eldersLoading.value && !eldersLoaded.value) return '正在与云端核对绑定关系'
  if (bindingFailed.value) return '网络异常，未取到最新绑定信息'
  return `${elders.value.length} 位老人 · 数据实时同步`
})

function retryElders() {
  ensureEldersLoaded({ force: true })
}

const greeting = computed(() => {
  const hour = new Date().getHours()
  if (hour < 6) return '夜深了'
  if (hour < 11) return '早上好'
  if (hour < 14) return '中午好'
  if (hour < 18) return '下午好'
  return '晚上好'
})

const dateText = new Date().toLocaleDateString('zh-CN', {
  month: 'long',
  day: 'numeric',
  weekday: 'long'
})

// ---- 入口索引：命中页面关键词直接跳转，其余问题交给 照护决策智能体 ----
// 关键词只保留明确的“页面名/功能名”，避免把“今天状态怎么样”这类提问误判成跳转
// desc 只写「点进去能看到什么」，不写功能名重复的话；tone 是卡片色块的主色
const ENTRIES = [
  { path: '/records', label: '用药记录', desc: '每次服药与漏服明细', tone: '#1189b0', icon: List, keywords: ['用药记录', '服药记录', '吃药记录', '漏服记录', '记录列表'] },
  { path: '/plan', label: '用药计划', desc: '药品、剂量与提醒时间', tone: '#2563eb', icon: AlarmClock, keywords: ['用药计划', '排药', '用药方案', '提醒时间'] },
  { path: '/location', label: '老人定位', desc: '当前位置与出行轨迹', tone: '#0891b2', icon: Location, keywords: ['老人定位', '定位', '位置', '在哪', '轨迹', '走失', '外出'] },
  { path: '/alerts', label: '异常预警', desc: '漏服与异常集中看', tone: '#d97706', icon: Warning, keywords: ['异常预警', '漏服预警', '预警', '告警', '报警'] },
  { path: '/emergency', label: '紧急呼救', desc: 'SOS 与处理进度', tone: '#e11d48', icon: Bell, keywords: ['紧急呼救', '呼救', 'sos', '急救'] },
  { path: '/weekly', label: '健康周报', desc: '一周用药总结', tone: '#7c3aed', icon: Document, keywords: ['健康周报', '周报', '一周总结', '周总结'] },
  { path: '/medical-report', label: '就诊报告', desc: '复查要带的记录', tone: '#4f46e5', icon: TrendCharts, keywords: ['就诊报告', '就诊', '病历', '复查', '检查报告'] },
  { path: '/agent', label: '照护决策智能体', desc: '提问并附工具依据', tone: '#059669', icon: ChatDotRound, keywords: ['ai', '助手', '咨询', '智能体', '决策'] },
  { path: '/effect', label: '照护效果', desc: '依从率改善对比', tone: '#d97706', icon: TrendCharts, keywords: ['照护效果', '依从率', '改善'] },
  { path: '/care', label: '家庭协作', desc: '邀请家属共同照看', tone: '#e11d48', icon: User, keywords: ['家庭协作', '家属', '邀请', '成员'] },
  { path: '/elders', label: '老人绑定', desc: '添加与解除绑定', tone: '#0891b2', icon: UserFilled, keywords: ['绑定老人', '添加老人', '老人列表', '绑定'] },
  { path: '/notify-settings', label: '通知设置', desc: '短信与飞书提醒', tone: '#475569', icon: Setting, keywords: ['通知设置', '通知', '短信', '飞书', '提醒设置'] },
  { path: '/community-care', label: '社区关怀', desc: '上门与社区协同', tone: '#059669', icon: OfficeBuilding, keywords: ['社区关怀', '社区', '上门'] },
  { path: '/audit', label: '隐私与访问记录', desc: '谁看过这些数据', tone: '#475569', icon: Lock, keywords: ['隐私', '访问记录', '审计', '日志'] },
  { path: '/dashboard', label: '数据看板', desc: '依从率与趋势', tone: '#2563eb', icon: DataBoard, keywords: ['数据看板', '看板', '首页', '概览', '总览'] },
  // 知识闭环三个入口要在这里登记：moduleHints 靠 path 找入口，
  // 提示指向一个不在 ENTRIES 里的页面时，「建议先看」永远不会显示
  { path: '/kg/quiz', label: '用药知识测评', desc: '练习/考试双模式，错了看依据', tone: '#0e8fb8', icon: EditPen, keywords: ['用药知识测评', '测评', '摸底', '答题', '考试', '练习'] },
  { path: '/kg/review', label: '错题本', desc: '错题重练与成长档案', tone: '#b45309', icon: Notebook, keywords: ['错题本', '错题', '重练', '成长档案'] },
  { path: '/rehearsal', label: '沟通演练', desc: '练怎么跟老人开口', tone: '#7c3aed', icon: ChatLineSquare, keywords: ['沟通演练', '演练', '话术', '练习说话'] }
]

const query = ref('')
const entriesExpanded = ref(false)

// ---- 每日照护小结 + 个性化入口排序（借鉴参考项目的 AI 每日总结） ----
// 数字全从后端 overview 取，前端不自己算；模块提示只用来排入口顺序
const brief = ref(null)
const moduleHints = ref([])
const briefLoading = ref(false)
const hintReason = (path) => moduleHints.value.find((item) => item.path === path)?.reason || ''

const ONBOARD_KEY = 'ylysh-home-onboarded'
const onboarded = ref(localStorage.getItem(ONBOARD_KEY) === '1')
// 后端按 kg_mastery 判断「是否真的摸过底」，比只看本地「知道了」可靠
const assessed = ref(false)
const showOnboard = computed(() => !onboarded.value && !assessed.value)

function finishOnboard() {
  onboarded.value = true
  try {
    localStorage.setItem(ONBOARD_KEY, '1')
  } catch {
    // 隐私模式下写不进去也只影响下次是否再提示
  }
}

const orderedEntries = computed(() => {
  const priority = new Map(moduleHints.value.map((item) => [item.path, item.priority]))
  return [...ENTRIES].sort((a, b) => (priority.get(b.path) || 0) - (priority.get(a.path) || 0))
})

const visibleEntries = computed(() =>
  entriesExpanded.value ? orderedEntries.value : orderedEntries.value.slice(0, 7)
)

async function loadOverview() {
  briefLoading.value = true
  try {
    const data = await getHomeOverview()
    brief.value = data?.brief || null
    moduleHints.value = Array.isArray(data?.moduleHints) ? data.moduleHints : []
    assessed.value = data?.assessed === true
  } catch {
    // 首页是入口页，小结取不到也照常能提问、能点入口，不弹打扰提示
    brief.value = null
  } finally {
    briefLoading.value = false
  }
}

onMounted(() => {
  // 首页直达（刷新/收藏夹/外部入口）时也主动对齐一次绑定关系，不依赖 App 的首次初始化
  ensureEldersLoaded({ force: true })
  loadOverview()
})

/* ---------------------------------------------------------------------------
   门户指标：今日用药时间轴 + 依从率/风险环形
   数据全部复用既有接口，不新增后端字段：
   - 时间轴：计划列表 + 今日记录（按 planId 对应状态）；
   - 环形：/api/home/overview 的 brief.facts（昨日依从率、近 14 天风险分）。
   ------------------------------------------------------------------------- */
const todayPlans = ref([])
const todayRecordMap = ref({})
const careLoading = ref(false)

function localTodayKey() {
  const now = new Date()
  const pad = (value) => String(value).padStart(2, '0')
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`
}

async function loadTodayCare() {
  // 退出登录时 activeElderId 会先归零，此时组件尚未卸载，不能再带着空 token 发请求
  if (!getToken()) {
    todayPlans.value = []
    todayRecordMap.value = {}
    careLoading.value = false
    return
  }
  careLoading.value = true
  try {
    const [planResult, recordResult] = await Promise.allSettled([
      getPlanList(),
      getRecordList({ page: 1, size: 50, elderId: activeElderId.value || undefined })
    ])
    const elderId = activeElderId.value
    const plans = planResult.status === 'fulfilled' ? planResult.value : []
    todayPlans.value = plans
      .filter((plan) => plan.status === undefined || Number(plan.status) === 1)
      .filter((plan) => elderId == null || plan.elderId == null || Number(plan.elderId) === Number(elderId))
      .sort((a, b) => String(a.remindTime || '').localeCompare(String(b.remindTime || '')))

    const records = recordResult.status === 'fulfilled' ? recordResult.value.list : []
    const today = localTodayKey()
    const map = {}
    records
      .filter((record) => String(record.time || '').startsWith(today))
      .forEach((record) => {
        // 同一计划可能有多条记录（重试/补记），保留时间最新的一条
        const key = record.planId == null ? `record-${record.id}` : `plan-${record.planId}`
        if (!map[key] || String(record.time) > String(map[key].time)) {
          map[key] = record
        }
      })
    todayRecordMap.value = map
  } finally {
    careLoading.value = false
  }
}

/** 记录状态口径与记录列表页一致；没有记录时按提醒时间判断「未到点 / 待确认」 */
// 提醒窗口：计划时间前 30 分钟内才进入「待确认」，更早统一显示「未到点」，
// 与后端提醒/超时口径一致，避免同屏出现两个判定标准
const REMIND_WINDOW_MIN = 30

function planStatusMeta(plan) {
  const record = todayRecordMap.value[`plan-${plan.id}`] || null
  const status = record ? Number(record.status) : null
  if (status === VOICE_STATUS.CONFIRMED) return { label: '已服', tone: 'ok' }
  if (status === VOICE_STATUS.ALERT) return { label: '需关注', tone: 'warn' }
  if (status === VOICE_STATUS.SUSPECTED) return { label: '疑似漏服', tone: 'warn' }
  if (status === VOICE_STATUS.SEVERE) return { label: '严重漏服', tone: 'danger' }
  if (status === VOICE_STATUS.SKIPPED) return { label: '已跳过', tone: 'muted' }

  const [hour, minute] = String(plan.remindTime || '').split(':').map(Number)
  if (Number.isNaN(hour)) return { label: '待确认', tone: 'pending' }
  const now = new Date()
  const planMinutes = hour * 60 + (Number.isNaN(minute) ? 0 : minute)
  const nowMinutes = now.getHours() * 60 + now.getMinutes()
  if (nowMinutes < planMinutes - REMIND_WINDOW_MIN) return { label: '未到点', tone: 'wait' }
  return { label: '待确认', tone: 'pending' }
}

const timelineItems = computed(() =>
  todayPlans.value.map((plan) => {
    const meta = planStatusMeta(plan)
    return {
      id: plan.id ?? `${plan.medicineName}-${plan.remindTime}`,
      time: (plan.remindTime || '--:--').slice(0, 5),
      name: plan.medicineName || '未命名药品',
      dosage: plan.dosage || '按计划服用',
      ...meta
    }
  })
)

const takenCount = computed(() => timelineItems.value.filter((item) => item.tone === 'ok').length)
const pendingCount = computed(
  () => timelineItems.value.filter((item) => item.tone === 'pending' || item.tone === 'warn' || item.tone === 'danger').length
)

/* ---------------------------------------------------------------------------
   应用内灵动胶囊：把「下一次服药」压缩成一颗黑色药丸
   到点后自动变成红色紧急态，点击展开药名、剂量与跳转入口。
   ------------------------------------------------------------------------- */
const nowTick = ref(Date.now())
const capsuleOpen = ref(false)
const capsuleBody = ref(null)
let capsuleTicker = null

const nextDoseInfo = computed(() => {
  // 依赖 nowTick，让倒计时每 30 秒刷新一次
  nowTick.value
  const items = todayPlans.value
    .map((plan) => {
      const [hour, minute] = String(plan.remindTime || '').split(':').map(Number)
      if (Number.isNaN(hour)) return null
      const due = new Date()
      due.setHours(hour, minute || 0, 0, 0)
      return {
        plan,
        meta: planStatusMeta(plan),
        diff: due.getTime() - Date.now()
      }
    })
    .filter(Boolean)

  const urgent = items.find(
    (item) => item.meta.tone === 'pending' || item.meta.tone === 'warn' || item.meta.tone === 'danger'
  )
  if (urgent) {
    return { urgent: true, plan: urgent.plan, meta: urgent.meta, minutes: 0, text: '现在该服药了' }
  }

  const upcoming = items
    .filter((item) => item.meta.tone === 'wait' && item.diff > 0)
    .sort((a, b) => a.diff - b.diff)[0]
  if (!upcoming) return null

  const minutes = Math.max(1, Math.ceil(upcoming.diff / 60000))
  return { urgent: false, plan: upcoming.plan, meta: upcoming.meta, minutes, text: `${minutes} 分钟后` }
})

function toggleCapsule() {
  if (!nextDoseInfo.value) return
  capsuleOpen.value = !capsuleOpen.value
  if (!capsuleOpen.value) return
  nextTick(() => {
    animateSpring(capsuleBody.value, 0, 1, {
      preset: 'bouncy',
      duration: 520,
      buildFrame: (value) => ({
        opacity: Math.min(1, Math.max(0, value)),
        transform: `scale(${0.94 + Math.max(0, value) * 0.06})`
      })
    })
  })
}

function goNextDose() {
  capsuleOpen.value = false
  router.push('/records')
}

const briefFacts = computed(() => brief.value?.facts || {})

// -1 / rateAvailable=false 表示「没有证据」，显示「—」，不能报成 0%
const adherenceRate = computed(() => {
  const facts = briefFacts.value
  if (facts.rateAvailable === false) return null
  const value = Number(facts.adherence)
  return Number.isFinite(value) && value >= 0 ? Math.round(value) : null
})

const riskScore = computed(() => {
  const facts = briefFacts.value
  if (facts.riskAvailable === false) return null
  const value = Number(facts.risk)
  return Number.isFinite(value) ? Math.round(value) : null
})

const riskLevel = computed(() => briefFacts.value.riskLevel || '')

function adherenceTone(rate) {
  if (rate === null) return '#9aa7a2'
  if (rate >= 90) return '#0f766e'
  if (rate >= 70) return '#d99a4e'
  return '#d95563'
}

/** 风险分阈值与后端 ElderRiskIndex 的 60/40/20 保持一致 */
function riskTone(score) {
  if (score === null) return '#9aa7a2'
  if (score >= 60) return '#d95563'
  if (score >= 40) return '#d9822b'
  if (score >= 20) return '#d99a4e'
  return '#0f766e'
}

function ringStyle(rate, tone) {
  return {
    '--ring-deg': `${Math.max(0, Math.min(100, rate ?? 0)) * 3.6}deg`,
    '--ring-color': tone
  }
}

onMounted(() => {
  loadTodayCare()
  capsuleTicker = window.setInterval(() => {
    nowTick.value = Date.now()
  }, 30000)
})

// 顶栏切换老人后，首页时间轴同步换人
watch(activeElderId, () => {
  loadTodayCare()
})

/** 命中关键词最长的一项，避免「访问记录」被误判成「用药记录」 */
function matchEntry(text) {
  const normalized = text.toLowerCase().replace(/\s+/g, '')
  let matched = null
  let matchedScore = 0
  ENTRIES.forEach((entry) => {
    entry.keywords.forEach((keyword) => {
      const key = keyword.toLowerCase()
      if (normalized.includes(key) && key.length > matchedScore) {
        matched = entry
        matchedScore = key.length
      }
    })
  })
  return matched
}

// ---- 对话：页面直达失败时交给 照护决策智能体，流式输出 + 思考过程 ----
const messages = ref([])
const sending = ref(false)
const sessionId = ref(sessionStorage.getItem(SESSION_KEY) || '')
const homeRef = ref(null)
const inputRef = ref(null)
let seq = 0
let phaseTimer = null
let streamHandle = null

const exampleQuestions = [
  '今天用药情况怎么样？',
  '未来 24 小时漏服风险如何？',
  '最近老人有什么需要关注的？',
  '干预之后依从率改善了吗？'
]

const THINK_PHASES = [
  '正在理解你的问题',
  '正在查询用药与照护数据',
  '正在核对风险信息',
  '正在组织回答'
]
const thinkingLabel = ref(THINK_PHASES[0])

function startThinking() {
  let index = 0
  thinkingLabel.value = THINK_PHASES[0]
  stopThinking()
  phaseTimer = window.setInterval(() => {
    index = (index + 1) % THINK_PHASES.length
    thinkingLabel.value = THINK_PHASES[index]
  }, 1200)
}

function stopThinking() {
  if (phaseTimer) {
    window.clearInterval(phaseTimer)
    phaseTimer = null
  }
}

function scrollToBottom() {
  nextTick(() => {
    const el = homeRef.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

function autoResize() {
  const el = inputRef.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = `${Math.min(el.scrollHeight, 132)}px`
}

watch(query, () => nextTick(autoResize))
watch(() => messages.value.length, scrollToBottom)

/** 工具轨迹文案：兼容字符串与对象两种返回结构 */
function stepLabel(step) {
  if (!step) return '已查询照护数据'
  if (typeof step === 'string') return step
  return step.title || step.tool || step.name || step.action || '已查询照护数据'
}

function rememberSession(id) {
  if (!id) return
  sessionId.value = id
  sessionStorage.setItem(SESSION_KEY, id)
}

function goEntry(entry) {
  router.push(entry.path)
}

/** 时间轴与首页指标统一跳到用药记录；没有当前老人时只跳页面 */
function goRecords() {
  const elder = activeElder.value
  if (!elder) {
    router.push('/records')
    return
  }
  router.push({ path: '/records', query: { elderId: elder.id, name: elder.name } })
}

function resetChat() {
  streamHandle?.abort()
  stopThinking()
  messages.value = []
  sessionId.value = ''
  sessionStorage.removeItem(SESSION_KEY)
  query.value = ''
}

// ---- 语音提问与自动朗读（Chrome/Edge） ----
const {
  supported: speechSupported,
  listening,
  autoRead,
  speak,
  startVoiceInput,
  toggleAutoRead
} = useSpeech({
  onResult: (text) => {
    query.value = text
    nextTick(autoResize)
  }
})

// ---- 写操作确认 / 反馈 ----
async function confirmAction(item) {
  const action = item.pendingAction
  if (!action?.id || sending.value) return
  sending.value = true
  try {
    const data = await confirmPendingAction(action.id)
    item.pendingAction = null
    messages.value.push({
      id: ++seq,
      role: 'agent',
      text: (data?.reply || '已按您的确认执行。'),
      steps: Array.isArray(data?.steps) ? data.steps : [],
      suggestions: Array.isArray(data?.suggestions) ? data.suggestions.slice(0, 3) : [],
      provider: data?.provider || '用户确认执行',
      latencyMs: data?.latencyMs ?? null,
      pendingAction: null
    })
    ElMessage.success('已按您的确认执行')
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '执行失败，请稍后重试')
  } finally {
    sending.value = false
    scrollToBottom()
  }
}

async function dismissAction(item) {
  const action = item.pendingAction
  if (!action?.id) return
  try {
    await dismissPendingAction(action.id)
  } catch {
    // 已过期或已处理时也直接收起卡片
  }
  item.pendingAction = null
  messages.value.push({
    id: ++seq,
    role: 'agent',
    text: '好的，已取消这次操作。需要时随时告诉我。'
  })
  scrollToBottom()
}

async function sendFeedback(item, rating) {
  if (item.feedback) return
  item.feedback = rating
  const index = messages.value.indexOf(item)
  const previous = index > 0 ? messages.value[index - 1] : null
  const question = previous?.role === 'user' ? previous.text : ''
  try {
    await submitAgentFeedback({
      rating,
      elderId: activeElderId.value,
      question,
      answer: item.text || ''
    })
    ElMessage.success(rating === 'up' ? '感谢反馈' : '已记录，我们会继续改进')
  } catch {
    item.feedback = ''
  }
}

watch(activeElderId, () => {
  resetChat()
  const name = elders.value?.find((item) => item.id === activeElderId.value)?.name
  if (name) ElMessage.success(`已切换到${name}`)
})

/** 表单提交：先按关键词直达页面，未命中再走 AI 问答 */
function handleSubmit() {
  const text = query.value.trim()
  if (!text || sending.value) return
  const entry = matchEntry(text)
  if (entry) {
    query.value = ''
    router.push(entry.path)
    return
  }
  ask(text)
}

/** 向 AI 提问：流式展示回答，结束后附带思考轨迹与追问建议 */
async function ask(rawText) {
  const text = String(rawText || '').trim()
  if (!text || sending.value) return

  messages.value.push({ id: ++seq, role: 'user', text })
  messages.value.push({
    id: ++seq,
    role: 'agent',
    text: '',
    thinking: true,
    steps: [],
    suggestions: [],
    provider: '',
    latencyMs: null,
    pendingAction: null
  })
  const agentMessage = messages.value[messages.value.length - 1]

  query.value = ''
  nextTick(autoResize)
  sending.value = true
  startThinking()
  scrollToBottom()

  try {
    streamHandle = streamChatWithAgent(
      {
        message: text,
        elderId: activeElderId.value,
        sessionId: sessionId.value || null,
        page: '/home',
        pageTitle: '智能入口'
      },
      {
        onMeta(data) {
          rememberSession(data.sessionId)
        },
        onStep(step) {
          if (!step) return
          agentMessage.steps.push(step)
          scrollToBottom()
        },
        onDelta(chunk) {
          agentMessage.thinking = false
          agentMessage.text += chunk
          agentMessage.provider = '正在回答'
          scrollToBottom()
        },
        onReset() {
          agentMessage.text = ''
        },
        onDone(data) {
          rememberSession(data.sessionId)
          stopThinking()
          agentMessage.thinking = false
          if (!agentMessage.text) {
            agentMessage.text = data.reply || '暂时没有查到相关数据。'
          }
          if (Array.isArray(data.steps) && data.steps.length) {
            agentMessage.steps = data.steps
          }
          agentMessage.suggestions = Array.isArray(data.suggestions) ? data.suggestions.slice(0, 3) : []
          agentMessage.provider = data.provider || '照护决策智能体'
          agentMessage.latencyMs = data.latencyMs ?? null
          agentMessage.pendingAction = data.pendingAction || null
          agentMessage.notice = data.notice || ''
          if (autoRead.value) speak(agentMessage.text)
          scrollToBottom()
        }
      }
    )
    await streamHandle.done
  } catch (error) {
    agentMessage.thinking = false
    agentMessage.text = agentMessage.text
      || `${error?.friendlyMessage || error?.message || '照护决策智能体暂时不可用'}，你可以直接点下方入口进入对应页面。`
  } finally {
    stopThinking()
    agentMessage.thinking = false
    sending.value = false
    streamHandle = null
    if (!agentMessage.text) agentMessage.text = '暂时没有查到相关数据。'
    scrollToBottom()
  }
}

function handleKeydown(event) {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
    event.preventDefault()
    handleSubmit()
  }
}

function openAgent() {
  ElMessage.success('已为你打开 照护决策智能体')
  router.push('/agent')
}

onBeforeUnmount(() => {
  stopThinking()
  streamHandle?.abort()
  if (capsuleTicker) window.clearInterval(capsuleTicker)
})
</script>

<template>
  <div ref="homeRef" class="home">
    <div class="home-body">
      <!-- 应用内灵动胶囊：下一次服药倒计时，到点变红并可展开确认 -->
      <div
        v-if="nextDoseInfo"
        class="live-capsule"
        :class="{ expanded: capsuleOpen, urgent: nextDoseInfo.urgent }"
        role="button"
        :aria-expanded="capsuleOpen"
        tabindex="0"
        @click="toggleCapsule"
        @keydown.enter.prevent="toggleCapsule"
        @keydown.space.prevent="toggleCapsule"
      >
        <template v-if="!capsuleOpen">
          <span class="capsule-live" aria-hidden="true"></span>
          <span class="capsule-title">{{ nextDoseInfo.urgent ? '该服药了' : '下次用药' }}</span>
          <span class="capsule-name">{{ nextDoseInfo.plan.medicineName }}</span>
          <span class="capsule-badge">{{ nextDoseInfo.text }}</span>
        </template>

        <div v-else ref="capsuleBody" class="capsule-detail" @click.stop>
          <div class="capsule-detail-head">
            <span class="capsule-live" aria-hidden="true"></span>
            <strong>{{ nextDoseInfo.plan.medicineName }}</strong>
            <span class="capsule-badge">{{ nextDoseInfo.text }}</span>
          </div>
          <p class="capsule-desc">
            {{ nextDoseInfo.plan.dosage || '按计划服用' }}
            <span v-if="nextDoseInfo.plan.remindTime">· {{ String(nextDoseInfo.plan.remindTime).slice(0, 5) }}</span>
          </p>
          <div class="capsule-actions">
            <button type="button" class="capsule-ghost" @click="capsuleOpen = false">收起</button>
            <button type="button" class="capsule-primary" @click="goNextDose">去记录</button>
          </div>
        </div>
      </div>

      <section v-if="!messages.length" class="home-hero" v-spotlight="360">
        <!-- 两团缓慢漂移的极光，给深色横幅一点「活着」的空气感 -->
        <span class="hero-glow glow-a" aria-hidden="true"></span>
        <span class="hero-glow glow-b" aria-hidden="true"></span>
        <span class="hero-grid" aria-hidden="true"></span>

        <div class="hero-copy">
          <div class="home-eyebrow">
            <span class="live-dot"></span>
            全人群 · 全场景 · 多模态 AI 健康照护
            <span class="home-date">{{ dateText }}</span>
          </div>
          <h1 class="home-title">
            {{ greeting }}，<span class="hero-name">{{ nickname }}</span>
          </h1>
          <p class="home-desc">
            面向老人、儿童、慢病与孕产等人群，覆盖居家、社区与机构场景；语音、图像、文本多模态 AI 主动照护与用药安全，说一句话即可直达功能或咨询健康问题。
          </p>
          <div class="hero-actions">
            <button type="button" class="hero-btn primary" v-magnetic="0.16" data-ripple @click="openAgent">问问照护智能体</button>
            <button type="button" class="hero-btn ghost" v-magnetic="0.12" data-ripple @click="router.push('/dashboard')">查看数据看板</button>
          </div>
        </div>

        <aside class="hero-side">
          <span class="hero-side-label">正在照看</span>
          <strong class="hero-side-name">{{ bindingName }}</strong>
          <span class="hero-side-meta">{{ bindingMeta }}</span>
          <button
            v-if="bindingFailed"
            type="button"
            class="hero-sync-retry"
            @click="retryElders"
          >
            重新同步
          </button>

          <!-- 今日三格：把「今天吃了几次、吃了几次、还差几次」直接放进首屏；整格可点进对应页面 -->
          <div class="hero-vitals">
            <div
              class="hero-vital"
              role="button"
              tabindex="0"
              @click="router.push('/plan')"
              @keydown.enter.prevent="router.push('/plan')"
              @keydown.space.prevent="router.push('/plan')"
            >
              <b v-count-up="timelineItems.length"></b>
              <span>今日剂次</span>
            </div>
            <div
              class="hero-vital"
              role="button"
              tabindex="0"
              @click="goRecords"
              @keydown.enter.prevent="goRecords"
              @keydown.space.prevent="goRecords"
            >
              <b v-count-up="takenCount"></b>
              <span>已服</span>
            </div>
            <div
              class="hero-vital"
              :class="{ 'has-pending': pendingCount > 0 }"
              role="button"
              tabindex="0"
              @click="goRecords"
              @keydown.enter.prevent="goRecords"
              @keydown.space.prevent="goRecords"
            >
              <b v-count-up="pendingCount"></b>
              <span>待处理</span>
            </div>
          </div>
        </aside>
      </section>

      <div v-if="!messages.length" class="portal-grid">
        <div class="portal-main">
          <div class="portal-top">
            <!-- 每日照护小结：数字由后端从既有口径装好，前端只展示，不自己拼 -->
            <div v-if="brief" class="daily-brief">
              <div class="brief-head">
                <span class="brief-tag">今日照护小结</span>
                <span class="brief-time">{{ brief.generatedAt }}</span>
              </div>
              <p class="brief-line">{{ brief.yesterday }}</p>
              <p class="brief-line brief-focus">{{ brief.today }}</p>
              <p class="brief-line">{{ brief.attention }}</p>
            </div>
            <div v-if="briefLoading" class="daily-brief brief-loading">
              正在生成今日小结…
            </div>

            <!-- 两个环形：昨日依从率与近 14 天风险分，数字来自同一个 overview -->
            <div class="portal-stats">
              <div class="stat-ring-card">
                <div
                  class="stat-ring"
                  :style="ringStyle(adherenceRate, adherenceTone(adherenceRate))"
                  :title="adherenceRate === null ? '暂无可用的服药结果' : `昨日依从率 ${adherenceRate}%`"
                >
                  <span class="ring-center" v-count-up="{ value: adherenceRate, suffix: '%' }"></span>
                </div>
                <div class="stat-meta">
                  <b>昨日依从率</b>
                  <span>{{ adherenceRate === null ? '暂无结果，不按 0% 计' : '按应为剂次统计' }}</span>
                </div>
              </div>
              <div class="stat-ring-card">
                <div
                  class="stat-ring"
                  :style="ringStyle(riskScore, riskTone(riskScore))"
                  :title="riskScore === null ? '风险分暂不可用' : `风险分 ${riskScore}`"
                >
                  <span class="ring-center" v-count-up="riskScore"></span>
                </div>
                <div class="stat-meta">
                  <b>风险分</b>
                  <span>{{ riskLevel || (riskScore === null ? '暂无评估' : '近 14 天口径') }}</span>
                </div>
              </div>
            </div>
          </div>

          <!-- 今日用药时间轴：计划 + 今日记录，按提醒时间排成一天 -->
          <div class="care-timeline">
            <div class="timeline-head">
              <span class="timeline-title">今日用药</span>
              <span v-if="timelineItems.length" class="timeline-summary">
                已服 {{ takenCount }} / {{ timelineItems.length }} 剂
                <template v-if="pendingCount"> · {{ pendingCount }} 剂待处理</template>
              </span>
              <button type="button" class="side-link" @click="router.push('/plan')">用药计划</button>
            </div>
            <ul v-if="timelineItems.length" class="timeline-list">
              <li
                v-for="item in timelineItems"
                :key="item.id"
                class="timeline-row"
                role="button"
                tabindex="0"
                v-ios-swipe="goRecords"
                @click="goRecords"
                @keydown.enter.prevent="goRecords"
                @keydown.space.prevent="goRecords"
              >
                <span class="timeline-time">{{ item.time }}</span>
                <span class="timeline-rail"><i class="timeline-dot" :class="item.tone"></i></span>
                <span class="timeline-body">
                  <b>{{ item.name }}</b>
                  <em>{{ item.dosage }}</em>
                </span>
                <span class="timeline-badge" :class="item.tone">{{ item.label }}</span>
              </li>
            </ul>
            <p v-else class="timeline-empty">
              {{ careLoading ? '正在同步今日用药…' : '今天没有启用中的用药计划' }}
            </p>
          </div>

          <!-- 首次进入的摸底引导：不强制，跳过也照常用 -->
          <div v-if="showOnboard" class="onboard-tip">
            <span>第一次来？先花一分钟做个用药知识摸底，首页会按你的掌握情况排入口。</span>
            <button type="button" class="onboard-go" @click="router.push('/kg/quiz'); finishOnboard()">去摸底</button>
            <button type="button" class="onboard-skip" @click="finishOnboard">知道了</button>
          </div>

          <div class="section-head">
            <h2>常用入口</h2>
            <span>按你的使用习惯排序</span>
          </div>

          <div class="entry-grid">
            <button
              v-for="entry in visibleEntries"
              :key="entry.path"
              type="button"
              class="entry-card"
              :style="{ '--tone': entry.tone }"
              @click="goEntry(entry)"
            >
              <span class="entry-card-top">
                <span class="entry-icon">
                  <el-icon><component :is="entry.icon" /></el-icon>
                </span>
                <el-icon class="entry-arrow"><ArrowRight /></el-icon>
              </span>
              <span class="entry-label">{{ entry.label }}</span>
              <span class="entry-desc">{{ hintReason(entry.path) || entry.desc }}</span>
              <span v-if="hintReason(entry.path)" class="entry-hint">建议先看</span>
            </button>

            <button
              v-if="!entriesExpanded"
              type="button"
              class="entry-card more"
              @click="entriesExpanded = true"
            >
              <span class="entry-card-top">
                <span class="entry-icon">
                  <el-icon><MoreFilled /></el-icon>
                </span>
              </span>
              <span class="entry-label">全部入口</span>
              <span class="entry-desc">展开剩余 {{ ENTRIES.length - visibleEntries.length }} 个入口</span>
            </button>
          </div>
        </div>

        <aside class="portal-side">
          <div class="side-head">
            <span>今日照护</span>
            <button type="button" class="side-link" @click="router.push('/plan')">用药计划</button>
          </div>
          <CareContextPanel compact />
        </aside>
      </div>

      <div v-else class="chat-list">
        <div class="chat-actions">
          <span class="chat-label">照护对话</span>
          <button type="button" class="chat-reset" @click="resetChat">新对话</button>
        </div>
        <div v-for="item in messages" :key="item.id" class="msg" :class="item.role">
          <div class="bubble">
            <template v-if="item.role === 'agent'">
              <div v-if="item.thinking && !item.text" class="thinking">
                <span class="thinking-dot"></span>
                {{ thinkingLabel }}
                <span class="thinking-wave"><i></i><i></i><i></i></span>
              </div>
              <details v-if="item.steps && item.steps.length" class="think-steps" :open="item.thinking">
                <summary>思考过程 · 已查询 {{ item.steps.length }} 项数据</summary>
                <ul>
                  <li v-for="(step, index) in item.steps" :key="index">
                    <span>{{ stepLabel(step) }}</span>
                    <em v-if="step.durationMs">{{ step.durationMs }}ms</em>
                  </li>
                </ul>
              </details>
              <div v-if="item.text" class="md" v-html="renderMarkdown(item.text)"></div>
              <div v-if="item.pendingAction" class="pending-card">
                <div class="pending-title">{{ item.pendingAction.title || '需要你确认后执行' }}</div>
                <p v-if="item.pendingAction.description">{{ item.pendingAction.description }}</p>
                <div class="pending-actions">
                  <button type="button" class="primary" :disabled="sending" @click="confirmAction(item)">
                    确认执行
                  </button>
                  <button type="button" class="ghost" :disabled="sending" @click="dismissAction(item)">
                    暂不处理
                  </button>
                </div>
              </div>
              <p v-if="item.notice" class="msg-notice">{{ item.notice }}</p>
              <div v-if="item.provider || item.latencyMs" class="msg-meta">
                <span>{{ item.provider || '照护决策智能体' }}</span>
                <span v-if="item.latencyMs">{{ item.latencyMs }}ms</span>
                <span class="msg-feedback">
                  <button
                    type="button"
                    :class="{ active: item.feedback === 'up' }"
                    title="这个回答有帮助"
                    @click="sendFeedback(item, 'up')"
                  >
                    有用
                  </button>
                  <button
                    type="button"
                    :class="{ active: item.feedback === 'down' }"
                    title="回答不准确"
                    @click="sendFeedback(item, 'down')"
                  >
                    没用
                  </button>
                </span>
              </div>
              <div v-if="item.suggestions && item.suggestions.length" class="follow-ups">
                <button
                  v-for="suggestion in item.suggestions"
                  :key="suggestion"
                  type="button"
                  @click="ask(suggestion)"
                >
                  {{ suggestion }}
                </button>
              </div>
            </template>
            <template v-else>{{ item.text }}</template>
          </div>
        </div>
      </div>
    </div>

    <div class="home-dock" :class="{ 'with-side': !messages.length }">
      <form class="composer" @submit.prevent="handleSubmit">
        <textarea
          ref="inputRef"
          v-model="query"
          class="composer-input"
          rows="1"
          placeholder="发消息或输入页面名称，例如：用药记录、老人定位、今天漏服了吗"
          aria-label="输入一句话直达页面或向 AI 提问"
          @keydown="handleKeydown"
        ></textarea>
        <div class="composer-bar">
          <div class="composer-tools">
            <select
              v-if="showElderPicker"
              :value="activeElderId"
              class="elder-select"
              aria-label="选择要咨询的老人"
              @change="setActiveElder($event.target.value)"
            >
              <option v-for="elder in elders" :key="elder.id" :value="elder.id">
                {{ elder.name }}
              </option>
            </select>
            <button
              type="button"
              class="voice-toggle"
              :class="{ active: listening }"
              :disabled="!speechSupported"
              :title="listening ? '正在聆听，点击结束' : '语音提问'"
              @click="startVoiceInput"
            >
              <el-icon><Microphone /></el-icon>
            </button>
            <button
              type="button"
              class="voice-toggle"
              :class="{ active: autoRead }"
              :title="autoRead ? '关闭自动朗读' : '自动朗读回答'"
              @click="toggleAutoRead"
            >
              <el-icon><Headset /></el-icon>
            </button>
          </div>
          <span class="composer-hint">Enter 发送 · Shift + Enter 换行</span>
          <button
            type="submit"
            class="composer-send"
            :disabled="!query.trim() || sending"
            title="发送"
            v-magnetic="0.22"
            data-ripple
          >
            <el-icon><Promotion /></el-icon>
          </button>
        </div>
      </form>

      <div v-if="!messages.length" class="ask-row">
        <span class="ask-label">试着问我</span>
        <button
          v-for="question in exampleQuestions"
          :key="question"
          type="button"
          class="ask-chip"
          @click="ask(question)"
        >
          {{ question }}
        </button>
      </div>

      <p v-if="!messages.length" class="home-tip">
        输入页面名称可直达；其他问题交给照护决策智能体，回答附工具调用依据
      </p>
    </div>
  </div>
</template>

<style scoped>
.home {
  /* 顶栏固定 62px；页面自己滚动，输入区吸底 */
  height: calc(100vh - 62px);
  display: flex;
  flex-direction: column;
  padding: 0 30px;
  overflow-y: auto;
  scrollbar-gutter: stable;
  background:
    radial-gradient(1000px 520px at 20% -10%, rgba(61, 214, 191, 0.08), transparent 62%),
    radial-gradient(900px 480px at 100% 0%, rgba(217, 154, 78, 0.07), transparent 60%),
    transparent;
}

/* 首页内容与输入区共用同一条栏宽，宽屏下不会散得太开 */
.home-body {
  flex: none;
  width: 100%;
  max-width: 1420px;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
}

/* 2K 屏放宽门户宽度，避免内容挤在中间 */
@media (min-width: 1800px) {
  .home-body {
    max-width: 1580px;
  }
}

/* 内容区是 flex 纵向容器：子块必须保持自身高度，
   否则内容超高时会被压缩（横幅 overflow: hidden 会把按钮裁掉） */
.home-body > * {
  flex: none;
}

/* 输入区吸底后浮在内容之上，末块（今日用药）会被渐隐背景盖住，
   桌面端给内容区让出与输入区大致等高的底部留白；手机端另有悬浮标签栏处理 */
@media (min-width: 901px) {
  .home-body {
    padding-bottom: 188px;
  }
}

/* 卡片入场：只做一次位移，用 backwards 填充，
   结束后不残留 transform，否则会压住卡片的 hover 抬升 */
@keyframes cardRise {
  from {
    opacity: 0;
    transform: translateY(10px);
  }
}

.portal-side {
  animation: cardRise 0.45s var(--ease-out, ease) 0.16s backwards;
}

.entry-card {
  animation: cardRise 0.38s var(--ease-out, ease) backwards;
}

.entry-card:nth-child(2) { animation-delay: 30ms; }
.entry-card:nth-child(3) { animation-delay: 60ms; }
.entry-card:nth-child(4) { animation-delay: 90ms; }
.entry-card:nth-child(5) { animation-delay: 120ms; }
.entry-card:nth-child(6) { animation-delay: 150ms; }
.entry-card:nth-child(n + 7) { animation-delay: 180ms; }

/* 门户首屏：深墨青大横幅，左侧问候 + 右侧当前照护对象与今日三格 */
.home-hero {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 28px;
  margin: 16px 0;
  padding: 28px 34px;
  overflow: hidden;
  color: #eafffa;
  background:
    radial-gradient(120% 130% at 88% -24%, rgba(61, 214, 191, 0.26), transparent 58%),
    radial-gradient(90% 120% at 6% 112%, rgba(217, 154, 78, 0.16), transparent 60%),
    linear-gradient(118deg, #0a302b 0%, #0d3b36 52%, #0f5a52 100%);
  border-radius: 30px;
  box-shadow:
    0 36px 80px -46px rgba(6, 38, 34, 0.85),
    inset 0 1px 0 rgba(255, 255, 255, 0.1);
  animation: homeIn 0.6s cubic-bezier(0.22, 1, 0.36, 1) both;
}

/* 极光光团：15–20 秒漂一轮，慢到不打扰阅读 */
.hero-glow {
  position: absolute;
  border-radius: 50%;
  pointer-events: none;
  filter: blur(2px);
}

.hero-glow.glow-a {
  top: -180px;
  right: -60px;
  width: 460px;
  height: 460px;
  background: radial-gradient(circle, rgba(94, 234, 212, 0.28), transparent 66%);
  animation: heroDrift 17s ease-in-out infinite alternate;
}

.hero-glow.glow-b {
  bottom: -220px;
  left: 24%;
  width: 400px;
  height: 400px;
  background: radial-gradient(circle, rgba(217, 154, 78, 0.2), transparent 68%);
  animation: heroDrift 23s ease-in-out infinite alternate-reverse;
}

/* 极细网格：只在上半部分可见，像一层压印的坐标纸 */
.hero-grid {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.05) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.05) 1px, transparent 1px);
  background-size: 46px 46px;
  -webkit-mask-image: radial-gradient(110% 90% at 78% 0%, #000 8%, transparent 72%);
  mask-image: radial-gradient(110% 90% at 78% 0%, #000 8%, transparent 72%);
  opacity: 0.6;
}

@keyframes heroDrift {
  from {
    transform: translate3d(0, 0, 0) scale(1);
  }
  to {
    transform: translate3d(-38px, 26px, 0) scale(1.1);
  }
}

/* 滚动视差：极光随页面往下走慢慢下沉淡出，坐标纸背景同步退后。
   用独立的 translate 属性，叠加在 heroDrift 的 transform 之上，互不覆盖。 */
@supports (animation-timeline: scroll()) {
  .home-hero .glow-a {
    animation:
      heroDrift 17s ease-in-out infinite alternate,
      heroParallaxA linear both;
    animation-timeline: auto, scroll(nearest);
    animation-range: normal, 0 520px;
  }

  .home-hero .glow-b {
    animation:
      heroDrift 23s ease-in-out infinite alternate-reverse,
      heroParallaxB linear both;
    animation-timeline: auto, scroll(nearest);
    animation-range: normal, 0 520px;
  }

  .home-hero .hero-grid {
    animation: heroGridOut linear both;
    animation-timeline: scroll(nearest);
    animation-range: 0 520px;
  }
}

@keyframes heroParallaxA {
  to {
    translate: 0 120px;
    opacity: 0.5;
  }
}

@keyframes heroParallaxB {
  to {
    translate: 0 180px;
    opacity: 0.32;
  }
}

@keyframes heroGridOut {
  to {
    opacity: 0.15;
    translate: 0 36px;
  }
}

.hero-copy {
  position: relative;
  z-index: 1;
  min-width: 0;
}

.home-hero .home-eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 5px 13px;
  font-size: 11.5px;
  letter-spacing: 0.02em;
  color: rgba(234, 255, 250, 0.82);
  background: rgba(255, 255, 255, 0.09);
  border: 1px solid rgba(255, 255, 255, 0.14);
  border-radius: 999px;
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.08);
}

.home-hero .live-dot {
  background: #8ff2e2;
  box-shadow: 0 0 0 3px rgba(143, 242, 226, 0.18), 0 0 10px rgba(143, 242, 226, 0.7);
  animation: livePulse 2.4s ease-in-out infinite;
}

@keyframes livePulse {
  0%,
  100% {
    box-shadow: 0 0 0 3px rgba(143, 242, 226, 0.14);
  }
  50% {
    box-shadow: 0 0 0 6px rgba(143, 242, 226, 0.04), 0 0 12px rgba(143, 242, 226, 0.8);
  }
}

.home-hero .home-date {
  padding-left: 9px;
  border-left: 1px solid rgba(255, 255, 255, 0.2);
}

.home-hero .home-title {
  margin: 14px 0 9px;
  font-size: clamp(28px, 3vw, 42px);
  font-weight: 750;
  line-height: 1.14;
  letter-spacing: -0.04em;
  color: #ffffff;
}

.home-hero .hero-name {
  position: relative;
  white-space: nowrap;
}

/* 名字下方一道薄荷色荧光笔，和页面标题同一套语言 */
.home-hero .hero-name::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: -6px;
  height: 5px;
  border-radius: 4px;
  background: linear-gradient(90deg, rgba(94, 234, 212, 0.85), rgba(94, 234, 212, 0.05));
  opacity: 0.9;
}

.home-hero .home-desc {
  max-width: 560px;
  margin: 0;
  font-size: 13.5px;
  line-height: 1.75;
  color: rgba(234, 255, 250, 0.72);
}

.hero-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 18px;
}

.hero-btn {
  padding: 11px 20px;
  font-size: 13px;
  font-weight: 650;
  border-radius: 999px;
  cursor: pointer;
  transition:
    transform var(--app-transition),
    background-color var(--app-transition),
    box-shadow var(--app-transition);
}

.hero-btn:hover {
  transform: translateY(-2px);
}

.hero-btn.primary {
  color: #06322c;
  background: linear-gradient(135deg, #d8fff7, #8ff2e2);
  border: 1px solid rgba(255, 255, 255, 0.7);
  box-shadow: 0 16px 30px -18px rgba(94, 234, 212, 0.9);
}

.hero-btn.primary:hover {
  box-shadow: 0 20px 36px -18px rgba(94, 234, 212, 0.95);
}

.hero-btn.ghost {
  color: #eafffa;
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.24);
}

.hero-btn.ghost:hover {
  background: rgba(255, 255, 255, 0.16);
}

/* 右侧当前照护对象：一条竖线隔开，像编辑页的旁注 */
.hero-side {
  position: relative;
  z-index: 1;
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 210px;
  padding: 4px 0 4px 26px;
  border-left: 1px solid rgba(255, 255, 255, 0.16);
}

.hero-side-label {
  font-size: 10.5px;
  letter-spacing: 0.16em;
  color: rgba(234, 255, 250, 0.55);
}

.hero-side-name {
  font-size: 24px;
  font-weight: 700;
  letter-spacing: -0.03em;
  color: #ffffff;
  line-height: 1.25;
}

.hero-side-meta {
  font-size: 11px;
  color: rgba(234, 255, 250, 0.6);
}

/* 绑定信息同步失败时给一个就地重试入口，不打断首屏其他操作 */
.hero-sync-retry {
  align-self: flex-start;
  margin-top: 6px;
  padding: 4px 12px;
  font-size: 12px;
  color: #ecfffb;
  background: rgba(255, 255, 255, 0.16);
  border: 1px solid rgba(255, 255, 255, 0.32);
  border-radius: 999px;
  cursor: pointer;
}

.hero-sync-retry:hover {
  background: rgba(255, 255, 255, 0.24);
}

.hero-vitals {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  margin-top: 18px;
}

.hero-vital {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 9px 10px;
  background: rgba(255, 255, 255, 0.06);
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 14px;
  cursor: pointer;
  transition: background-color var(--app-transition), border-color var(--app-transition),
    transform var(--app-transition);
}

.hero-vital:hover,
.hero-vital:focus-visible {
  background: rgba(255, 255, 255, 0.12);
  border-color: rgba(255, 255, 255, 0.24);
  transform: translateY(-2px);
}

.hero-vital:focus-visible {
  outline: 2px solid rgba(94, 234, 212, 0.75);
  outline-offset: 2px;
}

.hero-vital.has-pending:hover,
.hero-vital.has-pending:focus-visible {
  background: rgba(217, 154, 78, 0.24);
  border-color: rgba(240, 181, 106, 0.45);
}

.hero-vital b {
  font-size: 21px;
  font-weight: 750;
  line-height: 1.1;
  letter-spacing: -0.03em;
  color: #f4fffb;
  font-variant-numeric: tabular-nums;
}

.hero-vital span {
  font-size: 10px;
  letter-spacing: 0.05em;
  color: rgba(234, 255, 250, 0.58);
}

.hero-vital.has-pending {
  background: rgba(217, 154, 78, 0.16);
  border-color: rgba(240, 181, 106, 0.32);
}

.hero-vital.has-pending b {
  color: #ffd9a3;
}

/* 门户两栏：左侧照护小结 + 入口，右侧固定上下文 */
.portal-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 318px;
  gap: 20px;
  align-items: start;
}

.portal-main {
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.portal-main > * {
  flex: none;
}

/* 小结 + 两个指标环形并排；窄屏改为纵向后环形横排 */
.portal-top {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 256px;
  gap: 14px;
  align-items: stretch;
  margin-bottom: 16px;
}

.portal-top .daily-brief {
  margin-bottom: 0;
}

.portal-stats {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

/* 小结还没回来时（首屏加载/接口异常），指标仍留在右列，
   不会突然撑满左列把版面顶开 */
.portal-top > .portal-stats:only-child {
  grid-column: 2 / 3;
}

@media (max-width: 1180px) {
  .portal-top > .portal-stats:only-child {
    grid-column: auto;
  }
}

.stat-ring-card {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
  padding: 14px 16px;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: 18px;
  box-shadow: var(--app-shadow-sm);
  animation: cardRise 0.45s var(--ease-out, ease) 0.08s backwards;
  transition: border-color var(--app-transition), box-shadow var(--app-transition),
    transform var(--app-transition);
}

.portal-stats .stat-ring-card:nth-child(2) {
  animation-delay: 0.14s;
}

.stat-ring-card:hover {
  transform: translateY(-2px);
  border-color: var(--page-accent-border);
  box-shadow: var(--app-shadow-md);
}

/* 环形的角度是可插值的自定义属性：数据回来时弧线从 0 长到目标值 */
@property --ring-deg {
  syntax: '<angle>';
  inherits: false;
  initial-value: 0deg;
}

.stat-ring {
  --ring-deg: 0deg;
  --ring-color: #0f766e;
  position: relative;
  flex: none;
  display: grid;
  place-items: center;
  width: 60px;
  height: 60px;
  border-radius: 50%;
  background: conic-gradient(var(--ring-color) var(--ring-deg), rgba(16, 39, 36, 0.07) var(--ring-deg));
  box-shadow: 0 8px 20px -14px var(--ring-color);
  transition: --ring-deg 1.1s var(--ease-out, cubic-bezier(0.22, 1, 0.36, 1));
}

.stat-ring::before {
  content: '';
  position: absolute;
  inset: 8px;
  background: var(--app-surface);
  border-radius: 50%;
}

.ring-center {
  position: relative;
  z-index: 1;
  font-size: 14px;
  font-weight: 750;
  letter-spacing: -0.03em;
  color: var(--app-text);
  font-variant-numeric: tabular-nums;
}

.stat-meta {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}

.stat-meta b {
  font-size: 12.5px;
  font-weight: 700;
  color: var(--app-text);
}

.stat-meta span {
  font-size: 10.5px;
  line-height: 1.45;
  color: var(--app-text-muted);
}

/* 今日用药时间轴：一条竖线串起一天的计划与状态 */
.care-timeline {
  position: relative;
  margin-bottom: 16px;
  padding: 18px 20px 14px;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: 20px;
  box-shadow: var(--app-shadow-sm);
  animation: cardRise 0.45s var(--ease-out, ease) 0.12s backwards;
}

.timeline-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.timeline-title {
  font-size: 14px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--app-text);
}

.timeline-summary {
  font-size: 11px;
  color: var(--app-text-muted);
}

.timeline-head .side-link {
  margin-left: auto;
}

.timeline-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
}

.timeline-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 0;
  border-radius: 10px;
  cursor: pointer;
  animation: timelineRowIn 0.3s var(--ease-out, ease) both;
  transition: background-color var(--app-transition), transform var(--app-transition);
}

.timeline-row:nth-child(1) { animation-delay: 0ms; }
.timeline-row:nth-child(2) { animation-delay: 40ms; }
.timeline-row:nth-child(3) { animation-delay: 80ms; }
.timeline-row:nth-child(4) { animation-delay: 120ms; }
.timeline-row:nth-child(n + 5) { animation-delay: 150ms; }

@keyframes timelineRowIn {
  from {
    opacity: 0;
    transform: translateY(6px);
  }
}

.timeline-row:hover {
  background: rgba(16, 39, 36, 0.04);
  transform: translateX(2px);
}

.timeline-row:focus-visible {
  outline: 2px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  outline-offset: 2px;
  background: rgba(16, 39, 36, 0.035);
}

.timeline-time {
  flex: none;
  width: 46px;
  font-size: 12.5px;
  font-weight: 700;
  letter-spacing: -0.01em;
  font-variant-numeric: tabular-nums;
  color: var(--app-primary);
}

.timeline-rail {
  position: relative;
  flex: none;
  align-self: stretch;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 12px;
}

.timeline-rail::before {
  content: '';
  position: absolute;
  top: -6px;
  bottom: -6px;
  width: 1px;
  background: rgba(16, 39, 36, 0.12);
}

.timeline-row:first-child .timeline-rail::before {
  top: 50%;
}

.timeline-row:last-child .timeline-rail::before {
  bottom: 50%;
}

.timeline-dot {
  position: relative;
  z-index: 1;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: rgba(16, 39, 36, 0.18);
  box-shadow: 0 0 0 3px rgba(16, 39, 36, 0.05);
}

.timeline-dot.ok {
  background: var(--app-primary, #0f766e);
  box-shadow: 0 0 0 3px rgba(15, 118, 110, 0.14);
}

.timeline-dot.warn {
  background: var(--app-accent, #d99a4e);
  box-shadow: 0 0 0 3px rgba(217, 154, 78, 0.16);
}

.timeline-dot.danger {
  background: var(--app-danger, #d95563);
  box-shadow: 0 0 0 3px rgba(217, 85, 99, 0.14);
}

.timeline-dot.muted {
  background: #9aa7a2;
}

.timeline-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.timeline-body b {
  font-size: 13px;
  font-weight: 650;
  color: var(--app-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.timeline-body em {
  font-style: normal;
  font-size: 11px;
  color: var(--app-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.timeline-badge {
  flex: none;
  padding: 2px 8px;
  font-size: 10.5px;
  font-weight: 600;
  color: var(--app-text-sub, #4d605b);
  background: rgba(16, 39, 36, 0.05);
  border-radius: 999px;
}

.timeline-badge.ok {
  color: var(--app-primary, #0f766e);
  background: rgba(15, 118, 110, 0.1);
}

.timeline-badge.warn {
  color: #a2661f;
  background: rgba(217, 154, 78, 0.14);
}

.timeline-badge.danger {
  color: #b23b4a;
  background: rgba(217, 85, 99, 0.1);
}

.timeline-badge.wait {
  color: var(--app-text-muted);
  background: rgba(16, 39, 36, 0.04);
}

.timeline-empty {
  margin: 0;
  padding: 10px 0 2px;
  font-size: 12px;
  color: var(--app-text-muted);
}

.portal-side {
  position: sticky;
  top: 0;
  min-width: 0;
}

.side-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
  padding: 0 2px;
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.06em;
  color: var(--app-text-sub);
}

.side-link {
  padding: 2px 6px;
  font-size: 11.5px;
  color: var(--app-primary);
  background: transparent;
  border: none;
  border-radius: 6px;
  cursor: pointer;
  transition: background-color var(--app-transition);
}

.side-link:hover {
  background: var(--app-primary-soft);
}

.section-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  margin: 8px 0 14px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--app-border);
}

.section-head h2 {
  margin: 0;
  font-size: 18px;
  font-weight: 750;
  letter-spacing: -0.025em;
  color: var(--app-text);
}

.section-head span {
  font-size: 11px;
  letter-spacing: 0.02em;
  color: var(--app-text-muted);
}


@keyframes homeIn {
  from {
    opacity: 0;
    transform: translateY(10px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

/* 光标聚光灯：一团薄荷光跟着指针在深色横幅上游走，只在悬停时出现 */
.home-hero::after {
  content: '';
  position: absolute;
  inset: 0;
  z-index: 0;
  pointer-events: none;
  opacity: 0;
  background: radial-gradient(
    var(--spot-r, 360px) circle at var(--spot-x, 76%) var(--spot-y, 26%),
    rgba(143, 242, 226, 0.16),
    transparent 68%
  );
  transition: opacity 0.4s ease;
}

.home-hero.is-spotlit::after {
  opacity: 1;
}

.home-eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 5px 13px;
  font-size: 12px;
  color: var(--app-text-muted);
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: 999px;
  box-shadow: var(--app-shadow-sm);
}

.live-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--app-primary, #0f766e);
  box-shadow: 0 0 0 3px rgba(15, 118, 110, 0.16);
}

.home-date {
  padding-left: 9px;
  border-left: 1px solid var(--app-border);
}

.home-title {
  margin: 22px 0 12px;
  font-size: clamp(28px, 3vw, 40px);
  font-weight: 680;
  letter-spacing: -1px;
  color: var(--app-text);
}

.home-desc {
  max-width: 560px;
  margin: 0 auto;
  font-size: 14px;
  line-height: 1.8;
  color: var(--app-text-muted);
}

/* 每日照护小结：像一张编辑页的导语，重点段用主色 */
.daily-brief {
  position: relative;
  margin: 0 0 16px;
  padding: 20px 24px;
  overflow: hidden;
  background:
    radial-gradient(120% 140% at 100% 0%, rgba(61, 214, 191, 0.09), transparent 58%),
    var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: 20px;
  box-shadow: var(--app-shadow-sm);
  animation: cardRise 0.45s var(--ease-out, ease) backwards;
}

/* 左侧一道主色细线，声明「这是今天最重要的一段话」 */
.daily-brief::before {
  content: '';
  position: absolute;
  left: 0;
  top: 20px;
  bottom: 20px;
  width: 3px;
  border-radius: 0 3px 3px 0;
  background: linear-gradient(180deg, var(--page-accent-light), var(--page-accent));
}

.brief-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.brief-tag {
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.08em;
  color: var(--page-accent);
}

.brief-time {
  font-size: 10.5px;
  color: var(--app-text-muted);
}

.brief-line {
  margin: 7px 0;
  font-size: 13.5px;
  line-height: 1.75;
  color: var(--app-text-sub);
}

.brief-focus {
  font-size: 15px;
  font-weight: 650;
  line-height: 1.65;
  letter-spacing: -0.01em;
  color: var(--app-text);
}

.brief-loading {
  font-size: 13px;
  color: var(--app-text-muted);
}

.onboard-tip {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin: 0 0 16px;
  padding: 12px 16px;
  font-size: 12.5px;
  color: var(--app-text-sub);
  background: var(--app-accent-soft);
  border: 1px solid rgba(217, 154, 78, 0.24);
  border-radius: 14px;
}

.onboard-go,
.onboard-skip {
  border: none;
  cursor: pointer;
  font-size: 12.5px;
  padding: 6px 13px;
  border-radius: 999px;
}

.onboard-go {
  color: #fff;
  background: var(--app-primary);
}

.onboard-skip {
  color: #64748b;
  background: transparent;
  border: 1px solid var(--app-border);
}

.entry-hint {
  position: absolute;
  top: 10px;
  right: 10px;
  font-size: 10px;
  color: #0f766e;
  background: #ccfbf1;
  padding: 2px 7px;
  border-radius: 999px;
}

/* 底部输入区：浮在纸面上的一块玻璃，向上渐隐，滚动内容从它背后经过 */
.home-dock {
  position: sticky;
  bottom: 0;
  z-index: 6;
  flex: none;
  width: 100%;
  max-width: 900px;
  margin: 0 auto;
  margin-top: auto;
  padding: 16px 0 24px;
  /* 顶部快速过渡到纸色：滚动内容从输入区背后经过时不会被半透明「切半」 */
  background: linear-gradient(180deg, rgba(244, 241, 233, 0) 0%, rgba(244, 241, 233, 0.94) 14%, #f4f1e9 42%);
  box-shadow: 0 -20px 36px -32px rgba(10, 47, 43, 0.45);
}

/* 门户模式下右侧有「今日照护」栏，输入区只占左栏宽度，
   否则吸底后会盖住右栏的待关注与快捷操作 */
.home-dock.with-side {
  width: calc(100% - 338px);
  max-width: none;
  margin: 0;
}

@media (max-width: 1180px) {
  .home-dock.with-side {
    width: 100%;
    max-width: 900px;
    margin: 0 auto;
  }
}

.composer {
  padding: 15px 15px 11px 20px;
  background: rgba(255, 253, 248, 0.9);
  border: 1px solid var(--app-border-strong);
  border-radius: 24px;
  box-shadow:
    0 24px 50px -30px rgba(10, 47, 43, 0.45),
    inset 0 1px 0 rgba(255, 255, 255, 0.9);
  backdrop-filter: blur(16px);
  transition: border-color var(--app-transition), box-shadow var(--app-transition);
}

.composer:focus-within {
  border-color: var(--page-accent-border);
  box-shadow:
    0 28px 56px -28px rgba(15, 118, 110, 0.36),
    0 0 0 4px var(--page-accent-soft);
}

.composer-input {
  display: block;
  width: 100%;
  min-height: 28px;
  max-height: 132px;
  padding: 0;
  font-family: inherit;
  font-size: 14.5px;
  line-height: 1.7;
  color: var(--app-text);
  background: transparent;
  border: none;
  outline: none;
  resize: none;
}

.composer-input::placeholder {
  color: #9fadb2;
}

.composer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 8px;
}

.composer-tools {
  display: flex;
  align-items: center;
  gap: 6px;
}

.elder-select {
  height: 30px;
  padding: 0 9px;
  font-size: 12px;
  color: var(--app-text-sub);
  background: rgba(16, 39, 36, 0.04);
  border: 1px solid var(--app-border);
  border-radius: 9px;
  outline: none;
  cursor: pointer;
}

.voice-toggle {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  font-size: 14px;
  color: var(--app-text-sub);
  background: rgba(16, 39, 36, 0.04);
  border: 1px solid var(--app-border);
  border-radius: 9px;
  cursor: pointer;
  transition: color var(--app-transition), background-color var(--app-transition);
}

.voice-toggle:hover:not(:disabled) {
  color: var(--app-primary);
  background: var(--app-primary-soft);
}

.voice-toggle.active {
  color: #ffffff;
  background: var(--page-accent);
  border-color: var(--page-accent);
}

.voice-toggle:disabled {
  color: #c3cdd0;
  cursor: default;
}

.composer-hint {
  flex: 1;
  padding-right: 10px;
  font-size: 11.5px;
  color: #a8b5b9;
  text-align: right;
}

.composer-send {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  color: #ffffff;
  background: linear-gradient(140deg, var(--app-mint, #3dd6bf), var(--page-accent) 62%, var(--page-primary-dark));
  border: none;
  border-radius: 50%;
  cursor: pointer;
  box-shadow: 0 12px 24px -10px var(--page-accent-border);
  transition: transform var(--app-transition), opacity var(--app-transition),
    box-shadow var(--app-transition);
}

.composer-send:hover:not(:disabled) {
  transform: translateY(-2px) scale(1.03);
  box-shadow: 0 16px 28px -10px var(--page-accent-border);
}

.composer-send:disabled {
  color: #b7c4c7;
  background: #eef3f4;
  box-shadow: none;
  cursor: default;
}

.ask-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 8px;
  margin-top: 14px;
}

.ask-label {
  font-size: 11.5px;
  color: var(--app-text-muted);
}

.ask-chip {
  padding: 7px 13px;
  font-size: 12px;
  color: var(--app-primary);
  background: rgba(233, 244, 241, 0.8);
  border: 1px solid rgba(15, 118, 110, 0.16);
  border-radius: 999px;
  cursor: pointer;
  transition: background-color var(--app-transition), border-color var(--app-transition),
    transform var(--app-transition);
}

.ask-chip:hover {
  background: #dff5f0;
  border-color: rgba(15, 118, 110, 0.3);
  transform: translateY(-1px);
}

/* 入口宫格：每个页面一个色块，图标 + 标题 + 一句「点进去能看什么」 */
.entry-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(190px, 1fr));
  gap: 12px;
  margin-top: 0;
  text-align: left;
}

.entry-card {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 16px 17px 15px;
  text-align: left;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: 18px;
  cursor: pointer;
  overflow: hidden;
  box-shadow: var(--app-shadow-sm);
  transition:
    transform 0.26s var(--ease-out, ease),
    box-shadow 0.26s var(--ease-out, ease),
    border-color 0.26s var(--ease-out, ease);
}

/* 顶部 3px 主色条：色块的身份靠它，不靠整块刷色，白底上更好读 */
.entry-card::before {
  content: '';
  position: absolute;
  inset: 0 0 auto 0;
  height: 3px;
  background: var(--tone, #0f766e);
  opacity: 0.92;
  transform-origin: top center;
  transition: transform 0.3s var(--ease-out, ease);
}

.entry-card:hover::before {
  transform: scaleY(1.6);
}

.entry-card:active {
  transform: translateY(-1px) scale(0.995);
}

/* 右上角同色柔光：悬停时放大，卡片像被点亮 */
.entry-card::after {
  content: '';
  position: absolute;
  right: -40px;
  top: -40px;
  width: 108px;
  height: 108px;
  border-radius: 50%;
  background: var(--tone, #0f766e);
  opacity: 0.06;
  transition:
    transform 0.5s var(--ease-out, ease),
    opacity 0.3s ease;
}

.entry-card:hover {
  transform: translateY(-4px);
  border-color: var(--app-border-strong);
  box-shadow: 0 24px 42px -26px rgba(10, 47, 43, 0.5);
}

.entry-card:hover::after {
  transform: scale(1.5);
  opacity: 0.12;
}

.entry-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.entry-icon {
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border-radius: 12px;
  font-size: 17px;
  color: #ffffff;
  background: var(--tone, #0f766e);
  box-shadow:
    0 12px 22px -12px var(--tone, #0f766e),
    inset 0 1px 0 rgba(255, 255, 255, 0.28);
  transition: transform 0.3s var(--ease-spring, ease);
}

.entry-card:hover .entry-icon {
  transform: scale(1.07) rotate(-3deg);
}

.entry-arrow {
  font-size: 13px;
  color: var(--app-text-muted);
  opacity: 0;
  transform: translateX(-4px);
  transition:
    opacity 0.24s ease,
    transform 0.24s var(--ease-out, ease),
    color 0.24s ease;
}

.entry-card:hover .entry-arrow {
  opacity: 1;
  transform: translateX(0);
  color: var(--tone, #0f766e);
}

.entry-label {
  font-size: 14px;
  font-weight: 700;
  letter-spacing: -0.015em;
  color: var(--app-text);
}

.entry-desc {
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--app-text-muted);
}

/* 「全部入口」用虚线 + 灰调，和真实入口区分开 */
.entry-card.more {
  border-style: dashed;
  background: rgba(255, 253, 248, 0.55);
  box-shadow: none;
}

.entry-card.more::before {
  background: var(--app-border-strong);
}

.entry-card.more .entry-icon {
  background: #93a5a0;
  box-shadow: none;
}

.entry-card.more .entry-label {
  color: var(--app-text-sub);
}

@media (max-width: 1180px) {
  .portal-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .portal-side {
    display: none;
  }

  .portal-top {
    grid-template-columns: minmax(0, 1fr);
  }

  .portal-stats {
    flex-direction: row;
  }
}

@media (max-width: 1100px) {
  .entry-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 820px) {
  .entry-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .home {
    padding: 0 16px;
  }

  /* 手机端玻璃吸底输入区改用实色，滚动更稳 */
  .composer {
    backdrop-filter: none;
    background: var(--app-surface);
  }

  .hero-btn,
  .composer-send {
    min-height: 42px;
  }
}

@media (max-width: 760px) {
  .home-hero {
    flex-direction: column;
    align-items: flex-start;
    gap: 12px;
    padding: 20px 18px;
  }

  .hero-side {
    width: 100%;
    padding: 12px 0 0;
    border-left: none;
    border-top: 1px solid rgba(255, 255, 255, 0.18);
  }
}

/* 窄屏把输入提示与底部说明让位给内容，避免吸底输入区过高挤压首屏 */
@media (max-width: 900px) {
  .composer-hint,
  .home-tip {
    display: none;
  }

  /* 示例问题改成单行横向滚动，不再换行占掉半屏 */
  .ask-row {
    flex-wrap: nowrap;
    justify-content: flex-start;
    overflow-x: auto;
    padding-bottom: 2px;
    scrollbar-width: none;
  }

  .ask-row::-webkit-scrollbar {
    display: none;
  }

  .ask-label,
  .ask-chip {
    flex: none;
    white-space: nowrap;
  }
}

.home-tip {
  margin: 12px 0 0;
  font-size: 11.5px;
  text-align: center;
  color: var(--app-text-muted);
}

/* 对话区 */
.chat-list {
  width: 100%;
  max-width: 860px;
  margin: 0 auto;
  padding: 22px 0 12px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.chat-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 6px;
  border-bottom: 1px dashed var(--app-border);
}

.chat-label {
  font-size: 12px;
  letter-spacing: 0.08em;
  color: var(--app-text-muted);
}

.chat-reset {
  padding: 4px 10px;
  font-size: 12px;
  color: var(--app-primary);
  background: var(--app-primary-soft);
  border: 1px solid transparent;
  border-radius: 999px;
  cursor: pointer;
  transition: background-color var(--app-transition);
}

.chat-reset:hover {
  background: #d9f2ee;
}

.msg {
  display: flex;
}

.msg.user {
  justify-content: flex-end;
}

.msg.agent {
  justify-content: flex-start;
}

.bubble {
  max-width: 78%;
  padding: 12px 16px;
  font-size: 14px;
  line-height: 1.75;
  white-space: pre-wrap;
  word-break: break-word;
}

.msg.user .bubble {
  color: #ffffff;
  background: linear-gradient(135deg, #0f766e, #0b5751);
  border-radius: 16px 16px 4px 16px;
  box-shadow: 0 10px 22px -14px rgba(15, 118, 110, 0.6);
}

.msg.agent .bubble {
  color: var(--app-text, #102724);
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: 16px 16px 16px 4px;
  box-shadow: var(--app-shadow-sm);
  white-space: normal;
}

/* 思考中 */
.thinking {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--app-text-sub, #4d605b);
}

.thinking-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--app-primary, #0f766e);
  animation: thinkPulse 1.3s ease-in-out infinite;
}

@keyframes thinkPulse {
  0%,
  100% {
    box-shadow: 0 0 0 0 rgba(15, 118, 110, 0.32);
  }
  50% {
    box-shadow: 0 0 0 6px rgba(15, 118, 110, 0.04);
  }
}

.thinking-wave {
  display: inline-flex;
  gap: 3px;
}

.thinking-wave i {
  width: 4px;
  height: 4px;
  border-radius: 50%;
  background: #7dcbc3;
  animation: typing 1.1s ease-in-out infinite;
}

.thinking-wave i:nth-child(2) {
  animation-delay: 0.15s;
}

.thinking-wave i:nth-child(3) {
  animation-delay: 0.3s;
}

/* 思考过程（工具轨迹） */
.think-steps {
  margin: 0 0 10px;
  padding: 8px 10px;
  font-size: 12px;
  background: #f6faf9;
  border: 1px solid #e6f1ee;
  border-radius: 10px;
}

.think-steps summary {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: #0f766e;
  cursor: pointer;
  list-style: none;
}

.think-steps summary::-webkit-details-marker {
  display: none;
}

.think-steps summary::before {
  content: '▸';
  color: #5aa79c;
  transition: transform 0.2s ease;
}

.think-steps[open] summary::before {
  transform: rotate(90deg);
}

.think-steps ul {
  margin: 8px 0 0;
  padding-left: 16px;
  line-height: 1.8;
  color: #5b6b73;
}

.think-steps li {
  display: flex;
  justify-content: space-between;
  gap: 8px;
}

.think-steps em {
  font-style: normal;
  color: #a3b1b5;
}

/* 回答正文（轻量 Markdown） */
.md :deep(strong) {
  font-weight: 650;
  color: #10302c;
}

.md :deep(.md-li) {
  display: block;
  position: relative;
  padding-left: 14px;
}

.md :deep(.md-li)::before {
  content: '';
  position: absolute;
  left: 2px;
  top: 0.74em;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--app-mint, #3dd6bf);
}

.md :deep(.md-h) {
  display: block;
  margin: 6px 0 4px;
  font-weight: 650;
  color: #10302c;
}

.md :deep(pre) {
  display: block;
  margin: 8px 0;
  padding: 10px 12px;
  overflow-x: auto;
  white-space: pre;
  font-size: 12px;
  color: #d7f7ef;
  background: #0f2f2b;
  border-radius: 8px;
}

.md :deep(code) {
  padding: 1px 5px;
  font-size: 12.5px;
  color: #0a776e;
  background: #eef4f3;
  border-radius: 5px;
}

.msg-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 8px;
  font-size: 11px;
  color: #a3b1b5;
}

.msg-feedback {
  display: inline-flex;
  gap: 6px;
  margin-left: auto;
}

.msg-feedback button {
  padding: 2px 7px;
  font-size: 10.5px;
  color: #8b9a9e;
  background: transparent;
  border: 1px solid #e7eef1;
  border-radius: 999px;
  cursor: pointer;
}

.msg-feedback button.active {
  color: #0f766e;
  background: #eaf9f6;
  border-color: #bde9e2;
}

.msg-notice {
  margin: 8px 0 0;
  padding: 5px 8px;
  font-size: 11.5px;
  line-height: 1.5;
  color: #b45309;
  background: #fff7ed;
  border-radius: 6px;
}

/* 待确认动作 */
.pending-card {
  margin-top: 10px;
  padding: 10px 12px;
  background: #fff7ed;
  border: 1px solid #fde4c4;
  border-radius: 10px;
}

.pending-title {
  font-size: 12.5px;
  font-weight: 600;
  color: #b45309;
}

.pending-card p {
  margin: 4px 0 8px;
  font-size: 12px;
  line-height: 1.6;
  color: #8a6a3a;
}

.pending-card button {
  padding: 5px 10px;
  font-size: 12px;
  color: #b45309;
  background: #fff1dc;
  border: 1px solid #f6d6a8;
  border-radius: 8px;
  cursor: pointer;
}

.pending-actions {
  display: flex;
  gap: 8px;
}

.pending-card button.primary {
  color: #ffffff;
  background: #b45309;
  border-color: #b45309;
}

.pending-card button.ghost {
  color: #8a6a3a;
  background: transparent;
}

.pending-card button:disabled {
  opacity: 0.6;
  cursor: default;
}

/* 追问建议 */
.follow-ups {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed #eef2f5;
}

.follow-ups button {
  padding: 5px 10px;
  font-size: 12px;
  color: #0f766e;
  background: #f1faf8;
  border: 1px solid #d9efe9;
  border-radius: 999px;
  cursor: pointer;
  transition: background-color var(--app-transition), border-color var(--app-transition);
}

.follow-ups button:hover {
  background: #e2f7f2;
  border-color: #b7e5dc;
}

@keyframes typing {
  0%,
  60%,
  100% {
    opacity: 0.3;
    transform: translateY(0);
  }
  30% {
    opacity: 1;
    transform: translateY(-3px);
  }
}

@media (max-width: 900px) {
  .home {
    height: calc(100vh - 62px);
    padding: 0 14px;
  }

  .home-dock {
    padding-bottom: 18px;
  }

  .home-title {
    font-size: 26px;
  }

  .bubble {
    max-width: 88%;
  }
}

/* 手机宽度：两个指标环压缩，时间轴标题允许换行，避免挤成一团 */
@media (max-width: 640px) {
  .portal-stats {
    gap: 8px;
  }

  .stat-ring-card {
    gap: 8px;
    padding: 8px 9px;
  }

  .stat-ring {
    width: 46px;
    height: 46px;
  }

  .stat-ring::before {
    inset: 6px;
  }

  .stat-meta span {
    display: none;
  }

  .timeline-head {
    flex-wrap: wrap;
  }

  .timeline-summary {
    width: 100%;
    order: 3;
  }
}
</style>

<style scoped>
/* ============================================================================
   iOS 26 液态玻璃视觉覆盖
   ----------------------------------------------------------------------------
   首页是家属端第一屏：横幅换成系统渐变，卡片与入口换成白色玻璃，
   输入框做成 iMessage 式的悬浮胶囊。只覆盖视觉，不改任何交互逻辑。
   ========================================================================== */

.home-hero {
  border-radius: 34px;
  background:
    radial-gradient(120% 130% at 86% -22%, rgba(255, 255, 255, 0.34), transparent 56%),
    radial-gradient(90% 120% at 4% 114%, rgba(255, 159, 10, 0.3), transparent 58%),
    linear-gradient(132deg, #0a84ff 0%, #5e5ce6 48%, #af52de 78%, #ff375f 118%);
  box-shadow:
    0 40px 90px -46px rgba(10, 132, 255, 0.7),
    inset 0 1px 0 rgba(255, 255, 255, 0.4);
}

.hero-glow.glow-a {
  background: radial-gradient(circle, rgba(255, 255, 255, 0.38), transparent 68%);
}

.hero-glow.glow-b {
  background: radial-gradient(circle, rgba(255, 214, 10, 0.3), transparent 70%);
}

.home-hero .home-eyebrow {
  color: rgba(255, 255, 255, 0.92);
  background: rgba(255, 255, 255, 0.18);
  border-color: rgba(255, 255, 255, 0.3);
  backdrop-filter: blur(18px) saturate(180%);
}

.home-hero .home-desc {
  color: rgba(255, 255, 255, 0.8);
}

.hero-btn {
  transition:
    transform 0.26s var(--ios-spring, cubic-bezier(0.32, 1.28, 0.44, 1)),
    background-color 0.26s var(--ios-ease, ease),
    box-shadow 0.26s var(--ios-ease, ease);
}

.hero-btn.primary {
  color: #0a84ff;
  background: rgba(255, 255, 255, 0.96);
  border-color: rgba(255, 255, 255, 0.9);
  box-shadow: 0 16px 34px -18px rgba(6, 20, 45, 0.5);
}

.hero-btn.primary:hover {
  color: #0062cc;
  background: #ffffff;
  box-shadow: 0 20px 38px -18px rgba(6, 20, 45, 0.55);
}

.hero-btn.ghost {
  color: #ffffff;
  background: rgba(255, 255, 255, 0.16);
  border-color: rgba(255, 255, 255, 0.3);
  backdrop-filter: blur(20px) saturate(180%);
}

.hero-btn.ghost:hover {
  background: rgba(255, 255, 255, 0.26);
}

.hero-btn:active {
  transform: scale(0.96);
}

.hero-side {
  border-left-color: rgba(255, 255, 255, 0.24);
}

.hero-side-label,
.hero-side-meta {
  color: rgba(255, 255, 255, 0.66);
}

.hero-vital {
  background: rgba(255, 255, 255, 0.14);
  border-color: rgba(255, 255, 255, 0.2);
  border-radius: 16px;
  backdrop-filter: blur(20px) saturate(180%);
  transition:
    transform 0.26s var(--ios-spring, cubic-bezier(0.32, 1.28, 0.44, 1)),
    background-color 0.26s var(--ios-ease, ease),
    border-color 0.26s var(--ios-ease, ease);
}

.hero-vital:hover,
.hero-vital:focus-visible {
  background: rgba(255, 255, 255, 0.24);
  border-color: rgba(255, 255, 255, 0.36);
  transform: translateY(-2px);
}

.hero-vital span {
  color: rgba(255, 255, 255, 0.66);
}

.hero-vital.has-pending {
  background: rgba(255, 214, 10, 0.26);
  border-color: rgba(255, 214, 10, 0.42);
}

.hero-vital.has-pending b {
  color: #fff6d6;
}

/* ---- 玻璃卡片：小结、指标环、今日用药与常用入口 ---- */
.daily-brief,
.stat-ring-card,
.care-timeline,
.entry-card {
  border: 1px solid rgba(255, 255, 255, 0.76);
  background: rgba(255, 255, 255, 0.82);
  box-shadow:
    0 1px 2px rgba(15, 23, 42, 0.04),
    0 16px 38px -30px rgba(15, 23, 42, 0.42);
  backdrop-filter: blur(24px) saturate(180%);
  -webkit-backdrop-filter: blur(24px) saturate(180%);
}

.daily-brief {
  border-radius: 22px;
}

.daily-brief::before {
  display: none;
}

.brief-tag {
  color: #007aff;
}

.brief-time {
  color: var(--app-text-muted);
}

.stat-ring-card {
  border-radius: 22px;
}

.stat-ring-card:hover {
  transform: translateY(-2px);
  border-color: rgba(255, 255, 255, 0.96);
  box-shadow:
    0 2px 6px rgba(15, 23, 42, 0.05),
    0 22px 48px -30px rgba(15, 23, 42, 0.48);
}

.stat-ring::before {
  background: #ffffff;
}

.care-timeline {
  border-radius: 24px;
}

.timeline-badge {
  font-weight: 600;
}

/* 入口卡：iOS 主屏小方块，顶部彩条换成彩色的圆角图标 */
.entry-card {
  border-radius: 22px;
  transition:
    transform 0.34s var(--ios-spring, cubic-bezier(0.32, 1.28, 0.44, 1)),
    box-shadow 0.34s var(--ios-ease, ease),
    border-color 0.34s var(--ios-ease, ease);
}

.entry-card::before {
  display: none;
}

.entry-icon {
  width: 44px;
  height: 44px;
  border-radius: 14px;
  font-size: 19px;
  box-shadow:
    0 10px 20px -12px var(--tone, #0f766e),
    inset 0 1px 0 rgba(255, 255, 255, 0.35);
}

.entry-card:hover {
  transform: translateY(-3px);
  border-color: rgba(255, 255, 255, 0.96);
  box-shadow:
    0 2px 6px rgba(15, 23, 42, 0.05),
    0 26px 54px -34px rgba(15, 23, 42, 0.5);
}

.entry-card:hover .entry-icon {
  transform: scale(1.06);
}

.entry-hint {
  color: #0062cc;
  background: rgba(0, 122, 255, 0.12);
}

.entry-card.more {
  background: rgba(255, 255, 255, 0.5);
  border-color: rgba(60, 60, 67, 0.16);
  border-style: dashed;
}

.entry-card.more .entry-icon {
  background: rgba(118, 118, 128, 0.35);
}

/* ---- 吸底输入区：iMessage 式玻璃胶囊 ---- */
.home-dock {
  background: linear-gradient(
    180deg,
    rgba(242, 242, 247, 0) 0%,
    rgba(242, 242, 247, 0.94) 14%,
    #f2f2f7 42%
  );
  box-shadow: 0 -20px 36px -34px rgba(15, 23, 42, 0.35);
}

.composer {
  background: rgba(255, 255, 255, 0.86);
  border: 1px solid rgba(255, 255, 255, 0.8);
  border-radius: 26px;
  box-shadow:
    0 1px 1px rgba(15, 23, 42, 0.03),
    0 22px 48px -28px rgba(15, 23, 42, 0.45),
    inset 0 1px 0 rgba(255, 255, 255, 0.95);
  backdrop-filter: blur(30px) saturate(180%);
  -webkit-backdrop-filter: blur(30px) saturate(180%);
}

.composer:focus-within {
  border-color: rgba(0, 122, 255, 0.35);
  box-shadow:
    0 0 0 4px rgba(0, 122, 255, 0.1),
    0 1px 1px rgba(15, 23, 42, 0.03),
    0 22px 48px -28px rgba(15, 23, 42, 0.45);
}

.composer-send {
  background: linear-gradient(180deg, #3a9bff, #007aff);
  box-shadow:
    0 10px 22px -12px rgba(0, 122, 255, 0.75),
    inset 0 1px 0 rgba(255, 255, 255, 0.35);
}

.composer-send:hover:not(:disabled) {
  transform: scale(1.04);
  box-shadow: 0 14px 28px -12px rgba(0, 122, 255, 0.8);
}

.elder-select {
  border: none;
  background: rgba(118, 118, 128, 0.1);
  border-radius: 10px;
}

.voice-toggle {
  border: none;
  background: rgba(118, 118, 128, 0.1);
  border-radius: 10px;
}

.voice-toggle.active {
  color: #ffffff;
  background: #007aff;
}

.ask-chip {
  color: #007aff;
  background: rgba(0, 122, 255, 0.08);
  border-color: transparent;
}

.ask-chip:hover {
  color: #0062cc;
  background: rgba(0, 122, 255, 0.14);
  border-color: transparent;
}

.side-link {
  color: #007aff;
}

.side-link:hover {
  background: rgba(0, 122, 255, 0.1);
}

.section-head h2 {
  font-size: 19px;
  font-weight: 650;
}

.section-head {
  border-bottom-color: var(--app-border);
}

/* ---------------------------------------------------------------------------
   应用内灵动胶囊
   ------------------------------------------------------------------------- */
.live-capsule {
  display: flex;
  align-items: center;
  gap: 8px;
  width: fit-content;
  max-width: 100%;
  margin: 0 auto 14px;
  padding: 7px 14px 7px 10px;
  color: #ffffff;
  background: rgba(28, 28, 30, 0.92);
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 999px;
  box-shadow:
    0 16px 34px -20px rgba(0, 0, 0, 0.65),
    inset 0 1px 0 rgba(255, 255, 255, 0.08);
  backdrop-filter: blur(24px) saturate(180%);
  -webkit-backdrop-filter: blur(24px) saturate(180%);
  cursor: pointer;
  user-select: none;
  transition:
    width 0.42s var(--ios-spring, cubic-bezier(0.32, 1.28, 0.44, 1)),
    padding 0.32s var(--ios-ease, ease),
    border-radius 0.32s var(--ios-ease, ease),
    background-color 0.3s var(--ios-ease, ease),
    box-shadow 0.3s var(--ios-ease, ease);
}

.live-capsule:hover {
  transform: translateY(-1px);
}

.live-capsule.urgent {
  background: linear-gradient(180deg, #ff5c52, #ff3b30);
  border-color: rgba(255, 255, 255, 0.2);
  box-shadow:
    0 18px 36px -16px rgba(255, 59, 48, 0.7),
    inset 0 1px 0 rgba(255, 255, 255, 0.24);
  animation: capsulePulse 2.4s ease-in-out infinite;
}

.live-capsule.expanded {
  width: min(100%, 380px);
  padding: 12px 14px;
  border-radius: 26px;
  align-items: stretch;
}

.capsule-live {
  flex: none;
  width: 8px;
  height: 8px;
  background: #30d158;
  border-radius: 50%;
  box-shadow: 0 0 0 3px rgba(48, 209, 88, 0.18);
  animation: capsuleLive 1.8s ease-in-out infinite;
}

.live-capsule.urgent .capsule-live {
  background: #ffffff;
  box-shadow: 0 0 0 3px rgba(255, 255, 255, 0.26);
}

.capsule-title {
  font-size: 11px;
  font-weight: 600;
  color: rgba(255, 255, 255, 0.6);
}

.capsule-name {
  max-width: 150px;
  overflow: hidden;
  font-size: 12.5px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.capsule-badge {
  margin-left: auto;
  padding: 2px 8px;
  font-size: 10.5px;
  font-weight: 700;
  color: #ffffff;
  white-space: nowrap;
  background: rgba(255, 255, 255, 0.16);
  border-radius: 999px;
}

.capsule-detail {
  display: flex;
  width: 100%;
  flex-direction: column;
  gap: 8px;
}

.capsule-detail-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.capsule-detail-head strong {
  font-size: 15px;
  font-weight: 650;
}

.capsule-desc {
  margin: 0;
  font-size: 11.5px;
  color: rgba(255, 255, 255, 0.72);
}

.capsule-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.capsule-ghost,
.capsule-primary {
  height: 30px;
  padding: 0 14px;
  font-size: 12px;
  font-weight: 600;
  border: none;
  border-radius: 999px;
  cursor: pointer;
}

.capsule-ghost {
  color: rgba(255, 255, 255, 0.82);
  background: rgba(255, 255, 255, 0.14);
}

.capsule-primary {
  color: #1c1c1e;
  background: #ffffff;
}

.capsule-ghost:active,
.capsule-primary:active {
  transform: scale(0.95);
}

@keyframes capsuleLive {
  0%,
  100% {
    opacity: 1;
    transform: scale(1);
  }
  50% {
    opacity: 0.55;
    transform: scale(0.82);
  }
}

@keyframes capsulePulse {
  0%,
  100% {
    box-shadow:
      0 18px 36px -16px rgba(255, 59, 48, 0.7),
      0 0 0 0 rgba(255, 59, 48, 0.28);
  }
  50% {
    box-shadow:
      0 18px 36px -16px rgba(255, 59, 48, 0.7),
      0 0 0 7px rgba(255, 59, 48, 0);
  }
}

@media (prefers-reduced-motion: reduce) {
  .live-capsule,
  .capsule-live {
    animation: none !important;
  }
}

@media (max-width: 640px) {
  .composer {
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
    background: #ffffff;
  }

  .home-hero {
    border-radius: 28px;
  }
}
</style>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElNotification } from 'element-plus'
import echarts from '../utils/echarts'
import { API_BASE } from '../config'
import {
  acceptCommunityOrder,
  changeCommunityPassword,
  confirmCommunityOrder,
  getCareMessages,
  getCommunityToday,
  createCommunityAdminUser,
  createCommunityOrder,
  escalateCommunityOrder,
  finishCommunityOrder,
  getCommunityAdminUsers,
  getCommunityDashboard,
  getCommunityDeviceAlerts,
  getCommunityDevices,
  getCommunityElders,
  getCommunityLocations,
  getCommunityNotifications,
  getCommunityOrderTimeline,
  getCommunityOrdersPage,
  getCommunityPerformance,
  getCommunityRecentEvents,
  getCommunityRiskElders,
  getCommunityStaff,
  getCommunityUnreadCount,
  getVisitEvidence,
  getVisitPhoto,
  notifyCommunityDevice,
  readAllCommunityNotifications,
  readCareMessages,
  readCommunityNotification,
  resetCommunityUserPassword,
  sendCareMessage,
  transferCommunityOrder,
  updateCommunityUserStatus,
  uploadVisitEvidence
} from '../api/community'
import {
  acceptHandover,
  cancelVisitTask,
  checkinVisitTask,
  createAnnouncement,
  createHandover,
  createVisitTask,
  deleteAnnouncement,
  finishVisitTask,
  generateVisitTasks,
  getAnnouncements,
  getCareSops,
  getFollowups,
  getGridMap,
  getHandovers,
  getPriorityList,
  getVisitTasks,
  getVolunteers,
  recommendVolunteers,
  saveVolunteer,
  toggleVolunteer
} from '../api/communityExt'
import { clearCommunityAuth, getCommunityToken, getCommunityUser } from '../utils/auth'
import TrajectoryMap from '../components/TrajectoryMap.vue'
import CommunityElderProfile from '../components/CommunityElderProfile.vue'
import CaseArchivePanel from '../components/CaseArchivePanel.vue'
import ModelCenter from './ModelCenter.vue'

const router = useRouter()
const user = getCommunityUser()

const dashboard = ref({})
const dashboardLoaded = ref(false)
const devices = ref([])
const elders = ref([])
const locations = ref([])
const riskElders = ref([])
const recentEvents = ref([])
const eventsLoading = ref(false)
const performance = ref({})
const perfDays = ref(7)
const perfLoading = ref(false)
const loading = ref(false)
const riskLoading = ref(false)
const activeTab = ref('today')
const mobileMore = ref(false)
/** 病例档案面板：切回该 tab 时主动刷新，避免看到上次的旧状态 */
const casePanelRef = ref(null)
const today = ref({})
const todayLoading = ref(false)
const todayLoaded = ref(false)
const activeStatus = ref('')
const onlyMine = ref(false)
const keyword = ref('')
const sourceFilter = ref('')
const nowTs = ref(Date.now())
const sseConnected = ref(false)

const detailVisible = ref(false)
const currentOrder = ref(null)
const timeline = ref([])
const timelineLoading = ref(false)
const finishVisible = ref(false)
const finishForm = reactive({ remark: '' })
const finishingId = ref(null)

// 家属回访登记：社区代登记时写清楚是"已确认"还是"有异议"
const confirmVisible = ref(false)
const confirmForm = reactive({ confirmStatus: 1, remark: '' })
const confirmingId = ref(null)
const createVisible = ref(false)
const createForm = reactive({ elderId: null, title: '', content: '', riskLevel: 'medium', source: 'manual' })
const creating = ref(false)
const transferVisible = ref(false)
const transferring = ref(false)
const transferTargets = ref([])
const transferForm = reactive({ orderId: null, targetUserId: null })
const profileVisible = ref(false)
const profileElderId = ref(null)

// 现场跟进：一个抽屉装两件事——先跟家属说清楚，再上门拍照留证。
// 现场用手机，所以照片既支持相册选取也支持直接调起相机（input capture）。
const careVisible = ref(false)
const careOrder = ref(null)
const careMessages = ref([])
const careUnreadFamily = ref(0)
const careText = ref('')
const careSending = ref(false)
const careReading = ref(false)
const evidenceList = ref([])
const evidenceNote = ref('')
const evidenceUploading = ref(false)
const evidenceLoading = ref(false)
const evidencePhotoUrls = ref({})
const evidenceInput = ref(null)
const careTab = ref('messages')

// 工单分页与时间筛选
const orderPage = ref({ records: [], total: 0, page: 1, size: 10 })
const orderPageNo = ref(1)
const orderPageSize = ref(10)
const dateFrom = ref('')
const dateTo = ref('')

// 消息中心
const notifyVisible = ref(false)
const notifications = ref([])
const unreadCount = ref(0)
const notifyLoading = ref(false)
// P0-3：消息列表按需加载，避免一次性渲染过多节点导致抽屉卡顿
const NOTIFY_PAGE_SIZE = 20
const NOTIFY_MAX = 100
const notifyLimit = ref(NOTIFY_PAGE_SIZE)

// 升级上报
const escalateVisible = ref(false)
const escalating = ref(false)
const escalateForm = reactive({ orderId: null, level: 'street', reason: '', visitRequired: false })

// 设备异常
const deviceAlerts = ref([])
const deviceAlertLoading = ref(false)

// 团队管理（管理员）
const isAdmin = computed(() => user?.role === 'admin')
const teamUsers = ref([])
const teamLoading = ref(false)
const teamVisible = ref(false)
const teamForm = reactive({ username: '', realName: '', role: 'grid', phone: '' })
const teamCreating = ref(false)

// 修改密码
const passwordVisible = ref(false)
const passwordSaving = ref(false)

// ===== 上门服务扩展：走访任务 / SOP / 交接班 / 志愿者 =====
const visitLoading = ref(false)
const visitStatus = ref('')
const visitDate = ref('')
const visitTasks = ref([])
const visitDialog = ref(false)
const visitSaving = ref(false)
const visitForm = reactive({
  elderId: null,
  title: '慢病随访',
  serviceItems: '用药核对,设备检查,居家安全',
  scheduledDate: '',
  timeSlot: '上午',
  assigneeId: null,
  source: 'manual'
})
const visitFinishVisible = ref(false)
const visitFinishingId = ref(null)
const visitFinishForm = reactive({ note: '' })
const visitSubmitting = ref(false)
const sopSource = ref('all')
const sopList = ref([])
const sopLoading = ref(false)
const handoverList = ref([])
const handoverLoading = ref(false)
const handoverDialog = ref(false)
const handoverForm = reactive({ shiftType: 'day', summary: '' })
const volunteerList = ref([])
const volunteerDialog = ref(false)
const volunteerForm = reactive({ id: null, name: '', phone: '', address: '', skill: '', lat: null, lng: null })
const recommendElderId = ref(null)
const recommendList = ref([])
const recommendLoading = ref(false)

const visitStats = computed(() => {
  const today = new Date().toISOString().slice(0, 10)
  const list = visitTasks.value
  return {
    pending: list.filter((item) => item.status === 0).length,
    checkedIn: list.filter((item) => item.status === 1).length,
    done: list.filter((item) => item.status === 2).length,
    today: list.filter((item) => String(item.scheduledDate || '').slice(0, 10) === today && item.status !== 3).length,
    confirmPending: list.filter((item) => item.status === 2 && item.familyConfirm === 0).length
  }
})

// ===== 辖区地图与今日优先名单 =====
const gridLoading = ref(false)
const gridData = ref({ markers: [], buildings: [] })
const gridChartRef = ref(null)
let gridChart = null
const priorityLoading = ref(false)
const priorityList = ref([])

// ===== 公告宣教与家属回访评分 =====
const announcementList = ref([])
const announcementDialog = ref(false)
const announcementForm = reactive({ title: '', content: '', category: 'notice', tags: '' })
const followupData = ref({ items: [], count: 0, avgRating: null })
const followupDays = ref(30)
const extLoading = ref(false)
const passwordForm = reactive({ oldPassword: '', newPassword: '', confirmPassword: '' })

const trendRef = ref(null)
let trendChart = null
let refreshTimer = null
let tickTimer = null
let eventSource = null
let sseRetryTimer = null
let sseRetryDelay = 3000
const slaAlerted = new Set()

const sourceOptions = [
  { label: '全部来源', value: '' },
  { label: '紧急呼救', value: 'sos' },
  { label: '漏服干预', value: 'missed' },
  { label: '心率异常', value: 'heart' },
  { label: '设备异常', value: 'device' },
  { label: '走失预警', value: 'location' },
  { label: 'AI 巡检', value: 'agent' },
  { label: '人工创建', value: 'manual' }
]

const focusCount = computed(() => riskElders.value.filter((item) => (item.score ?? 0) >= 40).length)
const criticalCount = computed(() => riskElders.value.filter((item) => (item.score ?? 0) >= 60).length)
const stableCount = computed(() => riskElders.value.filter((item) => (item.score ?? 0) < 20).length)

const communityGreeting = computed(() => {
  const hour = new Date().getHours()
  if (hour < 11) return '早上好'
  if (hour < 14) return '中午好'
  if (hour < 18) return '下午好'
  return '晚上好'
})

const weekdayText = computed(() => {
  const now = new Date()
  const monthDay = now.toLocaleDateString('zh-CN', { month: 'long', day: 'numeric' })
  const weekday = now.toLocaleDateString('zh-CN', { weekday: 'long' })
  return `${monthDay} ${weekday}`
})

// ===== 社区端改版：侧栏导航 =====
const navGroups = computed(() => {
  const groups = [
    {
      title: '工作台',
      items: [
        { name: 'today', label: '今日工作台', icon: 'M3 3h7v7H3zM14 3h7v7h-7zM14 14h7v7h-7zM3 14h7v7H3z' },
        {
          name: 'orders',
          label: '工单处理',
          icon: 'M9 5H7a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-2M9 5a2 2 0 0 1 2-2h2a2 2 0 0 1 2 2M9 5a2 2 0 0 0 2 2h2a2 2 0 0 0 2-2',
          badge: dashboard.value?.pending ?? 0
        },
        {
          name: 'care',
          label: '重点关怀',
          icon: 'M20.8 4.6a5.5 5.5 0 0 0-7.8 0L12 5.7l-1-1.1a5.5 5.5 0 0 0-7.8 7.8L12 21l8.8-8.6a5.5 5.5 0 0 0 0-7.8z',
          badge: today.value?.summary?.highRiskElders ?? 0,
          badgeTone: 'warn'
        }
      ]
    },
    {
      title: '社区运营',
      items: [
        { name: 'performance', label: '协同考核', icon: 'M3 3v18h18M7 15l4-4 3 3 5-6' },
        { name: 'cases', label: '病例档案', icon: 'M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z' },
        { name: 'visits', label: '上门服务', icon: 'M3 10.5 12 3l9 7.5M5 9.5V21h14V9.5' },
        { name: 'gridmap', label: '辖区地图', icon: 'M12 21s7-6.1 7-11a7 7 0 1 0-14 0c0 4.9 7 11 7 11zM12 12a2 2 0 1 0 0-4 2 2 0 0 0 0 4z' },
        { name: 'publish', label: '协同发布', icon: 'M3 11v2l12 5V6L3 11zM15 8a4 4 0 0 1 0 8' }
      ]
    },
    {
      title: '管理',
      items: isAdmin.value
        ? [
            { name: 'team', label: '团队管理', icon: 'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM22 21v-2a4 4 0 0 0-3-3.9' },
            { name: 'model', label: '模型管理', icon: 'M9 3v2M15 3v2M9 19v2M15 19v2M3 9h2M3 15h2M19 9h2M19 15h2M7 7h10v10H7z' }
          ]
        : []
    }
  ]
  return groups.filter((group) => group.items.length)
})

function scrollToTop() {
  window.scrollTo({
    top: 0,
    behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth'
  })
}

function switchTab(name) {
  if (!name || activeTab.value === name) return
  activeTab.value = name
  onTabChange(name)
  scrollToTop()
}

// 顶部全局搜索：直接落到工单列表，复用既有筛选与接口
const quickKeyword = ref('')
function searchAll() {
  const value = quickKeyword.value.trim()
  if (!value) return
  keyword.value = value
  activeStatus.value = ''
  orderPageNo.value = 1
  activeTab.value = 'orders'
  loadOrders()
  scrollToTop()
}

// ===== 概览卡：只展示真实字段，不伪造环比 =====
const yesterdayCreated = computed(() => {
  const trend = dashboard.value?.trend || []
  if (trend.length < 2) return null
  return Number(trend[trend.length - 2]?.created) || 0
})

const todayCreatedDelta = computed(() => {
  if (yesterdayCreated.value == null) return null
  return (Number(dashboard.value?.todayNew) || 0) - yesterdayCreated.value
})

const overdueShare = computed(() => {
  const data = dashboard.value || {}
  const open = (Number(data.total) || 0) - (Number(data.done) || 0)
  if (!open) return 0
  return Math.round(((Number(data.overdue) || 0) * 100) / open)
})

const todayCreatedDeltaText = computed(() => {
  if (todayCreatedDelta.value == null) return ''
  if (todayCreatedDelta.value === 0) return '较昨日全天持平'
  return `较昨日全天 ${todayCreatedDelta.value > 0 ? '+' : ''}${todayCreatedDelta.value}`
})

const railProgress = computed(() => {
  const data = dashboard.value || {}
  const rate = data.completionRate == null ? 0 : Math.round(Number(data.completionRate))
  return {
    rate,
    text: data.completionRate == null ? '暂无工单数据' : `已完成 ${data.done ?? 0} / ${data.total ?? 0} 单`
  }
})

const trendHasData = computed(() =>
  (dashboard.value?.trend || []).some((point) => (Number(point.created) || 0) + (Number(point.finished) || 0) > 0)
)

// ===== 实时通知：设备异常按老人聚合 + 临期工单 + 高风险待接单 =====
const liveFeedAll = computed(() => {
  const feed = []
  const deviceGroups = new Map()
  ;(today.value?.deviceAlerts || []).forEach((item, index) => {
    const elderName = item.elderName || '未绑定老人'
    const groupKey = item.elderId || `${elderName}-${index}`
    const group = deviceGroups.get(groupKey) || {
      elderName,
      elderId: item.elderId,
      devices: [],
      issues: [],
      level: 'warn'
    }
    const deviceName = item.deviceName || '设备'
    if (!group.devices.includes(deviceName)) group.devices.push(deviceName)
    ;(item.issues || []).forEach((issue) => {
      if (issue && !group.issues.includes(issue)) group.issues.push(issue)
    })
    if (item.level === 'danger') group.level = 'danger'
    deviceGroups.set(groupKey, group)
  })

  deviceGroups.forEach((group, key) => {
    const danger = group.level === 'danger'
    const singleDevice = group.devices[0] || '设备'
    const singleTitle = singleDevice.startsWith(group.elderName)
      ? `${singleDevice}异常`
      : `${group.elderName} · ${singleDevice}异常`
    feed.push({
      key: `device-${key}`,
      tone: danger ? 'coral' : 'amber',
      tag: danger ? '危险' : '提醒',
      title:
        group.devices.length > 1
          ? `${group.elderName} · ${group.devices.length} 台设备异常`
          : singleTitle,
      desc: group.issues.slice(0, 2).join('；') || '设备状态异常',
      name: group.elderName,
      device: group.elderId ? { elderId: group.elderId } : null,
      priority: danger ? 0 : 1
    })
  })

  ;(today.value?.dueSoon || []).forEach((row) => {
    feed.push({
      key: `due-${row.id}`,
      tone: 'amber',
      tag: '临期',
      title: row.title || '工单即将超时',
      desc: `${row.elderName || '老人'} · 剩余 ${row.slaText || `${row.slaMinutes ?? 0} 分钟`}`,
      name: row.elderName || '工',
      order: row,
      priority: 2
    })
  })
  ;(today.value?.waitAccept || [])
    .filter((row) => row.riskLevel === 'high')
    .slice(0, 3)
    .forEach((row) => {
      feed.push({
        key: `pending-${row.id}`,
        tone: 'blue',
        tag: '待接单',
        title: row.title || '高风险工单待接单',
        desc: `${row.elderName || '老人'} · ${row.sourceLabel || '社区工单'}`,
        name: row.elderName || '工',
        order: row,
        priority: 3
      })
    })

  return feed.sort((a, b) => a.priority - b.priority)
})

const liveFeed = computed(() => liveFeedAll.value.slice(0, 5))
const liveFeedOverflow = computed(() => Math.max(0, liveFeedAll.value.length - 5))

function openFeedItem(item) {
  if (item.order) {
    openDetail(item.order)
    return
  }
  if (item.device?.elderId) {
    openProfile(item.device.elderId)
    return
  }
  openNotifications()
}

// ===== 概览卡配置：一张卡一处数据源，模板只负责渲染 =====
const statIcons = {
  clipboard:
    'M9 5H7a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-2M9 5a2 2 0 0 1 2-2h2a2 2 0 0 1 2 2M9 5a2 2 0 0 0 2 2h2a2 2 0 0 0 2-2M9 13h6M9 17h4',
  alarm: 'M12 21a8 8 0 1 0 0-16 8 8 0 0 0 0 16zM12 9v4l2.5 1.5M5 3 3 5M19 3l2 2',
  hourglass: 'M7 3h10M7 21h10M8 3v3l4 4 4-4V3M8 21v-3l4-4 4 4v3',
  heart: 'M20.8 4.6a5.5 5.5 0 0 0-7.8 0L12 5.7l-1-1.1a5.5 5.5 0 0 0-7.8 7.8L12 21l8.8-8.6a5.5 5.5 0 0 0 0-7.8z'
}

const overviewStats = computed(() => {
  const data = dashboard.value || {}
  const overdue = Number(data.overdue) || 0
  const dueSoon = Number(today.value?.summary?.dueSoon) || 0
  return [
    {
      key: 'pending',
      tone: 'blue',
      label: '待接单',
      value: data.pending ?? 0,
      unit: '单',
      chip: `今日新增 ${data.todayNew ?? 0} 单`,
      foot: todayCreatedDeltaText.value || '等有人认领，先接高风险',
      iconPath: statIcons.clipboard,
      action: () => jumpToOrders(0)
    },
    {
      key: 'overdue',
      tone: 'coral',
      label: '已超时',
      value: overdue,
      unit: '单',
      chip: `占未完成 ${overdueShare.value}%`,
      foot: overdue ? '超过 SLA，需升级处置' : '当前没有超时工单',
      zero: !overdue,
      iconPath: statIcons.alarm,
      action: () => jumpToOrders(3)
    },
    {
      key: 'dueSoon',
      tone: 'amber',
      label: '临期待办',
      value: dueSoon,
      unit: '单',
      chip: '1 小时内',
      foot: dueSoon ? '马上到期，优先跟进' : '当前没有临期工单',
      zero: !dueSoon,
      iconPath: statIcons.hourglass,
      action: () => jumpToOrders(4)
    },
    {
      key: 'focus',
      tone: 'violet',
      label: '高风险关怀',
      value: today.value?.summary?.highRiskElders ?? focusCount.value,
      unit: '人',
      chip: '高风险',
      foot: 'AI 风险分 ≥ 60，优先走访',
      iconPath: statIcons.heart,
      action: () => switchTab('care')
    }
  ]
})

const locationMarkers = computed(() =>  locations.value
    .filter((item) => item.hasLocation)
    .map((item) => ({
      lng: item.lng,
      lat: item.lat,
      elderName: item.elderName,
      outsideFence: item.outsideFence,
      online: item.online
    }))
)

const outsideCount = computed(() => locations.value.filter((item) => item.outsideFence).length)

const statusTabs = computed(() => [
  { label: `全部 ${dashboard.value?.total ?? 0}`, value: '' },
  { label: `待接单 ${dashboard.value?.pending ?? 0}`, value: 0 },
  { label: `处理中 ${dashboard.value?.processing ?? 0}`, value: 1 },
  { label: `临期 ${today.value?.summary?.dueSoon ?? 0}`, value: 4 },
  { label: `已超时 ${dashboard.value?.overdue ?? 0}`, value: 3 },
  { label: `已完成 ${dashboard.value?.done ?? 0}`, value: 2 }
])

const filteredOrders = computed(() => orderPage.value.records || [])

async function loadOrders(silent = false) {
  if (!silent) loading.value = true
  try {
    orderPage.value = await getCommunityOrdersPage({
      status: activeStatus.value,
      mine: onlyMine.value,
      keyword: keyword.value.trim(),
      source: sourceFilter.value,
      from: dateFrom.value,
      to: dateTo.value,
      page: orderPageNo.value,
      size: orderPageSize.value
    })
  } catch {
    // 错误提示由 request 拦截器统一处理
  } finally {
    loading.value = false
  }
}

function reloadOrders() {
  orderPageNo.value = 1
  loadOrders()
}

async function loadAll() {
  try {
    const [dash, dev, loc] = await Promise.all([
      getCommunityDashboard(),
      getCommunityDevices(),
      getCommunityLocations()
    ])
    dashboard.value = dash || {}
    dashboardLoaded.value = true
    devices.value = dev
    locations.value = loc
    await loadOrders(true)
    if (activeTab.value === 'today') {
      await nextTick()
      renderTrend()
    }
  } catch {
    // 错误提示由 request 拦截器统一处理
  } finally {
    dashboardLoaded.value = true
  }
}

/** 只刷新概览数字，供轮询使用；不重复拉设备、位置与订单 */
async function loadOverview() {
  try {
    dashboard.value = (await getCommunityDashboard()) || {}
    dashboardLoaded.value = true
    if (activeTab.value === 'today') {
      await nextTick()
      renderTrend()
    }
  } catch {
    // 轮询失败保持上一次数据，避免看板闪成空值
  }
}

async function loadToday(silent = false) {
  if (!silent) todayLoading.value = true
  try {
    today.value = await getCommunityToday()
  } catch {
    // 错误提示由 request 拦截器统一处理
  } finally {
    todayLoaded.value = true
    todayLoading.value = false
  }
}

/** 从今日工作台跳到工单列表的指定状态筛选 */
function jumpToOrders(status) {
  activeTab.value = 'orders'
  activeStatus.value = status
  onlyMine.value = false
  orderPageNo.value = 1
  loadOrders()
}

/** 今日工作台快速接单：accept 内部已刷新看板与工单，这里只补今日概览 */
async function quickAccept(row) {
  await accept(row)
  loadToday(true)
}

async function loadRisk(silent = false) {
  if (!silent) riskLoading.value = true
  try {
    riskElders.value = await getCommunityRiskElders()
  } catch {
    // 错误提示由 request 拦截器统一处理
  } finally {
    riskLoading.value = false
  }
}

async function loadPerformance(silent = false) {
  if (!silent) perfLoading.value = true
  try {
    performance.value = await getCommunityPerformance(perfDays.value)
  } catch {
    // 错误提示由 request 拦截器统一处理
  } finally {
    perfLoading.value = false
  }
}

async function loadEvents(silent = false) {
  if (!silent) eventsLoading.value = true
  try {
    recentEvents.value = await getCommunityRecentEvents(20)
  } catch {
    // 错误提示由 request 拦截器统一处理
  } finally {
    eventsLoading.value = false
  }
}

function changePerfDays(days) {
  perfDays.value = days
  loadPerformance()
}

/** SLA 剩余 5 分钟内提醒一次，避免同一工单反复弹窗 */
function checkSlaWarnings() {
  filteredOrders.value.forEach((row) => {
    // 用「工单 + 截止时间」做键：SLA 超时重派后 deadline 会更新，需要重新提醒一次
    const key = `${row.id}:${row.deadline || ''}`
    if (row.status === 2 || slaAlerted.has(key)) return
    const deadline = parseTime(row.deadline)
    if (!deadline) return
    const remain = deadline - Date.now()
    if (remain > 0 && remain <= 5 * 60000) {
      slaAlerted.add(key)
      ElNotification({
        title: '工单即将超时',
        message: `${row.elderName} · ${row.title} · 剩余 ${Math.ceil(remain / 60000)} 分钟`,
        type: 'warning',
        duration: 8000
      })
    }
  })
}

function renderTrend() {
  if (!trendRef.value) return
  if (!trendChart) trendChart = echarts.init(trendRef.value)
  const trend = dashboard.value?.trend || []
  trendChart.setOption({
    grid: { left: 34, right: 12, top: 30, bottom: 24 },
    textStyle: { fontFamily: 'inherit' },
    tooltip: {
      trigger: 'axis',
      backgroundColor: 'rgba(255, 255, 255, 0.98)',
      borderColor: 'rgba(124, 111, 240, 0.2)',
      borderWidth: 1,
      textStyle: { color: '#1f2a27', fontSize: 12 },
      extraCssText: 'box-shadow: 0 14px 32px -18px rgba(11, 51, 46, 0.35); border-radius: 10px;'
    },
    legend: {
      data: ['新建工单', '完成工单'],
      top: 0,
      right: 0,
      icon: 'roundRect',
      itemWidth: 10,
      itemHeight: 10,
      textStyle: { fontSize: 12, color: '#566e7f' }
    },
    xAxis: {
      type: 'category',
      data: trend.map((item) => item.date),
      axisTick: { show: false },
      axisLine: { lineStyle: { color: 'rgba(30, 84, 116, 0.16)' } },
      axisLabel: { color: '#566e7f', fontSize: 12 }
    },
    yAxis: {
      type: 'value',
      minInterval: 1,
      axisLabel: { color: '#566e7f', fontSize: 12 },
      splitLine: { lineStyle: { color: 'rgba(30, 84, 116, 0.08)' } }
    },
    series: [
      {
        name: '新建工单',
        type: 'bar',
        data: trend.map((item) => item.created),
        barWidth: 14,
        itemStyle: {
          borderRadius: [5, 5, 0, 0],
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: '#a5b4fc' },
            { offset: 1, color: '#dbe3ff' }
          ])
        }
      },
      {
        name: '完成工单',
        type: 'line',
        smooth: true,
        data: trend.map((item) => item.finished),
        symbolSize: 6,
        lineStyle: { width: 2.5, color: '#7c6ff0' },
        itemStyle: { color: '#7c6ff0', borderColor: '#ffffff', borderWidth: 2 },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(124, 111, 240, 0.22)' },
            { offset: 1, color: 'rgba(79, 125, 249, 0)' }
          ])
        }
      }
    ]
  })
}

function parseTime(text) {
  return text ? new Date(String(text).replace(' ', 'T')).getTime() : 0
}

function slaText(row) {
  if (row.status === 2) return '已完成'
  const deadline = parseTime(row.deadline)
  if (!deadline) return '—'
  const diff = deadline - nowTs.value
  if (diff <= 0) return '已超时'
  const minutes = Math.floor(diff / 60000)
  const seconds = Math.floor((diff % 60000) / 1000)
  return `${minutes}分${String(seconds).padStart(2, '0')}秒`
}

function slaClass(row) {
  if (row.status === 2) return 'sla-done'
  const deadline = parseTime(row.deadline)
  if (deadline && deadline - nowTs.value <= 0) return 'sla-danger'
  if (deadline && deadline - nowTs.value <= 5 * 60000) return 'sla-warn'
  return 'sla-normal'
}

function statusType(row) {
  if (row.status === 2) return 'success'
  if (row.status === 3) return 'danger'
  if (row.status === 1) return 'warning'
  return 'info'
}

function riskType(level) {
  if (level === 'high') return 'danger'
  if (level === 'low') return 'success'
  return 'warning'
}

async function openDetail(row) {
  currentOrder.value = row
  detailVisible.value = true
  timeline.value = []
  timelineLoading.value = true
  try {
    timeline.value = await getCommunityOrderTimeline(row.id)
  } catch {
    // 拦截器已提示
  } finally {
    timelineLoading.value = false
  }
}

/** 升级上报：现场无法独立处置时上报街道或联动急救 */
function openEscalate(row) {
  escalateForm.orderId = row.id
  escalateForm.level = 'street'
  escalateForm.reason = ''
  escalateForm.visitRequired = false
  escalateVisible.value = true
}

async function submitEscalate() {
  if (!escalateForm.reason.trim()) {
    ElMessage.warning('请填写升级原因，便于协同处置')
    return
  }
  escalating.value = true
  try {
    const body = await escalateCommunityOrder(escalateForm.orderId, {
      level: escalateForm.level,
      reason: escalateForm.reason.trim(),
      visitRequired: escalateForm.visitRequired
    })
    if (body?.code === 0) {
      ElMessage.success('已升级上报，同社区与家属均已同步')
      escalateVisible.value = false
      detailVisible.value = false
      await loadAll()
    } else {
      ElMessage.warning(body?.message || '升级失败')
    }
  } catch {
    // 拦截器已提示
  } finally {
    escalating.value = false
  }
}

/** 档案页发起上门关怀预约 */
async function createVisit(payload) {
  await ensureElders()
  profileVisible.value = false
  createForm.elderId = payload.elderId
  createForm.title = `上门关怀预约：${payload.elderName}`
  createForm.content = payload.suggestion || '社区安排上门查看老人身体状况与用药情况。'
  createForm.riskLevel = payload.riskLevel || 'medium'
  createForm.source = 'visit'
  createVisible.value = true
}

async function loadNotifications() {
  notifyLoading.value = true
  try {
    const [list, count] = await Promise.all([
      getCommunityNotifications({ unreadOnly: false, limit: notifyLimit.value }),
      getCommunityUnreadCount()
    ])
    notifications.value = list
    unreadCount.value = count
  } catch {
    // 拦截器已提示
  } finally {
    notifyLoading.value = false
  }
}

async function openNotifications() {
  // P0-3：每次打开从第一页开始，避免上次的加载深度影响首次展开速度
  notifyLimit.value = NOTIFY_PAGE_SIZE
  notifyVisible.value = true
  await loadNotifications()
}

function loadMoreNotifications() {
  if (notifyLoading.value || notifyLimit.value >= NOTIFY_MAX) return
  notifyLimit.value = Math.min(notifyLimit.value + NOTIFY_PAGE_SIZE, NOTIFY_MAX)
  loadNotifications()
}

async function markNotification(item) {
  if (item.readFlag === 1) return
  try {
    await readCommunityNotification(item.id)
    item.readFlag = 1
    unreadCount.value = Math.max(unreadCount.value - 1, 0)
  } catch {
    // 拦截器已提示
  }
}

async function markAllNotifications() {
  try {
    await readAllCommunityNotifications()
    notifications.value.forEach((item) => { item.readFlag = 1 })
    unreadCount.value = 0
  } catch {
    // 拦截器已提示
  }
}

async function loadDeviceAlerts() {
  deviceAlertLoading.value = true
  try {
    deviceAlerts.value = await getCommunityDeviceAlerts()
  } catch {
    // 拦截器已提示
  } finally {
    deviceAlertLoading.value = false
  }
}

async function remindDevice(item) {
  try {
    const body = await notifyCommunityDevice(item.deviceSn, '')
    if (body?.code === 0) {
      ElMessage.success(`已向 ${item.elderName || '老人'} 的家属推送设备提醒`)
    } else {
      ElMessage.warning(body?.message || '提醒发送失败')
    }
  } catch {
    // 拦截器已提示
  }
}

async function loadTeam() {
  if (!isAdmin.value) return
  teamLoading.value = true
  try {
    teamUsers.value = await getCommunityAdminUsers()
  } catch {
    // 拦截器已提示
  } finally {
    teamLoading.value = false
  }
}

async function submitTeamUser() {
  if (!teamForm.username.trim() || !teamForm.realName.trim()) {
    ElMessage.warning('请填写账号与姓名')
    return
  }
  teamCreating.value = true
  try {
    const body = await createCommunityAdminUser({
      username: teamForm.username.trim(),
      realName: teamForm.realName.trim(),
      role: teamForm.role,
      phone: teamForm.phone.trim()
    })
    if (body?.code === 0) {
      ElMessage.success(`账号已创建，初始密码 ${body.data?.initialPassword || '123456'}`)
      teamForm.username = ''
      teamForm.realName = ''
      teamForm.phone = ''
      await loadTeam()
    } else {
      ElMessage.warning(body?.message || '创建失败')
    }
  } catch {
    // 拦截器已提示
  } finally {
    teamCreating.value = false
  }
}

async function toggleTeamUser(row) {
  try {
    const body = await updateCommunityUserStatus(row.id, row.status === 1 ? 0 : 1)
    if (body?.code === 0) {
      ElMessage.success(row.status === 1 ? '账号已停用' : '账号已启用')
      await loadTeam()
    } else {
      ElMessage.warning(body?.message || '操作失败')
    }
  } catch {
    // 拦截器已提示
  }
}

async function resetTeamPassword(row) {
  try {
    const body = await resetCommunityUserPassword(row.id)
    if (body?.code === 0) {
      ElMessage.success(`已重置 ${row.realName} 的密码为 ${body.data?.initialPassword || '123456'}`)
    } else {
      ElMessage.warning(body?.message || '重置失败')
    }
  } catch {
    // 拦截器已提示
  }
}

async function submitPassword() {
  if (passwordForm.newPassword !== passwordForm.confirmPassword) {
    ElMessage.warning('两次输入的新密码不一致')
    return
  }
  passwordSaving.value = true
  try {
    const body = await changeCommunityPassword(passwordForm.oldPassword, passwordForm.newPassword)
    if (body?.code === 0) {
      ElMessage.success('密码已修改，请重新登录')
      passwordVisible.value = false
      passwordForm.oldPassword = ''
      passwordForm.newPassword = ''
      passwordForm.confirmPassword = ''
    } else {
      ElMessage.warning(body?.message || '修改失败')
    }
  } catch {
    // 拦截器已提示
  } finally {
    passwordSaving.value = false
  }
}

async function accept(row) {
  try {
    const body = await acceptCommunityOrder(row.id)
    if (body?.code === 0) {
      ElMessage.success('已接单，请在 SLA 时限内完成处置')
      await loadAll()
    } else {
      ElMessage.warning(body?.message || '接单失败')
    }
  } catch {
    // 拦截器已提示
  }
}

function openFinish(row) {
  finishingId.value = row.id
  finishForm.remark = ''
  finishVisible.value = true
}

async function submitFinish() {
  try {
    const body = await finishCommunityOrder(finishingId.value, finishForm.remark)
    if (body?.code === 0) {
      ElMessage.success('工单已完成，干预闭环已记录')
      finishVisible.value = false
      await loadAll()
      loadRisk(true)
    } else {
      ElMessage.warning(body?.message || '完成失败')
    }
  } catch {
    // 拦截器已提示
  }
}

function openConfirm(row) {
  confirmingId.value = row.id
  confirmForm.confirmStatus = 1
  confirmForm.remark = ''
  confirmVisible.value = true
}

async function submitConfirm() {
  try {
    const body = await confirmCommunityOrder(
      confirmingId.value,
      confirmForm.confirmStatus,
      confirmForm.remark
    )
    if (body?.code === 0) {
      ElMessage.success('回访结果已登记')
      confirmVisible.value = false
      await loadAll()
    } else {
      ElMessage.warning(body?.message || '登记失败')
    }
  } catch {
    // 拦截器已提示
  }
}

/* ---------- 现场跟进：家属沟通 + 上门存证 ---------- */

function openCare(row) {
  careOrder.value = row
  careTab.value = 'messages'
  careText.value = ''
  careMessages.value = []
  evidenceList.value = []
  evidenceNote.value = ''
  releaseEvidenceUrls()
  careVisible.value = true
  loadCareMessages()
  loadEvidence()
}

async function loadCareMessages(options = {}) {
  const elderId = careOrder.value?.elderId
  if (!elderId) return
  if (!options.silent) careReading.value = true
  try {
    const data = await getCareMessages(elderId)
    careMessages.value = data.messages || []
    careUnreadFamily.value = Number(data.unreadFamily) || 0
    // 打开会话即视为社区侧已读，否则角标永远清不掉
    if (!options.skipRead) await readCareMessages(elderId)
    await nextTick()
    scrollCareToBottom()
  } catch {
    // 拦截器已提示
  } finally {
    careReading.value = false
  }
}

async function sendMessage() {
  const content = careText.value.trim()
  const elderId = careOrder.value?.elderId
  if (!content || !elderId) {
    ElMessage.warning('请输入要告诉家属的内容')
    return
  }
  careSending.value = true
  try {
    const body = await sendCareMessage(elderId, content, careOrder.value?.id || null)
    if (body?.code === 0) {
      careText.value = ''
      await loadCareMessages({ silent: true, skipRead: true })
    } else {
      ElMessage.warning(body?.message || '发送失败')
    }
  } catch {
    // 拦截器已提示
  } finally {
    careSending.value = false
  }
}

function scrollCareToBottom() {
  const box = document.querySelector('.care-thread')
  if (box) box.scrollTop = box.scrollHeight
}

async function loadEvidence() {
  const orderId = careOrder.value?.id
  if (!orderId) return
  evidenceLoading.value = true
  try {
    evidenceList.value = await getVisitEvidence(orderId)
    await loadEvidencePhotos()
  } catch {
    // 拦截器已提示
  } finally {
    evidenceLoading.value = false
  }
}

/** 照片受权限保护，只能带 token 拉 blob 再转成本地 URL */
async function loadEvidencePhotos() {
  const orderId = careOrder.value?.id
  for (const item of evidenceList.value) {
    if (!item.hasPhoto || evidencePhotoUrls.value[item.id]) continue
    try {
      const blob = await getVisitPhoto(orderId, item.id)
      evidencePhotoUrls.value[item.id] = URL.createObjectURL(blob)
    } catch {
      // 单张失败不影响其它存证展示
    }
  }
}

function releaseEvidenceUrls() {
  Object.values(evidencePhotoUrls.value).forEach((url) => URL.revokeObjectURL(url))
  evidencePhotoUrls.value = {}
}

function pickEvidencePhoto() {
  evidenceInput.value?.click()
}

/** 当前定位：拿不到就静默放弃，不阻塞上传，也不写 0,0 */
function currentPosition() {
  return new Promise((resolve) => {
    if (!navigator.geolocation) {
      resolve(null)
      return
    }
    navigator.geolocation.getCurrentPosition(
      (pos) => resolve({ latitude: pos.coords.latitude, longitude: pos.coords.longitude }),
      () => resolve(null),
      { timeout: 4000, maximumAge: 60000 }
    )
  })
}

async function onEvidencePicked(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  if (!file.type.startsWith('image/')) {
    ElMessage.warning('请选择照片文件')
    return
  }
  evidenceUploading.value = true
  try {
    const position = await currentPosition()
    const body = await uploadVisitEvidence(careOrder.value?.id, {
      photo: file,
      note: evidenceNote.value.trim() || null,
      ...(position || {})
    })
    if (body?.code === 0) {
      ElMessage.success('现场照片已留证')
      evidenceNote.value = ''
      await loadEvidence()
    } else {
      ElMessage.warning(body?.message || '上传失败')
    }
  } catch {
    // 拦截器已提示
  } finally {
    evidenceUploading.value = false
  }
}

/** 只写文字说明也要留一条记录：电话联系、家属代述都属于处置过程 */
async function saveEvidenceNote() {
  const note = evidenceNote.value.trim()
  if (!note) {
    ElMessage.warning('请填写处置说明')
    return
  }
  evidenceUploading.value = true
  try {
    const position = await currentPosition()
    const body = await uploadVisitEvidence(careOrder.value?.id, {
      note,
      ...(position || {})
    })
    if (body?.code === 0) {
      ElMessage.success('处置说明已记录')
      evidenceNote.value = ''
      await loadEvidence()
    } else {
      ElMessage.warning(body?.message || '保存失败')
    }
  } catch {
    // 拦截器已提示
  } finally {
    evidenceUploading.value = false
  }
}

function onCareClosed() {
  releaseEvidenceUrls()
  careOrder.value = null
}

async function openTransfer(row) {
  transferForm.orderId = row.id
  transferForm.targetUserId = null
  if (!transferTargets.value.length) {
    try {
      transferTargets.value = await getCommunityStaff()
    } catch {
      // 拦截器已提示
    }
  }
  transferVisible.value = true
}

async function submitTransfer() {
  if (!transferForm.targetUserId) {
    ElMessage.warning('请选择转派对象')
    return
  }
  transferring.value = true
  try {
    const body = await transferCommunityOrder(transferForm.orderId, transferForm.targetUserId)
    if (body?.code === 0) {
      ElMessage.success('工单已转派，新处理人将在实时提醒中收到通知')
      transferVisible.value = false
      await loadAll()
    } else {
      ElMessage.warning(body?.message || '转派失败')
    }
  } catch {
    // 拦截器已提示
  } finally {
    transferring.value = false
  }
}

async function ensureElders() {
  if (elders.value.length) return
  try {
    elders.value = await getCommunityElders()
  } catch {
    // 拦截器已提示
  }
}

async function openCreate() {
  createForm.elderId = null
  createForm.title = ''
  createForm.content = ''
  createForm.riskLevel = 'medium'
  createVisible.value = true
  await ensureElders()
}

async function createFromRisk(row) {
  await ensureElders()
  createForm.elderId = row.elderId
  createForm.title = `重点关注：${row.elderName} 风险分 ${row.score}`
  createForm.content = `AI 风险评分 ${row.score}（${row.level || '中风险'}）。主要因素：${
    (row.factors || []).join('、') || '近 14 天无明显异常'
  }。建议：${(row.suggestions || [])[0] || '电话核实并关注用药情况'}。`
  // 三档码由后端按 ElderRiskIndex 下发；前端不再复制 60/40 阈值
  createForm.riskLevel = row.riskLevel || 'low'
  createVisible.value = true
}

async function createFromProfile(payload) {
  await ensureElders()
  profileVisible.value = false
  createForm.elderId = payload.elderId
  createForm.title = `重点关注：${payload.elderName} 健康档案复核`
  createForm.content = payload.suggestion || '社区复核老人健康档案，确认用药与身体情况。'
  createForm.riskLevel = 'medium'
  createVisible.value = true
}

async function submitCreate() {
  if (!createForm.elderId) {
    ElMessage.warning('请选择需要关怀的老人')
    return
  }
  if (!createForm.title.trim()) {
    ElMessage.warning('请填写工单标题')
    return
  }
  creating.value = true
  try {
    const body = await createCommunityOrder({
      elderId: createForm.elderId,
      title: createForm.title.trim(),
      content: createForm.content.trim(),
      riskLevel: createForm.riskLevel,
      source: createForm.source
    })
    if (body?.code === 0) {
      ElMessage.success(`工单已创建并自动派单：${body.data?.orderNo || ''}`)
      createVisible.value = false
      createForm.source = 'manual'
      await loadAll()
      loadRisk(true)
    } else {
      ElMessage.warning(body?.message || '创建失败')
    }
  } catch {
    // 拦截器已提示
  } finally {
    creating.value = false
  }
}

function openProfile(elderId) {
  if (!elderId) return
  profileElderId.value = elderId
  profileVisible.value = true
}

let exportBusy = false

/** 导出当前筛选条件下的全部工单：逐页拉取，避免只导出屏幕上的第一页 */
async function exportCsv() {
  if (exportBusy) return
  const query = {
    status: activeStatus.value,
    mine: onlyMine.value,
    keyword: keyword.value.trim(),
    source: sourceFilter.value,
    from: dateFrom.value,
    to: dateTo.value
  }
  exportBusy = true
  const rows = []
  try {
    const size = 100
    for (let page = 1; page <= 50; page += 1) {
      const data = await getCommunityOrdersPage({ ...query, page, size })
      const records = data?.records || []
      rows.push(...records)
      if (records.length < size || rows.length >= (data?.total || 0)) break
    }
  } catch {
    ElMessage.error('导出失败，请稍后重试')
    return
  } finally {
    exportBusy = false
  }
  if (!rows.length) {
    ElMessage.warning('当前筛选条件下没有可导出的工单')
    return
  }
  const header = ['工单号', '老人', '电话', '来源', '风险等级', '标题', '处理人', '状态', 'SLA截止', '创建时间', '接单时间', '完成时间', '处理结果']
  const escape = (value) => `"${String(value ?? '').replace(/"/g, '""')}"`
  const lines = [header.join(',')]
  rows.forEach((row) => {
    lines.push(
      [
        row.orderNo,
        row.elderName,
        row.elderPhone,
        row.sourceLabel,
        row.riskLabel,
        row.title,
        row.assigneeName,
        row.statusLabel,
        row.deadline,
        row.createTime,
        row.acceptTime,
        row.finishTime,
        row.finishRemark
      ]
        .map(escape)
        .join(',')
    )
  })
  const blob = new Blob([`\uFEFF${lines.join('\r\n')}`], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `社区工单日报_${new Date().toISOString().slice(0, 10)}.csv`
  link.click()
  URL.revokeObjectURL(url)
}

function handleWorkOrderEvent(payload) {
  const action = payload?.action
  if (action === 'created' || action === 'overdue' || action === 'transferred') {
    ElNotification({
      title: payload.eventLabel || '社区工单',
      message: `${payload.elderName || '老人'} · ${payload.title || ''}`,
      type: action === 'created' || action === 'overdue' ? 'warning' : 'info',
      duration: 6000
    })
  }
  loadAll()
  loadNotifications()
  if (activeTab.value === 'care') {
    loadRisk(true)
    loadEvents(true)
  }
}

async function connectEvents() {
  const token = getCommunityToken()
  if (!token || typeof EventSource === 'undefined') return
  // EventSource 无法携带 Authorization 头，先用社区登录态换取 60 秒有效的一次性票据
  let ticket = null
  try {
    const res = await fetch(`${API_BASE}/api/community/events/ticket`, {
      headers: { Authorization: `Bearer ${token}` },
    })
    const body = await res.json()
    ticket = body?.data?.ticket || body?.ticket
  } catch {
    ticket = null
  }
  if (!ticket) {
    sseConnected.value = false
    return
  }
  const url = `${API_BASE}/api/events/community/subscribe?ticket=${encodeURIComponent(ticket)}`
  eventSource = new EventSource(url)
  eventSource.addEventListener('connected', () => {
    sseConnected.value = true
    sseRetryDelay = 3000
  })
  eventSource.addEventListener('work_order', (event) => {
    let payload = {}
    try {
      payload = JSON.parse(event.data || '{}')
    } catch {
      payload = {}
    }
    handleWorkOrderEvent(payload)
  })
  eventSource.onerror = () => {
    sseConnected.value = false
    closeEvents()
    scheduleReconnect()
  }
}

function closeEvents() {
  if (eventSource) {
    eventSource.close()
    eventSource = null
  }
  sseConnected.value = false
}

function scheduleReconnect() {
  if (sseRetryTimer) return
  sseRetryTimer = window.setTimeout(() => {
    sseRetryTimer = null
    connectEvents()
  }, sseRetryDelay)
  sseRetryDelay = Math.min(sseRetryDelay * 2, 30000)
}

// ==================== 扩展：上门服务 ====================
function dateText(value) {
  if (value == null || value === '') return '—'
  if (typeof value === 'number') {
    const d = new Date(value)
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
  }
  const text = String(value)
  return text.length >= 10 ? text.slice(0, 10) : text
}

function dateTimeText(value) {
  if (value == null || value === '') return '—'
  if (typeof value === 'number') {
    const d = new Date(value)
    return `${dateText(value)} ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
  }
  const text = String(value).replace('T', ' ')
  return text.length >= 16 ? text.slice(0, 16) : text
}

function visitStatusText(status) {
  return { 0: '待上门', 1: '已签到', 2: '已完成', 3: '已取消' }[status] || '—'
}

function visitStatusType(status) {
  if (status === 2) return 'success'
  if (status === 1) return 'warning'
  if (status === 3) return 'info'
  return 'primary'
}

function familyConfirmText(value) {
  return { 0: '待家属确认', 1: '家属已确认', 2: '家属有异议' }[value] || '—'
}

async function loadVisits() {
  visitLoading.value = true
  try {
    visitTasks.value = await getVisitTasks({ status: visitStatus.value, date: visitDate.value })
  } catch {
    visitTasks.value = []
  } finally {
    visitLoading.value = false
  }
}

function openVisitDialog() {
  const tomorrow = new Date(Date.now() + 86400000)
  visitForm.elderId = elders.value[0]?.id ?? null
  visitForm.title = '慢病随访'
  visitForm.serviceItems = '用药核对,设备检查,居家安全'
  visitForm.scheduledDate = dateText(tomorrow.getTime())
  visitForm.timeSlot = '上午'
  visitForm.assigneeId = user?.id ?? null
  visitForm.source = 'manual'
  visitDialog.value = true
}

async function submitVisit() {
  if (!visitForm.elderId) {
    ElMessage.warning('请选择老人')
    return
  }
  if (!visitForm.title.trim()) {
    ElMessage.warning('请填写走访标题')
    return
  }
  visitSaving.value = true
  try {
    await createVisitTask({ ...visitForm, title: visitForm.title.trim() })
    ElMessage.success('走访任务已创建')
    visitDialog.value = false
    await loadVisits()
  } catch {
    // 拦截器已提示
  } finally {
    visitSaving.value = false
  }
}

async function generateFollowupVisits() {
  try {
    const data = await generateVisitTasks()
    ElMessage.success(`已生成 ${data?.created ?? 0} 条高风险随访任务`)
    await loadVisits()
  } catch {
    // 拦截器已提示
  }
}

async function checkinVisit(row) {
  const position = await currentPosition()
  try {
    await checkinVisitTask(row.id, position ? { ...position, address: `${row.elderName || '老人'}家` } : {})
    ElMessage.success('已签到，记得完成服务后填写小结')
    await loadVisits()
  } catch {
    // 拦截器已提示
  }
}

function openVisitFinish(row) {
  visitFinishingId.value = row.id
  visitFinishForm.note = ''
  visitFinishVisible.value = true
}

async function submitVisitFinish() {
  if (!visitFinishForm.note.trim()) {
    ElMessage.warning('请填写服务小结')
    return
  }
  visitSubmitting.value = true
  try {
    await finishVisitTask(visitFinishingId.value, { note: visitFinishForm.note.trim() })
    ElMessage.success('走访已完成，等待家属确认')
    visitFinishVisible.value = false
    await loadVisits()
  } catch {
    // 拦截器已提示
  } finally {
    visitSubmitting.value = false
  }
}

async function cancelVisit(row) {
  try {
    await cancelVisitTask(row.id)
    ElMessage.success('已取消')
    await loadVisits()
  } catch {
    // 拦截器已提示
  }
}

async function loadSops() {
  sopLoading.value = true
  try {
    sopList.value = await getCareSops(sopSource.value)
  } catch {
    sopList.value = []
  } finally {
    sopLoading.value = false
  }
}

function changeSopSource(value) {
  sopSource.value = value
  loadSops()
}

async function loadHandovers() {
  handoverLoading.value = true
  try {
    handoverList.value = await getHandovers()
  } catch {
    handoverList.value = []
  } finally {
    handoverLoading.value = false
  }
}

async function submitHandover() {
  try {
    const data = await createHandover({ ...handoverForm })
    ElMessage.success(`已交班：未结工单 ${data?.openOrders ?? 0}，待上门 ${data?.pendingVisits ?? 0}`)
    handoverDialog.value = false
    handoverForm.summary = ''
    await loadHandovers()
  } catch {
    // 拦截器已提示
  }
}

async function acceptHandoverRow(row) {
  try {
    await acceptHandover(row.id)
    ElMessage.success('已接班，交接事项已转入我的待办')
    await loadHandovers()
  } catch {
    // 拦截器已提示
  }
}

async function loadVolunteers() {
  try {
    volunteerList.value = await getVolunteers()
  } catch {
    volunteerList.value = []
  }
}

function openVolunteerDialog(row = null) {
  volunteerForm.id = row?.id ?? null
  volunteerForm.name = row?.name ?? ''
  volunteerForm.phone = row?.phone ?? ''
  volunteerForm.address = row?.address ?? ''
  volunteerForm.skill = row?.skill ?? ''
  volunteerForm.lat = row?.lat ?? null
  volunteerForm.lng = row?.lng ?? null
  volunteerDialog.value = true
}

async function submitVolunteer() {
  if (!volunteerForm.name.trim()) {
    ElMessage.warning('请填写志愿者姓名')
    return
  }
  try {
    await saveVolunteer({ ...volunteerForm, name: volunteerForm.name.trim() })
    ElMessage.success('已保存')
    volunteerDialog.value = false
    await loadVolunteers()
  } catch {
    // 拦截器已提示
  }
}

async function toggleVolunteerRow(row) {
  try {
    await toggleVolunteer(row.id, row.status === 1 ? 0 : 1)
    await loadVolunteers()
  } catch {
    // 拦截器已提示
  }
}

async function recommendForElder() {
  if (!recommendElderId.value) {
    ElMessage.warning('请先选择老人')
    return
  }
  recommendLoading.value = true
  try {
    recommendList.value = await recommendVolunteers(recommendElderId.value)
  } catch {
    recommendList.value = []
  } finally {
    recommendLoading.value = false
  }
}

// ==================== 扩展：辖区地图与优先名单 ====================
async function loadGrid() {
  gridLoading.value = true
  try {
    gridData.value = await getGridMap()
    await nextTick()
    renderGridChart()
  } catch {
    gridData.value = { markers: [], buildings: [] }
  } finally {
    gridLoading.value = false
  }
}

function renderGridChart() {
  const el = gridChartRef.value
  if (!el) return
  if (!gridChart) gridChart = echarts.init(el)
  const markers = gridData.value.markers || []
  const buckets = [
    { name: '高风险', color: '#dc2626', data: [] },
    { name: '中风险', color: '#d97706', data: [] },
    { name: '平稳', color: '#0d9488', data: [] }
  ]
  markers.forEach((marker) => {
    const score = Number(marker.riskScore ?? 0)
    const point = {
      name: marker.name,
      value: [Number(marker.lng), Number(marker.lat), score, marker.openOrders ?? 0],
      address: marker.address
    }
    const bucket = score >= 60 ? buckets[0] : score >= 40 ? buckets[1] : buckets[2]
    bucket.data.push(point)
  })
  gridChart.setOption({
    tooltip: {
      formatter: (params) => {
        const value = params.data.value
        return `${params.data.name}<br/>风险分 ${value[2]} · 在办工单 ${value[3]}<br/>${params.data.address || '未登记住址'}`
      }
    },
    legend: { bottom: 0, textStyle: { fontSize: 12, color: '#566e7f' } },
    grid: { left: 24, right: 24, top: 20, bottom: 48, containLabel: true },
    xAxis: {
      type: 'value',
      scale: true,
      axisLabel: { show: false },
      splitLine: { lineStyle: { color: 'rgba(30, 84, 116, 0.12)' } }
    },
    yAxis: {
      type: 'value',
      scale: true,
      axisLabel: { show: false },
      splitLine: { lineStyle: { color: 'rgba(30, 84, 116, 0.12)' } }
    },
    series: buckets.map((bucket) => ({
      name: bucket.name,
      type: 'scatter',
      symbolSize: (value) => 12 + Math.min(Number(value[3]) || 0, 4) * 3,
      itemStyle: { color: bucket.color, opacity: 0.85 },
      data: bucket.data
    }))
  }, true)
  gridChart.resize()
}

async function loadPriority() {
  priorityLoading.value = true
  try {
    priorityList.value = await getPriorityList(12)
  } catch {
    priorityList.value = []
  } finally {
    priorityLoading.value = false
  }
}

function openPriorityElder(row) {
  openProfile(row.elderId)
}

// ==================== 扩展：公告与回访评分 ====================
async function loadAnnouncements() {
  try {
    announcementList.value = await getAnnouncements()
  } catch {
    announcementList.value = []
  }
}

function openAnnouncementDialog() {
  announcementForm.title = ''
  announcementForm.content = ''
  announcementForm.category = 'notice'
  announcementForm.tags = ''
  announcementDialog.value = true
}

async function submitAnnouncement() {
  if (!announcementForm.title.trim() || !announcementForm.content.trim()) {
    ElMessage.warning('请填写标题和内容')
    return
  }
  try {
    await createAnnouncement({ ...announcementForm })
    ElMessage.success('已发布')
    announcementDialog.value = false
    await loadAnnouncements()
  } catch {
    // 拦截器已提示
  }
}

async function removeAnnouncement(row) {
  try {
    await deleteAnnouncement(row.id)
    ElMessage.success('已删除')
    await loadAnnouncements()
  } catch {
    // 拦截器已提示
  }
}

async function loadFollowups() {
  extLoading.value = true
  try {
    followupData.value = await getFollowups(followupDays.value)
  } catch {
    followupData.value = { items: [], count: 0, avgRating: null }
  } finally {
    extLoading.value = false
  }
}

function changeFollowupDays(days) {
  followupDays.value = days
  loadFollowups()
}

function onTabChange(name) {
  if (name === 'today') {
    loadToday()
    // 看板趋势图首次在隐藏容器里初始化会量到 0 尺寸，切回来重新测量
    nextTick(() => renderTrend())
  }
  if (name === 'care') {
    loadRisk()
    loadEvents()
  }
  if (name === 'performance') loadPerformance()
  if (name === 'cases') casePanelRef.value?.reload?.()
  if (name === 'team') loadTeam()
  if (name === 'orders') {
    loadDeviceAlerts()
    loadOrders(true)
    // 图表在隐藏的 tab 里初始化时容器宽高为 0，切回来要重新测量才能画出来
    nextTick(() => {
      renderTrend()
      handleChartResize()
    })
  }
  if (name === 'visits') {
    loadVisits()
    loadSops()
    loadHandovers()
    loadVolunteers()
  }
  if (name === 'gridmap') {
    loadGrid()
    loadPriority()
  }
  if (name === 'publish') {
    loadAnnouncements()
    loadFollowups()
  }
}

function logout() {
  clearCommunityAuth()
  router.replace('/community/login')
}

function handleUserCommand(command) {
  if (command === 'logout') {
    logout()
  } else if (command === 'password') {
    passwordVisible.value = true
  } else if (command === 'team') {
    switchTab('team')
  } else if (command === 'family') {
    router.push('/dashboard')
  }
}

function handleChartResize() {
  trendChart?.resize()
  gridChart?.resize()
}

/** 60 秒静默刷新：只刷新当前分区需要的数据，后台标签页直接跳过 */
function refreshLiveData() {
  if (document.hidden) return
  loadOverview()
  loadNotifications()
  if (activeTab.value === 'today') {
    loadToday(true)
    loadDeviceAlerts()
  } else if (activeTab.value === 'orders') {
    loadOrders(true)
    loadDeviceAlerts()
  } else if (activeTab.value === 'care') {
    loadEvents(true)
  }
}

/** 从后台切回前台立即刷新一次，值守人员不需要再等下一个 30 秒周期 */
function handleVisibilityChange() {
  if (!document.hidden) refreshLiveData()
}

onMounted(() => {
  loadAll()
  loadToday()
  loadRisk()
  loadEvents()
  loadDeviceAlerts()
  loadNotifications()
  connectEvents()
  window.addEventListener('resize', handleChartResize)
  document.addEventListener('visibilitychange', handleVisibilityChange)
  refreshTimer = window.setInterval(refreshLiveData, 60000)
  // SLA 文案精确到分钟，30 秒一次即可；避免整页每秒重渲染
  tickTimer = window.setInterval(() => {
    nowTs.value = Date.now()
    checkSlaWarnings()
  }, 30000)
})

onBeforeUnmount(() => {
  if (refreshTimer) window.clearInterval(refreshTimer)
  if (tickTimer) window.clearInterval(tickTimer)
  if (sseRetryTimer) window.clearTimeout(sseRetryTimer)
  window.removeEventListener('resize', handleChartResize)
  document.removeEventListener('visibilitychange', handleVisibilityChange)
  closeEvents()
  if (trendChart) trendChart.dispose()
  if (gridChart) {
    gridChart.dispose()
    gridChart = null
  }
  releaseEvidenceUrls()
})
</script>

<template>
  <div class="workbench">
    <div class="app-shell">
      <aside class="side-rail">
        <div class="rail-brand">
          <div class="rail-logo">犀</div>
          <div class="rail-brand-text">
            <b>灵犀守护</b>
            <span>社区协同工作台</span>
          </div>
        </div>

        <nav class="rail-nav">
          <div v-for="group in navGroups" :key="group.title" class="rail-group">
            <div class="rail-group-title">{{ group.title }}</div>
            <button
              v-for="item in group.items"
              :key="item.name"
              type="button"
              class="rail-item"
              :class="{ active: activeTab === item.name }"
              :title="item.label"
              :aria-current="activeTab === item.name ? 'page' : undefined"
              @click="switchTab(item.name)"
            >
              <svg class="rail-icon" viewBox="0 0 24 24" aria-hidden="true">
                <path :d="item.icon" />
              </svg>
              <span class="rail-label">{{ item.label }}</span>
              <em v-if="item.badge" class="rail-badge" :class="item.badgeTone">
                {{ item.badge > 99 ? '99+' : item.badge }}
              </em>
            </button>
          </div>
          <button type="button" class="rail-item rail-more-btn" @click="mobileMore = true">
            <svg class="rail-icon" viewBox="0 0 24 24" aria-hidden="true">
              <path d="M5 12h.01M12 12h.01M19 12h.01" />
            </svg>
            <span class="rail-label">更多</span>
          </button>
        </nav>

        <div class="rail-foot">
          <div class="rail-progress">
            <div class="rail-progress-top">
              <span>累计完成率</span>
              <b>{{ railProgress.rate }}%</b>
            </div>
            <div class="rail-progress-bar"><i :style="{ width: railProgress.rate + '%' }"></i></div>
            <p>{{ railProgress.text }}</p>
            <button type="button" class="rail-progress-btn" @click="switchTab('performance')">
              查看协同考核
            </button>
          </div>

          <el-dropdown trigger="click" class="rail-user" @command="handleUserCommand">
            <button type="button" class="rail-user-btn">
              <span class="rail-avatar">{{ (user?.realName || '社').slice(0, 1) }}</span>
              <span class="rail-user-meta">
                <b>{{ user?.realName || '社区账号' }}</b>
                <em>{{ user?.roleLabel || '网格员' }}</em>
              </span>
              <svg class="rail-caret" viewBox="0 0 24 24"><path d="m6 9 6 6 6-6" /></svg>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="password">修改密码</el-dropdown-item>
                <el-dropdown-item v-if="isAdmin" command="team">团队管理</el-dropdown-item>
                <el-dropdown-item command="family">前往家属端</el-dropdown-item>
                <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </aside>

      <div v-if="mobileMore" class="mobile-sheet-mask" @click.self="mobileMore = false">
        <section class="mobile-sheet" role="dialog" aria-label="全部功能">
          <header class="mobile-sheet-head">
            <b>全部功能</b>
            <button type="button" @click="mobileMore = false">关闭</button>
          </header>
          <div v-for="group in navGroups" :key="group.title" class="mobile-sheet-group">
            <div class="mobile-sheet-title">{{ group.title }}</div>
            <div class="mobile-sheet-grid">
              <button
                v-for="item in group.items"
                :key="item.name"
                type="button"
                class="mobile-sheet-item"
                :class="{ active: activeTab === item.name }"
                @click="switchTab(item.name); mobileMore = false"
              >
                <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="item.icon" /></svg>
                <span>{{ item.label }}</span>
                <em v-if="item.badge">{{ item.badge > 99 ? '99+' : item.badge }}</em>
              </button>
            </div>
          </div>
        </section>
      </div>

      <main class="content">
        <header class="page-head">
          <div class="greet">
            <div class="greet-sub">{{ communityGreeting }}，{{ user?.realName || '网格员' }}</div>
            <h1 class="greet-title">欢迎回来</h1>
            <div class="greet-meta">
              <span>{{ weekdayText }}</span>
              <span class="dot">·</span>
              <span>{{ user?.community || '朝阳社区' }}</span>
              <span class="dot">·</span>
              <span>{{ user?.roleLabel || '网格员' }}</span>
              <span class="live-state" :class="{ on: sseConnected }">
                <i></i>{{ sseConnected ? '实时同步中' : '同步重连中' }}
              </span>
            </div>
          </div>
          <div class="head-tools">
            <el-input
              v-model="quickKeyword"
              class="quick-search"
              placeholder="搜索工单 / 老人"
              clearable
              @keyup.enter="searchAll"
              @clear="quickKeyword = ''"
            >
              <template #prefix>
                <svg class="search-icon" viewBox="0 0 24 24">
                  <circle cx="11" cy="11" r="7" />
                  <path d="m20 20-3.2-3.2" />
                </svg>
              </template>
            </el-input>
            <button type="button" class="icon-btn" aria-label="打开消息中心" @click="openNotifications">
              <svg viewBox="0 0 24 24">
                <path d="M18 8a6 6 0 1 0-12 0c0 7-3 7-3 7h18s-3 0-3-7" />
                <path d="M13.7 21a2 2 0 0 1-3.4 0" />
              </svg>
              <i v-if="unreadCount" class="icon-badge">{{ unreadCount > 99 ? '99+' : unreadCount }}</i>
            </button>
            <el-button class="head-create" @click="openCreate">＋ 手工建单</el-button>
          </div>
        </header>

        <el-tabs v-model="activeTab" class="main-tabs">
        <el-tab-pane name="today" label="今日工作台">
          <section class="today-board">
            <div v-if="!dashboardLoaded || !todayLoaded" class="stat-grid" aria-hidden="true">
              <div v-for="n in 4" :key="n" class="stat-card stat-skeleton">
                <span class="skeleton-block skeleton-icon"></span>
                <span class="skeleton-block skeleton-label"></span>
                <span class="skeleton-block skeleton-value"></span>
                <span class="skeleton-block skeleton-foot"></span>
              </div>
            </div>
            <div v-else class="stat-grid">
              <button
                v-for="stat in overviewStats"
                :key="stat.key"
                type="button"
                class="stat-card"
                :class="['tone-' + stat.tone, { 'is-zero': stat.zero }]"
                @click="stat.action"
              >
                <div class="stat-top">
                  <span class="stat-icon">
                    <svg viewBox="0 0 24 24" aria-hidden="true">
                      <path :d="stat.iconPath" />
                    </svg>
                  </span>
                  <span class="stat-chip">{{ stat.chip }}</span>
                </div>
                <div class="stat-label">{{ stat.label }}</div>
                <div class="stat-value">{{ stat.value }}<span>{{ stat.unit }}</span></div>
                <div class="stat-foot">{{ stat.foot }}</div>
              </button>
            </div>

            <div class="dash-main">
              <section class="panel chart-panel">
                <div class="panel-head">
                  <div>
                    <div class="panel-title">本周工单趋势</div>
                    <div class="panel-sub">近 7 天新建与完成，数据来自社区工单库</div>
                  </div>
                  <span class="panel-chip">近 7 天</span>
                </div>
                <div class="chart-wrap" :class="{ 'is-empty': !dashboardLoaded || !trendHasData }">
                  <div ref="trendRef" class="trend-chart dash-chart"></div>
                  <div v-if="!dashboardLoaded" class="chart-empty">正在加载趋势…</div>
                  <div v-else-if="!trendHasData" class="chart-empty">近 7 天暂无工单数据</div>
                </div>
              </section>

              <section class="panel feed-panel" v-loading="todayLoading">
                <div class="panel-head">
                  <div>
                    <div class="panel-title">实时通知</div>
                    <div class="panel-sub">SOS、设备异常与临期工单</div>
                  </div>
                  <span v-if="liveFeedAll.length" class="feed-unread">{{ liveFeedAll.length }} 条待关注</span>
                </div>
                <div v-if="liveFeed.length" class="feed-list">
                  <button
                    v-for="item in liveFeed"
                    :key="item.key"
                    type="button"
                    class="feed-item"
                    :class="['tone-' + item.tone, { hot: item.tone === 'coral' }]"
                    @click="openFeedItem(item)"
                  >
                    <span class="feed-avatar" :class="'tone-' + item.tone">{{ (item.name || '社').slice(0, 1) }}</span>
                    <span class="feed-main">
                      <span class="feed-title">{{ item.title }}</span>
                      <span class="feed-desc">{{ item.desc }}</span>
                    </span>
                    <span class="feed-tag" :class="'tone-' + item.tone">{{ item.tag }}</span>
                  </button>
                </div>
                <div v-else class="feed-empty">当前没有新的异常提醒</div>
                <div v-if="liveFeedOverflow" class="feed-overflow">
                  还有 {{ liveFeedOverflow }} 条未展示，请到工单处理中查看
                </div>
                <button type="button" class="feed-more" @click="openNotifications">查看全部活动</button>
              </section>
            </div>

            <div class="today-columns">
              <div class="panel today-panel">
                <div class="panel-head">
                  <div>
                    <div class="panel-title">优先跟进 · 待接单</div>
                    <div class="panel-sub">共 {{ todayLoaded ? (today.summary?.waitAccept ?? 0) : '—' }} 单 · 按风险等级与剩余时间排序，此处显示前 8 条</div>
                  </div>
                  <el-button link type="primary" @click="jumpToOrders(0)">查看全部</el-button>
                </div>
                <div v-if="today.waitAccept?.length" class="today-list">
                  <div v-for="row in today.waitAccept" :key="row.id" class="today-list-row">
                    <span class="today-risk-dot" :class="'risk-' + row.riskLevel"></span>
                    <div class="today-list-main">
                      <div class="today-list-title">{{ row.title }}</div>
                      <div class="today-list-meta">{{ row.elderName }} · {{ row.sourceLabel }} · {{ row.slaText || (row.slaMinutes + ' 分钟') }}</div>
                    </div>
                    <el-button size="small" type="primary" plain @click="quickAccept(row)">接单</el-button>
                  </div>
                </div>
                <div v-else class="today-empty">{{ todayLoaded ? '暂无待接单工单' : '正在加载…' }}</div>
              </div>

              <div class="panel today-panel">
                <div class="panel-head">
                  <div>
                    <div class="panel-title">重点关怀对象</div>
                    <div class="panel-sub">按 AI 风险分排序，可一键建关怀单</div>
                  </div>
                  <el-button link type="primary" @click="switchTab('care')">查看名单</el-button>
                </div>
                <div v-if="today.focusElders?.length" class="today-list">
                  <div v-for="row in today.focusElders" :key="row.elderId" class="today-list-row">
                    <span class="today-score" :class="'score-' + row.level">{{ row.score }}</span>
                    <div class="today-list-main">
                      <div class="today-list-title">{{ row.elderName }} <span class="muted">· {{ row.age }} 岁</span></div>
                      <div class="today-list-meta">
                        依从率 {{ row.adherence == null ? '待确认' : row.adherence + '%' }}
                        · 漏服 {{ row.missed ?? 0 }} 次
                      </div>
                    </div>
                    <el-button size="small" @click="openProfile(row.elderId)">360°档案</el-button>
                  </div>
                </div>
                <div v-else class="today-empty">{{ todayLoaded ? '本社区暂无可评估的关怀对象' : '正在加载…' }}</div>
              </div>
            </div>

          </section>
        </el-tab-pane>

        <el-tab-pane name="orders">
          <template #label>
            工单处理
            <el-badge v-if="dashboard.pending" :value="dashboard.pending" class="tab-badge" />
          </template>
          <section class="panel-row orders-row">
            <div class="panel orders-panel" v-loading="loading">
              <div class="panel-head">
                <div>
                  <div class="panel-title">社区工单</div>
                  <div class="panel-sub">SOS、心率异常自动生成工单；漏服关怀可手工建单</div>
                </div>
                <div class="filters">
                  <el-checkbox v-model="onlyMine" label="只看我的" border size="small" @change="reloadOrders()" />
                </div>
              </div>

              <el-radio-group v-model="activeStatus" size="small" class="status-tabs" @change="reloadOrders()">
                <el-radio-button v-for="tab in statusTabs" :key="String(tab.value)" :value="tab.value">
                  {{ tab.label }}
                </el-radio-button>
              </el-radio-group>

              <div class="order-toolbar">
                <el-input
                  v-model="keyword"
                  size="small"
                  clearable
                  placeholder="搜索工单号 / 老人 / 标题"
                  class="search-input"
                  @keyup.enter="reloadOrders()"
                  @clear="reloadOrders()"
                />
                <el-select v-model="sourceFilter" size="small" class="source-select" @change="reloadOrders()">
                  <el-option v-for="opt in sourceOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
                </el-select>
                <el-date-picker
                  v-model="dateFrom"
                  size="small"
                  type="date"
                  value-format="YYYY-MM-DD"
                  placeholder="开始日期"
                  class="date-picker"
                  @change="reloadOrders()"
                />
                <el-date-picker
                  v-model="dateTo"
                  size="small"
                  type="date"
                  value-format="YYYY-MM-DD"
                  placeholder="结束日期"
                  class="date-picker"
                  @change="reloadOrders()"
                />
                <el-button size="small" plain @click="reloadOrders">查询</el-button>
                <el-button size="small" plain @click="exportCsv">导出日报</el-button>
              </div>

              <el-table :data="filteredOrders" size="small" class="order-table" empty-text="暂无工单，演示可先在「设备模拟器」触发异常">
                <el-table-column label="工单 / 老人" min-width="140">
                  <template #default="{ row }">
                    <div class="order-no">{{ row.orderNo }}</div>
                    <div class="order-elder">{{ row.elderName }}<span v-if="row.elderPhone"> · {{ row.elderPhone }}</span></div>
                  </template>
                </el-table-column>
                <el-table-column label="来源 / 等级" width="110">
                  <template #default="{ row }">
                    <div>{{ row.sourceLabel }}</div>
                    <el-tag :type="riskType(row.riskLevel)" size="small" effect="plain">{{ row.riskLabel }}</el-tag>
                  </template>
                </el-table-column>
                <el-table-column prop="title" label="工单标题" min-width="130" show-overflow-tooltip />
                <el-table-column label="处理人" width="90">
                  <template #default="{ row }">
                    <div>{{ row.assigneeName || '待抢单' }}</div>
                    <div class="muted">{{ row.assigneeRole === 'doctor' ? '社区医生' : row.assigneeRole === 'grid' ? '网格员' : '' }}</div>
                  </template>
                </el-table-column>
                <el-table-column
                  label="最近进展"
                  min-width="150"
                  class-name="col-progress"
                  label-class-name="col-progress"
                >
                  <template #default="{ row }">
                    <div>{{ row.latestAction || '工单创建' }}</div>
                    <div class="muted">{{ String(row.latestTime || row.createTime || '').slice(5, 16) }}</div>
                  </template>
                </el-table-column>
                <el-table-column label="SLA 剩余" width="120">
                  <template #default="{ row }">
                    <span class="sla" :class="slaClass(row)">{{ slaText(row) }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="状态" width="118">
                  <template #default="{ row }">
                    <div class="status-cell">
                      <el-tag :type="statusType(row)" size="small">{{ row.statusLabel }}</el-tag>
                      <el-tag v-if="row.visitRequired" type="danger" size="small" effect="plain" class="mini-tag">需上门</el-tag>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column label="操作" width="292">
                  <template #default="{ row }">
                    <div class="row-actions">
                    <el-button v-if="row.canAccept" link type="primary" size="small" @click="accept(row)">
                      接单
                    </el-button>
                    <el-button
                      v-if="row.canFinish"
                      link
                      type="success"
                      size="small"
                      @click="openFinish(row)"
                    >
                      完成
                    </el-button>
                    <el-button
                      v-if="row.canConfirm"
                      link
                      type="primary"
                      size="small"
                      @click="openConfirm(row)"
                    >
                      回访登记
                    </el-button>
                    <el-button
                      v-if="row.canTransfer"
                      link
                      type="warning"
                      size="small"
                      @click="openTransfer(row)"
                    >
                      转派
                    </el-button>
                    <el-button
                      v-if="row.canEscalate"
                      link
                      type="danger"
                      size="small"
                      @click="openEscalate(row)"
                    >
                      升级
                    </el-button>
                    <el-button link type="primary" size="small" @click="openCare(row)">跟进</el-button>
                    <el-button link size="small" @click="openDetail(row)">详情</el-button>
                    </div>
                  </template>
                </el-table-column>
              </el-table>

              <!-- 网格员现场多用手机，窄屏改用卡片列表，避免宽表格横向拖拽 -->
              <div class="mobile-orders">
                <article v-for="row in filteredOrders" :key="row.id" class="mobile-order">
                  <div class="mobile-order-head">
                    <div>
                      <div class="order-no">{{ row.orderNo }}</div>
                      <div class="order-elder">{{ row.elderName }} · {{ row.sourceLabel }}</div>
                    </div>
                    <el-tag :type="statusType(row)" size="small">{{ row.statusLabel }}</el-tag>
                  </div>
                  <div class="mobile-order-title">{{ row.title }}</div>
                  <div class="mobile-order-meta">
                    <span class="sla" :class="slaClass(row)">{{ slaText(row) }}</span>
                    <span>{{ row.assigneeName || '待抢单' }}</span>
                    <span v-if="row.visitRequired" class="danger-text">需上门</span>
                  </div>
                  <div class="mobile-order-actions">
                    <el-button v-if="row.canAccept" size="small" type="primary" plain @click="accept(row)">接单</el-button>
                    <el-button
                      v-if="row.canFinish"
                      size="small"
                      type="success"
                      plain
                      @click="openFinish(row)"
                    >
                      完成
                    </el-button>
                    <el-button v-if="row.canEscalate" size="small" type="danger" plain @click="openEscalate(row)">升级</el-button>
                    <el-button size="small" type="primary" plain @click="openCare(row)">跟进</el-button>
                    <el-button size="small" plain @click="openDetail(row)">详情</el-button>
                  </div>
                </article>
                <div v-if="!filteredOrders.length" class="muted mobile-empty">暂无工单</div>
              </div>

              <div class="pager">
                <el-pagination
                  v-model:current-page="orderPageNo"
                  v-model:page-size="orderPageSize"
                  :total="orderPage.total || 0"
                  :page-sizes="[10, 20, 50]"
                  layout="total, sizes, prev, pager, next"
                  small
                  background
                  @current-change="loadOrders()"
                  @size-change="reloadOrders()"
                />
              </div>
            </div>

            <div class="side">
              <div class="panel">
                <div class="panel-head">
                  <div class="panel-title">老人实时位置</div>
                  <el-tag :type="outsideCount ? 'danger' : 'success'" size="small" effect="plain">
                    {{ outsideCount ? `${outsideCount} 人走出围栏` : '全部在围栏内' }}
                  </el-tag>
                </div>
                <div class="loc-map">
                  <TrajectoryMap :markers="locationMarkers" mode="overview" />
                </div>
                <div class="loc-list">
                  <div v-for="item in locations" :key="item.elderId" class="loc-item">
                    <span class="loc-name">{{ item.elderName }}</span>
                    <span class="loc-meta">
                      {{ item.hasLocation ? `${item.distanceFromHome} 米 · ${item.lastReportTime}` : '暂无定位' }}
                    </span>
                    <el-tag v-if="item.outsideFence" type="danger" size="small" effect="plain">围栏外</el-tag>
                    <el-tag v-else-if="item.hasLocation" :type="item.online ? 'success' : 'info'" size="small" effect="plain">
                      {{ item.online ? '在线' : '离线' }}
                    </el-tag>
                  </div>
                  <div v-if="!locations.length" class="loc-empty">暂无老人定位数据</div>
                </div>
              </div>

              <div class="panel">
                <div class="panel-head">
                  <div class="panel-title">IoT 设备</div>
                  <span class="panel-sub">在线 {{ dashboard.onlineDevices ?? 0 }}/{{ dashboard.devices ?? 0 }}</span>
                </div>
                <div class="device-list">
                  <div v-for="device in devices" :key="device.deviceSn" class="device-item">
                    <span class="dot" :class="{ online: device.status === 1 }"></span>
                    <div class="device-main">
                      <div class="device-name">{{ device.deviceName }}</div>
                      <div class="device-meta">
                        {{ device.deviceSn }} · 电量 {{ device.battery }}%
                        <template v-if="device.lastEvent"> · {{ device.lastEvent.valueText }}</template>
                      </div>
                    </div>
                  </div>
                  <div v-if="!devices.length" class="muted">暂无设备</div>
                </div>
              </div>

              <div class="panel" v-loading="deviceAlertLoading">
                <div class="panel-head">
                  <div class="panel-title">设备异常巡检</div>
                  <el-tag :type="deviceAlerts.length ? 'danger' : 'success'" size="small" effect="plain">
                    {{ deviceAlerts.length ? `${deviceAlerts.length} 台需关注` : '全部正常' }}
                  </el-tag>
                </div>
                <div class="alert-list">
                  <div v-for="item in deviceAlerts" :key="item.deviceSn" class="alert-item" :class="{ danger: item.level === 'danger' }">
                    <div class="alert-main">
                      <div class="device-name">{{ item.elderName || '未知老人' }} · {{ item.deviceName }}</div>
                      <div class="device-meta">{{ item.issues.join('｜') }}</div>
                      <div class="device-meta">{{ item.suggestion }}</div>
                    </div>
                    <el-button link type="primary" size="small" @click="remindDevice(item)">提醒家属</el-button>
                  </div>
                  <div v-if="!deviceAlerts.length" class="muted">暂无设备异常，设备状态良好</div>
                </div>
              </div>
            </div>
          </section>
        </el-tab-pane>

        <el-tab-pane name="care">
          <template #label>
            重点关怀
            <el-tag v-if="focusCount" type="danger" size="small" effect="plain" class="tab-badge">{{ focusCount }}</el-tag>
          </template>
          <section class="panel-row care-row">
            <div class="panel care-panel" v-loading="riskLoading">
              <div class="panel-head">
                <div>
                  <div class="panel-title">重点关怀名单</div>
                  <div class="panel-sub">基于近 14 天真实行为记录生成 AI 风险分，点击查看可解释健康档案</div>
                </div>
                <el-button size="small" plain :loading="riskLoading" @click="loadRisk()">刷新评分</el-button>
              </div>

              <el-table :data="riskElders" size="small" class="order-table" empty-text="本社区暂无老人档案">
                <el-table-column label="老人" min-width="140">
                  <template #default="{ row }">
                    <div class="elder-name">{{ row.elderName }}</div>
                    <div class="muted">
                      {{ row.age ? `${row.age} 岁` : '—' }}<span v-if="row.phone"> · {{ row.phone }}</span>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column label="风险分" width="150">
                  <template #default="{ row }">
                    <div class="risk-cell">
                      <span class="risk-score" :style="{ color: row.levelColor }">{{ row.score }}</span>
                      <el-progress
                        :percentage="row.score"
                        :stroke-width="6"
                        :show-text="false"
                        :color="row.levelColor"
                        class="risk-bar"
                      />
                    </div>
                  </template>
                </el-table-column>
                <el-table-column label="等级" width="100">
                  <template #default="{ row }">
                    <el-tag
                      size="small"
                      effect="plain"
                      :style="{ color: row.levelColor, borderColor: `${row.levelColor}66` }"
                    >
                      {{ row.level }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="依从率" width="90">
                  <template #default="{ row }">{{ row.adherence == null ? '—' : row.adherence + '%' }}</template>
                </el-table-column>
                <el-table-column label="漏服" width="80">
                  <template #default="{ row }">
                    <span :class="{ 'text-danger': row.missed > 0 }">{{ row.missed }} 次</span>
                  </template>
                </el-table-column>
                <el-table-column label="主要因素" min-width="180">
                  <template #default="{ row }">
                    <div class="factor-tags">
                      <el-tag
                        v-for="factor in (row.factors || []).slice(0, 2)"
                        :key="factor"
                        size="small"
                        type="info"
                        effect="plain"
                      >
                        {{ factor }}
                      </el-tag>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column label="操作" width="130" fixed="right">
                  <template #default="{ row }">
                    <el-button link type="primary" size="small" @click="openProfile(row.elderId)">档案</el-button>
                    <el-button link type="warning" size="small" @click="createFromRisk(row)">建单</el-button>
                  </template>
                </el-table-column>
              </el-table>
            </div>

            <div class="side">
              <div class="panel">
                <div class="panel-title">社区风险概览</div>
                <div class="risk-overview">
                  <div class="risk-stat">
                    <span class="risk-num" style="color: #dc2626">{{ criticalCount }}</span>
                    <span class="muted">极高风险</span>
                  </div>
                  <div class="risk-stat">
                    <span class="risk-num" style="color: #ea580c">{{ focusCount }}</span>
                    <span class="muted">重点关怀</span>
                  </div>
                  <div class="risk-stat">
                    <span class="risk-num" style="color: #0d9488">{{ stableCount }}</span>
                    <span class="muted">状态稳定</span>
                  </div>
                </div>
              </div>

              <div class="panel">
                <div class="panel-head">
                  <div class="panel-title">今日风险事件</div>
                  <el-button link size="small" :loading="eventsLoading" @click="loadEvents()">刷新</el-button>
                </div>
                <div class="risk-line">
                  <span class="muted">危险级 IoT 事件</span>
                  <b>{{ dashboard.dangerToday ?? 0 }}</b>
                </div>
                <div class="risk-line">
                  <span class="muted">围栏外老人</span>
                  <b>{{ outsideCount }}</b>
                </div>
                <div class="risk-line">
                  <span class="muted">SLA 超时工单</span>
                  <b>{{ dashboard.overdue ?? 0 }}</b>
                </div>
                <div class="event-list">
                  <div
                    v-for="event in recentEvents"
                    :key="event.id"
                    class="event-item"
                    :class="{ danger: event.level === 'danger' }"
                    @click="openProfile(event.elderId)"
                  >
                    <div class="event-main">
                      <span class="event-name">{{ event.elderName || '未知老人' }}</span>
                      <span class="event-text">{{ event.deviceName }} · {{ event.valueText || event.eventType }}</span>
                    </div>
                    <span class="event-time">{{ String(event.createTime || '').slice(11, 16) }}</span>
                  </div>
                  <div v-if="!recentEvents.length" class="muted event-empty">近 24 小时无预警事件</div>
                </div>
              </div>

              <div class="panel">
                <div class="panel-title">关怀建议</div>
                <ul class="tips">
                  <li>风险分 ≥ 40 建议 24 小时内电话或上门核实。</li>
                  <li>出现严重漏服时先检查药盒与分装情况。</li>
                  <li>语音命中不适表达，建议协助预约复诊。</li>
                </ul>
              </div>
            </div>
          </section>
        </el-tab-pane>

        <el-tab-pane name="performance">
          <template #label>协同考核</template>
          <section class="panel perf-panel" v-loading="perfLoading">
            <div class="panel-head">
              <div>
                <div class="panel-title">社区协同考核</div>
                <div class="panel-sub">完成率 70% + 准时率 30%，统计区间 {{ performance.start || '—' }} 起</div>
              </div>
              <el-radio-group :model-value="perfDays" size="small" @change="changePerfDays">
                <el-radio-button :value="7">近 7 天</el-radio-button>
                <el-radio-button :value="30">近 30 天</el-radio-button>
              </el-radio-group>
            </div>

            <div class="perf-team">
              <div class="perf-stat">
                <span class="perf-label">团队接单</span>
                <span class="perf-value">{{ performance.team?.assigned ?? 0 }}</span>
              </div>
              <div class="perf-stat">
                <span class="perf-label">已完成</span>
                <span class="perf-value" style="color: #0d9488">{{ performance.team?.done ?? 0 }}</span>
              </div>
              <div class="perf-stat">
                <span class="perf-label">未完成</span>
                <span class="perf-value">{{ performance.team?.open ?? 0 }}</span>
              </div>
              <div class="perf-stat">
                <span class="perf-label">超时</span>
                <span class="perf-value" style="color: #dc2626">{{ performance.team?.overdue ?? 0 }}</span>
              </div>
              <div class="perf-stat">
                <span class="perf-label">完成率</span>
                <span class="perf-value">
                  {{ performance.team?.completionRate == null ? '—' : performance.team.completionRate + '%' }}
                </span>
              </div>
              <div class="perf-stat">
                <span class="perf-label">平均响应</span>
                <span class="perf-value">
                  {{ performance.team?.avgAcceptMinutes == null ? '—' : performance.team.avgAcceptMinutes }}
                  <small v-if="performance.team?.avgAcceptMinutes != null">分</small>
                </span>
              </div>
              <div class="perf-stat">
                <span class="perf-label">平均完成</span>
                <span class="perf-value">
                  {{ performance.team?.avgFinishMinutes == null ? '—' : performance.team.avgFinishMinutes }}
                  <small v-if="performance.team?.avgFinishMinutes != null">分</small>
                </span>
              </div>
            </div>

            <el-table :data="performance.members || []" size="small" class="order-table" empty-text="暂无考核数据">
              <el-table-column label="工作人员" min-width="130">
                <template #default="{ row }">
                  <div class="elder-name">{{ row.realName }}</div>
                  <div class="muted">{{ row.roleLabel }}</div>
                </template>
              </el-table-column>
              <el-table-column label="综合得分" width="110">
                <template #default="{ row }">
                  <span class="perf-score">{{ row.score == null ? '—' : row.score }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="assigned" label="接单" width="80" />
              <el-table-column prop="done" label="完成" width="80" />
              <el-table-column prop="open" label="未完成" width="90" />
              <el-table-column label="超时" width="80">
                <template #default="{ row }">
                  <span :class="{ 'text-danger': row.overdue > 0 }">{{ row.overdue }}</span>
                </template>
              </el-table-column>
              <el-table-column label="完成率" width="90">
                <template #default="{ row }">
                  {{ row.completionRate == null ? '—' : row.completionRate + '%' }}
                </template>
              </el-table-column>
              <el-table-column label="准时率" width="90">
                <template #default="{ row }">{{ row.punctuality == null ? '—' : row.punctuality + '%' }}</template>
              </el-table-column>
              <el-table-column label="平均响应" width="100">
                <template #default="{ row }">
                  {{ row.avgAcceptMinutes == null ? '—' : row.avgAcceptMinutes + ' 分' }}
                </template>
              </el-table-column>
              <el-table-column label="平均完成" width="100">
                <template #default="{ row }">
                  {{ row.avgFinishMinutes == null ? '—' : row.avgFinishMinutes + ' 分' }}
                </template>
              </el-table-column>
            </el-table>
          </section>
        </el-tab-pane>

        <!-- 家属上传的病例原件：网格员看清单，社区医生看原件与识别全文 -->
        <el-tab-pane name="cases" lazy>
          <template #label>病例档案</template>
          <section class="panel case-panel">
            <div class="panel-head">
              <div>
                <div class="panel-title">老人病例档案</div>
                <div class="panel-sub">
                  家属上传的门诊病历、出院小结与检查报告。核验后可作随访与护理建议的依据，原件与识别全文仅社区医生可见。
                </div>
              </div>
            </div>
            <CaseArchivePanel ref="casePanelRef" mode="community" />
          </section>
        </el-tab-pane>

        <el-tab-pane v-if="isAdmin" name="team">
          <template #label>团队管理</template>
          <section class="panel">
            <div class="panel-head">
              <div>
                <div class="panel-title">社区账号管理</div>
                <div class="panel-sub">仅社区管理员可新增人员、启停账号与重置密码（初始密码 123456）</div>
              </div>
              <el-button size="small" plain :loading="teamLoading" @click="loadTeam">刷新</el-button>
            </div>

            <div class="team-create">
              <el-input v-model="teamForm.username" size="small" placeholder="登录账号" class="team-input" />
              <el-input v-model="teamForm.realName" size="small" placeholder="姓名" class="team-input" />
              <el-select v-model="teamForm.role" size="small" class="team-role">
                <el-option label="网格员" value="grid" />
                <el-option label="社区医生" value="doctor" />
                <el-option label="社区管理员" value="admin" />
              </el-select>
              <el-input v-model="teamForm.phone" size="small" placeholder="手机号（选填）" class="team-input" />
              <el-button size="small" type="primary" :loading="teamCreating" @click="submitTeamUser">新增账号</el-button>
            </div>

            <el-table :data="teamUsers" size="small" class="order-table" v-loading="teamLoading" empty-text="暂无团队成员">
              <el-table-column prop="username" label="账号" width="130" />
              <el-table-column prop="realName" label="姓名" width="120" />
              <el-table-column prop="roleLabel" label="角色" width="120" />
              <el-table-column prop="phone" label="手机号" min-width="130" />
              <el-table-column label="状态" width="90">
                <template #default="{ row }">
                  <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small">
                    {{ row.status === 1 ? '启用' : '停用' }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="160" fixed="right">
                <template #default="{ row }">
                  <el-button link type="primary" size="small" @click="toggleTeamUser(row)">
                    {{ row.status === 1 ? '停用' : '启用' }}
                  </el-button>
                  <el-button link type="warning" size="small" @click="resetTeamPassword(row)">重置密码</el-button>
                </template>
              </el-table-column>
            </el-table>
          </section>
        </el-tab-pane>

        <el-tab-pane name="visits" label="上门服务" lazy>
          <section class="panel ext-panel">
            <div class="panel-head">
              <div>
                <div class="panel-title">上门走访任务</div>
                <div class="panel-sub">慢病随访与工单转上门：到场签到、服务留痕、家属确认形成闭环</div>
              </div>
              <div class="panel-actions">
                <el-button size="small" @click="generateFollowupVisits">按风险生成随访</el-button>
                <el-button size="small" type="primary" @click="openVisitDialog">新增走访</el-button>
              </div>
            </div>

            <div class="ext-stats">
              <div class="ext-stat"><span>待上门</span><b>{{ visitStats.pending }}</b></div>
              <div class="ext-stat"><span>已签到</span><b>{{ visitStats.checkedIn }}</b></div>
              <div class="ext-stat"><span>今日计划</span><b>{{ visitStats.today }}</b></div>
              <div class="ext-stat"><span>已完成</span><b>{{ visitStats.done }}</b></div>
              <div class="ext-stat warn"><span>待家属确认</span><b>{{ visitStats.confirmPending }}</b></div>
            </div>

            <div class="ext-filter">
              <el-select v-model="visitStatus" size="small" placeholder="全部状态" clearable style="width: 130px" @change="loadVisits">
                <el-option label="待上门" :value="0" />
                <el-option label="已签到" :value="1" />
                <el-option label="已完成" :value="2" />
                <el-option label="已取消" :value="3" />
              </el-select>
              <el-date-picker v-model="visitDate" size="small" type="date" value-format="YYYY-MM-DD"
                placeholder="计划日期" style="width: 150px" @change="loadVisits" />
            </div>

            <el-table :data="visitTasks" size="small" v-loading="visitLoading" empty-text="暂无走访任务">
              <el-table-column label="老人 / 任务" min-width="180">
                <template #default="{ row }">
                  <div class="cell-main">{{ row.elderName || '—' }}</div>
                  <div class="cell-sub">{{ row.title }}</div>
                </template>
              </el-table-column>
              <el-table-column prop="serviceItems" label="服务项" min-width="170" show-overflow-tooltip />
              <el-table-column label="计划" width="130">
                <template #default="{ row }">{{ dateText(row.scheduledDate) }} {{ row.timeSlot || '' }}</template>
              </el-table-column>
              <el-table-column prop="assigneeName" label="负责人" width="90" />
              <el-table-column label="状态" width="90">
                <template #default="{ row }">
                  <el-tag size="small" :type="visitStatusType(row.status)" effect="plain">{{ visitStatusText(row.status) }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="家属确认" width="118">
                <template #default="{ row }">
                  <el-tag size="small" effect="plain"
                    :type="row.familyConfirm === 1 ? 'success' : row.familyConfirm === 2 ? 'danger' : 'info'">
                    {{ familyConfirmText(row.familyConfirm) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="170" fixed="right">
                <template #default="{ row }">
                  <el-button v-if="row.status === 0" link type="primary" size="small" @click="checkinVisit(row)">签到</el-button>
                  <el-button v-if="row.status === 1" link type="success" size="small" @click="openVisitFinish(row)">完成</el-button>
                  <el-button v-if="row.status === 0 || row.status === 1" link type="warning" size="small" @click="cancelVisit(row)">取消</el-button>
                  <span v-if="row.status === 2" class="cell-sub">{{ dateTimeText(row.finishTime) }}</span>
                </template>
              </el-table-column>
            </el-table>

            <div class="ext-grid-2">
              <div class="panel inner-panel">
                <div class="panel-head compact">
                  <div class="panel-title">处置 SOP 与话术</div>
                  <el-select v-model="sopSource" size="small" style="width: 120px" @change="changeSopSource">
                    <el-option label="全部" value="all" />
                    <el-option label="紧急呼救" value="sos" />
                    <el-option label="严重漏服" value="missed" />
                    <el-option label="心率异常" value="heart" />
                    <el-option label="设备离线" value="device" />
                    <el-option label="走失预警" value="location" />
                  </el-select>
                </div>
                <div v-loading="sopLoading" class="sop-list">
                  <div v-for="sop in sopList" :key="sop.id" class="sop-item">
                    <div class="sop-title">{{ sop.title }}</div>
                    <ul class="sop-steps">
                      <li v-for="(line, index) in String(sop.steps || '').split('\n')" :key="index">{{ line }}</li>
                    </ul>
                    <div class="sop-scripts">
                      <span>话术</span>
                      <p v-for="(line, index) in String(sop.scripts || '').split('\n')" :key="index">{{ line }}</p>
                    </div>
                  </div>
                  <el-empty v-if="!sopList.length" description="暂无 SOP" :image-size="60" />
                </div>
              </div>

              <div class="panel inner-panel">
                <div class="panel-head compact">
                  <div class="panel-title">交接班</div>
                  <el-button size="small" type="primary" plain @click="handoverDialog = true">交班</el-button>
                </div>
                <div v-loading="handoverLoading" class="handover-list">
                  <div v-for="item in handoverList" :key="item.id" class="handover-item">
                    <div class="handover-head">
                      <span>{{ dateText(item.shiftDate) }} · {{ item.shiftType === 'night' ? '夜班' : '白班' }}</span>
                      <el-tag size="small" :type="item.status === 1 ? 'success' : 'warning'" effect="plain">
                        {{ item.status === 1 ? '已接班' : '待接班' }}
                      </el-tag>
                    </div>
                    <div class="cell-sub">
                      未结工单 {{ item.openOrderCount }} · 待上门 {{ item.pendingVisitCount }} · 设备异常 {{ item.deviceAlertCount }}
                    </div>
                    <div class="cell-sub">{{ item.fromStaffName || '—' }} → {{ item.toStaffName || '待接班' }}</div>
                    <p v-if="item.summary" class="handover-summary">{{ item.summary }}</p>
                    <el-button v-if="item.status === 0" link type="primary" size="small" @click="acceptHandoverRow(item)">接班</el-button>
                  </div>
                  <el-empty v-if="!handoverList.length" description="暂无交接记录" :image-size="60" />
                </div>
              </div>
            </div>

            <div class="panel inner-panel">
              <div class="panel-head compact">
                <div class="panel-title">邻里志愿者池</div>
                <el-button size="small" type="primary" plain @click="openVolunteerDialog()">新增志愿者</el-button>
              </div>
              <div class="ext-filter">
                <el-select v-model="recommendElderId" size="small" placeholder="选择老人做就近推荐" filterable style="width: 200px">
                  <el-option v-for="elder in elders" :key="elder.id" :label="elder.name" :value="elder.id" />
                </el-select>
                <el-button size="small" :loading="recommendLoading" @click="recommendForElder">就近推荐</el-button>
                <span v-if="recommendList.length" class="muted">
                  最近：{{ recommendList[0].name }}（{{ recommendList[0].distanceKm ?? '—' }} km）
                </span>
              </div>
              <el-table :data="volunteerList" size="small" empty-text="暂无志愿者">
                <el-table-column prop="name" label="姓名" width="90" />
                <el-table-column prop="phone" label="电话" width="130" />
                <el-table-column prop="skill" label="擅长" min-width="150" show-overflow-tooltip />
                <el-table-column prop="address" label="常驻点" min-width="150" show-overflow-tooltip />
                <el-table-column label="状态" width="80">
                  <template #default="{ row }">
                    <el-tag size="small" :type="row.status === 1 ? 'success' : 'info'" effect="plain">
                      {{ row.status === 1 ? '启用' : '停用' }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="操作" width="130">
                  <template #default="{ row }">
                    <el-button link type="primary" size="small" @click="openVolunteerDialog(row)">编辑</el-button>
                    <el-button link size="small" :type="row.status === 1 ? 'warning' : 'success'" @click="toggleVolunteerRow(row)">
                      {{ row.status === 1 ? '停用' : '启用' }}
                    </el-button>
                  </template>
                </el-table-column>
              </el-table>
            </div>
          </section>
        </el-tab-pane>

        <el-tab-pane name="gridmap" label="辖区地图" lazy>
          <section class="panel ext-panel" v-loading="gridLoading">
            <div class="panel-head">
              <div>
                <div class="panel-title">{{ gridData.community || '本社区' }} 网格分布</div>
                <div class="panel-sub">
                  共 {{ gridData.total || 0 }} 位老人，点位按风险分着色，气泡大小代表在办工单
                </div>
              </div>
              <el-button size="small" @click="loadGrid">刷新</el-button>
            </div>

            <div class="grid-chart-wrap">
              <div ref="gridChartRef" class="grid-chart"></div>
              <div v-if="!gridData.markers?.length" class="grid-empty">暂无带定位的老人档案</div>
            </div>

            <div class="building-list">
              <div v-for="building in gridData.buildings || []" :key="building.name"
                class="building-chip" :class="{ danger: building.highRisk > 0 }">
                <span class="building-name">{{ building.name }}</span>
                <span class="building-meta">
                  {{ building.total }} 人 · 高风险 {{ building.highRisk }} · 在办 {{ building.openOrders }}
                </span>
              </div>
            </div>

            <div class="panel-head compact" style="margin-top: 18px">
              <div>
                <div class="panel-title">今日优先名单</div>
                <div class="panel-sub">风险分 + 超时工单 + 设备异常 + 漏服合成排序，回答今天先看谁</div>
              </div>
              <el-button size="small" @click="loadPriority">刷新</el-button>
            </div>
            <el-table :data="priorityList" size="small" v-loading="priorityLoading" empty-text="暂无优先事项">
              <el-table-column prop="name" label="老人" width="100" />
              <el-table-column label="风险" width="120">
                <template #default="{ row }">
                  <el-tag size="small" effect="plain"
                    :type="row.riskScore >= 60 ? 'danger' : row.riskScore >= 40 ? 'warning' : 'success'">
                    {{ row.riskLevel }} {{ row.riskScore }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="优先原因" min-width="220">
                <template #default="{ row }">
                  <span v-for="reason in row.reasons" :key="reason" class="reason-chip">{{ reason }}</span>
                  <span v-if="!row.reasons?.length" class="cell-sub">暂无异常</span>
                </template>
              </el-table-column>
              <el-table-column prop="suggestion" label="建议动作" min-width="220" show-overflow-tooltip />
              <el-table-column label="操作" width="90">
                <template #default="{ row }">
                  <el-button link type="primary" size="small" @click="openPriorityElder(row)">档案</el-button>
                </template>
              </el-table-column>
            </el-table>
          </section>
        </el-tab-pane>

        <el-tab-pane name="publish" label="协同发布" lazy>
          <section class="panel ext-panel">
            <div class="panel-head">
              <div>
                <div class="panel-title">社区公告与健康宣教</div>
                <div class="panel-sub">按社区发布通知或宣教内容，记录触达与已读人数</div>
              </div>
              <el-button size="small" type="primary" @click="openAnnouncementDialog">发布内容</el-button>
            </div>

            <div class="announcement-list">
              <div v-for="item in announcementList" :key="item.id" class="announcement-item">
                <div class="announcement-head">
                  <el-tag size="small" :type="item.category === 'education' ? 'success' : 'primary'" effect="plain">
                    {{ item.category === 'education' ? '健康宣教' : '通知' }}
                  </el-tag>
                  <b>{{ item.title }}</b>
                  <span class="muted">{{ dateTimeText(item.createdAt) }}</span>
                  <el-button link type="danger" size="small" @click="removeAnnouncement(item)">删除</el-button>
                </div>
                <p class="announcement-content">{{ item.content }}</p>
                <div class="cell-sub">
                  发布人 {{ item.senderName || '—' }} · 触达 {{ item.targetCount }} 人 · 已读 {{ item.readCount }} 人
                  <span v-if="item.tags"> · 标签 {{ item.tags }}</span>
                </div>
              </div>
              <el-empty v-if="!announcementList.length" description="暂无公告" :image-size="60" />
            </div>

            <div class="panel-head compact" style="margin-top: 18px">
              <div>
                <div class="panel-title">家属回访评分</div>
                <div class="panel-sub">家属对已完成工单的评价，低分自动进入管理端质量治理</div>
              </div>
              <div class="ext-filter">
                <span class="muted">平均 {{ followupData.avgRating ?? '—' }} 分</span>
                <el-radio-group :model-value="followupDays" size="small" @change="changeFollowupDays">
                  <el-radio-button :value="7">近 7 天</el-radio-button>
                  <el-radio-button :value="30">近 30 天</el-radio-button>
                </el-radio-group>
              </div>
            </div>
            <el-table :data="followupData.items || []" size="small" v-loading="extLoading" empty-text="暂无评分">
              <el-table-column prop="orderNo" label="工单号" width="160" />
              <el-table-column prop="title" label="工单标题" min-width="180" show-overflow-tooltip />
              <el-table-column label="评分" width="130">
                <template #default="{ row }"><el-rate :model-value="row.rating" disabled size="small" /></template>
              </el-table-column>
              <el-table-column prop="comment" label="家属评价" min-width="200" show-overflow-tooltip />
              <el-table-column label="时间" width="150">
                <template #default="{ row }">{{ dateTimeText(row.createdAt) }}</template>
              </el-table-column>
            </el-table>
          </section>
        </el-tab-pane>

        <el-tab-pane v-if="isAdmin" name="model" label="模型管理" lazy>
          <ModelCenter />
        </el-tab-pane>
      </el-tabs>
      </main>
    </div>

    <el-dialog v-model="visitDialog" title="新增走访任务" width="480px">
      <el-form label-width="90px">
        <el-form-item label="老人">
          <el-select v-model="visitForm.elderId" filterable placeholder="选择老人" style="width: 100%">
            <el-option v-for="elder in elders" :key="elder.id"
              :label="`${elder.name}（${elder.community || ''}）`" :value="elder.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="任务标题">
          <el-input v-model="visitForm.title" maxlength="60" placeholder="如 慢病随访" />
        </el-form-item>
        <el-form-item label="服务项">
          <el-input v-model="visitForm.serviceItems" placeholder="逗号分隔，如 用药核对,设备检查" />
        </el-form-item>
        <el-form-item label="计划日期">
          <el-date-picker v-model="visitForm.scheduledDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
        </el-form-item>
        <el-form-item label="时段">
          <el-radio-group v-model="visitForm.timeSlot">
            <el-radio-button value="上午">上午</el-radio-button>
            <el-radio-button value="下午">下午</el-radio-button>
            <el-radio-button value="晚间">晚间</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="负责人">
          <span class="muted">{{ user?.realName || user?.username || '当前登录人' }}</span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="visitDialog = false">取消</el-button>
        <el-button type="primary" :loading="visitSaving" @click="submitVisit">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="visitFinishVisible" title="完成走访" width="440px">
      <el-form label-width="80px">
        <el-form-item label="服务小结">
          <el-input v-model="visitFinishForm.note" type="textarea" :rows="4"
            maxlength="300" show-word-limit placeholder="记录本次上门做了什么、老人状态如何" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="visitFinishVisible = false">取消</el-button>
        <el-button type="primary" :loading="visitSubmitting" @click="submitVisitFinish">提交</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="handoverDialog" title="交班" width="460px">
      <el-form label-width="80px">
        <el-form-item label="班次">
          <el-radio-group v-model="handoverForm.shiftType">
            <el-radio-button value="day">白班</el-radio-button>
            <el-radio-button value="night">夜班</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="交接说明">
          <el-input v-model="handoverForm.summary" type="textarea" :rows="4"
            maxlength="500" show-word-limit placeholder="需要接班人重点关注的事项" />
        </el-form-item>
      </el-form>
      <p class="muted">提交时会自动带上当前未结工单、待上门任务与设备异常数量。</p>
      <template #footer>
        <el-button @click="handoverDialog = false">取消</el-button>
        <el-button type="primary" @click="submitHandover">确认交班</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="volunteerDialog" :title="volunteerForm.id ? '编辑志愿者' : '新增志愿者'" width="460px">
      <el-form label-width="80px">
        <el-form-item label="姓名">
          <el-input v-model="volunteerForm.name" maxlength="30" />
        </el-form-item>
        <el-form-item label="电话">
          <el-input v-model="volunteerForm.phone" maxlength="20" />
        </el-form-item>
        <el-form-item label="擅长">
          <el-input v-model="volunteerForm.skill" maxlength="60" placeholder="如 陪同就医、代买药品" />
        </el-form-item>
        <el-form-item label="常驻点">
          <el-input v-model="volunteerForm.address" maxlength="100" />
        </el-form-item>
        <el-form-item label="纬度">
          <el-input v-model.number="volunteerForm.lat" placeholder="可选，用于就近推荐" />
        </el-form-item>
        <el-form-item label="经度">
          <el-input v-model.number="volunteerForm.lng" placeholder="可选，用于就近推荐" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="volunteerDialog = false">取消</el-button>
        <el-button type="primary" @click="submitVolunteer">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="announcementDialog" title="发布公告 / 宣教" width="500px">
      <el-form label-width="80px">
        <el-form-item label="类型">
          <el-radio-group v-model="announcementForm.category">
            <el-radio-button value="notice">通知</el-radio-button>
            <el-radio-button value="education">健康宣教</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="标题">
          <el-input v-model="announcementForm.title" maxlength="60" />
        </el-form-item>
        <el-form-item label="内容">
          <el-input v-model="announcementForm.content" type="textarea" :rows="5"
            maxlength="1000" show-word-limit />
        </el-form-item>
        <el-form-item label="人群标签">
          <el-input v-model="announcementForm.tags" placeholder="如 高血压,糖尿病（可选）" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="announcementDialog = false">取消</el-button>
        <el-button type="primary" @click="submitAnnouncement">发布</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="detailVisible" title="工单详情" width="520px">
      <template v-if="currentOrder">
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="工单号">{{ currentOrder.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="老人">
            {{ currentOrder.elderName }} {{ currentOrder.elderPhone || '' }}
          </el-descriptions-item>
          <el-descriptions-item label="来源">{{ currentOrder.sourceLabel }}</el-descriptions-item>
          <el-descriptions-item label="风险等级">{{ currentOrder.riskLabel }}</el-descriptions-item>
          <el-descriptions-item label="标题">{{ currentOrder.title }}</el-descriptions-item>
          <el-descriptions-item label="详情">{{ currentOrder.content || '—' }}</el-descriptions-item>
          <el-descriptions-item label="处理人">
            {{ currentOrder.assigneeName || '待抢单' }}
            {{ currentOrder.assigneeRole === 'doctor' ? '（社区医生）' : currentOrder.assigneeRole === 'grid' ? '（网格员）' : '' }}
          </el-descriptions-item>
          <el-descriptions-item label="SLA 截止">{{ currentOrder.deadline }}</el-descriptions-item>
          <el-descriptions-item label="处理结果">{{ currentOrder.finishRemark || '—' }}</el-descriptions-item>
          <el-descriptions-item label="升级状态">
            {{ currentOrder.escalateLevelLabel || '常规处理' }}
            <span v-if="currentOrder.escalateReason"> · {{ currentOrder.escalateReason }}</span>
            <el-tag v-if="currentOrder.visitRequired" type="danger" size="small" effect="plain" class="mini-tag">需上门</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="家属确认">
            {{ currentOrder.confirmStatusLabel || '待家属确认' }}
            <span v-if="currentOrder.confirmRemark"> · {{ currentOrder.confirmRemark }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <div class="timeline-title">处置时间线</div>
        <el-timeline v-loading="timelineLoading" class="order-timeline">
          <el-timeline-item
            v-for="event in timeline"
            :key="event.id"
            :timestamp="event.createdAt"
            :color="event.action === 'escalated' ? '#dc2626' : event.action === 'finished' ? '#16a34a' : '#2563eb'"
          >
            <div class="timeline-action">{{ event.actionLabel || event.action }}</div>
            <div class="muted">
              {{ event.operatorName || '系统' }}
              <span v-if="event.operatorRole === 'family'">（家属）</span>
              <span v-else-if="event.operatorRole === 'doctor'">（社区医生）</span>
              <span v-else-if="event.operatorRole === 'grid'">（网格员）</span>
              <span v-if="event.remark"> · {{ event.remark }}</span>
            </div>
          </el-timeline-item>
          <el-timeline-item v-if="!timeline.length && !timelineLoading" timestamp="">
            暂无流转记录
          </el-timeline-item>
        </el-timeline>
      </template>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
        <el-button
          v-if="currentOrder && currentOrder.elderId"
          plain
          @click="detailVisible = false; openProfile(currentOrder.elderId)"
        >
          查看健康档案
        </el-button>
        <el-button
          v-if="currentOrder && currentOrder.canTransfer"
          type="warning"
          plain
          @click="detailVisible = false; openTransfer(currentOrder)"
        >
          转派他人
        </el-button>
        <el-button
          v-if="currentOrder && currentOrder.canEscalate"
          type="danger"
          plain
          @click="detailVisible = false; openEscalate(currentOrder)"
        >
          升级上报
        </el-button>
        <el-button
          v-if="currentOrder && currentOrder.canFinish"
          type="success"
          @click="detailVisible = false; openFinish(currentOrder)"
        >
          完成处置
        </el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="finishVisible" title="完成工单" width="420px">
      <el-form label-position="top">
        <el-form-item label="处置结果（会写入工单闭环记录）">
          <el-input
            v-model="finishForm.remark"
            type="textarea"
            :rows="3"
            maxlength="200"
            show-word-limit
            placeholder="如：已电话联系老人，确认已补服，家属已知晓"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="finishVisible = false">取消</el-button>
        <el-button type="success" @click="submitFinish">确认完成</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="confirmVisible" title="登记家属回访" width="440px">
      <el-form label-position="top">
        <el-form-item label="家属回访结果">
          <el-radio-group v-model="confirmForm.confirmStatus">
            <el-radio :value="1">家属已确认知晓</el-radio>
            <el-radio :value="2">家属有异议</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="回访说明（谁联系的、什么时候、家属怎么说的）">
          <el-input
            v-model="confirmForm.remark"
            type="textarea"
            :rows="3"
            maxlength="200"
            show-word-limit
            placeholder="如：12:20 电话联系家属李伟，已告知本次漏服处置情况，家属表示知晓"
          />
        </el-form-item>
      </el-form>
      <p class="confirm-tip">
        这里登记的是「社区代家属登记」，事件流会标明来源，不会算作家属自证。
      </p>
      <template #footer>
        <el-button @click="confirmVisible = false">取消</el-button>
        <el-button type="primary" @click="submitConfirm">提交登记</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="transferVisible" title="转派工单" width="420px">
      <el-form label-position="top">
        <el-form-item label="转派给（同社区工作人员）">
          <el-select v-model="transferForm.targetUserId" placeholder="选择转派对象" style="width: 100%">
            <el-option
              v-for="staff in transferTargets"
              :key="staff.id"
              :label="`${staff.realName}（${staff.roleLabel}）`"
              :value="staff.id"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="transferVisible = false">取消</el-button>
        <el-button type="warning" :loading="transferring" @click="submitTransfer">确认转派</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="escalateVisible" title="升级上报" width="440px">
      <el-form label-position="top">
        <el-form-item label="升级去向">
          <el-radio-group v-model="escalateForm.level">
            <el-radio value="street">上报街道</el-radio>
            <el-radio value="emergency">联动急救</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="升级原因">
          <el-input
            v-model="escalateForm.reason"
            type="textarea"
            :rows="3"
            maxlength="200"
            show-word-limit
            placeholder="如：老人电话无人接听，需街道协调上门核实"
          />
        </el-form-item>
        <el-form-item label="处置标记">
          <el-checkbox v-model="escalateForm.visitRequired">需要安排上门</el-checkbox>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="escalateVisible = false">取消</el-button>
        <el-button type="danger" :loading="escalating" @click="submitEscalate">确认升级</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="createVisible" title="手工创建关怀工单" width="480px">
      <el-form label-position="top">
        <el-form-item label="关怀对象">
          <el-select v-model="createForm.elderId" placeholder="选择老人" style="width: 100%">
            <el-option
              v-for="elder in elders"
              :key="elder.id"
              :label="`${elder.name}（${elder.age || '—'}岁）`"
              :value="elder.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="工单标题">
          <el-input v-model="createForm.title" placeholder="如：连续两天漏服，需上门查看" />
        </el-form-item>
        <el-form-item label="风险等级">
          <el-radio-group v-model="createForm.riskLevel">
            <el-radio value="high">高风险（15 分钟）</el-radio>
            <el-radio value="medium">中风险（60 分钟）</el-radio>
            <el-radio value="low">低风险（4 小时）</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="详细说明">
          <el-input v-model="createForm.content" type="textarea" :rows="3" placeholder="记录发现的问题与建议处置方式" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="submitCreate">创建并派单</el-button>
      </template>
    </el-dialog>

    <!-- 现场跟进：先跟家属说清楚，再上门拍照留证。现场多用手机，入口在工单行上。 -->
    <el-drawer
      v-model="careVisible"
      title="现场跟进"
      size="min(480px, 92vw)"
      class="care-drawer"
      @closed="onCareClosed"
    >
      <div v-if="careOrder" class="care-head">
        <div class="care-elder">
          {{ careOrder.elderName }}
          <span class="muted">{{ careOrder.elderPhone }}</span>
        </div>
        <div class="care-sub">{{ careOrder.orderNo }} · {{ careOrder.title }}</div>
      </div>

      <el-tabs v-model="careTab" class="care-tabs">
        <el-tab-pane name="messages">
          <template #label>
            家属沟通
            <el-badge v-if="careUnreadFamily" :value="careUnreadFamily" class="tab-badge" />
          </template>

          <div v-loading="careReading" class="care-thread">
            <div v-if="!careMessages.length" class="muted care-empty">
              还没有沟通记录。把处置结果告诉家属，比让家属自己猜要有效得多。
            </div>
            <div
              v-for="item in careMessages"
              :key="item.id"
              class="care-bubble"
              :class="item.senderRole === 'community' ? 'from-community' : 'from-family'"
            >
              <div class="care-bubble-head">
                <span class="care-sender">{{ item.senderName || (item.senderRole === 'community' ? '社区' : '家属') }}</span>
                <span class="care-time">{{ item.createdAt }}</span>
              </div>
              <div class="care-bubble-body">{{ item.content }}</div>
            </div>
          </div>

          <div class="care-compose">
            <el-input
              v-model="careText"
              type="textarea"
              :rows="2"
              maxlength="1000"
              show-word-limit
              placeholder="例如：上午已上门确认，老人这两天因为头晕漏服，已提醒按时吃药，明天再回访。"
              @keydown.enter.exact.prevent="sendMessage"
            />
            <div class="care-compose-actions">
              <span class="muted">家属会在「社区关怀」里看到并可以直接回复</span>
              <el-button type="primary" size="small" :loading="careSending" @click="sendMessage">
                发送给家属
              </el-button>
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane name="evidence">
          <template #label>
            现场存证
            <span v-if="evidenceList.length" class="care-count">{{ evidenceList.length }}</span>
          </template>

          <div class="evidence-upload">
            <el-input
              v-model="evidenceNote"
              type="textarea"
              :rows="2"
              maxlength="500"
              show-word-limit
              placeholder="处置说明，例如：14:20 上门，老人精神可，药盒内当日中午药未服，已当面提醒并记录。"
            />
            <div class="evidence-actions">
              <el-button
                size="small"
                :loading="evidenceUploading"
                @click="saveEvidenceNote"
              >
                只保存说明
              </el-button>
              <el-button type="primary" size="small" :loading="evidenceUploading" @click="pickEvidencePhoto">
                拍照留证
              </el-button>
              <input
                ref="evidenceInput"
                type="file"
                accept="image/*"
                capture="environment"
                class="hidden-input"
                @change="onEvidencePicked"
              />
            </div>
            <div class="muted evidence-tip">
              照片只存服务器，家属和社区登录后才能查看，不作为「老人是否服药」的判定依据。
            </div>
          </div>

          <div v-loading="evidenceLoading" class="evidence-list">
            <div v-if="!evidenceList.length" class="muted care-empty">还没有上门留痕</div>
            <div v-for="item in evidenceList" :key="item.id" class="evidence-item">
              <el-image
                v-if="item.hasPhoto && evidencePhotoUrls[item.id]"
                :src="evidencePhotoUrls[item.id]"
                :preview-src-list="[evidencePhotoUrls[item.id]]"
                fit="cover"
                class="evidence-photo"
                preview-teleported
              />
              <div v-else class="evidence-note-icon">说明</div>
              <div class="evidence-body">
                <div class="evidence-meta">
                  <span>{{ item.staffName || '社区人员' }}</span>
                  <span class="care-time">{{ item.createdAt }}</span>
                </div>
                <div v-if="item.note" class="evidence-text">{{ item.note }}</div>
                <div v-if="item.address" class="muted evidence-addr">位置：{{ item.address }}</div>
                <div v-else-if="item.latitude" class="muted evidence-addr">
                  位置：{{ item.latitude }}, {{ item.longitude }}
                </div>
              </div>
            </div>
          </div>
        </el-tab-pane>
      </el-tabs>
    </el-drawer>

    <!-- P0-4：固定宽度会在大屏/窄屏下被裁切，改用响应式宽度；P0-3：列表分页加载 -->
    <el-drawer v-model="notifyVisible" title="消息中心" size="min(420px, 92vw)" class="notify-drawer">
      <div class="notify-head">
        <span class="muted">未读 {{ unreadCount }} 条</span>
        <el-button link type="primary" size="small" :disabled="!unreadCount" @click="markAllNotifications">
          全部已读
        </el-button>
      </div>
      <div v-loading="notifyLoading" class="notify-list">
        <div
          v-for="item in notifications"
          :key="item.id"
          class="notify-item"
          :class="{ unread: item.readFlag !== 1 }"
          @click="markNotification(item)"
        >
          <div class="notify-title">{{ item.title }}</div>
          <div class="notify-content">{{ item.content }}</div>
          <div class="notify-time">{{ item.createdAt }}</div>
        </div>
        <div v-if="!notifications.length && !notifyLoading" class="muted notify-empty">暂无消息</div>
        <div v-if="notifications.length >= notifyLimit && notifyLimit < 100" class="notify-more">
          <el-button link type="primary" size="small" @click="loadMoreNotifications">加载更多</el-button>
        </div>
      </div>
    </el-drawer>

    <el-dialog v-model="passwordVisible" title="修改密码" width="420px">
      <el-form label-position="top">
        <el-form-item label="原密码">
          <el-input v-model="passwordForm.oldPassword" type="password" show-password />
        </el-form-item>
        <el-form-item label="新密码（至少 8 位，含字母和数字）">
          <el-input v-model="passwordForm.newPassword" type="password" show-password />
        </el-form-item>
        <el-form-item label="确认新密码">
          <el-input v-model="passwordForm.confirmPassword" type="password" show-password />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="passwordVisible = false">取消</el-button>
        <el-button type="primary" :loading="passwordSaving" @click="submitPassword">确认修改</el-button>
      </template>
    </el-dialog>

    <CommunityElderProfile
      v-model:visible="profileVisible"
      :elder-id="profileElderId"
      @create-order="createFromProfile"
      @create-visit="createVisit"
    />
  </div>
</template>

<style scoped>
.workbench {
  /* 社区端主色：比家属端的青绿略偏森林绿，和「社区/街道」的角色对应 */
  --community: #0f8a6a;
  --community-soft: rgba(15, 138, 106, 0.08);
  --community-border: rgba(15, 138, 106, 0.26);
  /* 冷色玻璃底：正文、描边、卡片底色统一换成冷调白 */
  --app-text: var(--b-text);
  --app-text-sub: var(--b-text-sub);
  --app-text-muted: var(--b-text-muted);
  --app-surface: rgba(255, 255, 255, 0.84);
  --app-surface-2: rgba(255, 255, 255, 0.58);
  --app-border: rgba(30, 84, 116, 0.14);
  --app-border-strong: rgba(30, 84, 116, 0.24);
  --el-text-color-primary: var(--b-text);
  --el-text-color-regular: var(--b-text-sub);
  --el-text-color-secondary: var(--b-text-muted);
  --el-border-color: rgba(30, 84, 116, 0.16);
  --el-border-color-light: rgba(30, 84, 116, 0.11);
  --el-border-color-lighter: rgba(30, 84, 116, 0.07);
  --el-fill-color-blank: #ffffff;
  --el-bg-color: #ffffff;

  position: relative;
  min-height: 100vh;
  overflow-x: hidden;
  background-color: var(--b-bg);
  background-image:
    radial-gradient(1040px 580px at 8% -12%, rgba(165, 243, 252, 0.44), transparent 62%),
    radial-gradient(900px 520px at 96% -8%, rgba(125, 211, 252, 0.42), transparent 60%),
    radial-gradient(760px 520px at 62% 112%, rgba(196, 181, 253, 0.22), transparent 66%);
  background-attachment: fixed;
}

/* 顶部环境光：冷色网格，让大面积浅色背景有层次，而不是一整块平色 */
.workbench::before {
  content: '';
  position: fixed;
  inset: 0;
  z-index: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(14, 116, 166, 0.045) 1px, transparent 1px),
    linear-gradient(90deg, rgba(14, 116, 166, 0.045) 1px, transparent 1px);
  background-size: 46px 46px;
  -webkit-mask-image: radial-gradient(120% 70% at 50% 0%, #000 6%, transparent 62%);
  mask-image: radial-gradient(120% 70% at 50% 0%, #000 6%, transparent 62%);
}

.topbar {
  position: sticky;
  top: 0;
  z-index: 30;
  height: 64px;
  padding: 0 26px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  background: rgba(240, 248, 252, 0.74);
  border-bottom: 1px solid var(--app-border);
  backdrop-filter: blur(18px) saturate(1.2);
  -webkit-backdrop-filter: blur(18px) saturate(1.2);
}

/* 顶栏底边一条社区主色光线，和家属端顶栏同款细节 */
.topbar::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 2px;
  pointer-events: none;
  opacity: 0.3;
  background: linear-gradient(90deg, transparent, var(--community) 24%, var(--community) 76%, transparent);
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
}

.logo {
  width: 42px;
  height: 42px;
  border-radius: 14px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 19px;
  font-weight: 700;
  color: #05332d;
  background: linear-gradient(145deg, #b8ffee 0%, #6ee7d4 48%, #3dd6bf 100%);
  box-shadow:
    0 10px 22px -10px rgba(61, 214, 191, 0.6),
    inset 0 1px 0 rgba(255, 255, 255, 0.7);
}

.brand-title {
  font-size: 16px;
  font-weight: 750;
  letter-spacing: -0.02em;
  color: var(--app-text);
}

.brand-sub {
  margin-top: 1px;
  font-size: 11.5px;
  letter-spacing: 0.01em;
  color: var(--app-text-muted);
}

.topbar-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.content {
  position: relative;
  z-index: 1;
  width: 100%;
  max-width: 1560px;
  margin: 0 auto;
  padding: 22px 28px 40px;
  display: flex;
  flex-direction: column;
  gap: 18px;
}

/* 表格落在实底上：玻璃面板里再叠半透明表格，数字会发糊 */
.content :deep(.el-table) {
  --el-table-bg-color: #ffffff;
  --el-table-tr-bg-color: #ffffff;
  --el-table-header-bg-color: #f1f8fc;
  --el-table-row-hover-bg-color: #eef7fc;
  --el-table-current-row-bg-color: #e8f4fb;
  --el-table-border-color: rgba(30, 84, 116, 0.1);
  --el-table-text-color: var(--b-text);
  --el-table-header-text-color: var(--b-text-sub);
  border-radius: 14px;
  overflow: hidden;
}

/* 社区端的 hero 改成蓝绿调：保留社区绿身份，同时和冷色背景同一色温 */
.content :deep(.app-hero.tone-dark) {
  background: radial-gradient(120% 165% at 88% -20%, #0f6b74 0%, #0a4450 48%, #05262f 100%);
}

.content :deep(.app-hero.tone-dark .hero-orb) {
  opacity: 0.55;
}

.content :deep(.el-table th.el-table__cell) {
  font-weight: 650;
  font-size: 12.5px;
  color: var(--b-text-sub);
  background: #f1f8fc;
  border-bottom-color: rgba(30, 84, 116, 0.14);
}

.content :deep(.el-table td.el-table__cell) {
  border-bottom-color: rgba(30, 84, 116, 0.08);
}

.content :deep(.el-table .el-table__row:hover > td.el-table__cell) {
  background: #eef7fc;
}

/* 表单控件在冷色底上统一成冷白，聚焦环改成蓝色 */
.content :deep(.el-input__wrapper),
.content :deep(.el-select__wrapper),
.content :deep(.el-range-editor.el-input__wrapper),
.content :deep(.el-textarea__inner) {
  background: rgba(255, 255, 255, 0.92);
  box-shadow: 0 0 0 1px rgba(30, 84, 116, 0.18) inset;
}

.content :deep(.el-input__wrapper:hover),
.content :deep(.el-select__wrapper:hover),
.content :deep(.el-range-editor.el-input__wrapper:hover) {
  box-shadow: 0 0 0 1px rgba(14, 116, 166, 0.34) inset;
}

.content :deep(.el-input__wrapper.is-focus),
.content :deep(.el-select__wrapper.is-focused),
.content :deep(.el-range-editor.el-input__wrapper.is-active) {
  box-shadow: 0 0 0 1px #0ea5e9 inset, 0 0 0 4px rgba(14, 165, 233, 0.14);
}

.content :deep(.el-input__inner::placeholder),
.content :deep(.el-range-input::placeholder) {
  color: #7c93a3;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 14px;
}

.kpi-card {
  position: relative;
  overflow: hidden;
  background: var(--glass-surface);
  border-radius: 20px;
  padding: 18px 20px;
  border: 1px solid var(--glass-stroke);
  box-shadow: var(--glass-shadow);
  backdrop-filter: blur(var(--glass-blur)) saturate(1.25);
  -webkit-backdrop-filter: blur(var(--glass-blur)) saturate(1.25);
  transition: transform var(--app-transition), box-shadow var(--app-transition),
    border-color var(--app-transition);
}

/* 顶部一条极淡主色渐变：卡片有了「方向」，又不会抢数字 */
.kpi-card::before {
  content: '';
  position: absolute;
  left: 20px;
  right: 20px;
  top: 0;
  height: 2px;
  border-radius: 0 0 3px 3px;
  background: linear-gradient(90deg, var(--community), transparent 84%);
  opacity: 0.45;
}

.kpi-card:hover {
  transform: translateY(-3px);
  border-color: var(--community-border);
  box-shadow: var(--glass-shadow-hover);
}

.kpi-card:hover::before {
  opacity: 0.75;
}

.kpi-dot {
  position: absolute;
  top: 19px;
  right: 20px;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  opacity: 0.7;
  box-shadow: 0 0 0 4px rgba(255, 255, 255, 0.6);
}

.kpi-label {
  font-size: 12.5px;
  letter-spacing: 0.02em;
  color: var(--app-text-sub);
}

.kpi-value {
  margin-top: 10px;
  font-size: 30px;
  font-weight: 750;
  line-height: 1.05;
  letter-spacing: -1.2px;
  font-variant-numeric: tabular-nums;
}

.kpi-suffix {
  margin-left: 4px;
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 0;
  color: var(--app-text-muted);
}

@media (max-width: 1400px) {
  .kpi-grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}

@media (max-width: 900px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.main-tabs {
  background: transparent;
  min-width: 0;
}

.main-tabs :deep(.el-tabs__content) {
  min-width: 0;
}

.tab-badge {
  margin-left: 4px;
}

.panel-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: 16px;
  align-items: start;
}

.panel {
  background: var(--glass-surface);
  border-radius: 22px;
  border: 1px solid var(--glass-stroke);
  box-shadow: var(--glass-shadow);
  backdrop-filter: blur(var(--glass-blur)) saturate(1.25);
  -webkit-backdrop-filter: blur(var(--glass-blur)) saturate(1.25);
  padding: 18px 20px;
  margin-bottom: 18px;
  min-width: 0;
}

.orders-panel {
  margin-bottom: 0;
  overflow: hidden;
}

.care-panel {
  margin-bottom: 0;
}

.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.panel-title {
  font-size: 14.5px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--app-text);
}

.panel-sub {
  margin-top: 3px;
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--app-text-muted);
}

.status-tabs {
  margin: 12px 0 10px;
}

.order-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.search-input {
  max-width: 240px;
}

.source-select {
  width: 130px;
}

.order-table {
  width: 100%;
}

.order-table :deep(.el-table .cell) {
  line-height: 1.5;
}

.status-cell {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  line-height: 1.2;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px 8px;
}

.row-actions :deep(.el-button) {
  margin-left: 0 !important;
  padding: 0 2px;
}

@media (max-width: 1700px) {
  .order-table :deep(.col-progress) {
    display: none;
  }
}

.order-no {
  font-size: 12px;
  color: var(--community);
  font-weight: 700;
  letter-spacing: 0.01em;
}

.order-elder {
  font-size: 12px;
  color: var(--app-text-muted);
}

.elder-name {
  font-size: 13px;
  font-weight: 650;
  color: var(--app-text);
}

.risk-cell {
  display: flex;
  align-items: center;
  gap: 8px;
}

.risk-score {
  font-size: 16px;
  font-weight: 700;
  width: 30px;
}

.risk-bar {
  flex: 1;
  min-width: 60px;
}

.factor-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.text-danger {
  color: #dc2626;
  font-weight: 600;
}

.muted {
  font-size: 12px;
  color: var(--app-text-muted);
}

.sla {
  font-size: 12px;
  font-weight: 600;
}

.sla-normal {
  color: #0d9488;
}

.sla-warn {
  color: #ea580c;
}

.sla-danger {
  color: #dc2626;
}

.sla-done {
  color: var(--app-text-muted);
}

.trend-chart {
  height: 170px;
  margin-top: 8px;
}

.loc-map {
  height: 190px;
  margin-top: 10px;
  overflow: hidden;
  border-radius: 12px;
}

.loc-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 10px;
  max-height: 190px;
  overflow-y: auto;
}

.loc-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  font-size: 12px;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: 11px;
}

.loc-name {
  flex: none;
  font-weight: 650;
  color: var(--app-text);
}

.loc-meta {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--app-text-muted);
}

.loc-empty {
  padding: 14px 0;
  font-size: 12px;
  color: var(--app-text-muted);
  text-align: center;
}

.device-list {
  margin-top: 10px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 240px;
  overflow-y: auto;
}

.device-item {
  display: flex;
  gap: 8px;
  align-items: flex-start;
}

.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #cbd5e1;
  margin-top: 5px;
  flex-shrink: 0;
}

.dot.online {
  background: #10b981;
  box-shadow: 0 0 0 3px rgba(16, 185, 129, 0.15);
}

.device-main {
  min-width: 0;
}

.device-name {
  font-size: 13px;
  color: var(--app-text);
}

.device-meta {
  font-size: 11px;
  color: var(--app-text-muted);
  line-height: 1.5;
}

.risk-overview {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  margin-top: 12px;
}

.risk-stat {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  padding: 11px 4px;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: 12px;
}

.risk-num {
  font-size: 22px;
  font-weight: 700;
}

.risk-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 10px;
  font-size: 13px;
}

.tips {
  margin: 10px 0 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.85;
  color: var(--app-text-sub);
}

.timeline-title {
  margin: 16px 0 10px;
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
}

.order-timeline {
  padding-left: 2px;
}

:deep(.el-timeline-item__timestamp) {
  font-size: 12px;
  color: var(--app-text-muted);
}

:deep(.el-timeline-item__content) {
  font-size: 13px;
  color: var(--app-text-sub);
}

.event-list {
  margin-top: 10px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 220px;
  overflow-y: auto;
}

.event-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--app-border);
  background: var(--app-surface-2);
  border-radius: 10px;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s;
}

.event-item:hover {
  border-color: var(--community-border);
  background: var(--community-soft);
}

.event-item.danger {
  border-color: #fecaca;
  background: #fff7f7;
}

.event-main {
  min-width: 0;
}

.event-name {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text);
}

.event-text {
  display: block;
  font-size: 11px;
  color: var(--app-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.event-time {
  flex: none;
  font-size: 11px;
  color: var(--app-text-muted);
}

.event-empty {
  padding: 10px 0;
  text-align: center;
}

.perf-panel {
  margin-bottom: 0;
}

.perf-team {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 10px;
  margin: 14px 0;
}

.perf-stat {
  padding: 12px 14px;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: 13px;
}

.perf-label {
  display: block;
  font-size: 12px;
  color: var(--app-text-muted);
}

.perf-value {
  display: block;
  margin-top: 4px;
  font-size: 21px;
  font-weight: 750;
  color: var(--app-text);
}

.perf-value small {
  margin-left: 2px;
  font-size: 11px;
  font-weight: 400;
  color: var(--app-text-muted);
}

.perf-score {
  font-size: 16px;
  font-weight: 750;
  color: var(--community);
}

@media (max-width: 1280px) {
  .kpi-grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
  .perf-team {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
  .panel-row {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 768px) {
  .topbar {
    height: auto;
    padding: 12px 14px;
    flex-wrap: wrap;
    gap: 10px;
  }
  .topbar-actions {
    flex-wrap: wrap;
  }
  .content {
    padding: 12px 12px 20px;
  }
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 8px;
  }
  .kpi-value {
    font-size: 22px;
  }
  .panel {
    padding: 12px;
  }
  .panel-head {
    flex-wrap: wrap;
  }
  .order-toolbar {
    flex-wrap: wrap;
  }
  .search-input {
    max-width: none;
    width: 100%;
  }
  .source-select {
    width: 100%;
  }
  .status-tabs {
    display: flex;
    flex-wrap: wrap;
  }
  .perf-team {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .loc-map {
    height: 160px;
  }
  .date-picker {
    width: 100%;
  }
  .orders-panel {
    overflow-x: auto;
  }
  .pager {
    justify-content: center;
  }
  .team-create {
    flex-direction: column;
    align-items: stretch;
  }
}

.pager {
  display: flex;
  justify-content: flex-end;
  padding-top: 12px;
}

.mobile-orders {
  display: none;
}

.mobile-order {
  padding: 14px;
  border: 1px solid var(--app-border);
  border-radius: 14px;
  background: var(--app-surface);
  box-shadow: var(--app-shadow-sm);
}

.mobile-order-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.mobile-order-title {
  margin-top: 6px;
  font-size: 13px;
  color: var(--app-text-sub);
}

.mobile-order-meta {
  display: flex;
  gap: 12px;
  margin-top: 6px;
  font-size: 12px;
  color: var(--app-text-muted);
  flex-wrap: wrap;
}

.mobile-order-actions {
  display: flex;
  gap: 6px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed var(--app-border);
}

.mobile-empty {
  padding: 20px 0;
  text-align: center;
}

.danger-text {
  color: #dc2626;
}

@media (max-width: 1100px) {
  .order-table {
    display: none;
  }
  .mobile-orders {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
}

.date-picker {
  width: 130px;
}

.mini-tag {
  margin-left: 0;
}

.timeline-action {
  font-size: 13px;
  font-weight: 600;
  color: #1f2937;
}

.notify-badge {
  margin-right: 4px;
}

/* P0-4：抽屉/弹窗统一改为不透明底并限制最大宽度。
   原先背景取的是 84% 透明度的 --app-surface，头部会透出底层的搜索框与建单按钮。 */
:deep(.el-drawer),
:deep(.el-dialog) {
  max-width: 92vw;
  background: #ffffff;
}

:deep(.el-drawer__header),
:deep(.el-dialog__header) {
  background: #ffffff;
}

/* 弹窗正文超高时内部滚动，避免时间线等内容溢出白色卡片压到遮罩上 */
:deep(.el-dialog__body) {
  max-height: 68vh;
  overflow-y: auto;
}

.notify-more {
  padding: 12px 0;
  text-align: center;
}

.notify-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--app-border);
}

.notify-list {
  max-height: calc(100vh - 180px);
  overflow-y: auto;
}

.notify-item {
  padding: 10px 8px;
  border-bottom: 1px dashed var(--app-border);
  cursor: pointer;
  border-radius: 6px;
}

.notify-item:hover {
  background: var(--community-soft);
}

.notify-item.unread .notify-title {
  color: var(--community);
}

.notify-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text-sub);
}

.notify-content {
  margin-top: 4px;
  font-size: 12px;
  color: var(--app-text-muted);
  line-height: 1.5;
}

.notify-time {
  margin-top: 4px;
  font-size: 11px;
  color: var(--app-text-muted);
}

.notify-empty {
  padding: 24px 0;
  text-align: center;
}

.alert-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 260px;
  overflow-y: auto;
}

.alert-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid #fde68a;
  background: #fffbeb;
  border-radius: 8px;
}

.alert-item.danger {
  border-color: #fecaca;
  background: #fef2f2;
}

.alert-main {
  min-width: 0;
}

.team-create {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.team-input {
  width: 150px;
}

.team-role {
  width: 120px;
}

/* 今日工作台：首屏即待办，卡片式四宫格 + 两列跟进 */
.today-lead {
  padding: 4px 2px 14px;
}
.today-lead-title {
  font-size: 17px;
  font-weight: 750;
  letter-spacing: -0.02em;
  color: var(--app-text);
}
.today-lead-sub {
  margin-top: 5px;
  font-size: 12px;
  color: var(--app-text-muted);
  line-height: 1.6;
}
.today-queue-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin-bottom: 16px;
}
.today-queue {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
  padding: 17px 20px;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: 18px;
  box-shadow: var(--app-shadow-sm);
  cursor: pointer;
  text-align: left;
  overflow: hidden;
  transition: box-shadow var(--motion-fast, 150ms) ease, transform var(--motion-fast, 150ms) ease,
    border-color var(--motion-fast, 150ms) ease;
}
.today-queue:hover {
  transform: translateY(-3px);
  border-color: var(--community-border);
  box-shadow: var(--app-shadow-md);
}
.today-queue:focus-visible {
  outline: 2px solid var(--community);
  outline-offset: 2px;
}
.today-queue.danger {
  border-color: rgba(220, 38, 38, 0.24);
}
.queue-bar {
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 4px;
  opacity: 0.9;
}
.queue-label {
  font-size: 12.5px;
  color: var(--app-text-sub);
}
.queue-value {
  font-size: 32px;
  font-weight: 750;
  letter-spacing: -1px;
  line-height: 1.05;
}
.queue-hint {
  font-size: 11px;
  color: var(--app-text-muted);
}
.today-columns {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 16px;
}
.today-panel {
  margin-bottom: 0;
}
.today-device {
  margin-top: 16px;
}
.today-list {
  margin-top: 12px;
}
.today-list-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 11px 2px;
  border-bottom: 1px solid var(--app-border);
}
.today-list-row:last-child {
  border-bottom: none;
}
.today-risk-dot {
  flex: 0 0 auto;
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background: var(--app-text-muted);
  box-shadow: 0 0 0 4px rgba(148, 163, 184, 0.14);
}
.today-risk-dot.risk-high { background: #dc2626; box-shadow: 0 0 0 4px rgba(220, 38, 38, 0.13); }
.today-risk-dot.risk-medium { background: #ea580c; box-shadow: 0 0 0 4px rgba(234, 88, 12, 0.13); }
.today-risk-dot.risk-low { background: #0d9488; box-shadow: 0 0 0 4px rgba(13, 148, 136, 0.13); }
.today-list-main {
  flex: 1 1 auto;
  min-width: 0;
}
.today-list-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.today-list-meta {
  margin-top: 3px;
  font-size: 11px;
  color: var(--app-text-muted);
}
.today-score {
  flex: 0 0 auto;
  min-width: 40px;
  text-align: center;
  padding: 4px 7px;
  border-radius: 8px;
  font-size: 13px;
  font-weight: 700;
  background: var(--app-surface-2);
  color: var(--app-text-sub);
}
.today-score.score-high { background: #fee2e2; color: #b91c1c; }
.today-score.score-medium { background: #ffedd5; color: #c2410c; }
.today-empty {
  padding: 26px 0;
  text-align: center;
  color: var(--app-text-muted);
  font-size: 12px;
}
.today-alert-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 10px 2px;
  border-bottom: 1px solid var(--app-border);
  font-size: 12px;
}
.today-alert-row:last-child {
  border-bottom: none;
}
.today-alert-name {
  font-weight: 600;
  color: var(--app-text);
}
.today-alert-issue {
  flex: 1 1 auto;
  color: var(--app-text-muted);
}

.confirm-tip {
  margin: 0;
  padding: 8px 10px;
  font-size: 12px;
  line-height: 1.6;
  color: #92400e;
  background: #fffbeb;
  border: 1px solid #fde68a;
  border-radius: 8px;
}

/* ---------- 现场跟进抽屉 ---------- */

.care-head {
  padding: 0 2px 10px;
  border-bottom: 1px solid #eef2f6;
}

.care-elder {
  display: flex;
  align-items: baseline;
  gap: 8px;
  font-size: 17px;
  font-weight: 600;
  color: #1f2d3d;
}

.care-elder .muted {
  font-size: 12px;
  font-weight: 400;
}

.care-sub {
  margin-top: 4px;
  font-size: 12px;
  color: var(--app-text-muted);
}

.care-tabs {
  margin-top: 6px;
}

.care-thread {
  height: 300px;
  overflow-y: auto;
  padding: 12px;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: 14px;
}

.care-empty {
  padding: 28px 14px;
  font-size: 12px;
  line-height: 1.7;
  text-align: center;
}

.care-bubble {
  max-width: 84%;
  margin-bottom: 10px;
  padding: 9px 12px;
  border-radius: 12px;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  box-shadow: var(--app-shadow-sm);
}

.care-bubble.from-family {
  margin-right: auto;
  border-left: 3px solid #d99a4e;
}

.care-bubble.from-community {
  margin-left: auto;
  background: var(--community-soft);
  border-color: var(--community-border);
  border-right: 3px solid var(--community);
}

.care-bubble-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 3px;
}

.care-sender {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text-sub);
}

.care-time {
  font-size: 11px;
  color: var(--app-text-muted);
  white-space: nowrap;
}

.care-bubble-body {
  font-size: 13px;
  line-height: 1.65;
  color: #26364a;
  white-space: pre-wrap;
  word-break: break-word;
}

.care-compose {
  margin-top: 10px;
}

.care-compose-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 8px;
  font-size: 11px;
}

.care-count {
  margin-left: 4px;
  padding: 0 6px;
  font-size: 11px;
  color: var(--community);
  background: var(--community-soft);
  border-radius: 8px;
}

.evidence-upload {
  padding: 12px;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: 14px;
}

.evidence-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 8px;
}

.evidence-tip {
  margin-top: 6px;
  font-size: 11px;
  line-height: 1.6;
}

.hidden-input {
  display: none;
}

.evidence-list {
  margin-top: 12px;
}

.evidence-item {
  display: flex;
  gap: 10px;
  padding: 10px 0;
  border-bottom: 1px dashed #e8eef4;
}

.evidence-item:last-child {
  border-bottom: none;
}

.evidence-photo {
  flex: 0 0 84px;
  width: 84px;
  height: 84px;
  border-radius: 8px;
  cursor: zoom-in;
}

.evidence-note-icon {
  display: flex;
  flex: 0 0 84px;
  align-items: center;
  justify-content: center;
  width: 84px;
  height: 84px;
  font-size: 12px;
  color: var(--app-text-muted);
  background: #eef2f6;
  border-radius: 8px;
}

.evidence-body {
  flex: 1 1 auto;
  min-width: 0;
}

.evidence-meta {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text-sub);
}

.evidence-text {
  margin-top: 4px;
  font-size: 13px;
  line-height: 1.6;
  color: #26364a;
  word-break: break-word;
}

.evidence-addr {
  margin-top: 4px;
  font-size: 11px;
}

@media (max-width: 900px) {
  .today-queue-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .today-columns { grid-template-columns: 1fr; }
  .care-thread { height: 260px; }
}

/* ===== 扩展：上门服务 / 辖区地图 / 协同发布 ===== */
.ext-panel { display: flex; flex-direction: column; gap: 14px; }
.panel-actions { display: flex; gap: 8px; }
.ext-stats { display: grid; grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 10px; }
.ext-stat { padding: 12px 14px; border-radius: 12px; background: rgba(15, 118, 110, 0.06); display: flex; flex-direction: column; gap: 4px; }
.ext-stat span { font-size: 12px; color: #64748b; }
.ext-stat b { font-size: 22px; color: #0f766e; }
.ext-stat.warn b { color: #d97706; }
.ext-filter { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.ext-grid-2 { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px; }
.inner-panel { padding: 14px; border: 1px solid rgba(148, 163, 184, 0.18); box-shadow: none; }
.panel-head.compact { align-items: center; }
.cell-main { font-weight: 600; color: #0f172a; }
.cell-sub { font-size: 12px; color: #64748b; }
.sop-list, .handover-list { max-height: 320px; overflow: auto; display: flex; flex-direction: column; gap: 10px; padding-right: 4px; }
.sop-item { padding: 12px; border-radius: 10px; background: rgba(15, 118, 110, 0.05); }
.sop-title { font-weight: 600; margin-bottom: 6px; }
.sop-steps { margin: 0; padding-left: 18px; font-size: 12px; color: #475569; line-height: 1.7; }
.sop-scripts { margin-top: 8px; padding-top: 8px; border-top: 1px dashed rgba(148, 163, 184, 0.4); font-size: 12px; color: #0f766e; }
.sop-scripts span { font-weight: 600; }
.sop-scripts p { margin: 4px 0 0; }
.handover-item { padding: 12px; border-radius: 10px; border: 1px solid rgba(148, 163, 184, 0.2); }
.handover-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 4px; font-weight: 600; }
.handover-summary { margin: 6px 0; font-size: 12px; color: #475569; }
.grid-chart-wrap { position: relative; height: 320px; border-radius: 14px; background: linear-gradient(180deg, rgba(15, 118, 110, 0.05), rgba(15, 118, 110, 0.01)); }
.grid-chart { width: 100%; height: 100%; }
.grid-empty { position: absolute; inset: 0; display: flex; align-items: center; justify-content: center; color: #94a3b8; font-size: 13px; }
.building-list { display: flex; flex-wrap: wrap; gap: 8px; }
.building-chip { display: flex; flex-direction: column; padding: 8px 12px; border-radius: 10px; border: 1px solid rgba(148, 163, 184, 0.25); font-size: 12px; }
.building-chip.danger { border-color: rgba(220, 38, 38, 0.35); background: rgba(220, 38, 38, 0.05); }
.building-name { font-weight: 600; color: #0f172a; }
.building-meta { color: #64748b; }
.reason-chip { display: inline-block; margin: 2px 6px 2px 0; padding: 2px 8px; border-radius: 999px; background: rgba(220, 38, 38, 0.08); color: #b91c1c; font-size: 11px; }
.announcement-list { display: flex; flex-direction: column; gap: 10px; }
.announcement-item { padding: 12px 14px; border-radius: 12px; border: 1px solid rgba(148, 163, 184, 0.2); }
.announcement-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.announcement-content { margin: 8px 0; font-size: 13px; color: #334155; white-space: pre-wrap; }

@media (max-width: 900px) {
  /* 顶栏在窄屏允许换行：右侧操作整体落到第二行，避免挤出屏幕 */
  .topbar {
    height: auto;
    min-height: 64px;
    padding: 10px 16px;
    flex-wrap: wrap;
    row-gap: 8px;
  }

  .topbar-actions {
    width: 100%;
    justify-content: flex-end;
    flex-wrap: wrap;
  }

  .ext-stats { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .ext-grid-2 { grid-template-columns: 1fr; }
  .grid-chart-wrap { height: 240px; }

  /* 手机上多层毛玻璃会拖慢滚动，统一关掉模糊并提高底色不透明度 */
  .topbar {
    background: rgba(248, 252, 255, 0.96);
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
  }

  .panel,
  .kpi-card {
    background: rgba(255, 255, 255, 0.9);
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
  }
}

@media (max-width: 640px) {
  .brand-sub {
    font-size: 11px;
  }

  .sse-tag {
    display: none;
  }
}

/* 不支持毛玻璃时回退为接近实底的白，保证文字对比度不下降 */
@supports not ((backdrop-filter: blur(2px)) or (-webkit-backdrop-filter: blur(2px))) {
  .panel,
  .kpi-card {
    background: rgba(255, 255, 255, 0.94);
  }

  .topbar {
    background: rgba(248, 252, 255, 0.96);
  }
}

/* 关闭动效时不做位移与模糊过渡，只保留颜色反馈 */
@media (prefers-reduced-motion: reduce) {
  .kpi-card,
  .kpi-card:hover {
    transform: none;
  }
}

/* ==========================================================================
   2026 社区端改版：左侧栏 + 概览看板（青绿品牌 + 紫蓝数据色）
   ========================================================================== */
.workbench {
  --c-primary: #0f8a6a;
  --c-primary-dark: #0b6b52;
  --c-violet: #7c6ff0;
  --c-blue: #4f7df9;
  --c-coral: #e4574f;
  --c-amber: #d99137;
  --c-ink: #0b2b3a;
  --c-sub: #4a6475;
  --c-muted: #5b7086;
  --c-line: rgba(30, 84, 116, 0.1);
}

.app-shell {
  position: relative;
  z-index: 1;
  display: flex;
  gap: 18px;
  align-items: flex-start;
  width: 100%;
  max-width: 1640px;
  margin: 0 auto;
  padding: 18px;
}

/* 隐藏 el-tabs 自带表头，导航完全交给左侧栏 */
.main-tabs :deep(.el-tabs__header) {
  display: none;
}

.main-tabs :deep(.el-tabs__content) {
  overflow: visible;
}

/* ---------- 左侧栏 ---------- */
.side-rail {
  position: sticky;
  top: 18px;
  flex: 0 0 230px;
  width: 230px;
  height: calc(100vh - 36px);
  display: flex;
  flex-direction: column;
  padding: 18px 14px 14px;
  border-radius: 24px;
  background: rgba(255, 255, 255, 0.86);
  border: 1px solid rgba(255, 255, 255, 0.9);
  box-shadow: 0 20px 46px -32px rgba(12, 52, 82, 0.42);
  backdrop-filter: blur(16px) saturate(1.2);
  -webkit-backdrop-filter: blur(16px) saturate(1.2);
}

.rail-brand {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 2px 6px 16px;
}

.rail-logo {
  width: 38px;
  height: 38px;
  border-radius: 13px;
  display: grid;
  place-items: center;
  font-size: 17px;
  font-weight: 700;
  color: #053a30;
  background: linear-gradient(145deg, #c9fff2, #6ee7d4 55%, #3dd6bf);
  box-shadow: 0 10px 20px -12px rgba(61, 214, 191, 0.7), inset 0 1px 0 rgba(255, 255, 255, 0.7);
}

.rail-brand-text {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
}

.rail-brand-text b {
  font-size: 15px;
  letter-spacing: -0.01em;
  color: var(--c-ink);
}

.rail-brand-text span {
  font-size: 11px;
  color: var(--c-muted);
}

.rail-nav {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 4px 2px 10px;
}

.rail-group {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.rail-group-title {
  padding: 0 10px 4px;
  font-size: 11px;
  letter-spacing: 0.12em;
  color: var(--c-muted);
}

.rail-item {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  height: 40px;
  padding: 0 11px;
  border: 0;
  border-radius: 11px;
  background: transparent;
  color: var(--c-sub);
  font: inherit;
  font-size: 13px;
  text-align: left;
  cursor: pointer;
  transition: background 0.18s, color 0.18s;
}

.rail-item:hover {
  background: rgba(79, 125, 249, 0.07);
  color: var(--c-ink);
}

.rail-item.active {
  background: linear-gradient(90deg, rgba(15, 138, 106, 0.14), rgba(79, 125, 249, 0.1));
  color: var(--c-primary-dark);
  font-weight: 650;
}

.rail-item.active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 9px;
  bottom: 9px;
  width: 3px;
  border-radius: 3px;
  background: linear-gradient(180deg, var(--c-primary), var(--c-blue));
}

.rail-icon {
  flex: 0 0 17px;
  width: 17px;
  height: 17px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.7;
  stroke-linecap: round;
  stroke-linejoin: round;
  opacity: 0.85;
}

.rail-item.active .rail-icon {
  opacity: 1;
}

.rail-label {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.rail-badge {
  font-style: normal;
  font-size: 10.5px;
  font-weight: 700;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 999px;
  display: grid;
  place-items: center;
  background: #eef2f7;
  color: #5b7086;
}

.rail-badge.warn {
  background: rgba(228, 87, 79, 0.12);
  color: #c23b34;
}

.rail-foot {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 10px;
}

.rail-progress {
  padding: 13px 13px 12px;
  border-radius: 16px;
  background: linear-gradient(150deg, rgba(15, 138, 106, 0.12), rgba(124, 111, 240, 0.16));
  border: 1px solid rgba(124, 111, 240, 0.16);
}

.rail-progress-top {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  font-size: 11.5px;
  color: var(--c-sub);
}

.rail-progress-top b {
  font-size: 19px;
  color: var(--c-primary-dark);
}

.rail-progress-bar {
  height: 6px;
  margin: 9px 0 8px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.7);
  overflow: hidden;
}

.rail-progress-bar i {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, var(--c-primary), var(--c-blue));
  transition: width 0.4s ease;
}

.rail-progress p {
  margin: 0;
  font-size: 11px;
  color: var(--c-sub);
}

.rail-progress-btn {
  width: 100%;
  height: 30px;
  margin-top: 10px;
  border: 0;
  border-radius: 9px;
  background: linear-gradient(135deg, var(--c-primary), var(--c-blue));
  color: #fff;
  font: inherit;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.rail-user-btn {
  display: flex;
  align-items: center;
  gap: 9px;
  width: 100%;
  padding: 7px 8px;
  border: 0;
  border-radius: 12px;
  background: rgba(240, 246, 251, 0.7);
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.rail-avatar {
  width: 30px;
  height: 30px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  background: linear-gradient(145deg, #d9f7ef, #b9e9ff);
  color: #0b6b52;
  font-size: 13px;
  font-weight: 700;
}

.rail-user-meta {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  line-height: 1.3;
}

.rail-user-meta b {
  font-size: 12.5px;
  color: var(--c-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.rail-user-meta em {
  font-style: normal;
  font-size: 11px;
  color: var(--c-muted);
}

.rail-caret {
  width: 14px;
  height: 14px;
  fill: none;
  stroke: var(--c-muted);
  stroke-width: 2;
  stroke-linecap: round;
  stroke-linejoin: round;
}

/* ---------- 主区与页头 ---------- */
.content {
  flex: 1;
  min-width: 0;
  width: auto;
  max-width: none;
  margin: 0;
  padding: 0 0 36px;
}

.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 18px;
  flex-wrap: wrap;
  margin: 6px 0 20px;
}

.greet-sub {
  font-size: 12.5px;
  color: var(--c-sub);
  letter-spacing: 0.01em;
}

.greet-title {
  margin: 2px 0 6px;
  font-size: clamp(24px, 2.4vw, 32px);
  font-weight: 750;
  line-height: 1.15;
  letter-spacing: -0.03em;
  color: var(--c-ink);
}

.greet-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  font-size: 12px;
  color: var(--c-muted);
}

.greet-meta .dot {
  opacity: 0.5;
}

.live-state {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-left: 4px;
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(228, 87, 79, 0.08);
  color: #c23b34;
  font-size: 11px;
}

.live-state i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}

.live-state.on {
  background: rgba(15, 138, 106, 0.1);
  color: #0b6b52;
}

.head-tools {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.quick-search {
  width: 240px;
}

.quick-search :deep(.el-input__wrapper) {
  height: 38px;
  padding: 0 14px;
  border-radius: 999px;
  background: #fff;
  box-shadow: 0 0 0 1px var(--c-line) inset, 0 8px 22px -20px rgba(12, 52, 82, 0.5);
}

.quick-search :deep(.el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 1px var(--c-blue) inset;
}

.search-icon {
  width: 15px;
  height: 15px;
  fill: none;
  stroke: var(--c-muted);
  stroke-width: 1.8;
  stroke-linecap: round;
}

.icon-btn {
  position: relative;
  width: 38px;
  height: 38px;
  display: grid;
  place-items: center;
  border: 1px solid var(--c-line);
  border-radius: 999px;
  background: #fff;
  cursor: pointer;
  transition: box-shadow 0.18s, transform 0.18s;
}

.icon-btn:hover {
  transform: translateY(-1px);
  box-shadow: 0 10px 20px -16px rgba(12, 52, 82, 0.5);
}

.icon-btn svg {
  width: 18px;
  height: 18px;
  fill: none;
  stroke: var(--c-sub);
  stroke-width: 1.7;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.icon-badge {
  position: absolute;
  top: -3px;
  right: -3px;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: 999px;
  border: 2px solid #eef4fa;
  background: #e4574f;
  color: #fff;
  font-size: 10px;
  font-style: normal;
  display: grid;
  place-items: center;
}

.head-create.el-button {
  height: 38px;
  padding: 0 16px;
  border: 0;
  border-radius: 999px;
  background: linear-gradient(135deg, var(--c-primary), #1f9d8b);
  color: #fff;
  font-weight: 600;
  box-shadow: 0 12px 24px -16px rgba(15, 138, 106, 0.8);
}

.head-create.el-button:hover {
  background: linear-gradient(135deg, #0c7a5e, #188b7b);
  color: #fff;
}

/* ---------- 概览卡 ---------- */
.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
  margin-bottom: 16px;
}

.stat-card {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  padding: 16px 18px 15px;
  border: 1px solid rgba(255, 255, 255, 0.75);
  border-radius: 20px;
  box-shadow: 0 14px 30px -26px rgba(12, 52, 82, 0.5);
  font: inherit;
  text-align: left;
  cursor: pointer;
  overflow: hidden;
  transition: transform 0.2s, box-shadow 0.2s;
}

.stat-card:hover {
  transform: translateY(-2px);
  box-shadow: 0 20px 36px -24px rgba(12, 52, 82, 0.5);
}

.stat-card.tone-blue {
  background: linear-gradient(155deg, #eff5ff, #dfeaff);
}

.stat-card.tone-coral {
  background: linear-gradient(155deg, #fdf0f1, #fbe1e4);
}

.stat-card.tone-amber {
  background: linear-gradient(155deg, #fff8e9, #fdf0d5);
}

.stat-card.tone-violet {
  background: linear-gradient(155deg, #f5f1ff, #eae3ff);
}

/* 零值不报警：去饱和成中性卡，避免全天红色告警疲劳 */
.stat-card.is-zero {
  background: linear-gradient(155deg, #f7f9fc, #eef3f8);
}

.stat-card.is-zero .stat-icon {
  color: #7c8fa0;
}

.stat-card.is-zero .stat-chip {
  color: #6b8294;
}

.stat-skeleton {
  background: linear-gradient(155deg, #f7f9fc, #eef3f8);
  cursor: default;
  gap: 10px;
}

.stat-skeleton:hover {
  transform: none;
  box-shadow: 0 14px 30px -26px rgba(12, 52, 82, 0.5);
}

.skeleton-block {
  display: block;
  border-radius: 8px;
  background: linear-gradient(90deg, #e8eef6 25%, #f5f9fd 50%, #e8eef6 75%);
  background-size: 200% 100%;
  animation: stat-shimmer 1.5s ease-in-out infinite;
}

.skeleton-icon {
  width: 38px;
  height: 38px;
  border-radius: 12px;
  margin-bottom: 8px;
}

.skeleton-label {
  width: 44px;
  height: 10px;
}

.skeleton-value {
  width: 58px;
  height: 26px;
}

.skeleton-foot {
  width: 92px;
  height: 9px;
}

@keyframes stat-shimmer {
  from {
    background-position: 200% 0;
  }
  to {
    background-position: -200% 0;
  }
}

.stat-top {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.stat-icon {
  width: 38px;
  height: 38px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  background: rgba(255, 255, 255, 0.72);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.9);
}

.stat-icon svg {
  width: 18px;
  height: 18px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.7;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.tone-blue .stat-icon {
  color: #3d6be0;
}

.tone-coral .stat-icon {
  color: #d0453d;
}

.tone-amber .stat-icon {
  color: #c07f1f;
}

.tone-violet .stat-icon {
  color: #6b5ce0;
}

.stat-chip {
  padding: 2px 7px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.72);
  color: #5b7086;
  font-size: 10.5px;
}

.stat-chip.up {
  background: rgba(15, 138, 106, 0.12);
  color: #0b7a5c;
}

.stat-chip.down {
  background: rgba(228, 87, 79, 0.12);
  color: #c23b34;
}

.stat-label {
  font-size: 12px;
  color: var(--c-sub);
}

.stat-value {
  font-size: 30px;
  font-weight: 750;
  line-height: 1.15;
  letter-spacing: -0.03em;
  color: var(--c-ink);
  font-variant-numeric: tabular-nums;
}

.stat-value span {
  margin-left: 3px;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--c-sub);
}

.stat-foot {
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--c-muted);
}

/* ---------- 趋势图 + 实时通知 ---------- */
.dash-main {
  display: grid;
  grid-template-columns: minmax(0, 1.75fr) minmax(300px, 0.85fr);
  gap: 16px;
  margin-bottom: 16px;
}

.dash-main .panel {
  margin-bottom: 0;
  background: #fff;
  border: 1px solid var(--c-line);
  border-radius: 20px;
  box-shadow: 0 16px 36px -30px rgba(12, 52, 82, 0.5);
  backdrop-filter: none;
  -webkit-backdrop-filter: none;
  padding: 18px 20px;
}

.chart-panel {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.dash-chart {
  height: 286px;
  margin-top: 6px;
}

.chart-wrap {
  position: relative;
}

.chart-wrap.is-empty {
  height: 200px;
}

.chart-wrap.is-empty .dash-chart {
  height: 200px;
}

.chart-empty {
  position: absolute;
  inset: 6px 0 0;
  display: grid;
  place-items: center;
  border-radius: 14px;
  background: #fff;
  color: var(--c-muted);
  font-size: 12.5px;
}

.panel-chip {
  padding: 2px 9px;
  border-radius: 999px;
  background: #f1f5fa;
  color: var(--c-sub);
  font-size: 11px;
}

.feed-panel {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.feed-unread {
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(79, 125, 249, 0.12);
  color: #3d6be0;
  font-size: 11px;
}

.feed-list {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin: 10px 0 12px;
}

.feed-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 10px;
  border: 0;
  border-radius: 13px;
  background: transparent;
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: background 0.18s;
}

.feed-item:hover {
  background: #f4f8fc;
}

.feed-item.hot {
  background: linear-gradient(90deg, rgba(79, 125, 249, 0.12), rgba(124, 111, 240, 0.07));
}

.feed-avatar {
  flex: 0 0 30px;
  width: 30px;
  height: 30px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  font-size: 12px;
  font-weight: 700;
}

.feed-avatar.tone-coral {
  background: #fde7e6;
  color: #c23b34;
}

.feed-avatar.tone-amber {
  background: #fdf0da;
  color: #a9711a;
}

.feed-avatar.tone-blue {
  background: #e6eeff;
  color: #3d6be0;
}

.feed-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.feed-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--c-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.feed-desc {
  font-size: 11.5px;
  color: var(--c-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.feed-tag {
  flex: 0 0 auto;
  padding: 2px 7px;
  border-radius: 999px;
  background: #eef2f7;
  color: #5b7086;
  font-size: 10.5px;
}

.feed-tag.tone-coral {
  background: rgba(228, 87, 79, 0.1);
  color: #c23b34;
}

.feed-tag.tone-amber {
  background: rgba(217, 145, 55, 0.13);
  color: #a9711a;
}

.feed-tag.tone-blue {
  background: rgba(79, 125, 249, 0.12);
  color: #3d6be0;
}

.feed-empty {
  margin: 18px 0;
  font-size: 12px;
  color: var(--c-muted);
  text-align: center;
}

.feed-overflow {
  margin: -4px 0 10px;
  padding: 0 10px;
  font-size: 11px;
  color: var(--c-muted);
}

.feed-more {
  margin-top: auto;
  width: 100%;
  height: 36px;
  border: 0;
  border-radius: 11px;
  background: linear-gradient(135deg, var(--c-primary), var(--c-blue));
  color: #fff;
  font: inherit;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  transition: filter 0.18s;
}

.feed-more:hover {
  filter: brightness(1.06);
}

/* ---------- 列表区沿用今日看板布局 ---------- */
.today-columns {
  margin-top: 16px;
}

.today-columns .panel {
  background: #fff;
  border: 1px solid var(--c-line);
  border-radius: 20px;
  box-shadow: 0 16px 36px -30px rgba(12, 52, 82, 0.5);
  backdrop-filter: none;
  -webkit-backdrop-filter: none;
}

.rail-more-btn {
  display: none;
}

/* ---------- 键盘焦点与移动端更多面板 ---------- */
.rail-item:focus-visible,
.stat-card:focus-visible,
.feed-item:focus-visible,
.icon-btn:focus-visible,
.feed-more:focus-visible,
.rail-progress-btn:focus-visible,
.rail-user-btn:focus-visible,
.mobile-sheet-item:focus-visible {
  outline: 2px solid var(--c-blue);
  outline-offset: 2px;
}

.mobile-sheet-mask {
  position: fixed;
  inset: 0;
  z-index: 90;
  display: flex;
  align-items: flex-end;
  padding: 10px;
  background: rgba(8, 32, 48, 0.36);
  backdrop-filter: blur(3px);
  -webkit-backdrop-filter: blur(3px);
}

.mobile-sheet {
  width: 100%;
  max-height: 78vh;
  overflow: auto;
  padding: 16px 16px calc(16px + env(safe-area-inset-bottom));
  border-radius: 20px;
  background: #fff;
  box-shadow: 0 -20px 50px -20px rgba(8, 32, 48, 0.5);
}

.mobile-sheet-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.mobile-sheet-head b {
  font-size: 15px;
  color: var(--c-ink);
}

.mobile-sheet-head button {
  border: 0;
  background: transparent;
  color: var(--c-muted);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.mobile-sheet-group + .mobile-sheet-group {
  margin-top: 14px;
}

.mobile-sheet-title {
  margin-bottom: 7px;
  font-size: 11px;
  letter-spacing: 0.1em;
  color: var(--c-muted);
}

.mobile-sheet-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}

.mobile-sheet-item {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 7px;
  padding: 12px 11px;
  border: 1px solid var(--c-line);
  border-radius: 13px;
  background: #f8fbfe;
  color: var(--c-sub);
  font: inherit;
  font-size: 12px;
  text-align: left;
  cursor: pointer;
}

.mobile-sheet-item svg {
  width: 18px;
  height: 18px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.7;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.mobile-sheet-item.active {
  background: linear-gradient(150deg, rgba(15, 138, 106, 0.14), rgba(79, 125, 249, 0.12));
  border-color: rgba(15, 138, 106, 0.3);
  color: var(--c-primary-dark);
  font-weight: 600;
}

.mobile-sheet-item em {
  position: absolute;
  top: 8px;
  right: 8px;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: 999px;
  background: rgba(228, 87, 79, 0.12);
  color: #c23b34;
  font-size: 10px;
  font-style: normal;
  display: grid;
  place-items: center;
}

/* ---------- 响应式 ---------- */
@media (max-width: 1600px) {
  /* 侧栏占位后，工单表需要整幅宽度；位置/设备卡片改为下方通栏 */
  .orders-row,
  .care-row {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 1280px) {
  .dash-main {
    grid-template-columns: minmax(0, 1.4fr) minmax(280px, 0.9fr);
  }

  .stat-grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}

@media (max-width: 1100px) {
  .app-shell {
    gap: 12px;
    padding: 12px;
  }

  .side-rail {
    top: 12px;
    flex: 0 0 78px;
    width: 78px;
    height: calc(100vh - 24px);
    align-items: center;
    padding: 16px 8px 10px;
    border-radius: 20px;
  }

  .rail-brand {
    padding: 0 0 14px;
  }

  .rail-brand-text,
  .rail-group-title,
  .rail-label,
  .rail-badge,
  .rail-progress,
  .rail-user-meta,
  .rail-caret {
    display: none;
  }

  .rail-nav {
    width: 100%;
    align-items: center;
    gap: 10px;
  }

  .rail-group {
    width: 100%;
    align-items: center;
  }

  .rail-item {
    width: 44px;
    height: 44px;
    justify-content: center;
    padding: 0;
    border-radius: 13px;
  }

  .rail-item.active::before {
    display: none;
  }

  .rail-user-btn {
    justify-content: center;
    padding: 4px;
  }

  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .dash-main {
    grid-template-columns: 1fr;
  }

  .page-head {
    align-items: flex-start;
  }

  .quick-search {
    width: 200px;
  }
}

@media (max-width: 860px) {
  .app-shell {
    display: block;
    padding: 10px 10px calc(88px + env(safe-area-inset-bottom));
  }

  .side-rail {
    position: fixed;
    left: 8px;
    right: 8px;
    bottom: calc(8px + env(safe-area-inset-bottom));
    top: auto;
    z-index: 60;
    width: auto;
    height: auto;
    flex-direction: row;
    align-items: center;
    padding: 8px;
    border-radius: 18px;
    box-shadow: 0 18px 40px -18px rgba(12, 52, 82, 0.5);
  }

  .rail-brand {
    display: none;
  }

  .rail-nav {
    flex: 1;
    flex-direction: row;
    align-items: center;
    gap: 4px;
    width: auto;
    padding: 0;
    overflow-x: auto;
    overflow-y: hidden;
  }

  .rail-group {
    flex-direction: row;
    align-items: center;
    gap: 2px;
    width: auto;
  }

  .rail-item {
    width: auto;
    height: 44px;
    padding: 0 8px;
    gap: 5px;
  }

  /* 底部只保留三个高频入口 + 更多，其余进抽屉 */
  .side-rail .rail-nav > .rail-group:nth-child(n + 2) {
    display: none;
  }

  .rail-more-btn {
    display: flex;
  }

  .rail-badge {
    display: grid;
  }

  .rail-label {
    display: inline;
    font-size: 12px;
  }

  .rail-icon {
    flex: 0 0 16px;
    width: 16px;
    height: 16px;
  }

  .rail-foot {
    display: none;
  }

  .content {
    padding: 0 0 8px;
  }

  .page-head {
    margin-top: 2px;
    gap: 12px;
  }

  .head-tools {
    width: 100%;
  }

  .quick-search {
    flex: 1;
    width: auto;
    min-width: 150px;
  }

  .icon-btn {
    width: 36px;
    height: 36px;
  }

  .stat-grid {
    gap: 10px;
  }

  .stat-card {
    padding: 13px 14px 12px;
  }

  .stat-value {
    font-size: 24px;
  }

  .dash-main .panel {
    padding: 14px;
  }

  .dash-chart {
    height: 230px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .stat-card,
  .stat-card:hover,
  .icon-btn:hover {
    transform: none;
  }
}
</style>

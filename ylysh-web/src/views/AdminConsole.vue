<script setup>
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  batchStaffStatus,
  changeAdminPassword,
  createAdminStaff,
  getAdminAudit,
  getAdminCockpit,
  getAdminCockpitCommunity,
  getAdminCommunities,
  getAdminEffect,
  getAdminOverview,
  getAdminQuality,
  getAdminQualityTrend,
  getAdminResourcePlan,
  getAdminStaff,
  getAdminSystem,
  getAdminTrend,
  offboardStaff,
  resetStaffPassword,
  updateAdminStaff,
  updateStaffStatus
} from '../api/admin'
import {
  getAuditAnomalies,
  getDataQuality,
  getKpiOverview,
  getSettlement,
  getShadowRuns,
  runShadow,
  saveKpiTarget,
  saveServicePrice
} from '../api/adminExt'
import { getModelVersions } from '../api/model'
import {
  Aim,
  Bell,
  ChatDotRound,
  CircleClose,
  Close,
  Clock,
  Collection,
  Cloudy,
  Cpu,
  DataAnalysis,
  Document,
  Expand,
  Fold,
  FolderOpened,
  Grid,
  Menu,
  Monitor,
  Odometer,
  OfficeBuilding,
  Lock,
  PieChart,
  Search,
  SwitchButton,
  Tickets,
  TrendCharts,
  User,
  UserFilled,
  Warning,
  WarningFilled
} from '@element-plus/icons-vue'
import { clearAdminAuth, getAdminUser } from '../utils/auth'
import ModelCenter from './ModelCenter.vue'
import CloudCenter from './CloudCenter.vue'
import DeviceSimulator from './DeviceSimulator.vue'
import AdminDrugLibrary from './AdminDrugLibrary.vue'
import AdminNotifyGovernance from './AdminNotifyGovernance.vue'
import CaseArchivePanel from '../components/CaseArchivePanel.vue'
import AgentQualityPanel from '../components/AgentQualityPanel.vue'
import AdminMobileCard from '../components/admin/AdminMobileCard.vue'
import AdminRuleOpsPanel from '../components/admin/AdminRuleOpsPanel.vue'

// 趋势图按需加载：echarts 只在真正渲染时进入页面，构建后是独立异步 chunk
const AdminTrendChart = defineAsyncComponent(() => import('../components/AdminTrendChart.vue'))

const router = useRouter()
const admin = ref(getAdminUser() || {})
const activeSection = ref('overview')
const ruleOpsPanel = ref(null)
const loading = ref(false)

// 侧栏：桌面端可收成图标栏（记忆用户选择），窄屏改为抽屉式导航
const SIDE_COLLAPSE_KEY = 'ylysh_admin_side_collapsed'
const sideCollapsed = ref(localStorage.getItem(SIDE_COLLAPSE_KEY) === '1')
const mobileNavOpen = ref(false)
const MOBILE_BREAKPOINT = 900
// 窄屏下表格改用卡片流，避免横向滚动；与侧栏抽屉共用同一断点
const narrowViewport = ref(typeof window !== 'undefined' && window.innerWidth <= MOBILE_BREAKPOINT)

function toggleSidebar() {
  if (window.innerWidth <= MOBILE_BREAKPOINT) {
    mobileNavOpen.value = !mobileNavOpen.value
    return
  }
  sideCollapsed.value = !sideCollapsed.value
  localStorage.setItem(SIDE_COLLAPSE_KEY, sideCollapsed.value ? '1' : '0')
}

function closeMobileNav() {
  mobileNavOpen.value = false
}

// 抽屉打开时锁定背景滚动；回到桌面宽度自动收起，避免遮罩残留
watch(mobileNavOpen, (open) => {
  document.body.style.overflow = open ? 'hidden' : ''
})

function handleResize() {
  narrowViewport.value = window.innerWidth <= MOBILE_BREAKPOINT
  if (window.innerWidth > MOBILE_BREAKPOINT) mobileNavOpen.value = false
}

onMounted(() => window.addEventListener('resize', handleResize))
onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  window.removeEventListener('keydown', handleGlobalKeydown)
  document.body.style.overflow = ''
})

const overview = ref({})
const overviewLoading = ref(true)
// 首次进入还没有数据时才显示骨架，手动刷新时保留旧数字，避免闪一下空白
const showOverviewSkeleton = computed(
  () => overviewLoading.value && Object.keys(overview.value).length === 0
)
const staff = ref([])
const selectedStaff = ref([])
const audits = ref([])
const auditTotal = ref(0)
const auditLoading = ref(false)
const trend = ref([])
const communities = ref([])
const system = ref({})
const analysisDays = ref(7)
const effect = ref({})
const effectWindow = ref(7)
const effectUpliftDays = ref(14)
const effectLoading = ref(false)

// 区域驾驶舱：全区一屏 + 点社区下钻
const cockpit = ref({})
const cockpitDays = ref(14)
const cockpitLoading = ref(false)
const drillName = ref('')
const drill = ref({})
const drillLoading = ref(false)

// 下钻名单里的老人详情：字段来自下钻接口，无需再拉一次接口
const elderDetailVisible = ref(false)
const elderDetail = ref(null)

function openElderDetail(row) {
  elderDetail.value = row
  elderDetailVisible.value = true
}

// 人员详情：先看信息，再决定编辑 / 重置 / 停用，避免列表里误点操作
const staffDetailVisible = ref(false)
const staffDetail = ref(null)

function openStaffDetail(row) {
  staffDetail.value = row
  staffDetailVisible.value = true
}

function onStaffRowClick(row, column) {
  // 勾选列只做多选，不弹详情
  if (column?.type === 'selection') return
  openStaffDetail(row)
}

function staffDetailAction(action) {
  const row = staffDetail.value
  staffDetailVisible.value = false
  if (!row) return
  if (action === 'edit') openEdit(row)
  else if (action === 'reset') openReset(row)
  else toggleStatus(row)
}

// 质量治理：超时归因与整改建议
const quality = ref({})
const qualityDays = ref(30)
const qualityLoading = ref(false)

// 资源配置：按社区测算人力缺口与调配
const resource = ref({})
const resourceDays = ref(30)
const resourceLoading = ref(false)

const staffQuery = reactive({ keyword: '', community: '', status: '' })
const auditQuery = reactive({ keyword: '', role: '', page: 1, size: 20 })
const auditRange = ref([])
const auditDetail = ref(null)

const createVisible = ref(false)
const createLoading = ref(false)
const createForm = reactive({
  username: '',
  realName: '',
  role: 'grid',
  community: '朝阳社区',
  phone: '',
  password: 'Aa123456'
})

const editVisible = ref(false)
const editLoading = ref(false)
const editForm = reactive({ id: null, username: '', realName: '', role: 'grid', community: '', phone: '' })

const resetVisible = ref(false)
const resetLoading = ref(false)
const resetTarget = ref(null)
const resetForm = reactive({ password: '', confirm: '' })

const offboardVisible = ref(false)
const offboardLoading = ref(false)
const offboardTarget = ref(null)
const offboardTo = ref(null)
const offboardOptions = ref([])

const passwordVisible = ref(false)
const passwordLoading = ref(false)
const passwordForm = reactive({ oldPassword: '', newPassword: '', confirm: '' })

const roleLabels = {
  grid: '网格员',
  doctor: '社区医生',
  family: '家属',
  elder: '老人',
  community: '社区人员',
  admin: '管理员'
}

// 审计动作码 → 中文：表格里直接显示 action key 对非技术管理员不可读
const actionLabels = {
  'admin.login': '管理员登录',
  'admin.login.failed': '管理员登录失败',
  'admin.password.change': '修改管理员密码',
  'admin.staff.create': '新增社区人员',
  'admin.staff.update': '编辑社区人员',
  'admin.staff.enable': '启用社区人员',
  'admin.staff.disable': '停用社区人员',
  'admin.staff.batch-enable': '批量启用人员',
  'admin.staff.batch-disable': '批量停用人员',
  'admin.staff.offboard': '离职交接',
  'admin.staff.reset-password': '重置人员密码',
  'admin.drug.create': '新增药品主数据',
  'admin.drug.update': '编辑药品主数据',
  'admin.drug.delete': '删除药品主数据',
  'admin.kpi.target.save': '调整考核目标',
  'admin.service.price.save': '调整服务单价',
  'admin.rule.toggle': '启停告警规则',
  'admin.rule.version.publish': '发布规则版本',
  'admin.rule.rollback': '回滚规则版本',
  'admin.flag.save': '保存灰度开关',
  'admin.flag.toggle': '切换灰度开关',
  'admin.model.shadow': '发起模型影子对比',
  'case.photo.view': '查看病例原件',
  'case.delete': '删除病例档案'
}

function actionText(action) {
  return actionLabels[action] || action || '—'
}

const targetLabels = {
  community_user: '社区账号',
  staff: '社区人员',
  case: '病例档案',
  elder: '老人档案',
  family: '家属账号',
  order: '服务工单',
  drug: '药品主数据',
  rule: '告警规则',
  flag: '灰度开关',
  model: '模型版本',
  audit: '审计记录'
}

function targetText(type) {
  return targetLabels[type] || type || '—'
}

// 预警文案没有附带跳转信息，按关键词给出最可能处理的模块
const alertRouteRules = [
  { keys: ['sla', '超时', '工单'], label: '去驾驶舱', section: 'cockpit' },
  { keys: ['模型', '影子', 'auc'], label: '去模型审计', section: 'modelaudit' },
  { keys: ['账号', '人员', '离职'], label: '去人员管理', section: 'staff' },
  { keys: ['规则', '告警'], label: '去规则运营', section: 'ruleops' },
  { keys: ['药品'], label: '去药品主数据', section: 'drugs' }
]

function alertAction(text = '') {
  const content = String(text).toLowerCase()
  const hit = alertRouteRules.find((rule) => rule.keys.some((key) => content.includes(key)))
  return hit || { label: '去运营分析', section: 'analysis' }
}

function formatCount(value) {
  if (value === null || value === undefined || value === '') return '—'
  const num = Number(value)
  return Number.isFinite(num) ? num.toLocaleString('zh-CN') : value
}

// 审计动态用相对时间，精确时间放到 title 里
function relativeTime(value) {
  if (!value) return '—'
  const time = new Date(String(value).replace(' ', 'T'))
  if (Number.isNaN(time.getTime())) return value
  const diff = Date.now() - time.getTime()
  if (diff < 60 * 1000) return '刚刚'
  if (diff < 60 * 60 * 1000) return `${Math.floor(diff / 60000)} 分钟前`
  if (diff < 24 * 60 * 60 * 1000) return `${Math.floor(diff / 3600000)} 小时前`
  if (diff < 48 * 60 * 60 * 1000) return '昨天'
  const pad = (num) => String(num).padStart(2, '0')
  return `${pad(time.getMonth() + 1)}-${pad(time.getDate())} ${pad(time.getHours())}:${pad(time.getMinutes())}`
}

const statCards = computed(() => [
  {
    label: '老人档案',
    value: overview.value.elders ?? '—',
    tone: 'teal',
    icon: User,
    hint: '在册独居老人',
    core: true,
    section: 'cockpit',
    target: '区域驾驶舱'
  },
  {
    label: '今日工单',
    value: overview.value.ordersToday ?? '—',
    tone: 'blue',
    icon: Tickets,
    hint: '今日新建工单',
    core: true,
    section: 'cockpit',
    target: '区域驾驶舱'
  },
  {
    label: '超 SLA 工单',
    value: overview.value.slaOverdue ?? '—',
    tone: 'red',
    icon: Warning,
    hint: '已超时需升级',
    core: true,
    section: 'cockpit',
    target: '区域驾驶舱'
  },
  {
    label: '停用账号',
    value: overview.value.disabledStaff ?? '—',
    tone: 'slate',
    icon: CircleClose,
    hint: '已停用的社区人员',
    core: true,
    section: 'staff',
    target: '社区人员'
  },
  {
    label: '家属账号',
    value: overview.value.families ?? '—',
    tone: 'blue',
    icon: UserFilled,
    hint: '已绑定家属账号'
  },
  {
    label: '社区人员',
    value: overview.value.staff ?? '—',
    tone: 'slate',
    icon: OfficeBuilding,
    // 这是账号数（含社区管理岗），走访人力看驾驶舱/资源配置，那边不含管理岗
    hint: '启用中的社区账号，含管理岗',
    section: 'staff',
    target: '社区人员'
  },
  {
    label: '待处理工单',
    value: overview.value.ordersPending ?? '—',
    tone: 'orange',
    icon: Clock,
    hint: '等待处置的工单',
    section: 'cockpit',
    target: '区域驾驶舱'
  },
  {
    label: '近 7 天审计',
    value: overview.value.audits7d ?? '—',
    tone: 'slate',
    icon: Document,
    hint: '敏感操作留痕',
    section: 'audit',
    target: '安全审计'
  }
])

// 侧栏导航：按“概览 / 治理 / 平台”分组，避免八项平铺难以扫读
const navGroups = [
  {
    title: '概览',
    items: [
      { name: 'overview', label: '运营概览', icon: Odometer },
      { name: 'cockpit', label: '区域驾驶舱', icon: Grid }
    ]
  },
  {
    title: '治理',
    items: [
      { name: 'kpi', label: '目标考核', icon: Tickets },
      { name: 'quality', label: '质量治理', icon: WarningFilled },
      { name: 'resource', label: '资源配置', icon: PieChart },
      { name: 'staff', label: '社区人员', icon: UserFilled },
      { name: 'cases', label: '病例档案', icon: FolderOpened },
      { name: 'audit', label: '安全审计', icon: Document },
      { name: 'notify', label: '通知治理', icon: Bell },
      { name: 'ruleops', label: '规则运营', icon: SwitchButton },
      { name: 'drugs', label: '药品主数据', icon: Collection }
    ]
  },
  {
    title: '平台',
    items: [
      { name: 'effect', label: '干预效果', icon: Aim },
      { name: 'analysis', label: '运营分析', icon: TrendCharts },
      { name: 'system', label: '系统观测', icon: Monitor },
      { name: 'agentQuality', label: '智能体质量', icon: ChatDotRound },
      { name: 'model', label: 'AI 模型中心', icon: DataAnalysis },
      { name: 'modelaudit', label: '模型与审计', icon: Warning },
      { name: 'cloud', label: '华为云能力', icon: Cloudy },
      { name: 'device', label: 'IoT 设备', icon: Cpu }
    ]
  }
]

// 顶栏全局搜索：直接搜功能名并跳转，避免十几个模块靠肉眼找
const navSearch = ref('')
const navSearchOpen = ref(false)
const navSearchInput = ref(null)
const navActiveIndex = ref(-1)
const RECENT_SECTIONS_KEY = 'ylysh_admin_recent_sections'
const recentSectionNames = ref(readRecentSections())

function readRecentSections() {
  try {
    const parsed = JSON.parse(localStorage.getItem(RECENT_SECTIONS_KEY) || '[]')
    return Array.isArray(parsed) ? parsed : []
  } catch {
    return []
  }
}

const navAllItems = computed(() =>
  navGroups.flatMap((group) => group.items.map((item) => ({ ...item, group: group.title })))
)

const navSearchResults = computed(() => {
  const keyword = navSearch.value.trim().toLowerCase()
  if (!keyword) return []
  return navAllItems.value
    .filter((item) => item.label.toLowerCase().includes(keyword) || item.group.includes(keyword))
    .slice(0, 6)
})

// 搜索框为空时展示最近访问，减少重复找菜单
const recentNavItems = computed(() =>
  recentSectionNames.value
    .map((name) => navAllItems.value.find((item) => item.name === name))
    .filter(Boolean)
)

function rememberSection(name) {
  const next = [name, ...recentSectionNames.value.filter((item) => item !== name)].slice(0, 4)
  recentSectionNames.value = next
  localStorage.setItem(RECENT_SECTIONS_KEY, JSON.stringify(next))
}

function jumpToSection(name) {
  navSearch.value = ''
  navSearchOpen.value = false
  navActiveIndex.value = -1
  navSearchInput.value?.blur()
  switchSection(name)
}

function focusNavSearch() {
  navSearchInput.value?.focus()
}

function handleSearchKeydown(event) {
  const total = navSearch.value.trim() ? navSearchResults.value.length : recentNavItems.value.length
  if (event.key === 'Escape') {
    navSearch.value = ''
    navSearchOpen.value = false
    navSearchInput.value?.blur()
    return
  }
  if (event.key === 'ArrowDown' && total) {
    event.preventDefault()
    navActiveIndex.value = (navActiveIndex.value + 1) % total
    return
  }
  if (event.key === 'ArrowUp' && total) {
    event.preventDefault()
    navActiveIndex.value = navActiveIndex.value <= 0 ? total - 1 : navActiveIndex.value - 1
    return
  }
  if (event.key === 'Enter') {
    const list = navSearch.value.trim() ? navSearchResults.value : recentNavItems.value
    const target = list[navActiveIndex.value] || list[0]
    if (target) {
      event.preventDefault()
      jumpToSection(target.name)
    }
  }
}

// 输入变化或重新打开时默认高亮第一项，方向键可直接切换
watch(navSearch, () => {
  const total = navSearch.value.trim() ? navSearchResults.value.length : recentNavItems.value.length
  navActiveIndex.value = total ? 0 : -1
})

watch(navSearchOpen, (open) => {
  if (!open) return
  const total = navSearch.value.trim() ? navSearchResults.value.length : recentNavItems.value.length
  navActiveIndex.value = total ? 0 : -1
})

// Ctrl / ⌘ + K 聚焦搜索，和常见后台保持一致
function handleGlobalKeydown(event) {
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k') {
    event.preventDefault()
    focusNavSearch()
  }
}

const trendMax = computed(() => {
  const values = trend.value.flatMap((item) => [item.created, item.finished, item.audits])
  return Math.max(1, ...values)
})

async function loadOverview() {
  overviewLoading.value = true
  try {
    overview.value = await getAdminOverview()
  } catch {
    // 拦截器已提示
  } finally {
    overviewLoading.value = false
  }
}

async function loadStaff() {
  loading.value = true
  try {
    staff.value = await getAdminStaff({
      keyword: staffQuery.keyword.trim(),
      community: staffQuery.community.trim(),
      status: staffQuery.status === '' ? undefined : staffQuery.status
    })
  } catch {
    staff.value = []
  } finally {
    loading.value = false
  }
}

async function loadAudits() {
  auditLoading.value = true
  try {
    const data = await getAdminAudit({
      keyword: auditQuery.keyword.trim(),
      role: auditQuery.role,
      from: auditRange.value?.[0],
      to: auditRange.value?.[1],
      page: auditQuery.page,
      size: auditQuery.size
    })
    audits.value = data.items
    auditTotal.value = data.total
  } catch {
    audits.value = []
    auditTotal.value = 0
  } finally {
    auditLoading.value = false
  }
}

async function loadAnalysis() {
  try {
    const [points, list] = await Promise.all([
      getAdminTrend(analysisDays.value),
      getAdminCommunities(analysisDays.value)
    ])
    trend.value = points
    communities.value = list
  } catch {
    // 拦截器已提示
  }
}

async function loadSystem() {
  try {
    system.value = await getAdminSystem()
  } catch {
    // 拦截器已提示
  }
}

async function loadEffect() {
  effectLoading.value = true
  try {
    effect.value = await getAdminEffect({
      windowDays: effectWindow.value,
      upliftDays: effectUpliftDays.value
    })
  } catch {
    // 拦截器已提示
  } finally {
    effectLoading.value = false
  }
}

async function loadCockpit() {
  cockpitLoading.value = true
  try {
    cockpit.value = await getAdminCockpit(cockpitDays.value)
    // 下钻面板里的数据跟着窗口变，残留旧窗口会让人看错
    if (drillName.value) await drillCommunity(drillName.value)
  } catch {
    // 拦截器已提示
  } finally {
    cockpitLoading.value = false
  }
}

async function drillCommunity(name) {
  if (!name) return
  drillName.value = name
  drillLoading.value = true
  try {
    drill.value = await getAdminCockpitCommunity(name, cockpitDays.value)
  } catch {
    drill.value = {}
  } finally {
    drillLoading.value = false
  }
}

function closeDrill() {
  drillName.value = ''
  drill.value = {}
}

/** 概览社区排行点击：直接进驾驶舱并展开该社区的风险名单 */
async function openCommunityDrill(name) {
  if (!name) return
  drillName.value = name
  activeSection.value = 'cockpit'
  rememberSection('cockpit')
  closeMobileNav()
  // loadCockpit 会在拿到全区数据后按 drillName 自动下钻，失败时再补一次
  await loadCockpit()
  if (!Object.keys(drill.value).length) await drillCommunity(name)
}

/** 驾驶舱表格里高亮当前正在下钻的社区 */
function communityRowClass({ row }) {
  return row?.community && row.community === drillName.value ? 'is-drilling' : ''
}

/** 社区完成率标签配色：90% 以上绿、80% 以上黄、其余红 */
function finishRateTag(rate) {
  if (rate == null) return 'info'
  if (rate >= 90) return 'success'
  if (rate >= 80) return 'warning'
  return 'danger'
}

async function loadQuality() {
  qualityLoading.value = true
  try {
    // 现状与趋势一起取：一个说"现在什么样"，一个说"比上个月好了没有"，分开看容易误读
    const [current, trend] = await Promise.all([
      getAdminQuality(qualityDays.value),
      getAdminQualityTrend(qualityTrendWeeks.value).catch(() => ({}))
    ])
    quality.value = current
    qualityTrend.value = trend
  } catch {
    // 拦截器已提示
  } finally {
    qualityLoading.value = false
  }
}

async function loadResource() {
  resourceLoading.value = true
  try {
    resource.value = await getAdminResourcePlan(resourceDays.value)
  } catch {
    // 拦截器已提示
  } finally {
    resourceLoading.value = false
  }
}

function resetStaffQuery() {
  staffQuery.keyword = ''
  staffQuery.community = ''
  staffQuery.status = ''
  loadStaff()
}

function resetAuditQuery() {
  auditQuery.keyword = ''
  auditQuery.role = ''
  auditQuery.page = 1
  auditRange.value = []
  loadAudits()
}

function searchAudit() {
  auditQuery.page = 1
  loadAudits()
}

function switchSection(name) {
  activeSection.value = name
  rememberSection(name)
  closeMobileNav()
  if (name === 'overview') loadOverview()
  if (name === 'cockpit') loadCockpit()
  if (name === 'quality') loadQuality()
  if (name === 'resource') loadResource()
  if (name === 'staff') loadStaff()
  if (name === 'audit') loadAudits()
  if (name === 'analysis') loadAnalysis()
  if (name === 'effect') loadEffect()
  if (name === 'system') loadSystem()
  if (name === 'kpi') {
    loadKpi()
    loadSettlement()
    loadQualityData()
  }
  if (name === 'ruleops') {
    ruleOpsPanel.value?.reload()
  }
  if (name === 'modelaudit') {
    loadShadowRuns()
    loadAnomalies()
  }
}

function refreshCurrent() {
  loadOverview()
  if (activeSection.value === 'cockpit') loadCockpit()
  if (activeSection.value === 'quality') loadQuality()
  if (activeSection.value === 'resource') loadResource()
  if (activeSection.value === 'staff') loadStaff()
  if (activeSection.value === 'audit') loadAudits()
  if (activeSection.value === 'analysis') loadAnalysis()
  if (activeSection.value === 'effect') loadEffect()
  if (activeSection.value === 'system') loadSystem()
  if (activeSection.value === 'kpi') {
    loadKpi()
    loadSettlement()
    loadQualityData()
  }
  if (activeSection.value === 'ruleops') {
    ruleOpsPanel.value?.reload()
  }
  if (activeSection.value === 'modelaudit') {
    loadShadowRuns()
    loadAnomalies()
  }
}

const sectionMeta = computed(() => {
  const map = {
    overview: { title: '运营概览', subtitle: '人员规模、工单健康度与最新审计动态' },
    staff: { title: '社区人员管理', subtitle: '账号开通、角色调整、离职交接与批量处置' },
    cases: { title: '病例档案管理', subtitle: '全量病例的上传来源、核验进度与合规下架，查看原件均留痕' },
    audit: { title: '安全审计日志', subtitle: '跨社区检索敏感操作，所有管理动作均留痕' },
    notify: { title: '通知治理', subtitle: '统一屏蔽规则、跨源事件去重与设备可信度仲裁' },
    analysis: { title: '运营分析', subtitle: '工单趋势与社区协同效率对比' },
    cockpit: { title: '区域驾驶舱', subtitle: '全区一屏看风险与依从，按社区分层，点开可下钻到人' },
    quality: { title: '质量治理', subtitle: '把超时拆成原因：谁在拖、卡在哪个环节、家属知不知情' },
    resource: { title: '资源配置', subtitle: '走访量与工单量折算成工时，回答缺几个人、缺在哪一环、从哪调' },
    effect: { title: '干预效果看板', subtitle: '全区因果估计与优先干预名单：系统做没做功、先投谁' },
    system: { title: '系统观测', subtitle: '数据库迁移、JVM、连接池与模型版本（只读）' },
    kpi: { title: '目标考核与服务结算', subtitle: '按社区盯依从率、SLA、绑定率与走访完成率，并把服务量折算成对账单' },
    ruleops: { title: '规则运营中心', subtitle: '告警规则启停、表达式试算、版本回滚、灰度开关与 AI 成本' },
    drugs: { title: '药品主数据', subtitle: '维护可运营的药品覆盖层，保存后即时生效，无需发版' },
    modelaudit: { title: '模型影子发布与审计异常', subtitle: '候选模型影子对比后再切流，审计异常自动聚类提示' },
    agentQuality: { title: '智能体质量', subtitle: '轨迹自评：计划覆盖、查证、事实核验、答辩长度与耗时' },
    model: { title: 'AI 模型中心', subtitle: '模型卡、版本与漂移监控，平台侧只读' },
    cloud: { title: '华为云能力中心', subtitle: 'SIS、OCR、内容审核的真实调用与降级状态' },
    device: { title: 'IoT 设备管理', subtitle: '设备台账、事件流水与上报联动模拟' }
  }
  return map[activeSection.value] || map.overview
})

// ==================== 扩展：目标考核 / 结算 / 质量 ====================
function currentMonth() {
  const now = new Date()
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}`
}

const extLoading = ref(false)
const kpiPeriod = ref(currentMonth())
const kpiData = ref({ rows: [], metricLabels: [] })
const kpiTargetDialog = ref(false)
const kpiTargetForm = reactive({ community: '', metric: 'adherence', metricLabel: '', targetValue: 85 })
const settlementMonth = ref(currentMonth())
const settlement = ref({ rows: [], prices: [], total: 0 })
const qualityData = ref({ rows: [], missing: [], elders: 0 })

const shadowRuns = ref([])
const shadowDialog = ref(false)
const shadowForm = reactive({ candidateVersion: '' })
const shadowCandidates = ref([])
const shadowLoading = ref(false)
const anomalyDays = ref(7)
const anomalies = ref({ alerts: [], total: 0 })

async function loadKpi() {
  extLoading.value = true
  try {
    kpiData.value = await getKpiOverview(kpiPeriod.value)
  } catch (error) {
    ElMessage.error(error?.message || 'KPI 加载失败')
  } finally {
    extLoading.value = false
  }
}

function openKpiTarget(row, metricKey) {
  const metric = row.metrics?.[metricKey]
  const label = kpiData.value.metricLabels?.find((item) => item.key === metricKey)?.label || metricKey
  kpiTargetForm.community = row.community
  kpiTargetForm.metric = metricKey === 'familyBind' ? 'family_bind'
    : metricKey === 'visitDone' ? 'visit_done' : metricKey
  kpiTargetForm.metricLabel = label
  kpiTargetForm.targetValue = metric?.target ?? 85
  kpiTargetDialog.value = true
}

async function submitKpiTarget() {
  try {
    await saveKpiTarget({ ...kpiTargetForm, period: kpiPeriod.value })
    ElMessage.success('目标已更新')
    kpiTargetDialog.value = false
    await loadKpi()
  } catch (error) {
    ElMessage.error(error?.message || '保存失败')
  }
}

async function loadSettlement() {
  try {
    settlement.value = await getSettlement(settlementMonth.value)
  } catch (error) {
    ElMessage.error(error?.message || '结算数据加载失败')
  }
}

async function editServicePrice(row) {
  try {
    const { value } = await ElMessageBox.prompt(`调整「${row.itemName}」单价（${row.unit}）`, '服务单价', {
      inputValue: String(row.price),
      inputPattern: /^\d+(\.\d{1,2})?$/,
      inputErrorMessage: '请输入合法金额'
    })
    await saveServicePrice({ item: row.item, price: Number(value) })
    ElMessage.success('单价已更新')
    await loadSettlement()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(error?.message || '保存失败')
    }
  }
}

async function loadQualityData() {
  try {
    qualityData.value = await getDataQuality()
  } catch (error) {
    ElMessage.error(error?.message || '数据质量加载失败')
  }
}


// ==================== 扩展：模型影子与审计异常 ====================
async function loadShadowRuns() {
  try {
    shadowRuns.value = await getShadowRuns()
  } catch (error) {
    ElMessage.error(error?.message || '影子记录加载失败')
  }
}

async function openShadowDialog() {
  shadowForm.candidateVersion = ''
  try {
    shadowCandidates.value = await getModelVersions()
    const candidate = shadowCandidates.value.find((item) => item.status !== 'active') || shadowCandidates.value[0]
    shadowForm.candidateVersion = candidate?.version ?? ''
    shadowDialog.value = true
  } catch (error) {
    ElMessage.error(error?.message || '模型版本加载失败')
  }
}

async function submitShadow() {
  if (!shadowForm.candidateVersion) {
    ElMessage.warning('请选择候选模型版本')
    return
  }
  shadowLoading.value = true
  try {
    const data = await runShadow(shadowForm.candidateVersion)
    ElMessage.success(`影子对比完成：一致率 ${data.agreeRate}%`)
    shadowDialog.value = false
    await loadShadowRuns()
  } catch (error) {
    ElMessage.error(error?.message || '影子对比失败')
  } finally {
    shadowLoading.value = false
  }
}

async function loadAnomalies() {
  try {
    anomalies.value = await getAuditAnomalies(anomalyDays.value)
  } catch (error) {
    ElMessage.error(error?.message || '审计异常加载失败')
  }
}

function formatMoney(value) {
  return `¥${Number(value ?? 0).toFixed(2)}`
}

function metricTagType(status) {
  return status === 'good' ? 'success' : status === 'warn' ? 'warning' : status === 'bad' ? 'danger' : 'info'
}

// 干预效果看板派生数据
const effectDid = computed(() => effect.value.did || {})
const effectEstimate = computed(() => effectDid.value.did || {})
const effectArms = computed(() => effectDid.value.arms || {})
const effectPsm = computed(() => effectDid.value.psm || {})

// 区域驾驶舱派生数据
const cockpitOverview = computed(() => cockpit.value.overview || {})
const cockpitBands = computed(() => cockpit.value.riskBands || [])
const cockpitCommunities = computed(() => cockpit.value.communities || [])
const cockpitBandTotal = computed(() => cockpitBands.value.reduce((sum, band) => sum + (band.count || 0), 0))

// 质量治理派生数据
const qualitySummary = computed(() => quality.value.summary || {})
const qualityConfirm = computed(() => quality.value.confirm || {})
const qualityVisit = computed(() => quality.value.visit || {})
// 上期结转：窗口之前创建、至今未结的单子，窗口内看不见但是超时主因
const qualityCarried = computed(() => quality.value.carriedOver || {})
const qualitySuggestions = computed(() => quality.value.suggestions || [])

// 质量趋势：按创建周分批，回答"整改有没有用"
const qualityTrend = ref({})
const qualityTrendWeeks = ref(12)
const trendBuckets = computed(() => qualityTrend.value.buckets || [])
const trendVerdict = computed(() => qualityTrend.value.verdict || {})
// 柱长按超时率，最长的撑满；全部为 0 时给个最小宽度，否则图上什么都看不见
const trendMaxRate = computed(() => {
  const rates = trendBuckets.value.map((bucket) => bucket.overdueRate || 0)
  return Math.max(1, ...rates)
})
function trendBarWidth(bucket) {
  if (bucket.overdueRate == null) return '0%'
  return Math.max(2, (bucket.overdueRate / trendMaxRate.value) * 100) + '%'
}

// 资源配置派生数据
const resourceSummary = computed(() => resource.value.summary || {})
const resourceRows = computed(() => resource.value.communities || [])
const resourceTransfers = computed(() => resource.value.transfers || [])
const resourceAdvices = computed(() => resource.value.advices || [])
const resourceParams = computed(() => resource.value.params || {})
const resourceNotes = computed(() => resource.value.notes || [])

/** 负荷率条：超过 100% 表示现有编制撑不住，条本身封顶到 100% 再单独标红 */
function loadBarWidth(rate) {
  if (rate == null) return 0
  return Math.min(100, Math.max(2, Math.round(rate)))
}

/** 配备状态的标签色：缺编红、偏紧黄、匹配绿、富余灰 */
function gapTagType(tone) {
  return { high: 'danger', medium: 'warning', ok: 'success', idle: 'info' }[tone] || 'info'
}

/** 依从率：null 表示还没有明确结果，不能显示成 0% */
function rateText(value) {
  return value == null ? '暂无数据' : `${value}%`
}

/** 分档颜色的语义：越靠前越需要人管 */
function bandTone(index) {
  return ['danger', 'warn', 'notice', 'calm'][index] || 'calm'
}

function suggestionTone(level) {
  return level === 'high' ? 'danger' : level === 'medium' ? 'warn' : 'calm'
}
const effectUplift = computed(() => effect.value.uplift || {})
const effectUpliftItems = computed(() => effectUplift.value.items || [])
const effectByCommunity = computed(() => effect.value.byCommunity || [])
const effectSource = computed(() => effectUplift.value.effectSource || effectUplift.value.method || '—')

const adminDateText = computed(() => {
  const now = new Date()
  const week = ['周日', '周一', '周二', '周三', '周四', '周五', '周六'][now.getDay()]
  return `${now.getFullYear()}/${now.getMonth() + 1}/${now.getDate()} · ${week}`
})

const adminHeroChips = computed(() => {
  // 首屏还没拿到数据时不要先抛「数据库异常」，避免误报
  if (showOverviewSkeleton.value) return [{ text: '状态检测中…', tone: '' }]
  return [
    {
      text: overview.value.dbOk ? '服务运行正常' : '数据库连接异常',
      tone: overview.value.dbOk ? 'ok' : 'danger'
    },
    { text: `数据库版本 V${overview.value.flywayVersion || '—'}`, tone: '' },
    { text: `风险模型 ${overview.value.modelVersion || '—'}`, tone: '' }
  ]
})

const adminSecondaryCards = computed(() => statCards.value.filter((card) => !card.core))

const recentAudits = computed(() => audits.value.slice(0, 6))

// ==================== 运营概览：首屏仪表盘 ====================
const adminCoreCards = computed(() => statCards.value.filter((card) => card.core))

const trendTotals = computed(() =>
  trend.value.reduce(
    (acc, point) => ({
      created: acc.created + (point.created || 0),
      finished: acc.finished + (point.finished || 0),
      audits: acc.audits + (point.audits || 0)
    }),
    { created: 0, finished: 0, audits: 0 }
  )
)

// 点击趋势柱：弹出当日工单 / 审计明细
const trendDayVisible = ref(false)
const trendDay = ref(null)

function openTrendDay(point) {
  if (!point) return
  trendDay.value = point
  trendDayVisible.value = true
}

const trendDayFinishRate = computed(() => {
  const point = trendDay.value
  if (!point || !point.created) return '—'
  return Math.round(((point.finished || 0) / point.created) * 100)
})

const trendDayShare = computed(() => {
  const point = trendDay.value
  if (!point || !trendTotals.value.created) return '—'
  return Math.round(((point.created || 0) / trendTotals.value.created) * 100)
})

const topCommunities = computed(() =>
  [...communities.value].sort((a, b) => (b.orders || 0) - (a.orders || 0)).slice(0, 5)
)

const communityMaxOrders = computed(() =>
  Math.max(1, ...topCommunities.value.map((item) => item.orders || 0))
)

const greeting = computed(() => {
  const hour = new Date().getHours()
  if (hour < 6) return '夜深了'
  if (hour < 12) return '早上好'
  if (hour < 14) return '中午好'
  if (hour < 18) return '下午好'
  return '晚上好'
})

// 这些模块内部自带标题与操作区，外层的模块头会重复，直接省略
const embeddedSections = ['notify', 'cases', 'agentQuality', 'drugs', 'model', 'cloud', 'device']

function openCreate() {
  Object.assign(createForm, {
    username: '',
    realName: '',
    role: 'grid',
    community: staffQuery.community || '朝阳社区',
    phone: '',
    password: 'Aa123456'
  })
  createVisible.value = true
}

async function submitCreate() {
  if (createForm.username.trim().length < 3) {
    ElMessage.warning('账号至少 3 个字符')
    return
  }
  if (!createForm.realName.trim() || !createForm.community.trim()) {
    ElMessage.warning('请填写姓名和所属社区')
    return
  }
  createLoading.value = true
  try {
    const body = await createAdminStaff({ ...createForm })
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '新增失败')
      return
    }
    ElMessage.success('已新增社区人员账号')
    createVisible.value = false
    await Promise.all([loadStaff(), loadOverview()])
  } catch {
    // 拦截器已提示
  } finally {
    createLoading.value = false
  }
}

function openEdit(row) {
  Object.assign(editForm, {
    id: row.id,
    username: row.username,
    realName: row.realName,
    role: row.role === 'doctor' ? 'doctor' : 'grid',
    community: row.community || '',
    phone: row.phone || ''
  })
  editVisible.value = true
}

async function submitEdit() {
  if (!editForm.realName.trim() || !editForm.community.trim()) {
    ElMessage.warning('请填写姓名和所属社区')
    return
  }
  editLoading.value = true
  try {
    const body = await updateAdminStaff(editForm.id, {
      realName: editForm.realName,
      role: editForm.role,
      community: editForm.community,
      phone: editForm.phone
    })
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '保存失败')
      return
    }
    ElMessage.success('已保存')
    editVisible.value = false
    await loadStaff()
  } catch {
    // 拦截器已提示
  } finally {
    editLoading.value = false
  }
}

async function toggleStatus(row) {
  if (row.status === 1) {
    if (row.unfinishedOrders > 0) {
      openOffboard(row)
      return
    }
    try {
      await ElMessageBox.confirm(
        `停用后「${row.realName}」将立即无法登录社区工作台，确定停用吗？`,
        '停用账号',
        { type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
    await applyStatus(row.id, 0)
    return
  }
  await applyStatus(row.id, 1)
}

async function applyStatus(id, status) {
  try {
    const body = await updateStaffStatus(id, status)
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '操作失败')
      return
    }
    ElMessage.success(status === 1 ? '已启用' : '已停用')
    await Promise.all([loadStaff(), loadOverview()])
  } catch {
    // 拦截器已提示
  }
}

async function batchStatus(status) {
  if (!selectedStaff.value.length) {
    ElMessage.warning('请先勾选人员')
    return
  }
  try {
    await ElMessageBox.confirm(
      status === 0
        ? `将停用 ${selectedStaff.value.length} 个账号。若名下有未完成工单，请先单独办理离职交接。`
        : `将启用 ${selectedStaff.value.length} 个账号，确定继续吗？`,
      status === 0 ? '批量停用' : '批量启用',
      { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    const body = await batchStaffStatus(selectedStaff.value.map((row) => row.id), status)
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '操作失败')
      return
    }
    ElMessage.success(`已处理 ${body.data?.affected ?? 0} 个账号`)
    await Promise.all([loadStaff(), loadOverview()])
  } catch {
    // 拦截器已提示
  }
}

function openReset(row) {
  resetTarget.value = row
  resetForm.password = ''
  resetForm.confirm = ''
  resetVisible.value = true
}

async function submitReset() {
  if (resetForm.password.length < 8) {
    ElMessage.warning('密码至少 8 位')
    return
  }
  if (resetForm.password !== resetForm.confirm) {
    ElMessage.warning('两次输入的密码不一致')
    return
  }
  resetLoading.value = true
  try {
    const body = await resetStaffPassword(resetTarget.value.id, resetForm.password)
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '重置失败')
      return
    }
    ElMessage.success('密码已重置，请通知本人')
    resetVisible.value = false
  } catch {
    // 拦截器已提示
  } finally {
    resetLoading.value = false
  }
}

async function openOffboard(row) {
  offboardTarget.value = row
  offboardTo.value = null
  offboardVisible.value = true
  try {
    const all = await getAdminStaff({ status: 1 })
    offboardOptions.value = all.filter(
      (item) => item.community === row.community && item.id !== row.id
    )
  } catch {
    offboardOptions.value = []
  }
}

async function submitOffboard() {
  if (!offboardTo.value) {
    ElMessage.warning('请选择接收人')
    return
  }
  offboardLoading.value = true
  try {
    const body = await offboardStaff(offboardTarget.value.id, offboardTo.value)
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '离职交接失败')
      return
    }
    ElMessage.success(`已停用账号，并转派 ${body.data?.movedOrders ?? 0} 张未完成工单`)
    offboardVisible.value = false
    await Promise.all([loadStaff(), loadOverview()])
  } catch {
    // 拦截器已提示
  } finally {
    offboardLoading.value = false
  }
}

function openPassword() {
  passwordForm.oldPassword = ''
  passwordForm.newPassword = ''
  passwordForm.confirm = ''
  passwordVisible.value = true
}

async function submitPassword() {
  if (passwordForm.newPassword.length < 8) {
    ElMessage.warning('新密码至少 8 位')
    return
  }
  if (passwordForm.newPassword !== passwordForm.confirm) {
    ElMessage.warning('两次输入的新密码不一致')
    return
  }
  passwordLoading.value = true
  try {
    const body = await changeAdminPassword(passwordForm.oldPassword, passwordForm.newPassword)
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '修改失败')
      return
    }
    ElMessage.success('密码已修改，请牢记新密码')
    passwordVisible.value = false
  } catch {
    // 拦截器已提示
  } finally {
    passwordLoading.value = false
  }
}

function exportCsv(filename, headers, rows) {
  const escape = (value) => `"${String(value ?? '').replace(/"/g, '""')}"`
  const lines = [headers.map(escape).join(',')]
  rows.forEach((row) => lines.push(row.map(escape).join(',')))
  const blob = new Blob([`\uFEFF${lines.join('\n')}`], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  link.click()
  URL.revokeObjectURL(url)
}

function exportStaff() {
  if (!staff.value.length) {
    ElMessage.warning('当前没有可导出的数据')
    return
  }
  exportCsv(
    `社区人员_${new Date().toISOString().slice(0, 10)}.csv`,
    ['姓名', '账号', '角色', '社区', '电话', '状态', '未完成工单', '近7天完成', '最后登录'],
    staff.value.map((row) => [
      row.realName,
      row.username,
      row.roleLabel,
      row.community,
      row.phone,
      row.status === 1 ? '启用' : '停用',
      row.unfinishedOrders,
      row.handled7d,
      row.lastLoginAt || '未登录'
    ])
  )
}

function exportAudit() {
  if (!audits.value.length) {
    ElMessage.warning('当前页没有可导出的记录')
    return
  }
  exportCsv(
    `审计日志_${new Date().toISOString().slice(0, 10)}.csv`,
    ['时间', '操作人', '角色', '动作', '对象', '详情', 'IP'],
    audits.value.map((row) => [
      row.createTime,
      row.username,
      roleLabels[row.role] || row.role,
      actionText(row.action),
      targetText(row.targetType),
      row.detail,
      row.ip
    ])
  )
}

function isRiskAction(action = '') {
  return (
    action.includes('reset-password') ||
    action.includes('disable') ||
    action.includes('offboard') ||
    action.includes('password.change') ||
    action.includes('photo')
  )
}

function auditRowClass({ row }) {
  return isRiskAction(row.action) ? 'risk-row' : ''
}

function barHeight(value) {
  return `${Math.max(2, Math.round(((value || 0) / trendMax.value) * 100))}%`
}

function logout() {
  clearAdminAuth()
  router.replace('/admin/login')
}

onMounted(() => {
  loadOverview()
  loadAudits()
  loadAnalysis()
  window.addEventListener('keydown', handleGlobalKeydown)
})
</script>

<template>
  <div class="admin-shell" :class="{ 'side-collapsed': sideCollapsed, 'nav-open': mobileNavOpen }">
    <aside class="admin-side">
      <div class="side-brand">
        <div class="side-logo">管</div>
        <div class="side-brand-text">
          <div class="side-title">灵犀守护</div>
          <div class="side-sub">SYSTEM CONSOLE</div>
        </div>
        <button type="button" class="side-close" aria-label="关闭导航" @click="closeMobileNav">
          <el-icon><Close /></el-icon>
        </button>
      </div>

      <nav class="side-nav">
        <template v-for="group in navGroups" :key="group.title">
          <div class="nav-group-title">{{ group.title }}</div>
          <button
            v-for="item in group.items"
            :key="item.name"
            type="button"
            class="nav-item"
            :class="{ active: activeSection === item.name }"
            :title="item.label"
            @click="switchSection(item.name)"
          >
            <el-icon><component :is="item.icon" /></el-icon>
            <span>{{ item.label }}</span>
          </button>
        </template>
      </nav>

      <div class="side-footer">
        <div class="side-user">
          <span class="side-avatar">{{ (admin.realName || admin.username || '管').slice(0, 1) }}</span>
          <div class="side-user-text">
            <div class="side-user-name">{{ admin.realName || admin.username || '管理员' }}</div>
            <div class="side-user-role">系统管理员</div>
          </div>
        </div>
        <button type="button" class="side-logout" title="退出登录" @click="logout">
          <el-icon><SwitchButton /></el-icon>
          <span>退出登录</span>
        </button>
      </div>
    </aside>
    <div v-if="mobileNavOpen" class="side-mask" @click="closeMobileNav"></div>

    <div class="admin-main">
      <header class="admin-topbar">
        <div class="topbar-left">
          <button
            type="button"
            class="topbar-menu"
            aria-label="切换侧栏导航"
            title="切换侧栏导航"
            @click="toggleSidebar"
          >
            <el-icon class="menu-icon-desktop"><Expand v-if="sideCollapsed" /><Fold v-else /></el-icon>
            <el-icon class="menu-icon-mobile"><Menu /></el-icon>
          </button>
          <div class="topbar-crumb">
            <span class="crumb-eyebrow">SYSTEM CONSOLE</span>
            <span class="crumb-title">{{ sectionMeta.title }}</span>
          </div>
        </div>
        <div class="topbar-search" :class="{ focused: navSearchOpen }">
          <el-icon class="search-icon"><Search /></el-icon>
          <input
            ref="navSearchInput"
            v-model="navSearch"
            class="search-input"
            type="text"
            role="combobox"
            :aria-expanded="navSearchOpen"
            aria-controls="nav-search-list"
            aria-autocomplete="list"
            :aria-activedescendant="
              navActiveIndex >= 0
                ? `nav-search-opt-${navActiveIndex}`
                : undefined
            "
            placeholder="搜索功能，如 人员 / 审计 / 模型"
            aria-label="搜索管理功能"
            @focus="navSearchOpen = true"
            @input="navSearchOpen = true"
            @keydown="handleSearchKeydown"
            @blur="navSearchOpen = false"
          />
          <kbd class="search-kbd">Ctrl K</kbd>
          <transition name="search-drop">
            <div
              v-if="navSearchOpen && (navSearch.trim() || recentNavItems.length)"
              id="nav-search-list"
              class="search-panel"
              role="listbox"
              aria-label="功能搜索结果"
            >
              <template v-if="navSearch.trim()">
                <button
                  v-for="(item, index) in navSearchResults"
                  :id="`nav-search-opt-${index}`"
                  :key="item.name"
                  type="button"
                  class="search-result"
                  :class="{ active: index === navActiveIndex }"
                  role="option"
                  :aria-selected="index === navActiveIndex"
                  @mouseenter="navActiveIndex = index"
                  @mousedown.prevent="jumpToSection(item.name)"
                >
                  <el-icon><component :is="item.icon" /></el-icon>
                  <span>{{ item.label }}</span>
                  <em>{{ item.group }}</em>
                </button>
                <div v-if="!navSearchResults.length" class="search-empty">没有匹配的功能</div>
              </template>
              <template v-else>
                <div class="search-recent-title">最近访问</div>
                <button
                  v-for="(item, index) in recentNavItems"
                  :id="`nav-search-opt-${index}`"
                  :key="item.name"
                  type="button"
                  class="search-result"
                  :class="{ active: index === navActiveIndex }"
                  role="option"
                  :aria-selected="index === navActiveIndex"
                  @mouseenter="navActiveIndex = index"
                  @mousedown.prevent="jumpToSection(item.name)"
                >
                  <el-icon><component :is="item.icon" /></el-icon>
                  <span>{{ item.label }}</span>
                  <em>{{ item.group }}</em>
                </button>
              </template>
            </div>
          </transition>
        </div>
        <div class="topbar-right">
          <button
            type="button"
            class="env-chip env-chip-btn"
            :class="{ bad: !showOverviewSkeleton && overview.dbOk === false }"
            title="查看系统规则"
            @click="switchSection('system')"
          >
            <i class="env-dot"></i>{{
              showOverviewSkeleton ? '状态检测中' : overview.dbOk ? '数据库正常' : '数据库异常'
            }}
          </button>
          <button type="button" class="env-chip env-chip-btn" title="查看系统规则" @click="switchSection('system')">
            版本 V{{ overview.flywayVersion || '—' }}
          </button>
          <button type="button" class="env-chip env-chip-btn" title="查看模型审计" @click="switchSection('modelaudit')">
            模型 AUC {{ overview.modelAuc || '—' }}
          </button>
          <button
            type="button"
            class="topbar-bell"
            title="预警与提示"
            aria-label="预警与提示"
            @click="switchSection('overview')"
          >
            <el-icon><Bell /></el-icon>
            <i v-if="overview.alerts?.length" class="bell-badge">{{ overview.alerts.length }}</i>
          </button>
          <button type="button" class="topbar-link" title="修改密码" @click="openPassword">
            <span class="link-label">修改密码</span>
            <el-icon class="link-icon"><Lock /></el-icon>
          </button>
          <div class="topbar-user" :title="admin.realName || admin.username || '管理员'">
            <span class="tu-avatar">{{ (admin.realName || admin.username || '管').slice(0, 1) }}</span>
            <div class="tu-text">
              <b>{{ admin.realName || admin.username || '管理员' }}</b>
              <em>系统管理员</em>
            </div>
          </div>
        </div>
      </header>

      <main class="admin-body">
        <template v-if="activeSection === 'overview'">
          <section class="ov-hero">
            <div class="ov-hero-grid"></div>
            <div class="ov-hero-glow glow-a"></div>
            <div class="ov-hero-glow glow-b"></div>
            <div class="ov-hero-main">
              <div class="ov-eyebrow">
                <span class="live-dot"></span>
                SYSTEM OVERVIEW
                <em>{{ adminDateText }}</em>
              </div>
              <h1>{{ greeting }}，{{ admin.realName || admin.username || '管理员' }}</h1>
              <p>
                当前在册 {{ overview.elders ?? '—' }} 位老人、{{ overview.staff ?? '—' }} 个社区账号；
                今日新建工单 {{ overview.ordersToday ?? '—' }} 单，待处置 {{ overview.ordersPending ?? '—' }} 单。
              </p>
              <div class="ov-chips">
                <span
                  v-for="(chip, index) in adminHeroChips"
                  :key="index"
                  class="ov-chip"
                  :class="chip.tone"
                >
                  {{ chip.text }}
                </span>
              </div>
              <div class="ov-hero-actions">
                <button type="button" class="ov-btn primary" @click="refreshCurrent">刷新数据</button>
                <button type="button" class="ov-btn" @click="switchSection('cockpit')">
                  查看区域驾驶舱
                </button>
              </div>
            </div>
            <aside
              class="ov-spot is-clickable"
              role="button"
              tabindex="0"
              title="查看运营分析"
              @click="switchSection('analysis')"
              @keydown.enter.prevent="switchSection('analysis')"
            >
              <div class="ov-spot-head">
                <span>近 7 天新建工单</span>
                <b>{{ trendTotals.created }}</b>
              </div>
              <div class="ov-spark">
                <span v-for="point in trend" :key="point.date" class="ov-spark-col" :title="`${point.date} · ${point.created} 单`">
                  <i :style="{ height: barHeight(point.created) }"></i>
                </span>
                <div v-if="!trend.length" class="ov-spark-empty">暂无趋势数据</div>
              </div>
              <div class="ov-spot-foot">
                <span><i class="sdot done"></i>已完成 {{ trendTotals.finished }}</span>
                <span><i class="sdot audit"></i>审计 {{ trendTotals.audits }}</span>
              </div>
            </aside>
          </section>

          <section class="kpi-grid">
            <article
              v-for="card in adminCoreCards"
              :key="card.label"
              class="kpi-card"
              :class="[card.tone, { 'is-clickable': card.section }]"
              :role="card.section ? 'button' : undefined"
              :tabindex="card.section ? 0 : undefined"
              :title="card.section ? `查看${card.target || card.label}` : undefined"
              @click="card.section && switchSection(card.section)"
              @keydown.enter.prevent="card.section && switchSection(card.section)"
              @keydown.space.prevent="card.section && switchSection(card.section)"
            >
              <span v-if="card.section" class="kpi-go" aria-hidden="true">查看 →</span>
              <div class="kpi-head">
                <span class="kpi-icon">
                  <el-icon><component :is="card.icon" /></el-icon>
                </span>
                <span class="kpi-label">{{ card.label }}</span>
              </div>
              <div class="kpi-value" :class="{ skeleton: showOverviewSkeleton }">
                {{ showOverviewSkeleton ? '' : formatCount(card.value) }}
              </div>
              <div class="kpi-hint" :class="{ skeleton: showOverviewSkeleton }">
                {{ showOverviewSkeleton ? '' : card.hint }}
              </div>
            </article>
          </section>

          <section class="kpi-strip">
            <article
              v-for="card in adminSecondaryCards"
              :key="card.label"
              class="kpi-mini"
              :class="{ 'is-clickable': card.section }"
              :role="card.section ? 'button' : undefined"
              :tabindex="card.section ? 0 : undefined"
              :title="card.section ? `查看${card.target || card.label}` : card.hint"
              @click="card.section && switchSection(card.section)"
              @keydown.enter.prevent="card.section && switchSection(card.section)"
              @keydown.space.prevent="card.section && switchSection(card.section)"
            >
              <span class="kpi-mini-icon" :class="card.tone">
                <el-icon><component :is="card.icon" /></el-icon>
              </span>
              <div class="kpi-mini-main">
                <span class="kpi-mini-label">{{ card.label }}</span>
                <b class="kpi-mini-value" :class="{ skeleton: showOverviewSkeleton }">
                  {{ showOverviewSkeleton ? '' : formatCount(card.value) }}
                </b>
              </div>
            </article>
          </section>

          <div class="ov-grid">
            <section class="panel ov-panel ov-trend">
              <header class="ov-panel-head">
                <div>
                  <h3>运营趋势</h3>
                  <p>近 7 天工单与审计量走势，点击柱子查看当日明细</p>
                </div>
                <div class="ov-legend">
                  <span class="legend"><i class="legend-dot created"></i>新建</span>
                  <span class="legend"><i class="legend-dot finished"></i>完成</span>
                  <span class="legend"><i class="legend-dot audits"></i>审计</span>
                </div>
              </header>
              <AdminTrendChart :data="trend" :height="200" @select="openTrendDay" />
            </section>

            <section class="panel ov-panel ov-rank">
              <header class="ov-panel-head">
                <div>
                  <h3>社区协同</h3>
                  <p>按工单量排序，完成率越低越需要关注</p>
                </div>
                <button type="button" class="ov-link" @click="switchSection('analysis')">查看全部</button>
              </header>
              <ul v-if="topCommunities.length" class="rank-list">
                <li
                  v-for="(item, index) in topCommunities"
                  :key="item.community"
                  class="rank-item is-clickable"
                  role="button"
                  tabindex="0"
                  :title="`查看 ${item.community} 的老人风险名单`"
                  @click="openCommunityDrill(item.community)"
                  @keydown.enter.prevent="openCommunityDrill(item.community)"
                >
                  <span class="rank-no" :class="{ top: index < 3 }">{{ index + 1 }}</span>
                  <div class="rank-main">
                    <div class="rank-line">
                      <span class="rank-name">{{ item.community }}</span>
                      <span class="rank-meta">{{ item.elders }} 位老人 · {{ item.orders }} 单</span>
                    </div>
                    <div class="rank-bar">
                      <i :style="{ width: Math.max(4, ((item.orders || 0) / communityMaxOrders) * 100) + '%' }"></i>
                    </div>
                  </div>
                  <span class="rank-rate" :class="{ low: (item.finishRate || 0) < 85 }">
                    {{ item.finishRate == null ? '—' : item.finishRate + '%' }}
                  </span>
                </li>
              </ul>
              <div v-else class="ov-empty">暂无社区数据</div>
            </section>
          </div>

          <div class="ov-grid lower">
            <section class="panel ov-panel">
              <header class="ov-panel-head">
                <div>
                  <h3>最新审计动态</h3>
                  <p>敏感操作实时留痕，只展示最近 6 条</p>
                </div>
                <button type="button" class="ov-link" @click="switchSection('audit')">进入审计</button>
              </header>
              <ul v-if="recentAudits.length" class="audit-feed">
                <li
                  v-for="(row, index) in recentAudits"
                  :key="index"
                  class="audit-feed-item is-clickable"
                  role="button"
                  tabindex="0"
                  title="查看审计详情"
                  @click="auditDetail = row"
                  @keydown.enter.prevent="auditDetail = row"
                >
                  <span class="audit-feed-dot" :class="{ risk: isRiskAction(row.action) }"></span>
                  <div class="audit-feed-main">
                    <div class="audit-feed-title">
                      <b>{{ row.username }}</b>
                      <span>{{ actionText(row.action) }}</span>
                    </div>
                    <p>{{ row.detail || '—' }}</p>
                  </div>
                  <time :title="row.createTime">{{ relativeTime(row.createTime) }}</time>
                </li>
              </ul>
              <div v-else class="ov-empty">暂无审计记录</div>
            </section>

            <section class="panel ov-panel ov-alert-panel">
              <header class="ov-panel-head">
                <div>
                  <h3>预警与提示</h3>
                  <p>系统自动识别的高优事项</p>
                </div>
              </header>
              <div v-if="overview.alerts?.length" class="ov-alert-list">
                <div
                  v-for="(item, index) in overview.alerts"
                  :key="index"
                  class="alert-item is-clickable"
                  :class="item.level"
                  role="button"
                  tabindex="0"
                  :title="`去${alertAction(item.text).label.replace('去', '')}处理`"
                  @click="switchSection(alertAction(item.text).section)"
                  @keydown.enter.prevent="switchSection(alertAction(item.text).section)"
                >
                  <span class="alert-dot"></span>
                  <span class="alert-text">{{ item.text }}</span>
                  <button
                    type="button"
                    class="alert-action"
                    @click.stop="switchSection(alertAction(item.text).section)"
                  >
                    {{ alertAction(item.text).label }} →
                  </button>
                </div>
              </div>
              <div v-else class="ov-empty">当前没有需要处理的预警</div>
            </section>
          </div>
        </template>

        <template v-else>
          <header v-if="!embeddedSections.includes(activeSection)" class="module-head">
            <div>
              <h2>{{ sectionMeta.title }}</h2>
              <p>{{ sectionMeta.subtitle }}</p>
            </div>
            <div class="module-actions">
              <el-button
                v-if="['cockpit', 'quality', 'resource', 'staff', 'audit', 'analysis', 'effect', 'system', 'kpi', 'ruleops', 'modelaudit'].includes(activeSection)"
                @click="refreshCurrent"
              >
                刷新数据
              </el-button>
              <el-button v-if="activeSection === 'staff'" type="primary" @click="openCreate">
                新增人员
              </el-button>
            </div>
          </header>

          <section v-if="activeSection === 'cockpit'" class="panel" v-loading="cockpitLoading">
            <div class="effect-toolbar">
              <span class="muted">观察窗口</span>
              <el-radio-group v-model="cockpitDays" size="small" @change="loadCockpit">
                <el-radio-button :value="7">近 7 天</el-radio-button>
                <el-radio-button :value="14">近 14 天</el-radio-button>
                <el-radio-button :value="30">近 30 天</el-radio-button>
              </el-radio-group>
              <span class="muted effect-toolbar-note">
                {{ cockpitOverview.elders ?? 0 }} 位老人 · {{ cockpitCommunities.length }} 个社区 · 更新于 {{ cockpit.generatedAt || '—' }}
                <template v-if="cockpit.riskCacheSeconds > 0">
                  · 风险分缓存于 {{ cockpit.riskCacheSeconds }} 秒前
                </template>
              </span>
            </div>

            <div class="effect-kpi">
              <div class="effect-kpi-card">
                <span class="effect-kpi-label">在管老人</span>
                <span class="effect-kpi-value">{{ cockpitOverview.elders ?? 0 }}<small>人</small></span>
                <span class="ck-sub">覆盖 {{ cockpitCommunities.length }} 个社区</span>
              </div>
              <div class="effect-kpi-card danger">
                <span class="effect-kpi-label">需重点关注</span>
                <span class="effect-kpi-value">
                  {{ (cockpitOverview.highRisk || 0) + (cockpitOverview.mediumRisk || 0) }}<small>人</small>
                </span>
                <span class="ck-sub">极高 {{ cockpitOverview.highRisk || 0 }} · 中高 {{ cockpitOverview.mediumRisk || 0 }}</span>
              </div>
              <div class="effect-kpi-card">
                <span class="effect-kpi-label">全区依从率</span>
                <span class="effect-kpi-value" :class="{ muted: cockpitOverview.adherence == null }">
                  {{ rateText(cockpitOverview.adherence) }}
                </span>
                <span class="ck-sub">
                  已确认 {{ cockpitOverview.confirmed ?? 0 }} / 已知结果 {{ cockpitOverview.known ?? 0 }} 剂
                </span>
              </div>
              <div class="effect-kpi-card warn">
                <span class="effect-kpi-label">未结工单</span>
                <span class="effect-kpi-value">{{ cockpitOverview.openOrders ?? 0 }}<small>单</small></span>
                <!-- 没有在办工单时超时率是「无从判断」：写 0% 会让这个片区看起来零超时 -->
                <span class="ck-sub">
                  其中超时 {{ cockpitOverview.overdueOrders ?? 0 }} 单 ·
                  {{ cockpitOverview.overdueRate == null
                    ? '当前无在办工单'
                    : '超时率 ' + cockpitOverview.overdueRate + '%' }}
                </span>
              </div>
            </div>

            <div class="risk-band">
              <div class="band-head">
                <span class="band-title">风险分布</span>
                <span class="muted">共 {{ cockpitBandTotal }} 人，按药盒评分阈值分档</span>
              </div>
              <div class="band-bar">
                <div
                  v-for="(band, index) in cockpitBands"
                  :key="band.label"
                  class="band-seg"
                  :class="bandTone(index)"
                  :style="{ width: Math.max(band.ratio || 0, band.count > 0 ? 2 : 0) + '%' }"
                  :title="`${band.label}风险 ${band.count} 人（${band.ratio}%）`"
                ></div>
                <div v-if="!cockpitBandTotal" class="band-empty">暂无风险数据</div>
              </div>
              <div class="band-legend">
                <span v-for="(band, index) in cockpitBands" :key="band.label" class="legend-item">
                  <i class="legend-dot" :class="bandTone(index)"></i>
                  {{ band.label }} {{ band.count }} 人 · {{ band.ratio }}%
                </span>
              </div>
            </div>

            <el-table
              v-if="!narrowViewport"
              :data="cockpitCommunities"
              size="small"
              class="community-table is-clickable-table"
              row-key="community"
              :row-class-name="communityRowClass"
              empty-text="暂无社区数据"
              @row-click="(row) => drillCommunity(row.community)"
            >
              <el-table-column prop="community" label="社区" min-width="130" />
              <el-table-column prop="elders" label="老人" width="80" align="right" />
              <el-table-column label="在岗" width="110" align="right">
                <template #default="{ row }">
                  {{ row.staff ?? 0 }}
                  <span v-if="(row.adminStaff || 0) > 0" class="muted">（管理 {{ row.adminStaff }}）</span>
                </template>
              </el-table-column>
              <el-table-column label="需关注" width="96" align="right">
                <template #default="{ row }">
                  <!-- 与上方 KPI 同口径：需关注 = 极高 + 中高；只列极高会让「5 位中高」的社区显示成 0 -->
                  <span
                    :class="{ 'text-danger': row.highRisk > 0 }"
                    :title="`极高 ${row.highRisk || 0} 人 · 中高 ${row.mediumRisk || 0} 人`"
                  >{{ (row.highRisk || 0) + (row.mediumRisk || 0) }}</span>
                </template>
              </el-table-column>
              <el-table-column label="平均风险" width="100" align="right">
                <template #default="{ row }">{{ row.avgScore }}</template>
              </el-table-column>
              <el-table-column label="依从率" width="110" align="right">
                <template #default="{ row }">
                  <span :class="{ 'text-muted': row.adherence == null }">{{ rateText(row.adherence) }}</span>
                </template>
              </el-table-column>
              <el-table-column label="未结 / 超时" width="120" align="right">
                <template #default="{ row }">
                  {{ row.openOrders }} /
                  <span :class="{ 'text-danger': row.overdueOrders > 0 }">{{ row.overdueOrders }}</span>
                </template>
              </el-table-column>
              <el-table-column label="设备在线" width="110" align="right">
                <template #default="{ row }">
                  <span :class="{ 'text-muted': row.deviceOnlineRate == null }">
                    {{ row.deviceOnlineRate == null ? '—' : row.deviceOnlineRate + '%' }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column prop="staff" label="人员" width="80" align="right" />
              <el-table-column label="" width="90" align="right">
                <template #default="{ row }">
                  <el-button link type="primary" @click.stop="drillCommunity(row.community)">下钻</el-button>
                </template>
              </el-table-column>
            </el-table>

            <div v-else class="admin-mobile-cards">
              <AdminMobileCard
                v-for="row in cockpitCommunities"
                :key="row.community"
                clickable
                @click="drillCommunity(row.community)"
              >
                <div class="mc-head">
                  <b class="mc-action">{{ row.community }}</b>
                  <span class="mc-time">{{ row.elders ?? 0 }} 位老人</span>
                </div>
                <div class="mc-meta">
                  <span>
                    <em>在岗</em>{{ row.staff ?? 0 }}
                    <template v-if="row.adminStaff">（管理 {{ row.adminStaff }}）</template>
                  </span>
                  <span>
                    <em>需关注</em>
                    <b :class="{ 'text-danger': row.highRisk + row.mediumRisk > 0 }">
                      {{ (row.highRisk || 0) + (row.mediumRisk || 0) }}
                    </b>
                  </span>
                  <span><em>依从率</em>{{ rateText(row.adherence) }}</span>
                  <span>
                    <em>未结 / 超时</em>{{ row.openOrders ?? 0 }} /
                    <b :class="{ 'text-danger': row.overdueOrders > 0 }">{{ row.overdueOrders ?? 0 }}</b>
                  </span>
                  <span>
                    <em>设备在线</em>
                    {{ row.deviceOnlineRate == null ? '—' : row.deviceOnlineRate + '%' }}
                  </span>
                </div>
                <div class="mc-actions">
                  <el-button size="small" @click.stop="drillCommunity(row.community)">查看风险名单</el-button>
                </div>
              </AdminMobileCard>
              <div v-if="!cockpitCommunities.length" class="admin-mobile-empty">暂无社区数据</div>
            </div>

            <div v-if="drillName" class="drill-panel" v-loading="drillLoading">
              <div class="drill-head">
                <div>
                  <h3>{{ drillName }} · 老人风险名单</h3>
                  <p class="muted">按风险分降序，与社区端风险列表同源；依从率无结果显示「暂无数据」</p>
                </div>
                <el-button link @click="closeDrill">收起</el-button>
              </div>
              <el-table
                :data="drill.elders || []"
                size="small"
                max-height="380"
                class="drill-table"
                empty-text="该社区暂无老人档案"
                @row-click="openElderDetail"
              >
                <el-table-column prop="name" label="姓名" width="90" />
                <el-table-column prop="age" label="年龄" width="70" align="right" />
                <el-table-column label="风险" width="130">
                  <template #default="{ row }">
                    <span class="risk-tag" :style="{ color: row.levelColor }">{{ row.score }} · {{ row.level }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="依从率" width="110" align="right">
                  <template #default="{ row }">
                    <span :class="{ 'text-muted': row.adherence == null }">{{ rateText(row.adherence) }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="漏服" width="80" align="right">
                  <template #default="{ row }">
                    <span :class="{ 'text-danger': row.missed > 0 }">{{ row.missed }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="未结工单" width="100" align="right">
                  <template #default="{ row }">
                    <span :class="{ 'text-danger': row.overdueOrders > 0 }">{{ row.openOrders }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="设备在线" width="110" align="right">
                  <template #default="{ row }">{{ row.onlineDevices }} / {{ row.devices }}</template>
                </el-table-column>
                <el-table-column prop="phone" label="联系电话" min-width="130" />
              </el-table>
            </div>

            <ul class="cockpit-note">
              <li v-for="note in cockpit.notes || []" :key="note">{{ note }}</li>
            </ul>
          </section>

          <section v-else-if="activeSection === 'staff'" class="panel">
            <div class="toolbar">
              <el-input
                v-model="staffQuery.keyword"
                placeholder="姓名或账号"
                clearable
                class="filter"
                @keyup.enter="loadStaff"
              />
              <el-input
                v-model="staffQuery.community"
                placeholder="所属社区"
                clearable
                class="filter"
                @keyup.enter="loadStaff"
              />
              <el-select v-model="staffQuery.status" placeholder="账号状态" clearable class="filter narrow">
                <el-option label="启用" :value="1" />
                <el-option label="停用" :value="0" />
              </el-select>
              <el-button type="primary" @click="loadStaff">查询</el-button>
              <el-button @click="resetStaffQuery">重置</el-button>
              <span class="spacer"></span>
              <el-button :disabled="!selectedStaff.length" @click="batchStatus(1)">批量启用</el-button>
              <el-button :disabled="!selectedStaff.length" type="warning" @click="batchStatus(0)">
                批量停用
              </el-button>
              <el-button @click="exportStaff">导出 CSV</el-button>
            </div>

          <el-table
            v-if="!narrowViewport"
            v-loading="loading"
            :data="staff"
            row-key="id"
            style="width: 100%"
            class="is-clickable-table"
            @selection-change="(rows) => (selectedStaff = rows)"
            @row-click="onStaffRowClick"
          >
            <el-table-column type="selection" width="44" />
            <el-table-column prop="realName" label="姓名" min-width="90" />
            <el-table-column prop="username" label="账号" min-width="100" />
            <el-table-column label="角色" width="100">
              <template #default="{ row }">
                <el-tag :type="row.role === 'doctor' ? 'success' : 'primary'" size="small">
                  {{ row.roleLabel || roleLabels[row.role] || row.role }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="community" label="社区" min-width="100" />
            <el-table-column label="在办/近7天" width="110">
              <template #default="{ row }">
                <span :class="{ warn: row.unfinishedOrders > 0 }">{{ row.unfinishedOrders }}</span>
                <span class="muted"> / {{ row.handled7d }}</span>
              </template>
            </el-table-column>
            <el-table-column label="最后登录" min-width="150">
              <template #default="{ row }">{{ row.lastLoginAt || '从未登录' }}</template>
            </el-table-column>
            <el-table-column label="状态" width="80">
              <template #default="{ row }">
                <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small">
                  {{ row.status === 1 ? '启用' : '停用' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="210" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" @click.stop="openEdit(row)">编辑</el-button>
                <el-button link type="primary" @click.stop="openReset(row)">重置密码</el-button>
                <el-button link :type="row.status === 1 ? 'danger' : 'success'" @click.stop="toggleStatus(row)">
                  {{ row.status === 1 ? (row.unfinishedOrders > 0 ? '离职交接' : '停用') : '启用' }}
                </el-button>
              </template>
            </el-table-column>
          </el-table>

          <div v-else class="admin-mobile-cards" v-loading="loading">
            <AdminMobileCard
              v-for="row in staff"
              :key="row.id"
              clickable
              :off="row.status !== 1"
              @click="openStaffDetail(row)"
            >
              <div class="mc-head">
                <span class="mc-avatar">{{ (row.realName || row.username || '?').slice(0, 1) }}</span>
                <div class="mc-title">
                  <b>{{ row.realName || row.username }}</b>
                  <em>{{ row.username }} · {{ row.roleLabel || roleLabels[row.role] || row.role }}</em>
                </div>
                <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small">
                  {{ row.status === 1 ? '启用' : '停用' }}
                </el-tag>
              </div>
              <div class="mc-meta">
                <span><em>社区</em>{{ row.community || '—' }}</span>
                <span><em>在办 / 近7天</em>{{ row.unfinishedOrders ?? 0 }} / {{ row.handled7d ?? 0 }}</span>
                <span><em>最后登录</em>{{ row.lastLoginAt || '从未登录' }}</span>
              </div>
              <div class="mc-actions">
                <el-button size="small" @click.stop="openEdit(row)">编辑</el-button>
                <el-button size="small" @click.stop="openReset(row)">重置密码</el-button>
                <el-button
                  size="small"
                  :type="row.status === 1 ? 'danger' : 'success'"
                  @click.stop="toggleStatus(row)"
                >
                  {{ row.status === 1 ? (row.unfinishedOrders > 0 ? '离职交接' : '停用') : '启用' }}
                </el-button>
              </div>
            </AdminMobileCard>
            <div v-if="!staff.length" class="admin-mobile-empty">暂无社区人员</div>
          </div>
          </section>

          <section v-else-if="activeSection === 'audit'" class="panel">
          <div class="toolbar">
            <el-input
              v-model="auditQuery.keyword"
              placeholder="账号 / 动作 / 详情关键字"
              clearable
              class="filter wide"
              @keyup.enter="searchAudit"
            />
            <el-select v-model="auditQuery.role" placeholder="操作人角色" clearable class="filter narrow">
              <el-option label="社区人员" value="community" />
              <el-option label="家属" value="family" />
              <el-option label="老人" value="elder" />
              <el-option label="管理员" value="admin" />
            </el-select>
            <el-date-picker
              v-model="auditRange"
              type="daterange"
              value-format="YYYY-MM-DD"
              start-placeholder="开始日期"
              end-placeholder="结束日期"
              class="filter date"
            />
            <el-button type="primary" @click="searchAudit">查询</el-button>
            <el-button @click="resetAuditQuery">重置</el-button>
            <span class="spacer"></span>
            <el-button @click="exportAudit">导出当前页</el-button>
          </div>

          <el-table
            v-if="!narrowViewport"
            v-loading="auditLoading"
            :data="audits"
            style="width: 100%"
            :row-class-name="auditRowClass"
            @row-click="(row) => (auditDetail = row)"
          >
            <el-table-column prop="createTime" label="时间" min-width="155" />
            <el-table-column prop="username" label="操作人" min-width="105" />
            <el-table-column label="角色" width="95">
              <template #default="{ row }">{{ roleLabels[row.role] || row.role || '—' }}</template>
            </el-table-column>
            <el-table-column label="动作" min-width="190">
              <template #default="{ row }">{{ actionText(row.action) }}</template>
            </el-table-column>
            <el-table-column label="对象" min-width="140">
              <template #default="{ row }">{{ targetText(row.targetType) }}</template>
            </el-table-column>
            <el-table-column prop="detail" label="详情" min-width="240" show-overflow-tooltip />
            <el-table-column prop="ip" label="IP" width="125" />
          </el-table>

          <div v-else class="admin-mobile-cards" v-loading="auditLoading">
            <AdminMobileCard
              v-for="(row, index) in audits"
              :key="index"
              clickable
              :risk="isRiskAction(row.action)"
              @click="auditDetail = row"
            >
              <div class="mc-head">
                <b class="mc-action">{{ actionText(row.action) }}</b>
                <time class="mc-time">{{ row.createTime }}</time>
              </div>
              <p class="mc-detail">{{ row.detail || '—' }}</p>
              <div class="mc-meta">
                <span><em>操作人</em>{{ row.username }}（{{ roleLabels[row.role] || row.role }}）</span>
                <span><em>对象</em>{{ targetText(row.targetType) }}</span>
                <span><em>IP</em>{{ row.ip || '—' }}</span>
              </div>
            </AdminMobileCard>
            <div v-if="!audits.length" class="admin-mobile-empty">暂无审计记录</div>
          </div>

          <div class="pager">
            <span class="audit-tip">管理员操作同样留痕，红色行为高风险管理动作</span>
            <el-pagination
              v-model:current-page="auditQuery.page"
              :page-size="auditQuery.size"
              :total="auditTotal"
              layout="total, prev, pager, next"
              background
              @current-change="loadAudits"
            />
          </div>
          </section>

          <section v-else-if="activeSection === 'analysis'" class="panel">
          <div class="toolbar">
            <el-select v-model="analysisDays" class="filter narrow" @change="loadAnalysis">
              <el-option label="近 7 天" :value="7" />
              <el-option label="近 30 天" :value="30" />
            </el-select>
            <span class="legend"><i class="legend-dot created"></i>新建工单</span>
            <span class="legend"><i class="legend-dot finished"></i>完成工单</span>
            <span class="legend"><i class="legend-dot audits"></i>审计量</span>
          </div>

          <AdminTrendChart :data="trend" :height="260" />

          <h3 class="section-title">社区对比（近 {{ analysisDays }} 天）</h3>
          <el-table
            v-if="!narrowViewport"
            :data="communities"
            style="width: 100%"
            class="is-clickable-table"
            row-key="community"
            @row-click="(row) => openCommunityDrill(row.community)"
          >
            <el-table-column prop="community" label="社区" min-width="120" />
            <el-table-column prop="elders" label="老人数" width="90" />
            <el-table-column prop="staff" label="在岗人员" width="100" />
            <el-table-column prop="orders" label="工单量" width="90" />
            <el-table-column prop="finished" label="已完成" width="90" />
            <el-table-column label="完成率" width="100">
              <template #default="{ row }">
                {{ row.finishRate == null ? '—' : row.finishRate + '%' }}
              </template>
            </el-table-column>
            <el-table-column prop="overdue" label="超时未完成" width="110" />
            <el-table-column label="平均响应" min-width="110">
              <template #default="{ row }">{{ row.avgResponseMinutes }} 分钟</template>
            </el-table-column>
            <el-table-column label="" width="90" align="right">
              <template #default="{ row }">
                <el-button link type="primary" @click.stop="openCommunityDrill(row.community)">下钻</el-button>
              </template>
            </el-table-column>
          </el-table>

          <div v-else class="admin-mobile-cards">
            <AdminMobileCard
              v-for="row in communities"
              :key="row.community"
              clickable
              @click="openCommunityDrill(row.community)"
            >
              <div class="mc-head">
                <b class="mc-action">{{ row.community }}</b>
                <el-tag size="small" :type="finishRateTag(row.finishRate)" effect="plain">
                  完成率 {{ row.finishRate == null ? '—' : row.finishRate + '%' }}
                </el-tag>
              </div>
              <div class="mc-meta">
                <span><em>老人</em>{{ row.elders ?? 0 }}</span>
                <span><em>在岗</em>{{ row.staff ?? 0 }}</span>
                <span><em>工单</em>{{ row.orders ?? 0 }} / 完成 {{ row.finished ?? 0 }}</span>
                <span>
                  <em>超时</em>
                  <b :class="{ 'text-danger': row.overdue > 0 }">{{ row.overdue ?? 0 }}</b>
                </span>
                <span><em>平均响应</em>{{ row.avgResponseMinutes ?? '—' }} 分钟</span>
              </div>
              <div class="mc-actions">
                <el-button size="small" @click.stop="openCommunityDrill(row.community)">查看驾驶舱</el-button>
              </div>
            </AdminMobileCard>
            <div v-if="!communities.length" class="admin-mobile-empty">暂无社区数据</div>
          </div>
          </section>

          <section v-else-if="activeSection === 'quality'" class="panel" v-loading="qualityLoading">
            <div class="effect-toolbar">
              <span class="muted">统计窗口</span>
              <el-radio-group v-model="qualityDays" size="small" @change="loadQuality">
                <el-radio-button :value="7">近 7 天</el-radio-button>
                <el-radio-button :value="30">近 30 天</el-radio-button>
                <el-radio-button :value="90">近 90 天</el-radio-button>
              </el-radio-group>
              <span class="muted effect-toolbar-note">
                超时 = 未完成已过 SLA + 已完成但晚于 SLA 才完成 · 更新于 {{ quality.generatedAt || '—' }}
              </span>
            </div>

            <div class="effect-kpi">
              <div class="effect-kpi-card">
                <span class="effect-kpi-label">工单总量</span>
                <span class="effect-kpi-value">{{ qualitySummary.orders ?? 0 }}<small>单</small></span>
                <span class="ck-sub">已完成 {{ qualitySummary.finished ?? 0 }} · 在办 {{ qualitySummary.openOrders ?? 0 }}</span>
              </div>
              <div class="effect-kpi-card danger">
                <span class="effect-kpi-label">超时工单</span>
                <span class="effect-kpi-value">{{ qualitySummary.overdue ?? 0 }}<small>单</small></span>
                <span class="ck-sub">
                  超时率 {{ qualitySummary.overdueRate == null ? '—' : qualitySummary.overdueRate + '%' }} ·
                  此刻超时 {{ qualitySummary.openOverdue ?? 0 }} · 已重派 {{ qualitySummary.redispatched ?? 0 }}
                </span>
              </div>
              <div class="effect-kpi-card warn">
                <span class="effect-kpi-label">平均首响</span>
                <span class="effect-kpi-value">
                  {{ qualitySummary.avgFirstResponseMin == null ? '—' : qualitySummary.avgFirstResponseMin }}
                  <small v-if="qualitySummary.avgFirstResponseMin != null">分钟</small>
                </span>
                <span class="ck-sub">
                  {{ qualitySummary.avgFirstResponseMin == null ? '本期还没有工单被接单' : '从建单到有人接单' }}
                </span>
              </div>
              <div class="effect-kpi-card">
                <span class="effect-kpi-label">家属回访确认率</span>
                <span class="effect-kpi-value" :class="{ muted: qualityConfirm.rate == null }">
                  {{ qualityConfirm.rate == null ? '暂无数据' : qualityConfirm.rate + '%' }}
                </span>
                <span class="ck-sub">
                  待确认 {{ qualityConfirm.pending ?? 0 }} · 有异议 {{ qualityConfirm.disputed ?? 0 }}
                </span>
              </div>
            </div>

            <div class="quality-strip">
              <span>
                升级工单 <b>{{ qualitySummary.escalated ?? 0 }}</b> 单
              </span>
              <span>
                上门任务 <b>{{ qualityVisit.done ?? 0 }} / {{ qualityVisit.required ?? 0 }}</b>
                <template v-if="qualityVisit.rate != null">（{{ qualityVisit.rate }}%）</template>
              </span>
              <span :class="{ 'text-danger': (qualityCarried.overdue || 0) > 0 }">
                上期结转 <b>{{ qualityCarried.open ?? 0 }}</b> 单
                <template v-if="(qualityCarried.open || 0) > 0">
                  （已超时 {{ qualityCarried.overdue ?? 0 }}，最长已挂 {{ qualityCarried.oldestDays ?? 0 }} 天）
                </template>
              </span>
              <span class="muted">升级指上报街道或联动急救，正常流转不计；结转单在窗口之前创建，不计入本期超时率</span>
            </div>

            <!-- 趋势：上面的卡片回答"现在什么样"，这一块回答"整改有没有用" -->
            <div class="quality-block wide trend-block">
              <div class="quality-block-head">
                <h3>整改有没有用：按周看每批工单的最终结果</h3>
                <span class="muted">
                  最近 {{ qualityTrend.weeks || qualityTrendWeeks }} 周
                  <template v-if="(qualityTrend.bucketWeeks || 1) > 1">
                    · 单周量太少，每 {{ qualityTrend.bucketWeeks }} 周合并一批
                  </template>
                </span>
              </div>
              <p class="trend-verdict" :class="trendVerdict.level || 'insufficient'">
                {{ trendVerdict.text || '暂无趋势数据' }}
              </p>
              <ul class="trend-list">
                <li v-for="bucket in trendBuckets" :key="bucket.start">
                  <span class="trend-label">{{ bucket.label }}</span>
                  <div class="trend-bar">
                    <i :style="{ width: trendBarWidth(bucket) }"
                       :class="{ 'is-pending': !bucket.comparable }"></i>
                  </div>
                  <span class="trend-val">
                    {{ bucket.overdue }} / {{ bucket.orders }} 单 ·
                    {{ bucket.overdueRate == null ? '—' : bucket.overdueRate + '%' }}
                  </span>
                  <span class="trend-tag" :class="{ 'is-pending': !bucket.comparable }">
                    <template v-if="bucket.orders === 0">无工单</template>
                    <template v-else-if="!bucket.comparable">在办 {{ bucket.openOrders }}</template>
                    <template v-else>结案 {{ bucket.finished }}</template>
                  </span>
                </li>
                <li v-if="!trendBuckets.length" class="attr-empty">暂无趋势数据</li>
              </ul>
              <p class="muted trend-note">
                按工单创建时间分批。最近一批的单子很多还没结案，超时率天然偏低——
                所以结案率不到 80% 的批次照常画出来，但不参与「改善 / 恶化」的判断，
                避免拿「本周还没人超时」去汇报成绩。
              </p>
            </div>

            <div class="quality-grid">
              <div class="quality-block">
                <div class="quality-block-head">
                  <h3>超时集中在哪个社区</h3>
                  <span class="muted">按超时率降序</span>
                </div>
                <ul class="attr-list">
                  <li v-for="item in quality.byCommunity || []" :key="item.key">
                    <span class="attr-key">{{ item.key }}</span>
                    <div class="attr-bar"><i :style="{ width: Math.min(item.rate, 100) + '%' }"></i></div>
                    <span class="attr-val">{{ item.overdue }} / {{ item.orders }} · {{ item.rate }}%</span>
                  </li>
                  <li v-if="!(quality.byCommunity || []).length" class="attr-empty">本期没有工单</li>
                </ul>
              </div>

              <div class="quality-block">
                <div class="quality-block-head">
                  <h3>哪类事件最容易超时</h3>
                  <span class="muted">按工单来源</span>
                </div>
                <ul class="attr-list">
                  <li v-for="item in quality.bySource || []" :key="item.key">
                    <span class="attr-key">{{ item.key }}</span>
                    <div class="attr-bar"><i :style="{ width: Math.min(item.rate, 100) + '%' }"></i></div>
                    <span class="attr-val">{{ item.overdue }} / {{ item.orders }} · {{ item.rate }}%</span>
                  </li>
                  <li v-if="!(quality.bySource || []).length" class="attr-empty">本期没有工单</li>
                </ul>
              </div>

              <div class="quality-block">
                <div class="quality-block-head">
                  <h3>接单慢还是处理慢</h3>
                  <span class="muted">首响时长分布</span>
                </div>
                <ul class="attr-list">
                  <li v-for="band in quality.responseBands || []" :key="band.label">
                    <span class="attr-key">{{ band.label }}</span>
                    <div class="attr-bar"><i :style="{ width: Math.min(band.ratio, 100) + '%' }"></i></div>
                    <span class="attr-val">{{ band.count }} 单 · {{ band.ratio }}%</span>
                  </li>
                  <li v-if="!(quality.responseBands || []).length" class="attr-empty">暂无接单记录</li>
                </ul>
              </div>
            </div>

            <div class="quality-block wide">
              <div class="quality-block-head">
                <h3>谁手上积压最多</h3>
                <span class="muted">未结工单降序，含首响与超时情况</span>
              </div>
              <el-table
                v-if="!narrowViewport"
                :data="quality.staffLoad || []"
                size="small"
                empty-text="本期没有已派单的工单"
              >
                <el-table-column prop="name" label="处理人" width="110" />
                <el-table-column prop="community" label="所属社区" min-width="130" />
                <el-table-column prop="role" label="角色" width="90" />
                <el-table-column prop="orders" label="接单" width="80" align="right" />
                <el-table-column prop="finished" label="完成" width="80" align="right" />
                <el-table-column label="未结" width="80" align="right">
                  <template #default="{ row }">
                    <span :class="{ 'text-danger': row.open >= 5 }">{{ row.open }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="超时" width="80" align="right">
                  <template #default="{ row }">
                    <span :class="{ 'text-danger': row.overdue > 0 }">{{ row.overdue }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="首响均值" width="110" align="right">
                  <template #default="{ row }">
                    {{ row.avgFirstResponseMin == null ? '—' : row.avgFirstResponseMin + ' 分钟' }}
                  </template>
                </el-table-column>
              </el-table>

              <div v-else class="admin-mobile-cards">
                <article
                  v-for="(row, index) in quality.staffLoad || []"
                  :key="row.name + index"
                  class="admin-mobile-card"
                  :class="{ risk: row.open >= 5 || row.overdue > 0 }"
                >
                  <div class="mc-head">
                    <div class="mc-title">
                      <b>{{ row.name }}</b>
                      <em>{{ row.community }} · {{ row.role }}</em>
                    </div>
                    <el-tag v-if="row.open >= 5" size="small" type="danger" effect="plain">积压 {{ row.open }}</el-tag>
                    <el-tag v-else-if="row.overdue > 0" size="small" type="warning" effect="plain">超时 {{ row.overdue }}</el-tag>
                  </div>
                  <div class="mc-meta">
                    <span><em>接单</em>{{ row.orders }}</span>
                    <span><em>完成</em>{{ row.finished }}</span>
                    <span><em>未结</em><b :class="{ 'text-danger': row.open >= 5 }">{{ row.open }}</b></span>
                    <span><em>超时</em><b :class="{ 'text-danger': row.overdue > 0 }">{{ row.overdue }}</b></span>
                    <span><em>首响均值</em>{{ row.avgFirstResponseMin == null ? '—' : row.avgFirstResponseMin + ' 分钟' }}</span>
                  </div>
                </article>
                <div v-if="!(quality.staffLoad || []).length" class="admin-mobile-empty">本期没有已派单的工单</div>
              </div>
            </div>

            <div class="advice">
              <div class="quality-block-head">
                <h3>整改建议</h3>
                <span class="muted">每条都能指回一个具体数字，不做泛泛而谈</span>
              </div>
              <ul class="advice-list">
                <li
                  v-for="(item, index) in qualitySuggestions"
                  :key="index"
                  class="advice-item"
                  :class="suggestionTone(item.level)"
                >
                  <span class="advice-dot"></span>
                  <div>
                    <div class="advice-title">{{ item.title }}</div>
                    <div class="advice-detail">{{ item.detail }}</div>
                  </div>
                </li>
              </ul>
            </div>
          </section>

          <section v-else-if="activeSection === 'resource'" class="panel" v-loading="resourceLoading">
            <div class="effect-toolbar">
              <span class="muted">工单统计窗口</span>
              <el-radio-group v-model="resourceDays" size="small" @change="loadResource">
                <el-radio-button :value="7">近 7 天</el-radio-button>
                <el-radio-button :value="30">近 30 天</el-radio-button>
                <el-radio-button :value="90">近 90 天</el-radio-button>
              </el-radio-group>
              <span class="muted effect-toolbar-note">
                一次走访 {{ resourceParams.minutesPerVisit || 40 }} 分钟、一单 {{ resourceParams.minutesPerOrder || 20 }} 分钟；
                工单量已按窗口折算成月；在办与超时取当前全部未完结单
                <template v-if="(resourceSummary.unassignedElders || 0) > 0">
                  · <b class="text-danger">{{ resourceSummary.unassignedElders }} 位老人未标注社区</b>，未计入任何片区
                </template>
              </span>
            </div>

            <div class="effect-kpi">
              <div class="effect-kpi-card">
                <span class="effect-kpi-label">在岗社区人力</span>
                <span class="effect-kpi-value">{{ resourceSummary.staff ?? 0 }}<small>人</small></span>
                <span class="ck-sub">
                  对口 {{ resourceSummary.elders ?? 0 }} 位老人 · 人均
                  {{ resourceSummary.eldersPerStaff == null ? '—' : resourceSummary.eldersPerStaff }} 位
                </span>
              </div>
              <div class="effect-kpi-card" :class="{ danger: (resourceSummary.shortage || 0) > 0 }">
                <span class="effect-kpi-label">测算需配</span>
                <span class="effect-kpi-value">{{ resourceSummary.requiredStaff ?? 0 }}<small>人</small></span>
                <span class="ck-sub">
                  缺口合计 {{ resourceSummary.shortage ?? 0 }} 人 · 可调剂富余 {{ resourceSummary.spare ?? 0 }} 人
                </span>
              </div>
              <div class="effect-kpi-card warn">
                <span class="effect-kpi-label">最高负荷率</span>
                <span class="effect-kpi-value">{{ resourceSummary.maxLoadRate ?? '—' }}<small>%</small></span>
                <span class="ck-sub">
                  100% 为满编 · 社区间极差 {{ resourceSummary.loadSpread ?? 0 }} 个百分点
                </span>
              </div>
              <div class="effect-kpi-card">
                <span class="effect-kpi-label">待增编社区</span>
                <span class="effect-kpi-value">{{ resourceSummary.understaffed ?? 0 }}<small>个</small></span>
                <span class="ck-sub">
                  匹配 {{ resourceSummary.balanced ?? 0 }} 个 · 富余 {{ resourceSummary.surplus ?? 0 }} 个
                </span>
              </div>
            </div>

            <div class="quality-block wide">
              <div class="quality-block-head">
                <h3>按社区测算</h3>
                <span class="muted">工时口径与人均对口口径取大，缺口大的排前面</span>
              </div>
              <el-table
                v-if="!narrowViewport"
                :data="resourceRows"
                size="small"
                class="is-clickable-table"
                empty-text="暂无社区数据"
                @row-click="(row) => openCommunityDrill(row.community)"
              >
                <el-table-column label="社区" min-width="150" fixed>
                  <template #default="{ row }">
                    <span>{{ row.community }}</span>
                    <el-tag v-if="row.unassigned" size="small" type="warning" effect="plain">待补档案</el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="老人 / 风险档" min-width="190">
                  <template #default="{ row }">
                    <span>{{ row.elders }}</span>
                    <span class="muted">
                      · 极高{{ row.critical }} 高{{ row.high }} 中{{ row.medium }} 低{{ row.low }}
                    </span>
                    <el-tag v-if="row.smallSample" size="small" type="info" effect="plain">规模小</el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="月需走访" width="100" align="right">
                  <template #default="{ row }">{{ row.visitsPerMonth }} 次</template>
                </el-table-column>
                <el-table-column label="所需工时" width="100" align="right">
                  <template #default="{ row }">{{ row.needHours }} 小时</template>
                </el-table-column>
                <el-table-column prop="bottleneck" label="工时去向" width="130" />
                <el-table-column label="在岗 / 需配" width="110" align="right">
                  <template #default="{ row }">
                    <b :class="{ 'text-danger': row.gap > 0 }">{{ row.staff }}</b>
                    <span class="muted"> / {{ row.requiredStaff }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="状态" width="112">
                  <template #default="{ row }">
                    <el-tag size="small" :type="gapTagType(row.tone)" effect="plain">{{ row.verdict }}</el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="负荷率" width="150">
                  <template #default="{ row }">
                    <div class="load-cell">
                      <div class="attr-bar" :class="{ over: (row.loadRate || 0) > 100 }">
                        <i :style="{ width: loadBarWidth(row.loadRate) + '%' }"></i>
                      </div>
                      <span>{{ row.loadRate == null ? '—' : row.loadRate + '%' }}</span>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column prop="reason" label="测算依据" min-width="260" show-overflow-tooltip />
              </el-table>

              <div v-else class="admin-mobile-cards">
                <AdminMobileCard
                  v-for="row in resourceRows"
                  :key="row.community"
                  clickable
                  @click="openCommunityDrill(row.community)"
                >
                  <div class="mc-head">
                    <div class="mc-title">
                      <b>{{ row.community }}</b>
                      <em>极高 {{ row.critical }} · 高 {{ row.high }} · 中 {{ row.medium }} · 低 {{ row.low }}</em>
                    </div>
                    <el-tag v-if="row.unassigned" size="small" type="warning" effect="plain">待补档案</el-tag>
                    <el-tag v-if="row.smallSample" size="small" type="info" effect="plain">规模小</el-tag>
                    <el-tag size="small" :type="gapTagType(row.tone)" effect="plain">{{ row.verdict }}</el-tag>
                  </div>
                  <div class="mc-meta">
                    <span><em>老人</em>{{ row.elders }}</span>
                    <span><em>月需走访</em>{{ row.visitsPerMonth }} 次</span>
                    <span><em>所需工时</em>{{ row.needHours }} 小时</span>
                    <span><em>工时去向</em>{{ row.bottleneck }}</span>
                    <span>
                      <em>在岗 / 需配</em>
                      <b :class="{ 'text-danger': row.gap > 0 }">{{ row.staff }}</b>
                      <span class="muted"> / {{ row.requiredStaff }}</span>
                    </span>
                  </div>
                  <div class="mc-load">
                    <div class="attr-bar" :class="{ over: (row.loadRate || 0) > 100 }">
                      <i :style="{ width: loadBarWidth(row.loadRate) + '%' }"></i>
                    </div>
                    <span>{{ row.loadRate == null ? '—' : row.loadRate + '%' }}</span>
                  </div>
                  <p v-if="row.reason" class="mc-detail">{{ row.reason }}</p>
                </AdminMobileCard>
                <div v-if="!resourceRows.length" class="admin-mobile-empty">暂无社区数据</div>
              </div>
            </div>

            <div class="quality-grid two">
              <div class="quality-block">
                <div class="quality-block-head">
                  <h3>怎么调</h3>
                  <span class="muted">跨社区借调只对消到刚好匹配，不把富余社区抽空</span>
                </div>
                <ul class="advice-list">
                  <li
                    v-for="(item, index) in resourceTransfers"
                    :key="'t' + index"
                    class="advice-item calm"
                  >
                    <span class="advice-dot"></span>
                    <div>
                      <div class="advice-title">
                        {{ item.from }} → {{ item.to }} · {{ item.count }} 人
                      </div>
                      <div class="advice-detail">{{ item.note }}</div>
                    </div>
                  </li>
                  <li v-if="!resourceTransfers.length" class="advice-item calm">
                    <span class="advice-dot"></span>
                    <div>
                      <div class="advice-title">暂无可执行的跨社区调配</div>
                      <div class="advice-detail">
                        需要同时存在一个缺编社区和一个仍有富余的社区才会给出借调方案；单社区或普遍缺编时，按下方建议申请增编。
                      </div>
                    </div>
                  </li>
                </ul>
              </div>

              <div class="quality-block">
                <div class="quality-block-head">
                  <h3>结论</h3>
                  <span class="muted">每条都能指回上表的具体数字</span>
                </div>
                <ul class="advice-list">
                  <li
                    v-for="(item, index) in resourceAdvices"
                    :key="'a' + index"
                    class="advice-item"
                    :class="suggestionTone(item.level)"
                  >
                    <span class="advice-dot"></span>
                    <div>
                      <div class="advice-title">{{ item.title }}</div>
                      <div class="advice-detail">{{ item.detail }}</div>
                    </div>
                  </li>
                </ul>
              </div>
            </div>

            <div class="advice">
              <div class="quality-block-head">
                <h3>测算口径</h3>
                <span class="muted">参数集中在后端 ResourcePlanner，社区可按本地实际替换</span>
              </div>
              <ul class="advice-list">
                <li v-for="(note, index) in resourceNotes" :key="'n' + index" class="advice-item calm">
                  <span class="advice-dot"></span>
                  <div>
                    <div class="advice-detail">{{ note }}</div>
                  </div>
                </li>
              </ul>
            </div>
          </section>

          <section v-else-if="activeSection === 'effect'" class="panel" v-loading="effectLoading">
            <div class="effect-toolbar">
              <span class="muted">效应窗口</span>
              <el-radio-group v-model="effectWindow" size="small" @change="loadEffect">
                <el-radio-button :value="7">前后各 7 天</el-radio-button>
                <el-radio-button :value="14">前后各 14 天</el-radio-button>
              </el-radio-group>
              <span class="muted effect-toolbar-note">
                全区 {{ effect.elderCount ?? 0 }} 位老人 · 双口径并列 · 来源：{{ effectSource }}
              </span>
            </div>

            <div class="effect-kpi">
              <div class="effect-kpi-card primary">
                <span class="effect-kpi-label">干预净效应（DiD）</span>
                <span class="effect-kpi-value">
                  {{ effectEstimate.available ? (effectEstimate.absolute > 0 ? '+' : '') + effectEstimate.absolute : '—' }}
                  <small v-if="effectEstimate.available">个百分点</small>
                </span>
                <span class="effect-kpi-sub">
                  {{ effectEstimate.available
                    ? `95% 区间 ${effectEstimate.ciLower} ~ ${effectEstimate.ciUpper} · ${effectEstimate.significant ? '显著' : '尚不显著'}`
                    : (effectEstimate.note || '暂无对照样本') }}
                </span>
              </div>
              <div class="effect-kpi-card">
                <span class="effect-kpi-label">PSM 匹配 ATT</span>
                <span class="effect-kpi-value">
                  {{ effectPsm.available ? (effectPsm.att > 0 ? '+' : '') + effectPsm.att : '—' }}
                  <small v-if="effectPsm.available">个百分点</small>
                </span>
                <span class="effect-kpi-sub">
                  {{ effectPsm.available ? `匹配 ${effectPsm.matchedPairs} 对 · ${effectPsm.significant ? '匹配后仍显著' : '尚不显著'}` : (effectPsm.note || '样本不足') }}
                </span>
              </div>
              <div class="effect-kpi-card">
                <span class="effect-kpi-label">干预组 / 对照组</span>
                <span class="effect-kpi-value">
                  {{ effectArms.intervention?.elders ?? 0 }} <small>/ {{ effectArms.control?.elders ?? 0 }}</small>
                </span>
                <span class="effect-kpi-sub">转工单预警 vs 被忽略预警</span>
              </div>
              <div class="effect-kpi-card">
                <span class="effect-kpi-label">优先干预候选</span>
                <span class="effect-kpi-value">{{ effectUplift.candidateCount ?? 0 }} <small>人</small></span>
                <span class="effect-kpi-sub">{{ effectSource === 'psm_att' ? '按匹配净效应排序' : effectSource === 'did_gap' ? '按效果估计排序' : '仅按改善缺口排序' }}</span>
              </div>
            </div>

            <div class="effect-note-box" v-if="effectEstimate.interpretation">
              <b>结论：</b>{{ effectEstimate.interpretation }}
              <span v-if="effectPsm.relationToDid" class="muted"> · {{ effectPsm.relationToDid }}</span>
            </div>

            <h3 class="section-title">先投谁 · 优先干预名单</h3>
            <p class="muted effect-hint">
              预期提升 = min(自身依从缺口, 群体净效应)，来源为 {{ effectSource }}；名单是观察性推断，不是个体疗效承诺。
            </p>
            <el-table
              :data="effectUpliftItems"
              size="small"
              v-if="!narrowViewport && effectUpliftItems.length"
              class="effect-table"
            >
              <el-table-column label="序号" width="60">
                <template #default="{ row }">{{ row.rank }}</template>
              </el-table-column>
              <el-table-column prop="elderName" label="老人" min-width="110" />
              <el-table-column label="依从率" width="90">
                <template #default="{ row }">{{ row.adherence }}%</template>
              </el-table-column>
              <el-table-column label="改善缺口" width="100">
                <template #default="{ row }">{{ row.gap }} 个百分点</template>
              </el-table-column>
              <el-table-column label="预期提升" width="100">
                <template #default="{ row }">
                  <b class="effect-good">{{ row.expectedGain == null ? '—' : '+' + row.expectedGain }}</b>
                </template>
              </el-table-column>
              <el-table-column label="风险分" width="80">
                <template #default="{ row }">{{ row.riskScore }}</template>
              </el-table-column>
              <el-table-column prop="reason" label="建议" min-width="260" show-overflow-tooltip />
            </el-table>
            <div v-else-if="narrowViewport" class="admin-mobile-cards">
              <article
                v-for="row in effectUpliftItems"
                :key="row.rank"
                class="admin-mobile-card"
                :class="{ risk: row.adherence < 50 }"
              >
                <div class="mc-head">
                  <span class="mc-avatar">{{ row.rank }}</span>
                  <div class="mc-title">
                    <b>{{ row.elderName }}</b>
                    <em>依从率 {{ row.adherence }}% · 风险分 {{ row.riskScore }}</em>
                  </div>
                  <b class="effect-good">{{ row.expectedGain == null ? '—' : '+' + row.expectedGain }}</b>
                </div>
                <div class="mc-meta">
                  <span><em>改善缺口</em>{{ row.gap }} 个百分点</span>
                  <span><em>预期提升</em>{{ row.expectedGain == null ? '—' : '+' + row.expectedGain }} 个点</span>
                </div>
                <p v-if="row.reason" class="mc-detail">{{ row.reason }}</p>
              </article>
              <div v-if="!effectUpliftItems.length" class="admin-mobile-empty">
                {{ effectUplift.note || '暂无可排序的干预对象' }}
              </div>
            </div>
            <div v-else class="muted effect-empty">{{ effectUplift.note || '暂无可排序的干预对象' }}</div>

            <h3 class="section-title">社区分层 · 样本与效应</h3>
            <p class="muted effect-hint">样本不足的社区只显示规模与可用性，不强行给出显著性结论。</p>
            <el-table
              v-if="!narrowViewport"
              :data="effectByCommunity"
              size="small"
              class="effect-table is-clickable-table"
              @row-click="(row) => openCommunityDrill(row.community)"
            >
              <el-table-column prop="community" label="社区" min-width="130" />
              <el-table-column prop="elders" label="老人数" width="90" />
              <el-table-column prop="converted" label="干预样本" width="100" />
              <el-table-column prop="dismissed" label="对照样本" width="100" />
              <el-table-column label="DiD 净效应" width="110">
                <template #default="{ row }">
                  {{ row.didAvailable ? (row.didAbsolute > 0 ? '+' : '') + row.didAbsolute : '—' }}
                </template>
              </el-table-column>
              <el-table-column label="PSM ATT" width="100">
                <template #default="{ row }">
                  {{ row.psmAvailable && row.psmAtt != null ? (row.psmAtt > 0 ? '+' : '') + row.psmAtt : '—' }}
                </template>
              </el-table-column>
              <el-table-column label="可信度" width="110">
                <template #default="{ row }">
                  <el-tag size="small" :type="row.didSignificant ? 'success' : row.enoughSamples ? 'warning' : 'info'" effect="plain">
                    {{ row.didSignificant ? '样本足且显著' : row.enoughSamples ? '样本足·不显著' : '样本不足' }}
                  </el-tag>
                </template>
              </el-table-column>
            </el-table>

            <div v-else class="admin-mobile-cards">
              <AdminMobileCard
                v-for="row in effectByCommunity"
                :key="row.community"
                clickable
                @click="openCommunityDrill(row.community)"
              >
                <div class="mc-head">
                  <div class="mc-title">
                    <b>{{ row.community }}</b>
                    <em>老人 {{ row.elders }} · 干预 {{ row.converted }} / 对照 {{ row.dismissed }}</em>
                  </div>
                  <el-tag
                    size="small"
                    :type="row.didSignificant ? 'success' : row.enoughSamples ? 'warning' : 'info'"
                    effect="plain"
                  >
                    {{ row.didSignificant ? '样本足且显著' : row.enoughSamples ? '样本足·不显著' : '样本不足' }}
                  </el-tag>
                </div>
                <div class="mc-meta">
                  <span>
                    <em>DiD 净效应</em>
                    {{ row.didAvailable ? (row.didAbsolute > 0 ? '+' : '') + row.didAbsolute : '—' }}
                  </span>
                  <span>
                    <em>PSM ATT</em>
                    {{ row.psmAvailable && row.psmAtt != null ? (row.psmAtt > 0 ? '+' : '') + row.psmAtt : '—' }}
                  </span>
                </div>
              </AdminMobileCard>
              <div v-if="!effectByCommunity.length" class="admin-mobile-empty">暂无社区分层数据</div>
            </div>

            <ul class="effect-caveats" v-if="effectUplift.caveats?.length">
              <li v-for="(line, index) in effectUplift.caveats" :key="index">{{ line }}</li>
            </ul>
          </section>

          <section v-else-if="activeSection === 'system'" class="panel">
          <div class="obs-grid">
            <div class="obs-card">
              <div class="obs-title">JVM 内存</div>
              <div class="obs-value">{{ system.jvm?.heapUsedMb ?? '—' }} / {{ system.jvm?.heapMaxMb ?? '—' }} MB</div>
              <div class="obs-sub">已用 / 上限 · CPU {{ system.jvm?.processors ?? '—' }} 核</div>
            </div>
            <div class="obs-card">
              <div class="obs-title">数据库连接池</div>
              <div class="obs-value">
                {{ system.pool ? `${system.pool.active} / ${system.pool.total}` : '—' }}
              </div>
              <div class="obs-sub">活跃 / 总连接{{ system.pool ? ` · 空闲 ${system.pool.idle}` : '' }}</div>
            </div>
            <div class="obs-card">
              <div class="obs-title">运行时长</div>
              <div class="obs-value">{{ system.jvm?.uptimeMinutes ?? '—' }} 分钟</div>
              <div class="obs-sub">数据库 {{ system.dbOk ? '正常' : '异常' }}</div>
            </div>
            <div class="obs-card">
              <div class="obs-title">风险模型</div>
              <div class="obs-value">{{ system.modelVersion || '—' }}</div>
              <div class="obs-sub">
                AUC {{ system.modelAuc ?? '—' }} · {{ system.modelTrainedAt || '未训练' }}
              </div>
            </div>
          </div>

          <h3 class="section-title">Flyway 迁移历史</h3>
          <el-table :data="system.migrations || []" style="width: 100%">
            <el-table-column prop="version" label="版本" width="90" />
            <el-table-column prop="description" label="说明" min-width="200" />
            <el-table-column prop="state" label="状态" width="110" />
            <el-table-column prop="executionTime" label="耗时(ms)" width="100" />
            <el-table-column prop="installedOn" label="执行时间" min-width="190" />
          </el-table>
          </section>

          <section v-else-if="activeSection === 'notify'" class="panel">
            <AdminNotifyGovernance :narrow="narrowViewport" />
          </section>

          <section v-else-if="activeSection === 'cases'" class="panel">
            <CaseArchivePanel mode="admin" :narrow="narrowViewport" />
          </section>

          <section v-else-if="activeSection === 'agentQuality'" class="panel">
            <AgentQualityPanel :narrow="narrowViewport" />
          </section>

          <section v-else-if="activeSection === 'kpi'" class="panel" v-loading="extLoading">
            <div class="effect-toolbar">
              <span class="muted">统计周期</span>
              <el-date-picker v-model="kpiPeriod" type="month" value-format="YYYY-MM" size="small"
                style="width: 140px" @change="loadKpi" />
              <span class="muted effect-toolbar-note">
                红黄绿：达标 / 差距 5 个点内 / 明显未达标，点击「改目标」调整当月目标
              </span>
            </div>

            <el-table v-if="!narrowViewport" :data="kpiData.rows" size="small" empty-text="暂无社区数据">
              <el-table-column prop="community" label="社区" min-width="120" />
              <el-table-column prop="elders" label="老人" width="70" align="right" />
              <el-table-column prop="highRisk" label="高风险" width="80" align="right" />
              <el-table-column v-for="metric in kpiData.metricLabels" :key="metric.key" :label="metric.label" width="150">
                <template #default="{ row }">
                  <div class="kpi-cell" :class="row.metrics?.[metric.key]?.status">
                    <b>{{ row.metrics?.[metric.key]?.value == null ? '—' : row.metrics[metric.key].value + '%' }}</b>
                    <span v-if="row.metrics?.[metric.key]?.target != null">
                      目标 {{ row.metrics[metric.key].target }}%
                    </span>
                    <span v-else>未设目标</span>
                    <el-button link type="primary" size="small" @click="openKpiTarget(row, metric.key)">改目标</el-button>
                  </div>
                </template>
              </el-table-column>
            </el-table>

            <div v-else class="admin-mobile-cards">
              <article
                v-for="(row, index) in kpiData.rows || []"
                :key="row.community + index"
                class="admin-mobile-card"
              >
                <div class="mc-head">
                  <div class="mc-title">
                    <b>{{ row.community }}</b>
                    <em>老人 {{ row.elders }} · 高风险 {{ row.highRisk }}</em>
                  </div>
                </div>
                <div class="kpi-metrics">
                  <div
                    v-for="metric in kpiData.metricLabels || []"
                    :key="metric.key"
                    class="kpi-metric"
                    :class="row.metrics?.[metric.key]?.status"
                  >
                    <span class="kpi-metric-label">{{ metric.label }}</span>
                    <b>{{ row.metrics?.[metric.key]?.value == null ? '—' : row.metrics[metric.key].value + '%' }}</b>
                    <span class="kpi-metric-target">
                      {{ row.metrics?.[metric.key]?.target != null ? '目标 ' + row.metrics[metric.key].target + '%' : '未设目标' }}
                    </span>
                    <el-button link type="primary" size="small" @click="openKpiTarget(row, metric.key)">改目标</el-button>
                  </div>
                </div>
              </article>
              <div v-if="!(kpiData.rows || []).length" class="admin-mobile-empty">暂无社区数据</div>
            </div>

            <h3 class="section-title">月度服务结算</h3>
            <div class="effect-toolbar">
              <el-date-picker v-model="settlementMonth" type="month" value-format="YYYY-MM" size="small"
                style="width: 140px" @change="loadSettlement" />
              <span class="muted">合计 <b>{{ formatMoney(settlement.total) }}</b></span>
            </div>
            <el-table v-if="!narrowViewport" :data="settlement.rows" size="small" empty-text="暂无结算数据">
              <el-table-column prop="community" label="社区" min-width="120" />
              <el-table-column prop="sosOrders" label="呼救单" width="80" align="right" />
              <el-table-column prop="highOrders" label="高风险单" width="90" align="right" />
              <el-table-column prop="normalOrders" label="常规单" width="80" align="right" />
              <el-table-column prop="visits" label="上门" width="70" align="right" />
              <el-table-column prop="followups" label="回访" width="70" align="right" />
              <el-table-column label="金额" width="120" align="right">
                <template #default="{ row }"><b>{{ formatMoney(row.amount) }}</b></template>
              </el-table-column>
            </el-table>

            <div v-else class="admin-mobile-cards">
              <article
                v-for="(row, index) in settlement.rows || []"
                :key="row.community + index"
                class="admin-mobile-card"
              >
                <div class="mc-head">
                  <b class="mc-action">{{ row.community }}</b>
                  <b>{{ formatMoney(row.amount) }}</b>
                </div>
                <div class="mc-meta">
                  <span><em>呼救单</em>{{ row.sosOrders ?? 0 }}</span>
                  <span><em>高风险单</em>{{ row.highOrders ?? 0 }}</span>
                  <span><em>常规单</em>{{ row.normalOrders ?? 0 }}</span>
                  <span><em>上门</em>{{ row.visits ?? 0 }}</span>
                  <span><em>回访</em>{{ row.followups ?? 0 }}</span>
                </div>
              </article>
              <div v-if="!(settlement.rows || []).length" class="admin-mobile-empty">暂无结算数据</div>
            </div>
            <div class="price-editor">
              <div v-for="price in settlement.prices || []" :key="price.item" class="price-chip">
                <span>{{ price.itemName }}</span>
                <b>{{ formatMoney(price.price) }}/{{ price.unit }}</b>
                <el-button link type="primary" size="small" @click="editServicePrice(price)">调价</el-button>
              </div>
            </div>

            <h3 class="section-title">数据质量治理</h3>
            <div class="obs-grid">
              <div class="obs-card">
                <div class="obs-title">在管老人</div>
                <div class="obs-value">{{ qualityData.elders || 0 }}<small>人</small></div>
                <div class="obs-sub">覆盖 {{ qualityData.rows?.length || 0 }} 个社区</div>
              </div>
              <div class="obs-card">
                <div class="obs-title">档案缺项</div>
                <div class="obs-value">{{ qualityData.missing?.length || 0 }}<small>人</small></div>
                <div class="obs-sub">缺电话、住址或定位，建议优先补齐</div>
              </div>
              <div class="obs-card">
                <div class="obs-title">待补走访</div>
                <div class="obs-value">
                  {{ (qualityData.rows || []).reduce((sum, row) => sum + (row.overdueVisits || 0), 0) }}<small>单</small>
                </div>
                <div class="obs-sub">计划日期已过但未完成</div>
              </div>
              <div class="obs-card">
                <div class="obs-title">设备异常</div>
                <div class="obs-value">
                  {{ (qualityData.rows || []).reduce((sum, row) => sum + (row.deviceIssues || 0), 0) }}<small>台</small>
                </div>
                <div class="obs-sub">离线或电量低于 20%</div>
              </div>
            </div>
            <el-table
              v-if="!narrowViewport"
              :data="qualityData.rows || []"
              size="small"
              class="is-clickable-table"
              empty-text="暂无社区数据"
              @row-click="(row) => openCommunityDrill(row.community)"
            >
              <el-table-column prop="community" label="社区" min-width="120" />
              <el-table-column prop="elders" label="老人" width="70" align="right" />
              <el-table-column label="档案完整率" width="110" align="right">
                <template #default="{ row }">{{ row.completeRate == null ? '—' : row.completeRate + '%' }}</template>
              </el-table-column>
              <el-table-column label="家属绑定率" width="110" align="right">
                <template #default="{ row }">{{ row.familyBindRate == null ? '—' : row.familyBindRate + '%' }}</template>
              </el-table-column>
              <el-table-column label="设备绑定率" width="110" align="right">
                <template #default="{ row }">{{ row.deviceBindRate == null ? '—' : row.deviceBindRate + '%' }}</template>
              </el-table-column>
              <el-table-column prop="overdueVisits" label="逾期走访" width="90" align="right" />
              <el-table-column prop="deviceIssues" label="设备异常" width="90" align="right" />
            </el-table>

            <div v-else class="admin-mobile-cards">
              <AdminMobileCard
                v-for="(row, index) in qualityData.rows || []"
                :key="row.community + index"
                clickable
                :risk="(row.overdueVisits || 0) > 0 || (row.deviceIssues || 0) > 0"
                @click="openCommunityDrill(row.community)"
              >
                <div class="mc-head">
                  <div class="mc-title">
                    <b>{{ row.community }}</b>
                    <em>老人 {{ row.elders }}</em>
                  </div>
                  <el-tag v-if="(row.overdueVisits || 0) > 0" size="small" type="warning" effect="plain">
                    逾期 {{ row.overdueVisits }}
                  </el-tag>
                  <el-tag v-if="(row.deviceIssues || 0) > 0" size="small" type="danger" effect="plain">
                    设备 {{ row.deviceIssues }}
                  </el-tag>
                </div>
                <div class="mc-meta">
                  <span><em>档案完整率</em>{{ row.completeRate == null ? '—' : row.completeRate + '%' }}</span>
                  <span><em>家属绑定率</em>{{ row.familyBindRate == null ? '—' : row.familyBindRate + '%' }}</span>
                  <span><em>设备绑定率</em>{{ row.deviceBindRate == null ? '—' : row.deviceBindRate + '%' }}</span>
                  <span><em>逾期走访</em>{{ row.overdueVisits ?? 0 }}</span>
                  <span><em>设备异常</em>{{ row.deviceIssues ?? 0 }}</span>
                </div>
              </AdminMobileCard>
              <div v-if="!(qualityData.rows || []).length" class="admin-mobile-empty">暂无社区数据</div>
            </div>
            <h3 class="section-title">待补齐档案</h3>
            <el-table
              v-if="!narrowViewport"
              :data="qualityData.missing || []"
              size="small"
              class="is-clickable-table"
              empty-text="档案完整，无需补录"
              @row-click="(row) => openCommunityDrill(row.community)"
            >
              <el-table-column prop="name" label="老人" width="100" />
              <el-table-column prop="community" label="社区" min-width="120" />
              <el-table-column prop="missing" label="缺失项" min-width="180" />
            </el-table>

            <div v-else class="admin-mobile-cards">
              <AdminMobileCard
                v-for="(row, index) in qualityData.missing || []"
                :key="row.name + index"
                clickable
                @click="openCommunityDrill(row.community)"
              >
                <div class="mc-head">
                  <div class="mc-title">
                    <b>{{ row.name }}</b>
                    <em>{{ row.community }}</em>
                  </div>
                </div>
                <p class="mc-detail">缺失项：{{ row.missing || '—' }}</p>
              </AdminMobileCard>
              <div v-if="!(qualityData.missing || []).length" class="admin-mobile-empty">档案完整，无需补录</div>
            </div>
          </section>

          <AdminRuleOpsPanel v-else-if="activeSection === 'ruleops'" ref="ruleOpsPanel" :narrow="narrowViewport" />

          <section v-else-if="activeSection === 'modelaudit'" class="panel">
            <div class="effect-toolbar">
              <span class="muted">影子对比只读，不影响线上风险分；一致率达标后再到「AI 模型中心」切流</span>
              <el-button size="small" type="primary" @click="openShadowDialog">发起影子对比</el-button>
            </div>
            <el-table :data="shadowRuns" size="small" empty-text="暂无影子对比记录">
              <el-table-column prop="candidateVersion" label="候选版本" min-width="140" />
              <el-table-column prop="activeVersion" label="线上版本" min-width="140">
                <template #default="{ row }">{{ row.activeVersion || '未激活' }}</template>
              </el-table-column>
              <el-table-column prop="sampleSize" label="样本" width="70" align="right" />
              <el-table-column label="一致率" width="90" align="right">
                <template #default="{ row }">{{ row.agreeRate == null ? '—' : row.agreeRate + '%' }}</template>
              </el-table-column>
              <el-table-column prop="avgAbsDiff" label="平均差" width="90" align="right" />
              <el-table-column prop="bandShift" label="档位变化" width="90" align="right" />
              <el-table-column prop="candidateAuc" label="候选 AUC" width="90" align="right" />
              <el-table-column prop="activeAuc" label="线上 AUC" width="90" align="right" />
              <el-table-column prop="createdAt" label="时间" width="160" />
              <el-table-column prop="detail" label="对比结论" min-width="220" show-overflow-tooltip />
            </el-table>

            <h3 class="section-title">审计异常检测</h3>
            <div class="effect-toolbar">
              <el-radio-group :model-value="anomalyDays" size="small" @change="(value) => { anomalyDays = value; loadAnomalies() }">
                <el-radio-button :value="7">近 7 天</el-radio-button>
                <el-radio-button :value="30">近 30 天</el-radio-button>
              </el-radio-group>
              <span class="muted">共 {{ anomalies.total || 0 }} 条异常提示</span>
            </div>
            <div class="anomaly-list">
              <div v-for="(item, index) in anomalies.alerts || []" :key="index" class="anomaly-item" :class="item.severity">
                <div class="anomaly-head">
                  <el-tag size="small" effect="plain"
                    :type="item.severity === 'high' ? 'danger' : item.severity === 'medium' ? 'warning' : 'info'">
                    {{ item.title }}
                  </el-tag>
                  <span>{{ item.detail }}</span>
                </div>
                <div class="anomaly-suggestion">{{ item.suggestion }}</div>
              </div>
              <el-empty v-if="!(anomalies.alerts || []).length" description="近期未发现异常操作" :image-size="60" />
            </div>
          </section>

          <section v-else class="panel">
            <ModelCenter v-if="activeSection === 'model'" readonly />
            <CloudCenter v-else-if="activeSection === 'cloud'" />
            <AdminDrugLibrary v-else-if="activeSection === 'drugs'" :narrow="narrowViewport" />
            <DeviceSimulator v-else embedded />
          </section>
        </template>
      </main>
    </div>

    <el-dialog class="admin-dialog"
      append-to-body v-model="kpiTargetDialog" title="调整考核目标" width="420px">
      <el-form label-width="90px">
        <el-form-item label="社区">{{ kpiTargetForm.community }}</el-form-item>
        <el-form-item label="指标">{{ kpiTargetForm.metricLabel }}</el-form-item>
        <el-form-item label="目标值">
          <el-input-number v-model="kpiTargetForm.targetValue" :min="0" :max="100" :step="1" />
          <span class="muted" style="margin-left: 8px">%</span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="kpiTargetDialog = false">取消</el-button>
        <el-button type="primary" @click="submitKpiTarget">保存</el-button>
      </template>
    </el-dialog>


    <el-dialog class="admin-dialog"
      append-to-body v-model="shadowDialog" title="发起模型影子对比" width="500px">
      <el-form label-width="100px">
        <el-form-item label="候选模型">
          <el-select v-model="shadowForm.candidateVersion" placeholder="选择候选版本" style="width: 100%">
            <el-option v-for="item in shadowCandidates" :key="item.version"
              :label="`${item.version} · ${item.algorithm || ''} · ${item.status || ''}`" :value="item.version" />
          </el-select>
        </el-form-item>
      </el-form>
      <p class="muted">
        系统会用最近的真实用药样本让候选模型与线上模型各跑一次，只比较差异，不影响线上风险分。
      </p>
      <template #footer>
        <el-button @click="shadowDialog = false">取消</el-button>
        <el-button type="primary" :loading="shadowLoading" @click="submitShadow">开始对比</el-button>
      </template>
    </el-dialog>

    <el-dialog class="admin-dialog"
      append-to-body v-model="createVisible" title="新增社区人员" width="480px">
      <el-form label-width="90px">
        <el-form-item label="姓名" required>
          <el-input v-model="createForm.realName" placeholder="如 李敏" />
        </el-form-item>
        <el-form-item label="账号" required>
          <el-input v-model="createForm.username" placeholder="至少 3 个字符，如 grid02" />
        </el-form-item>
        <el-form-item label="角色">
          <el-radio-group v-model="createForm.role">
            <el-radio value="grid">网格员</el-radio>
            <el-radio value="doctor">社区医生</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="所属社区" required>
          <el-input v-model="createForm.community" placeholder="如 朝阳社区" />
        </el-form-item>
        <el-form-item label="电话">
          <el-input v-model="createForm.phone" placeholder="选填" />
        </el-form-item>
        <el-form-item label="初始密码">
          <el-input v-model="createForm.password" placeholder="至少 8 位" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="createLoading" @click="submitCreate">确定新增</el-button>
      </template>
    </el-dialog>

    <el-dialog class="admin-dialog"
      append-to-body v-model="editVisible" title="编辑社区人员" width="480px">
      <el-form label-width="90px">
        <el-form-item label="账号">
          <el-input v-model="editForm.username" disabled />
        </el-form-item>
        <el-form-item label="姓名" required>
          <el-input v-model="editForm.realName" />
        </el-form-item>
        <el-form-item label="角色">
          <el-radio-group v-model="editForm.role">
            <el-radio value="grid">网格员</el-radio>
            <el-radio value="doctor">社区医生</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="所属社区" required>
          <el-input v-model="editForm.community" />
        </el-form-item>
        <el-form-item label="电话">
          <el-input v-model="editForm.phone" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="editLoading" @click="submitEdit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog class="admin-dialog"
      append-to-body v-model="resetVisible" title="重置密码" width="440px">
      <p class="dialog-tip">
        为「{{ resetTarget?.realName }}（{{ resetTarget?.username }}）」设置新密码，至少 8 位。
      </p>
      <el-input v-model="resetForm.password" type="password" show-password placeholder="新密码（至少 8 位）" />
      <el-input
        v-model="resetForm.confirm"
        type="password"
        show-password
        placeholder="再次输入新密码"
        class="dialog-input"
      />
      <template #footer>
        <el-button @click="resetVisible = false">取消</el-button>
        <el-button type="primary" :loading="resetLoading" @click="submitReset">确定重置</el-button>
      </template>
    </el-dialog>

    <el-dialog class="admin-dialog"
      append-to-body v-model="offboardVisible" title="离职交接" width="500px">
      <p class="dialog-tip">
        「{{ offboardTarget?.realName }}」名下还有
        <b>{{ offboardTarget?.unfinishedOrders }}</b> 张未完成工单。停用账号前，请选择同社区接收人。
      </p>
      <el-select v-model="offboardTo" placeholder="选择接收人" style="width: 100%">
        <el-option
          v-for="item in offboardOptions"
          :key="item.id"
          :label="`${item.realName}（${item.roleLabel}，在办 ${item.unfinishedOrders}）`"
          :value="item.id"
        />
      </el-select>
      <p v-if="!offboardOptions.length" class="dialog-warn">
        该社区没有其他启用人员，请先新增或启用接收人。
      </p>
      <template #footer>
        <el-button @click="offboardVisible = false">取消</el-button>
        <el-button
          type="danger"
          :loading="offboardLoading"
          :disabled="!offboardTo"
          @click="submitOffboard"
        >
          停用并交接
        </el-button>
      </template>
    </el-dialog>

    <el-dialog class="admin-dialog"
      append-to-body v-model="passwordVisible" title="修改管理员密码" width="440px">
      <el-form label-width="90px">
        <el-form-item label="原密码">
          <el-input v-model="passwordForm.oldPassword" type="password" show-password />
        </el-form-item>
        <el-form-item label="新密码">
          <el-input v-model="passwordForm.newPassword" type="password" show-password placeholder="至少 8 位" />
        </el-form-item>
        <el-form-item label="确认新密码">
          <el-input v-model="passwordForm.confirm" type="password" show-password />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="passwordVisible = false">取消</el-button>
        <el-button type="primary" :loading="passwordLoading" @click="submitPassword">确认修改</el-button>
      </template>
    </el-dialog>

    <el-drawer
      class="admin-dialog"
      append-to-body
      :model-value="!!auditDetail"
      title="审计详情"
      size="420px"
      @close="auditDetail = null"
    >
      <div v-if="auditDetail" class="audit-detail">
        <div class="detail-row"><span>时间</span>{{ auditDetail.createTime }}</div>
        <div class="detail-row"><span>操作人</span>{{ auditDetail.username }}</div>
        <div class="detail-row"><span>角色</span>{{ roleLabels[auditDetail.role] || auditDetail.role }}</div>
        <div class="detail-row"><span>动作</span>{{ actionText(auditDetail.action) }}</div>
        <div class="detail-row"><span>对象</span>{{ targetText(auditDetail.targetType) }}</div>
        <div class="detail-row"><span>详情</span>{{ auditDetail.detail || '—' }}</div>
        <div class="detail-row"><span>IP</span>{{ auditDetail.ip || '—' }}</div>
      </div>
    </el-drawer>

    <el-dialog v-model="trendDayVisible" class="admin-dialog"
      append-to-body title="当日运营明细" width="400px">
      <div v-if="trendDay" class="trend-day">
        <p class="trend-day-date">{{ trendDay.date }} · 数据来自工单与审计日志</p>
        <div class="trend-day-grid">
          <div class="trend-day-item">
            <span>新建工单</span>
            <b>{{ trendDay.created ?? 0 }}</b>
          </div>
          <div class="trend-day-item done">
            <span>完成工单</span>
            <b>{{ trendDay.finished ?? 0 }}</b>
          </div>
          <div class="trend-day-item audit">
            <span>审计操作</span>
            <b>{{ trendDay.audits ?? 0 }}</b>
          </div>
        </div>
        <p class="trend-day-note">
          当日完成率 {{ trendDayFinishRate }}% · 新建量占近 7 天 {{ trendDayShare }}%
        </p>
        <div class="trend-day-actions">
          <el-button size="small" @click="trendDayVisible = false; switchSection('audit')">查看审计</el-button>
          <el-button size="small" type="primary" @click="trendDayVisible = false; switchSection('analysis')">
            去运营分析
          </el-button>
        </div>
      </div>
    </el-dialog>

    <el-drawer v-model="elderDetailVisible" class="admin-dialog"
      append-to-body size="min(420px, 92vw)">
      <template #header>
        <div class="detail-drawer-head">
          <span class="detail-drawer-title">{{ elderDetail?.name || '老人详情' }}</span>
          <span v-if="elderDetail" class="risk-tag" :style="{ color: elderDetail.levelColor }">
            {{ elderDetail.score }} · {{ elderDetail.level }}
          </span>
        </div>
      </template>

      <div v-if="elderDetail" class="info-detail">
        <div class="info-detail-grid">
          <div class="info-detail-row"><span>年龄</span><b>{{ elderDetail.age || '—' }} 岁</b></div>
          <div class="info-detail-row">
            <span>依从率</span>
            <b>{{ elderDetail.adherence == null ? '暂无数据' : elderDetail.adherence + '%' }}</b>
          </div>
          <div class="info-detail-row">
            <span>漏服</span>
            <b :class="{ 'text-danger': elderDetail.missed > 0 }">{{ elderDetail.missed ?? 0 }} 次</b>
          </div>
          <div class="info-detail-row">
            <span>未结工单</span>
            <b :class="{ 'text-danger': elderDetail.openOrders > 0 }">{{ elderDetail.openOrders ?? 0 }} 单</b>
          </div>
          <div class="info-detail-row">
            <span>设备在线</span>
            <b>{{ elderDetail.onlineDevices ?? 0 }} / {{ elderDetail.devices ?? 0 }}</b>
          </div>
          <div class="info-detail-row"><span>联系电话</span><b>{{ elderDetail.phone || '—' }}</b></div>
        </div>
        <p class="info-detail-note">
          风险分由用药、工单、设备与档案完整度综合计算，仅作走访排序参考。
        </p>
        <div class="info-detail-actions">
          <el-button @click="elderDetailVisible = false">关闭</el-button>
          <el-button type="primary" @click="elderDetailVisible = false; switchSection('cases')">
            去病例档案
          </el-button>
        </div>
      </div>
    </el-drawer>

    <el-drawer v-model="staffDetailVisible" class="admin-dialog"
      append-to-body size="min(440px, 92vw)">
      <template #header>
        <div class="detail-drawer-head">
          <span class="detail-drawer-title">{{ staffDetail?.realName || staffDetail?.username || '人员详情' }}</span>
          <el-tag v-if="staffDetail" :type="staffDetail.status === 1 ? 'success' : 'info'" size="small">
            {{ staffDetail.status === 1 ? '启用' : '停用' }}
          </el-tag>
        </div>
      </template>

      <div v-if="staffDetail" class="info-detail">
        <div class="info-detail-grid">
          <div class="info-detail-row"><span>账号</span><b>{{ staffDetail.username || '—' }}</b></div>
          <div class="info-detail-row">
            <span>角色</span>
            <b>{{ staffDetail.roleLabel || roleLabels[staffDetail.role] || staffDetail.role || '—' }}</b>
          </div>
          <div class="info-detail-row"><span>所属社区</span><b>{{ staffDetail.community || '—' }}</b></div>
          <div class="info-detail-row"><span>手机号</span><b>{{ staffDetail.phone || '—' }}</b></div>
          <div class="info-detail-row">
            <span>在办工单</span>
            <b :class="{ 'text-danger': staffDetail.unfinishedOrders > 0 }">
              {{ staffDetail.unfinishedOrders ?? 0 }} 单
            </b>
          </div>
          <div class="info-detail-row"><span>近 7 天完成</span><b>{{ staffDetail.handled7d ?? 0 }} 单</b></div>
        </div>

        <p class="info-detail-note">
          最后登录：{{ staffDetail.lastLoginAt || '从未登录' }}。停用后该账号无法登录，历史工单与审计记录会保留。
        </p>

        <div class="info-detail-actions">
          <el-button @click="staffDetailVisible = false">关闭</el-button>
          <el-button @click="staffDetailAction('reset')">重置密码</el-button>
          <el-button @click="staffDetailAction('edit')">编辑资料</el-button>
          <el-button
            :type="staffDetail.status === 1 ? 'danger' : 'success'"
            @click="staffDetailAction('status')"
          >
            {{ staffDetail.status === 1 ? (staffDetail.unfinishedOrders > 0 ? '离职交接' : '停用账号') : '启用账号' }}
          </el-button>
        </div>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.admin-shell {
  /* 管理端改用冷色玻璃体系：文字与描边整体冷调，避免暖纸色和蓝调背景打架 */
  --app-text: var(--b-text);
  --app-text-sub: var(--b-text-sub);
  --app-text-muted: var(--b-text-muted);
  --app-primary: #2563eb;
  --app-primary-dark: #1d4ed8;
  --app-primary-soft: rgba(219, 234, 254, 0.72);
  --app-danger: #dc2626;
  --app-danger-soft: #fef2f2;
  --app-accent: #f59e0b;
  --app-accent-soft: #fffbeb;
  /* 内嵌页面（AI 模型中心 / 华为云 / IoT 设备）沿用页面主题变量，这里统一成冷蓝 */
  --page-accent: #2563eb;
  --page-accent-light: #93c5fd;
  --page-accent-soft: rgba(37, 99, 235, 0.1);
  --page-accent-border: rgba(37, 99, 235, 0.28);
  --page-primary: #2563eb;
  --page-primary-dark: #1d4ed8;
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
  /* 管理端主色统一为冷蓝：按钮、单选、开关、分页都跟着走 */
  --el-color-primary: #2563eb;
  --el-color-primary-light-3: #5b8def;
  --el-color-primary-light-5: #8db4f5;
  --el-color-primary-light-7: #bfd5fa;
  --el-color-primary-light-8: #d6e4fc;
  --el-color-primary-light-9: #eaf2fe;
  --el-color-primary-dark-2: #1d4ed8;

  display: flex;
  min-height: 100vh;
  background-color: #eef5fb;
  background-image:
    radial-gradient(980px 520px at 78% -12%, rgba(96, 165, 250, 0.24), transparent 60%),
    radial-gradient(760px 460px at 6% 0%, rgba(125, 211, 252, 0.28), transparent 62%),
    radial-gradient(900px 620px at 52% 108%, rgba(165, 180, 252, 0.16), transparent 66%),
    linear-gradient(180deg, #f2f8fd 0%, #eaf3fa 100%);
  background-attachment: fixed;
}

/* 侧栏：白色磨砂玻璃 + 蓝色极光，和参考稿的浅色后台一致 */
.admin-side {
  position: sticky;
  top: 0;
  flex: none;
  display: flex;
  flex-direction: column;
  width: 236px;
  height: 100vh;
  padding: 18px 14px 14px;
  background:
    radial-gradient(120% 46% at 0% 0%, rgba(147, 197, 253, 0.34), transparent 62%),
    radial-gradient(90% 40% at 100% 100%, rgba(196, 181, 253, 0.2), transparent 64%),
    linear-gradient(180deg, rgba(255, 255, 255, 0.92) 0%, rgba(246, 251, 255, 0.8) 100%);
  border-right: 1px solid rgba(148, 183, 209, 0.26);
  box-shadow: 10px 0 40px -30px rgba(15, 58, 92, 0.45);
  backdrop-filter: blur(24px) saturate(1.3);
  -webkit-backdrop-filter: blur(24px) saturate(1.3);
  transition: width 0.28s ease, padding 0.28s ease, transform 0.28s ease;
}

.side-brand {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 2px 8px 16px;
  margin-bottom: 6px;
  border-bottom: 1px solid rgba(148, 183, 209, 0.22);
}

/* 移动端抽屉内的关闭按钮，桌面端隐藏 */
.side-close {
  display: none;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  margin-left: auto;
  color: #3f6076;
  background: rgba(255, 255, 255, 0.9);
  border: 1px solid rgba(148, 183, 209, 0.3);
  border-radius: 9px;
  cursor: pointer;
}

.side-logo {
  flex: none;
  width: 40px;
  height: 40px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 19px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(145deg, #7dd3fc 0%, #3b9df8 46%, #2563eb 100%);
  border-radius: 13px;
  box-shadow: 0 12px 24px -10px rgba(37, 99, 235, 0.55), inset 0 1px 0 rgba(255, 255, 255, 0.55);
}

.side-brand-text {
  min-width: 0;
  white-space: nowrap;
}

.side-title {
  font-size: 16px;
  font-weight: 750;
  letter-spacing: -0.01em;
  color: #10293c;
}

.side-sub {
  margin-top: 2px;
  font-size: 10.5px;
  letter-spacing: 0.16em;
  color: rgba(59, 130, 200, 0.72);
}

.side-nav {
  flex: 1;
  overflow-y: auto;
  padding-top: 4px;
}

.side-nav::-webkit-scrollbar {
  width: 0;
}

.nav-group-title {
  padding: 14px 12px 6px;
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.14em;
  text-transform: uppercase;
  color: rgba(90, 124, 148, 0.66);
}

.nav-item {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  height: 40px;
  margin-bottom: 4px;
  padding: 0 12px;
  font-size: 13.5px;
  text-align: left;
  color: #3c5a70;
  background: transparent;
  border: none;
  border-radius: 12px;
  cursor: pointer;
  transition: background-color var(--app-transition), color var(--app-transition),
    box-shadow var(--app-transition);
}

.nav-item .el-icon {
  font-size: 17px;
  color: #6b8ba1;
  transition: color var(--app-transition);
}

.nav-item:hover {
  color: #0f4c81;
  background: rgba(59, 157, 248, 0.09);
}

.nav-item:hover .el-icon {
  color: #2f8ae0;
}

.nav-item.active {
  font-weight: 650;
  color: #0e5aa7;
  background: linear-gradient(120deg, rgba(147, 197, 253, 0.4), rgba(219, 234, 254, 0.55));
  box-shadow: inset 0 0 0 1px rgba(96, 165, 250, 0.34), 0 8px 18px -14px rgba(37, 99, 235, 0.6);
}

.nav-item.active .el-icon {
  color: #1f7ae0;
}

.nav-item.active::before {
  content: '';
  position: absolute;
  left: 3px;
  top: 50%;
  width: 3px;
  height: 16px;
  border-radius: 3px;
  transform: translateY(-50%);
  background: linear-gradient(180deg, #93c5fd, #2563eb);
  box-shadow: 0 0 10px rgba(37, 99, 235, 0.45);
}

.side-footer {
  margin-top: auto;
  padding-top: 14px;
  border-top: 1px solid rgba(148, 183, 209, 0.22);
}

.side-user {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 6px 10px;
}

.side-avatar {
  flex: none;
  width: 34px;
  height: 34px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 13px;
  font-weight: 700;
  color: #0e5aa7;
  background: linear-gradient(145deg, #e0f2fe, #dbeafe);
  border: 1px solid rgba(96, 165, 250, 0.35);
  border-radius: 50%;
}

.side-user-text {
  min-width: 0;
  white-space: nowrap;
}

.side-user-name {
  overflow: hidden;
  font-size: 13px;
  font-weight: 600;
  color: #12293c;
  text-overflow: ellipsis;
}

.side-user-role {
  margin-top: 2px;
  font-size: 11.5px;
  color: #6b8ba1;
}

.side-logout {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  width: 100%;
  padding: 8px;
  font-size: 12px;
  color: #4b6d84;
  background: rgba(255, 255, 255, 0.6);
  border: 1px dashed rgba(148, 183, 209, 0.5);
  border-radius: 10px;
  cursor: pointer;
  transition: all var(--app-transition);
}

.side-logout:hover {
  color: #b42318;
  background: #fff1f0;
  border-color: rgba(239, 68, 68, 0.4);
}

/* 桌面端折叠：收起文字后变成 76px 图标栏，图标通过 title 提示含义 */
@media (min-width: 901px) {
  .admin-shell.side-collapsed .admin-side {
    width: 76px;
    padding: 18px 10px 14px;
  }

  .admin-shell.side-collapsed .side-brand {
    justify-content: center;
    padding: 2px 0 16px;
  }

  .admin-shell.side-collapsed .side-brand-text,
  .admin-shell.side-collapsed .nav-group-title,
  .admin-shell.side-collapsed .nav-item span,
  .admin-shell.side-collapsed .side-user-text,
  .admin-shell.side-collapsed .side-logout span {
    display: none;
  }

  .admin-shell.side-collapsed .nav-item {
    justify-content: center;
    padding: 0;
  }

  .admin-shell.side-collapsed .side-user {
    justify-content: center;
    padding: 0 0 10px;
  }

  /* 折叠态下退出按钮收成正方形图标键，避免文字隐藏后留下空胶囊 */
  .admin-shell.side-collapsed .side-logout {
    width: 38px;
    height: 38px;
    margin: 0 auto;
    padding: 0;
    border-style: solid;
    border-radius: 11px;
  }
}

.admin-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.admin-topbar {
  position: sticky;
  top: 0;
  z-index: 15;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  height: 64px;
  padding: 0 26px;
  background: rgba(255, 255, 255, 0.72);
  border-bottom: 1px solid rgba(148, 183, 209, 0.24);
  backdrop-filter: blur(20px) saturate(1.35);
  -webkit-backdrop-filter: blur(20px) saturate(1.35);
}

/* 顶栏底边一条主题光线，和整体冷蓝玻璃呼应 */
.admin-topbar::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 1px;
  pointer-events: none;
  opacity: 0.5;
  background: linear-gradient(90deg, transparent, #60a5fa 24%, #38bdf8 50%, #a78bfa 76%, transparent);
}

.topbar-left {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.topbar-menu {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  color: var(--b-text-sub);
  background: rgba(255, 255, 255, 0.78);
  border: 1px solid var(--app-border);
  border-radius: 10px;
  cursor: pointer;
  transition: color var(--app-transition), background var(--app-transition),
    border-color var(--app-transition);
}

.topbar-menu:hover {
  color: #0c7bb3;
  background: rgba(224, 242, 254, 0.9);
  border-color: rgba(14, 116, 166, 0.3);
}

.topbar-menu .el-icon {
  font-size: 16px;
}

.menu-icon-mobile {
  display: none;
}

/* 顶栏全局搜索：玻璃输入框 + 下拉结果 */
.topbar-search {
  position: relative;
  flex: 1;
  display: flex;
  align-items: center;
  gap: 8px;
  max-width: 400px;
  height: 38px;
  padding: 0 12px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(148, 183, 209, 0.34);
  border-radius: 12px;
  transition: border-color var(--app-transition), box-shadow var(--app-transition),
    background var(--app-transition);
}

.topbar-search:hover {
  border-color: rgba(96, 165, 250, 0.46);
}

.topbar-search.focused {
  background: #ffffff;
  border-color: rgba(59, 157, 248, 0.6);
  box-shadow: 0 0 0 4px rgba(59, 157, 248, 0.12);
}

.search-icon {
  flex: none;
  font-size: 15px;
  color: #7c98ab;
}

.search-input {
  flex: 1;
  min-width: 0;
  height: 100%;
  padding: 0;
  font-size: 13px;
  color: #163243;
  background: transparent;
  border: none;
  outline: none;
}

.search-input::placeholder {
  color: #8ea6b6;
}

.search-kbd {
  flex: none;
  padding: 2px 6px;
  font-family: inherit;
  font-size: 10.5px;
  color: #7c98ab;
  background: rgba(240, 246, 251, 0.9);
  border: 1px solid rgba(148, 183, 209, 0.4);
  border-radius: 6px;
}

.search-panel {
  position: absolute;
  top: calc(100% + 8px);
  left: 0;
  right: 0;
  z-index: 30;
  padding: 6px;
  background: rgba(255, 255, 255, 0.96);
  border: 1px solid rgba(148, 183, 209, 0.3);
  border-radius: 14px;
  box-shadow: 0 24px 48px -24px rgba(15, 58, 92, 0.45);
  backdrop-filter: blur(16px);
}

.search-result {
  display: flex;
  align-items: center;
  gap: 9px;
  width: 100%;
  padding: 9px 10px;
  font-size: 13px;
  text-align: left;
  color: #24455b;
  background: transparent;
  border: none;
  border-radius: 9px;
  cursor: pointer;
}

.search-result:hover,
.search-result.active {
  color: #0e5aa7;
  background: rgba(219, 234, 254, 0.65);
}

.search-recent-title {
  padding: 7px 10px 3px;
  font-size: 10.5px;
  letter-spacing: 0.12em;
  color: #8ea6b6;
}

.search-result .el-icon {
  font-size: 15px;
  color: #4f8bc4;
}

.search-result em {
  margin-left: auto;
  font-size: 11px;
  font-style: normal;
  color: #8ea6b6;
}

.search-empty {
  padding: 14px 10px;
  font-size: 12.5px;
  text-align: center;
  color: #8ea6b6;
}

.search-drop-enter-active,
.search-drop-leave-active {
  transition: opacity 0.16s ease, transform 0.16s ease;
}

.search-drop-enter-from,
.search-drop-leave-to {
  opacity: 0;
  transform: translateY(-6px);
}

.side-mask {
  display: none;
}

.topbar-crumb {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
}

.crumb-eyebrow {
  font-size: 11px;
  letter-spacing: 0.14em;
  color: var(--app-text-muted);
}

.crumb-title {
  font-size: 15.5px;
  font-weight: 700;
  letter-spacing: -0.015em;
  color: var(--app-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.env-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 11px;
  font-size: 12px;
  color: #3f5b6c;
  white-space: nowrap;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(148, 183, 209, 0.3);
  border-radius: 999px;
}

.env-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #10b981;
  box-shadow: 0 0 0 3px rgba(16, 185, 129, 0.14);
}

.env-chip.bad {
  color: #b91c1c;
  background: #fef2f2;
}

.env-chip.bad .env-dot {
  background: #ef4444;
  box-shadow: 0 0 0 3px rgba(239, 68, 68, 0.14);
}

.topbar-link {
  padding: 6px 8px;
  font-size: 12.5px;
  color: #0c6f9e;
  background: transparent;
  border: none;
  border-radius: 8px;
  cursor: pointer;
  white-space: nowrap;
  transition: background-color var(--app-transition);
}

.link-icon {
  display: none;
  font-size: 16px;
}

.topbar-link:hover {
  background: rgba(224, 242, 254, 0.9);
}

/* 窄屏把「修改密码」收成锁形图标键，避免文字竖排挤出顶栏 */
@media (max-width: 900px) {
  .topbar-link {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    width: 34px;
    height: 34px;
    padding: 0;
    background: rgba(255, 255, 255, 0.78);
    border: 1px solid rgba(148, 183, 209, 0.32);
    border-radius: 10px;
  }

  .topbar-link .link-label {
    display: none;
  }

  .topbar-link .link-icon {
    display: inline-flex;
  }
}

/* 顶栏提醒铃铛：数字角标直接取概览预警条数 */
.topbar-bell {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  color: #4b6d84;
  background: rgba(255, 255, 255, 0.78);
  border: 1px solid rgba(148, 183, 209, 0.32);
  border-radius: 10px;
  cursor: pointer;
  transition: color var(--app-transition), background var(--app-transition),
    border-color var(--app-transition);
}

.topbar-bell:hover {
  color: #1d4ed8;
  background: #ffffff;
  border-color: rgba(96, 165, 250, 0.55);
}

.topbar-bell .el-icon {
  font-size: 16px;
}

.bell-badge {
  position: absolute;
  top: -5px;
  right: -5px;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  font-size: 10px;
  font-style: normal;
  line-height: 16px;
  color: #ffffff;
  text-align: center;
  background: linear-gradient(145deg, #f87171, #dc2626);
  border: 1.5px solid #ffffff;
  border-radius: 999px;
}

/* 右上角管理员胶囊 */
.topbar-user {
  display: flex;
  align-items: center;
  gap: 9px;
  margin-left: 4px;
  padding: 4px 12px 4px 5px;
  background: rgba(255, 255, 255, 0.78);
  border: 1px solid rgba(148, 183, 209, 0.32);
  border-radius: 999px;
}

.tu-avatar {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  font-size: 12.5px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(145deg, #60a5fa, #2563eb);
  border-radius: 50%;
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.45);
}

.tu-text {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
  white-space: nowrap;
}

.tu-text b {
  font-size: 12.5px;
  font-weight: 650;
  color: #163243;
}

.tu-text em {
  font-size: 10.5px;
  font-style: normal;
  color: #7c98ab;
}

.admin-body {
  flex: 1;
  width: 100%;
  max-width: 1480px;
  margin: 0 auto;
  padding: 26px 30px 48px;
}

/* 按钮统一成冷蓝：主按钮渐变，次按钮玻璃白 */
.admin-body :deep(.el-button) {
  border-radius: 10px;
  font-weight: 500;
}

/* 只给实心主按钮上渐变，link / text 型按钮保持透明，否则表格操作列会变成色块 */
.admin-body :deep(.el-button--primary:not(.is-link):not(.is-text)) {
  background: linear-gradient(145deg, #3b82f6, #2563eb);
  border-color: transparent;
  box-shadow: 0 8px 18px -12px rgba(37, 99, 235, 0.7);
}

.admin-body :deep(.el-button--primary:not(.is-link):not(.is-text):hover) {
  background: linear-gradient(145deg, #60a5fa, #1d4ed8);
}

.admin-body :deep(.el-button--default) {
  color: #33556b;
  background: rgba(255, 255, 255, 0.86);
  border-color: rgba(148, 183, 209, 0.4);
}

.admin-body :deep(.el-button--default:hover) {
  color: #1d4ed8;
  background: #ffffff;
  border-color: rgba(96, 165, 250, 0.6);
}

.admin-body :deep(.el-radio-button__inner) {
  border-color: rgba(148, 183, 209, 0.4);
  color: #3f5b6c;
  background: rgba(255, 255, 255, 0.8);
}

.admin-body :deep(.el-radio-button__original-radio:checked + .el-radio-button__inner) {
  color: #ffffff;
  background: linear-gradient(145deg, #3b82f6, #2563eb);
  border-color: #2563eb;
  box-shadow: -1px 0 0 0 #2563eb;
}

/* 内嵌页面自带 .page 内边距，嵌进后台内容区会双重留白，这里收平 */
.admin-body :deep(.page) {
  max-width: none;
  padding: 0;
}

.admin-body :deep(.page-header) {
  margin-bottom: 18px;
  padding-bottom: 14px;
  border-bottom-color: rgba(148, 183, 209, 0.28);
}

.admin-body :deep(.page-header h2) {
  color: #10293c;
}

.admin-body :deep(.page-header p) {
  color: #5b7a8f;
}

/* 表格必须落在实底上：玻璃面板里再叠半透明表格会发糊 */
.admin-body :deep(.el-table) {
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

/* 管理端的首屏 hero 改成蓝调，避免暖绿光晕落在冷色背景上显得突兀 */
.admin-body :deep(.app-hero.tone-dark) {
  background: radial-gradient(120% 165% at 88% -20%, #106a80 0%, #0a3d52 48%, #06222e 100%);
}

.admin-body :deep(.app-hero.tone-dark .hero-orb) {
  opacity: 0.55;
}

.admin-body :deep(.el-table th.el-table__cell) {
  font-weight: 650;
  font-size: 12.5px;
  color: var(--b-text-sub);
  background: #f1f8fc;
  border-bottom-color: rgba(30, 84, 116, 0.14);
}

.admin-body :deep(.el-table td.el-table__cell) {
  border-bottom-color: rgba(30, 84, 116, 0.08);
}

.admin-body :deep(.el-table .el-table__row:hover > td.el-table__cell) {
  background: #eef7fc;
}

/* 空表格不撑到 180px，页面不至于因为没数据留下大片空白 */
.admin-body :deep(.el-table__empty-block) {
  min-height: 128px;
}

/* 表单控件在冷色底上统一成冷白，聚焦环改成蓝色 */
.admin-body :deep(.el-input__wrapper),
.admin-body :deep(.el-select__wrapper),
.admin-body :deep(.el-range-editor.el-input__wrapper),
.admin-body :deep(.el-textarea__inner) {
  background: rgba(255, 255, 255, 0.92);
  box-shadow: 0 0 0 1px rgba(30, 84, 116, 0.18) inset;
}

.admin-body :deep(.el-input__wrapper:hover),
.admin-body :deep(.el-select__wrapper:hover),
.admin-body :deep(.el-range-editor.el-input__wrapper:hover) {
  box-shadow: 0 0 0 1px rgba(14, 116, 166, 0.34) inset;
}

.admin-body :deep(.el-input__wrapper.is-focus),
.admin-body :deep(.el-select__wrapper.is-focused),
.admin-body :deep(.el-range-editor.el-input__wrapper.is-active) {
  box-shadow: 0 0 0 1px #0ea5e9 inset, 0 0 0 4px rgba(14, 165, 233, 0.14);
}

.admin-body :deep(.el-input__inner::placeholder),
.admin-body :deep(.el-range-input::placeholder) {
  color: #7c93a3;
}

.module-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  margin: 2px 2px 16px;
}

.module-head h2 {
  margin: 0;
  font-size: 22px;
  font-weight: 750;
  letter-spacing: -0.03em;
  color: var(--app-text);
}

.module-head p {
  margin: 7px 0 0;
  font-size: 13px;
  color: var(--app-text-muted);
}

.module-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: none;
}

.panel {
  padding: 20px 22px 22px;
  background: var(--glass-surface);
  border: 1px solid var(--glass-stroke);
  border-radius: 22px;
  box-shadow: var(--glass-shadow);
  backdrop-filter: blur(var(--glass-blur)) saturate(1.25);
  -webkit-backdrop-filter: blur(var(--glass-blur)) saturate(1.25);
}

.stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin-top: 18px;
}

.stat-card {
  position: relative;
  padding: 20px 20px 18px;
  background: var(--glass-surface);
  border: 1px solid var(--glass-stroke);
  border-radius: 22px;
  box-shadow: var(--glass-shadow);
  backdrop-filter: blur(var(--glass-blur)) saturate(1.25);
  -webkit-backdrop-filter: blur(var(--glass-blur)) saturate(1.25);
  transition: transform var(--app-transition), box-shadow var(--app-transition),
    border-color var(--app-transition);
}

.stat-card:hover {
  transform: translateY(-3px);
  border-color: rgba(14, 116, 166, 0.28);
  box-shadow: var(--glass-shadow-hover);
}

/* 顶部一条极淡冷色渐变：卡片有了方向感，又不会抢数字 */
.stat-card::before {
  content: '';
  position: absolute;
  left: 20px;
  right: 20px;
  top: 0;
  height: 2px;
  border-radius: 0 0 3px 3px;
  background: linear-gradient(90deg, #38bdf8, transparent 84%);
  opacity: 0.35;
  pointer-events: none;
  transition: opacity var(--app-transition);
}

.stat-card:hover::before {
  opacity: 0.7;
}

.stat-icon {
  position: absolute;
  top: 18px;
  right: 18px;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  font-size: 18px;
  color: #0d6f67;
  background: var(--app-primary-soft);
  border: 1px solid rgba(15, 118, 110, 0.12);
  border-radius: 13px;
}

.stat-card.blue .stat-icon {
  color: #1d6fb8;
  background: #eef5fb;
  border-color: rgba(29, 111, 184, 0.14);
}

.stat-card.orange .stat-icon {
  color: #b4701f;
  background: var(--app-accent-soft);
  border-color: rgba(217, 154, 78, 0.2);
}

.stat-card.red .stat-icon {
  color: #b93a4c;
  background: var(--app-danger-soft);
  border-color: rgba(217, 85, 99, 0.16);
}

.stat-card.slate .stat-icon {
  color: #5b6b66;
  background: var(--app-surface-2);
  border-color: var(--app-border);
}

.stat-label {
  font-size: 13px;
  font-weight: 500;
  color: var(--app-text-sub);
}

.stat-value {
  margin-top: 12px;
  font-size: 32px;
  font-weight: 750;
  letter-spacing: -1.2px;
  line-height: 1.05;
  color: var(--app-text);
  font-variant-numeric: tabular-nums;
}

.stat-hint {
  margin-top: 6px;
  font-size: 12px;
  color: var(--app-text-muted);
}

.alerts {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}

.alert-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  font-size: 13px;
  border-radius: 8px;
  background: #f0fdfa;
  color: #0f766e;
}

.alert-item.is-clickable {
  cursor: pointer;
  transition: transform var(--app-transition), box-shadow var(--app-transition);
}

.alert-item.is-clickable:hover {
  transform: translateX(2px);
  box-shadow: 0 8px 18px -16px currentColor;
}

.alert-item.is-clickable:focus-visible {
  outline: 2px solid currentColor;
  outline-offset: 1px;
}

.alert-item.warning {
  background: #fffbeb;
  color: #b45309;
}

.alert-item.danger {
  background: #fef2f2;
  color: #b91c1c;
}

.alert-item.info {
  background: #eff6ff;
  color: #1d4ed8;
}

.alert-text {
  flex: 1;
  min-width: 0;
}

.alert-action {
  flex: none;
  padding: 0;
  font-size: 12px;
  color: inherit;
  white-space: nowrap;
  background: transparent;
  border: none;
  opacity: 0.85;
  cursor: pointer;
}

.alert-action:hover {
  opacity: 1;
  text-decoration: underline;
}

.alert-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: currentColor;
}

.spacer {
  flex: 1;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.filter {
  width: 170px;
}

.filter.wide {
  width: 230px;
}

.filter.narrow {
  width: 125px;
}

.filter.date {
  width: 250px;
}

.audit-tip {
  font-size: 12.5px;
  color: var(--app-text-muted);
}

.pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 14px;
  flex-wrap: wrap;
  gap: 10px;
}

@media (max-width: 900px) {
  .toolbar .filter,
  .toolbar .filter.wide,
  .toolbar .filter.narrow,
  .toolbar .filter.date {
    width: 100%;
  }

  .toolbar .spacer {
    display: none;
  }

  .pager {
    justify-content: center;
  }

  .audit-tip {
    display: none;
  }
}

.muted {
  color: var(--app-text-muted);
}

.warn {
  color: #dc2626;
  font-weight: 600;
}

:deep(.risk-row) {
  background: #fff7f7;
}

:deep(.risk-row:hover > td) {
  background: #ffecec !important;
}

.legend {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12.5px;
  color: var(--app-text-muted);
}

.legend-dot {
  width: 10px;
  height: 10px;
  border-radius: 2px;
  background: #3b82f6;
}

.legend-dot.finished {
  background: #93c5fd;
}

.legend-dot.audits {
  background: #c4b5fd;
}

/* 可点击的数据表：整行下钻，当前下钻社区高亮 */
.is-clickable-table {
  --el-table-row-hover-bg-color: #eef6ff;
}

.is-clickable-table :deep(.el-table__row) {
  cursor: pointer;
}

.community-table :deep(.el-table__row.is-drilling > td) {
  background: #e6f1ff !important;
}

.community-table :deep(.el-table__row.is-drilling td:first-child) {
  box-shadow: inset 3px 0 0 #2563eb;
}

.section-title {
  margin: 22px 0 10px;
  font-size: 15px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--app-text);
}

.obs-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
  gap: 12px;
}

.obs-card {
  padding: 17px 19px;
  background: rgba(255, 255, 255, 0.58);
  border: 1px solid rgba(30, 84, 116, 0.12);
  border-radius: 16px;
}

.obs-title {
  font-size: 12.5px;
  color: var(--app-text-muted);
}

.obs-value {
  margin-top: 8px;
  font-size: 23px;
  font-weight: 750;
  letter-spacing: -0.6px;
  color: var(--app-text);
  font-variant-numeric: tabular-nums;
}

.obs-sub {
  margin-top: 4px;
  font-size: 12.5px;
  color: var(--app-text-muted);
}

.dialog-tip {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.6;
  color: #475569;
}

.dialog-warn {
  margin: 10px 0 0;
  font-size: 13px;
  color: #b45309;
}

.dialog-input {
  margin-top: 10px;
}

.audit-detail {
  font-size: 13px;
}

.detail-row {
  display: flex;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 1px dashed var(--app-border);
  color: var(--app-text);
  word-break: break-all;
}

.detail-row span {
  flex: 0 0 60px;
  color: var(--app-text-muted);
}

/* 不支持毛玻璃时回退为接近实底的白，保证文字对比度不下降 */
@supports not ((backdrop-filter: blur(2px)) or (-webkit-backdrop-filter: blur(2px))) {
  .panel,
  .stat-card {
    background: rgba(255, 255, 255, 0.94);
  }

  .admin-topbar {
    background: rgba(248, 252, 255, 0.96);
  }
}

@media (max-width: 1200px) {
  .stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 900px) {
  .admin-shell {
    display: block;
  }

  /* 手机上多层毛玻璃会拖慢滚动，统一关掉模糊并提高底色不透明度 */
  .admin-topbar {
    background: rgba(248, 252, 255, 0.96);
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
  }

  .panel,
  .stat-card {
    background: rgba(255, 255, 255, 0.9);
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
  }

  /* 窄屏把侧栏收成抽屉：顶栏菜单按钮唤出，遮罩点击关闭，避免横向导航条挤占内容 */
  .admin-side {
    position: fixed;
    top: 0;
    left: 0;
    z-index: 60;
    width: 264px;
    height: 100vh;
    transform: translateX(-100%);
    border-right: 1px solid rgba(148, 183, 209, 0.3);
    border-bottom: none;
    box-shadow: 24px 0 60px -30px rgba(15, 58, 92, 0.6);
  }

  .admin-shell.nav-open .admin-side {
    transform: translateX(0);
  }

  .side-mask {
    display: block;
    position: fixed;
    inset: 0;
    z-index: 55;
    background: rgba(13, 42, 66, 0.42);
    backdrop-filter: blur(2px);
  }

  .side-nav {
    flex-direction: column;
    gap: 0;
    padding-top: 4px;
    overflow-y: auto;
  }

  .nav-group-title {
    display: block;
  }

  .nav-item {
    width: 100%;
    height: 42px;
    margin-bottom: 4px;
    padding: 0 12px;
    justify-content: flex-start;
    white-space: normal;
  }

  .side-footer {
    display: block;
  }

  .side-close {
    display: inline-flex;
  }

  .menu-icon-desktop {
    display: none;
  }

  .menu-icon-mobile {
    display: inline-flex;
  }

  .admin-topbar {
    padding: 0 14px;
  }

  .topbar-menu {
    width: 36px;
    height: 36px;
  }

  .env-chip:nth-of-type(n + 2) {
    display: none;
  }

  .admin-body {
    padding: 16px 14px 32px;
  }
}

@media (max-width: 720px) {
  .crumb-eyebrow {
    display: none;
  }

  .env-chip {
    display: none;
  }

  .module-head {
    flex-direction: column;
    align-items: flex-start;
  }

  .stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .stat-value {
    font-size: 24px;
  }

  .filter,
  .filter.wide,
  .filter.date {
    width: 100%;
  }
}

/* 干预效果看板 */
.effect-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.effect-toolbar-note {
  margin-left: auto;
}
.effect-kpi {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
.effect-kpi-card {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 16px 18px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(148, 183, 209, 0.28);
  border-radius: 16px;
  box-shadow: inset 0 1px 0 #ffffff;
}
.effect-kpi-card.primary {
  background: rgba(234, 242, 254, 0.9);
  border-color: rgba(96, 165, 250, 0.34);
}
.effect-kpi-label {
  font-size: 12px;
  color: var(--app-text-muted);
}
.effect-kpi-value {
  font-size: 27px;
  font-weight: 750;
  letter-spacing: -0.8px;
  line-height: 1.05;
  color: var(--app-text);
}
.effect-kpi-card.primary .effect-kpi-value {
  color: var(--app-primary);
}
.effect-kpi-value small {
  font-size: 12px;
  font-weight: 400;
  color: var(--app-text-muted);
}
.effect-kpi-sub {
  font-size: 11px;
  color: var(--app-text-muted);
  line-height: 1.5;
}
.effect-good {
  color: #15803d;
}
.effect-note-box {
  padding: 12px 14px;
  margin-bottom: 18px;
  font-size: 13px;
  line-height: 1.65;
  color: var(--app-text-sub);
  background: var(--app-surface-2);
  border-left: 3px solid var(--app-primary);
  border-radius: 10px;
}
.effect-hint {
  margin: 4px 0 10px;
}
.effect-table {
  width: 100%;
  margin-bottom: 18px;
}
.effect-empty {
  padding: 20px 0;
  text-align: center;
}
.effect-caveats {
  margin: 6px 0 0;
  padding-left: 20px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--app-text-muted);
}

/* ---------- 区域驾驶舱 ---------- */
.ck-sub {
  font-size: 12px;
  color: var(--app-text-muted);
}
.effect-kpi-card.danger {
  background: #fef4f4;
  border-color: #fbe2e2;
}
.effect-kpi-card.danger .effect-kpi-value {
  color: #dc2626;
}
.effect-kpi-card.warn {
  background: #fffaf0;
  border-color: #fdefd5;
}
.effect-kpi-card.warn .effect-kpi-value {
  color: #b45309;
}
.text-danger {
  color: #dc2626;
  font-weight: 600;
}
.text-muted {
  color: var(--app-text-muted);
}

.risk-band {
  padding: 14px 16px;
  margin-bottom: 16px;
  background: rgba(255, 255, 255, 0.68);
  border: 1px solid rgba(148, 183, 209, 0.26);
  border-radius: 16px;
}
.band-head {
  display: flex;
  gap: 10px;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 10px;
}
.band-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text);
}
.band-bar {
  display: flex;
  gap: 3px;
  align-items: stretch;
  height: 14px;
  overflow: hidden;
  border-radius: 999px;
  background: rgba(96, 165, 250, 0.12);
}
.band-seg {
  height: 100%;
  transition: width var(--app-transition);
}
.band-seg.danger { background: #dc2626; }
.band-seg.warn { background: #ea580c; }
.band-seg.notice { background: #d9a406; }
.band-seg.calm { background: linear-gradient(90deg, #60a5fa, #2563eb); }
.band-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  font-size: 11px;
  color: var(--app-text-muted);
}
.band-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 16px;
  margin-top: 10px;
}
.legend-item {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  font-size: 12px;
  color: var(--app-text-sub);
}
.legend-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
}
.legend-dot.danger { background: #dc2626; }
.legend-dot.warn { background: #ea580c; }
.legend-dot.notice { background: #d9a406; }
.legend-dot.calm { background: #0d9488; }

.community-table {
  border-radius: var(--app-radius-md);
}
.drill-panel {
  padding: 14px 16px;
  margin-top: 16px;
  background: var(--app-surface);
  border: 1px solid var(--app-border-strong);
  border-radius: var(--app-radius-md);
  box-shadow: var(--app-shadow-sm);
}
.drill-head {
  display: flex;
  gap: 12px;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 10px;
}
.drill-head h3 {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text);
}
.drill-head p {
  margin: 4px 0 0;
  font-size: 12px;
}
.risk-tag {
  font-weight: 600;
  font-size: 12px;
}
.cockpit-note {
  margin: 14px 0 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--app-text-muted);
}

/* ---------- 质量治理 ---------- */
.quality-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 22px;
  padding: 10px 14px;
  margin-bottom: 16px;
  font-size: 12px;
  color: var(--app-text-sub);
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-sm);
}
.quality-strip b {
  color: var(--app-text);
}
.quality-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}
/* 两栏版：调配方案与结论篇幅长，三栏会挤成窄条 */
.quality-grid.two {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
/* 负荷率单元格：条 + 百分比，条超过 100% 时变红表示编制已撑不住 */
.load-cell {
  display: flex;
  gap: 8px;
  align-items: center;
}
.load-cell .attr-bar {
  flex: 1;
  min-width: 46px;
}
.load-cell span {
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  color: var(--app-text-muted);
}
.attr-bar.over i {
  background: linear-gradient(90deg, #fca5a5, #dc2626);
}
.quality-block {
  padding: 14px 16px;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md);
}
.quality-block.wide {
  margin-bottom: 16px;
}
.quality-block-head {
  display: flex;
  gap: 10px;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 10px;
}
.quality-block-head h3 {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text);
}
.quality-block-head .muted {
  font-size: 12px;
}
.attr-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}
.attr-list li {
  display: grid;
  grid-template-columns: 78px 1fr auto;
  gap: 8px;
  align-items: center;
}
.attr-key {
  overflow: hidden;
  font-size: 12px;
  color: var(--app-text-sub);
  text-overflow: ellipsis;
  white-space: nowrap;
}
.attr-bar {
  height: 8px;
  overflow: hidden;
  border-radius: 999px;
  background: rgba(15, 118, 110, 0.08);
}
.attr-bar i {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #5eead4, #0d9488);
  transition: width var(--app-transition);
}
.attr-val {
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  color: var(--app-text-muted);
  white-space: nowrap;
}
.attr-empty {
  display: block;
  padding: 6px 0;
  font-size: 12px;
  color: var(--app-text-muted);
}
/* 趋势块：结论一句话 + 每周一根条。条长按超时率相对最大值，全部为 0 时保留 2% 可见 */
.trend-verdict {
  margin: 0 0 12px;
  padding: 8px 12px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--app-text);
  background: var(--app-primary-soft);
  border-left: 3px solid var(--app-primary);
  border-radius: var(--app-radius-sm);
}
.trend-verdict.improving {
  color: #0f766e;
  background: #ecfdf5;
  border-left-color: #0d9488;
}
.trend-verdict.worsening {
  color: #b91c1c;
  background: #fef2f2;
  border-left-color: #dc2626;
}
.trend-verdict.insufficient {
  color: var(--app-text-sub);
  background: var(--app-surface-2);
  border-left-color: var(--app-border-strong);
}
.trend-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin: 0;
  padding: 0;
  list-style: none;
}
.trend-list li {
  display: grid;
  grid-template-columns: 148px 1fr 116px 78px;
  gap: 10px;
  align-items: center;
}
.trend-label {
  font-size: 12px;
  color: var(--app-text-sub);
  white-space: nowrap;
}
.trend-bar {
  height: 8px;
  overflow: hidden;
  border-radius: 999px;
  background: rgba(15, 118, 110, 0.08);
}
.trend-bar i {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #fca5a5, #dc2626);
  transition: width var(--app-transition);
}
/* 未结案的批次用灰条：能看出量，但不能被当成"这周超时率低" */
.trend-bar i.is-pending {
  background: linear-gradient(90deg, #cbd5e1, var(--app-text-muted));
}
.trend-val {
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  color: var(--app-text-muted);
  white-space: nowrap;
}
.trend-tag {
  padding: 1px 6px;
  font-size: 11px;
  color: var(--app-text-muted);
  text-align: center;
  white-space: nowrap;
  background: var(--app-surface-2);
  border-radius: 999px;
}
.trend-tag.is-pending {
  color: #92400e;
  background: #fef3c7;
}
.trend-note {
  margin: 12px 0 0;
  font-size: 12px;
  line-height: 1.6;
}
.advice {
  padding: 14px 16px;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md);
}
.advice-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}
.advice-item {
  display: flex;
  gap: 10px;
  align-items: flex-start;
  padding: 10px 12px;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-left-width: 3px;
  border-radius: var(--app-radius-sm);
}
.advice-item.danger {
  border-left-color: #ef4444;
  background: #fffafa;
}
.advice-item.warn {
  border-left-color: #f59e0b;
  background: #fffdf7;
}
.advice-item.calm {
  border-left-color: #0d9488;
}
.advice-dot {
  flex: none;
  width: 8px;
  height: 8px;
  margin-top: 5px;
  border-radius: 50%;
  background: currentColor;
  color: #cbd5e1;
}
.advice-item.danger .advice-dot { color: #ef4444; }
.advice-item.warn .advice-dot { color: #f59e0b; }
.advice-item.calm .advice-dot { color: #0d9488; }
.advice-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
}
.advice-detail {
  margin-top: 3px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--app-text-sub);
}

/* ===== 扩展：目标考核 / 规则运营 / 模型与审计 ===== */
.kpi-cell { display: flex; flex-direction: column; gap: 2px; font-size: 12px; color: var(--app-text-sub); }
.kpi-cell b { font-size: 16px; color: var(--app-text); }
.kpi-cell.good b { color: #0f766e; }
.kpi-cell.warn b { color: #d97706; }
.kpi-cell.bad b { color: #dc2626; }
.kpi-cell.na b { color: #94a3b8; }
/* 窄屏 KPI 卡片：动态指标列在手机上一格一个，改目标按钮跟着指标走 */
.kpi-metrics {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(148px, 1fr));
  gap: 10px;
  margin-top: 12px;
}
.kpi-metric {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 10px 12px;
  font-size: 12px;
  color: var(--app-text-sub);
  background: rgba(15, 118, 110, 0.04);
  border: 1px solid rgba(15, 118, 110, 0.12);
  border-radius: 10px;
}
.kpi-metric b { font-size: 17px; color: var(--app-text); }
.kpi-metric.good b { color: #0f766e; }
.kpi-metric.warn b { color: #d97706; }
.kpi-metric.bad b { color: #dc2626; }
.kpi-metric.na b { color: #94a3b8; }
.kpi-metric .el-button {
  align-self: flex-start;
  margin-top: 2px;
}
.kpi-metric-label { font-size: 12px; color: var(--app-text-sub); }
.kpi-metric-target { font-size: 11px; color: var(--app-text-muted); }
/* 资源配置窄屏卡片里的负荷条 */
.mc-load {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
  font-size: 12px;
  color: var(--app-text-sub);
}
.mc-load .attr-bar { flex: 1; }
.price-editor { display: flex; flex-wrap: wrap; gap: 8px; margin: 10px 0 4px; }
.price-chip { display: flex; align-items: center; gap: 8px; padding: 6px 10px; border-radius: 8px; border: 1px solid rgba(148, 163, 184, 0.25); font-size: 12px; color: var(--app-text-sub); }
.price-chip b { color: var(--app-text); }
.anomaly-list { display: flex; flex-direction: column; gap: 10px; }
.anomaly-item { padding: 12px 14px; border-radius: 10px; border: 1px solid rgba(148, 163, 184, 0.25); }
.anomaly-item.high { border-color: rgba(220, 38, 38, 0.35); background: rgba(220, 38, 38, 0.04); }
.anomaly-item.medium { border-color: rgba(217, 119, 6, 0.35); background: rgba(217, 119, 6, 0.04); }
.anomaly-head { display: flex; align-items: center; gap: 10px; font-size: 13px; color: var(--app-text); flex-wrap: wrap; }
.anomaly-suggestion { margin-top: 6px; font-size: 12px; color: var(--app-text-sub); }

@media (max-width: 900px) {
  .effect-kpi { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .effect-toolbar-note { margin-left: 0; }
  .quality-grid { grid-template-columns: 1fr; }
  /* 两栏版特异性高于上面那条，窄屏要单独压平，否则会挤成两列各半宽 */
  .quality-grid.two { grid-template-columns: 1fr; }
  /* 趋势行在窄屏去掉结案标签，让条和数字先活下来 */
  .trend-list li { grid-template-columns: 112px 1fr 104px; }
  .trend-tag { display: none; }
}

/* ===== 运营概览 2.0：渐变欢迎横幅 + KPI + 双栏面板 ===== */
.ov-hero {
  position: relative;
  display: flex;
  align-items: stretch;
  gap: 26px;
  overflow: hidden;
  padding: 30px 32px;
  color: #ecf5ff;
  background:
    radial-gradient(130% 150% at 86% -26%, #4f8ef7 0%, #1f5fdd 40%, #123f9e 72%, #0a2a66 100%);
  border-radius: 26px;
  box-shadow: 0 32px 64px -34px rgba(16, 54, 130, 0.62), inset 0 1px 0 rgba(255, 255, 255, 0.18);
  animation: ovHeroIn 0.5s cubic-bezier(0.22, 0.61, 0.36, 1) both;
}

@keyframes ovHeroIn {
  from {
    opacity: 0;
    transform: translateY(10px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

.ov-hero-grid {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.055) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.055) 1px, transparent 1px);
  background-size: 42px 42px;
  -webkit-mask-image: radial-gradient(90% 90% at 78% 0%, #000 10%, transparent 78%);
  mask-image: radial-gradient(90% 90% at 78% 0%, #000 10%, transparent 78%);
}

.ov-hero-glow {
  position: absolute;
  border-radius: 50%;
  pointer-events: none;
}

.ov-hero-glow.glow-a {
  width: 420px;
  height: 420px;
  right: -110px;
  top: -190px;
  background: radial-gradient(circle, rgba(147, 197, 253, 0.42), transparent 66%);
}

.ov-hero-glow.glow-b {
  width: 320px;
  height: 320px;
  left: -120px;
  bottom: -200px;
  background: radial-gradient(circle, rgba(167, 139, 250, 0.26), transparent 66%);
}

.ov-hero-main {
  position: relative;
  z-index: 1;
  flex: 1;
  min-width: 0;
}

.ov-eyebrow {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 11px;
  letter-spacing: 0.16em;
  color: rgba(219, 236, 255, 0.72);
}

.ov-eyebrow em {
  padding-left: 10px;
  font-style: normal;
  letter-spacing: 0.04em;
  color: rgba(206, 227, 255, 0.55);
  border-left: 1px solid rgba(255, 255, 255, 0.22);
}

.ov-hero h1 {
  margin: 14px 0 9px;
  font-size: clamp(24px, 2.4vw, 32px);
  font-weight: 700;
  letter-spacing: -0.6px;
  line-height: 1.25;
}

.ov-hero p {
  max-width: 640px;
  margin: 0;
  font-size: 13.5px;
  line-height: 1.75;
  color: rgba(226, 240, 255, 0.72);
}

.ov-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 16px;
}

.ov-chip {
  padding: 5px 11px;
  font-size: 12px;
  color: rgba(240, 248, 255, 0.88);
  background: rgba(255, 255, 255, 0.12);
  border: 1px solid rgba(255, 255, 255, 0.18);
  border-radius: 999px;
  backdrop-filter: blur(8px);
}

.ov-chip.ok {
  color: #bbf7d0;
  background: rgba(16, 185, 129, 0.2);
  border-color: rgba(110, 231, 183, 0.42);
}

.ov-chip.warn {
  color: #fde68a;
  background: rgba(245, 158, 11, 0.2);
  border-color: rgba(253, 230, 138, 0.42);
}

.ov-chip.danger {
  color: #fecaca;
  background: rgba(239, 68, 68, 0.22);
  border-color: rgba(252, 165, 165, 0.45);
}

.ov-hero-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 20px;
}

.ov-btn {
  padding: 9px 16px;
  font-size: 13px;
  color: #eaf4ff;
  background: rgba(255, 255, 255, 0.14);
  border: 1px solid rgba(255, 255, 255, 0.26);
  border-radius: 11px;
  cursor: pointer;
  backdrop-filter: blur(8px);
  transition: background var(--app-transition), border-color var(--app-transition),
    transform var(--app-transition);
}

.ov-btn:hover {
  background: rgba(255, 255, 255, 0.24);
  border-color: rgba(255, 255, 255, 0.4);
  transform: translateY(-1px);
}

.ov-btn.primary {
  font-weight: 650;
  color: #10408f;
  background: #ffffff;
  border-color: #ffffff;
  box-shadow: 0 12px 24px -14px rgba(4, 22, 66, 0.6);
}

.ov-btn.primary:hover {
  background: #f2f8ff;
}

.ov-spot {
  position: relative;
  z-index: 1;
  flex: none;
  width: 296px;
  padding: 18px 18px 16px;
  background: rgba(255, 255, 255, 0.13);
  border: 1px solid rgba(255, 255, 255, 0.24);
  border-radius: 20px;
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.2);
  backdrop-filter: blur(18px) saturate(1.2);
}

.ov-spot-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.ov-spot-head span {
  font-size: 12px;
  color: rgba(219, 236, 255, 0.7);
}

.ov-spot-head b {
  font-size: 34px;
  font-weight: 750;
  letter-spacing: -1.4px;
  line-height: 1.05;
  color: #ffffff;
  font-variant-numeric: tabular-nums;
}

.ov-spark {
  display: flex;
  align-items: flex-end;
  gap: 6px;
  height: 76px;
  margin-top: 14px;
}

.ov-spark-col {
  flex: 1;
  display: flex;
  align-items: flex-end;
  justify-content: center;
  height: 100%;
}

.ov-spark-col i {
  width: 100%;
  max-width: 24px;
  border-radius: 6px 6px 3px 3px;
  background: linear-gradient(180deg, #dbeafe, #60a5fa);
  box-shadow: 0 0 14px rgba(147, 197, 253, 0.35);
  transition: height 0.4s ease;
}

.ov-spark-empty {
  width: 100%;
  font-size: 12px;
  text-align: center;
  color: rgba(219, 236, 255, 0.6);
}

.ov-spot-foot {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  margin-top: 12px;
  font-size: 11.5px;
  color: rgba(226, 240, 255, 0.78);
}

.sdot {
  display: inline-block;
  width: 6px;
  height: 6px;
  margin-right: 5px;
  border-radius: 50%;
  vertical-align: 1px;
}

.sdot.done {
  background: #6ee7b7;
}

.sdot.audit {
  background: #c4b5fd;
}

/* KPI：核心四张卡 */
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin-top: 18px;
}

.kpi-card {
  position: relative;
  overflow: hidden;
  padding: 18px 20px 16px;
  background: rgba(255, 255, 255, 0.8);
  border: 1px solid rgba(148, 183, 209, 0.28);
  border-radius: 20px;
  box-shadow: 0 20px 42px -34px rgba(15, 58, 92, 0.6), inset 0 1px 0 #ffffff;
  backdrop-filter: blur(14px) saturate(1.2);
  -webkit-backdrop-filter: blur(14px) saturate(1.2);
  transition: transform var(--app-transition), box-shadow var(--app-transition),
    border-color var(--app-transition);
}

.kpi-card:hover {
  transform: translateY(-3px);
  border-color: rgba(96, 165, 250, 0.42);
  box-shadow: 0 26px 48px -32px rgba(15, 58, 92, 0.62), inset 0 1px 0 #ffffff;
}

/* 右上角一层淡色光斑，卡片有方向感但不抢数字 */
.kpi-card::after {
  content: '';
  position: absolute;
  right: -46px;
  top: -56px;
  width: 140px;
  height: 140px;
  border-radius: 50%;
  pointer-events: none;
  background: radial-gradient(circle, rgba(96, 165, 250, 0.16), transparent 70%);
}

.kpi-card.red::after {
  background: radial-gradient(circle, rgba(251, 113, 133, 0.18), transparent 70%);
}

.kpi-card.slate::after {
  background: radial-gradient(circle, rgba(148, 163, 184, 0.16), transparent 70%);
}

.kpi-head {
  display: flex;
  align-items: center;
  gap: 9px;
}

.kpi-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  font-size: 17px;
  color: #1d6fb8;
  background: linear-gradient(145deg, #e8f4ff, #dbeafe);
  border: 1px solid rgba(96, 165, 250, 0.28);
  border-radius: 11px;
}

.kpi-card.teal .kpi-icon {
  color: #0e7490;
  background: linear-gradient(145deg, #e6fbff, #cffafe);
  border-color: rgba(34, 211, 238, 0.3);
}

.kpi-card.red .kpi-icon {
  color: #c2410c;
  background: linear-gradient(145deg, #fff4ee, #ffe4d6);
  border-color: rgba(251, 146, 60, 0.32);
}

.kpi-card.slate .kpi-icon {
  color: #55657a;
  background: linear-gradient(145deg, #f4f7fa, #e9eef5);
  border-color: rgba(148, 163, 184, 0.32);
}

.kpi-label {
  font-size: 13px;
  font-weight: 500;
  color: #3f5b6c;
}

.kpi-value {
  margin-top: 14px;
  font-size: 34px;
  font-weight: 750;
  line-height: 1.05;
  letter-spacing: -1.4px;
  color: #0f2a3d;
  font-variant-numeric: tabular-nums;
}

.kpi-card.red .kpi-value {
  color: #b42318;
}

.kpi-hint {
  margin-top: 6px;
  font-size: 12px;
  color: #6b8ba1;
}

/* ---------------- 概览可点击区域 ---------------- */
.kpi-card.is-clickable,
.kpi-mini.is-clickable,
.rank-item.is-clickable,
.audit-feed-item.is-clickable,
.ov-spot.is-clickable,
.env-chip-btn {
  cursor: pointer;
}

.kpi-card.is-clickable:focus-visible,
.kpi-mini.is-clickable:focus-visible,
.rank-item.is-clickable:focus-visible,
.audit-feed-item.is-clickable:focus-visible,
.env-chip-btn:focus-visible {
  outline: 2px solid rgba(37, 99, 235, 0.5);
  outline-offset: 2px;
}

.ov-spot.is-clickable:focus-visible {
  outline: 2px solid rgba(191, 219, 254, 0.9);
  outline-offset: 2px;
}

/* 大 KPI 卡右上角的「查看」提示，只在悬停/聚焦时出现 */
.kpi-go {
  position: absolute;
  top: 14px;
  right: 16px;
  z-index: 1;
  font-size: 11px;
  color: #2563eb;
  opacity: 0;
  transform: translateX(-4px);
  pointer-events: none;
  transition: opacity var(--app-transition), transform var(--app-transition);
}

.kpi-card.is-clickable:hover .kpi-go,
.kpi-card.is-clickable:focus-visible .kpi-go {
  opacity: 1;
  transform: translateX(0);
}

.rank-item.is-clickable {
  padding: 5px 6px;
  margin: -5px -6px;
  border-radius: 12px;
  transition: background-color var(--app-transition);
}

.rank-item.is-clickable:hover {
  background: rgba(219, 234, 254, 0.5);
}

.audit-feed-item.is-clickable {
  border-radius: 10px;
  transition: background-color var(--app-transition);
}

.audit-feed-item.is-clickable:hover {
  background: rgba(219, 234, 254, 0.42);
}

.ov-spot.is-clickable {
  transition: background-color var(--app-transition), border-color var(--app-transition);
}

.ov-spot.is-clickable:hover {
  background: rgba(255, 255, 255, 0.19);
  border-color: rgba(255, 255, 255, 0.4);
}

.env-chip-btn {
  font-family: inherit;
  cursor: pointer;
  transition: background-color var(--app-transition), border-color var(--app-transition);
}

.env-chip-btn:hover {
  background: #ffffff;
  border-color: rgba(96, 165, 250, 0.5);
}

/* 趋势柱点击后的当日明细 */
.trend-day-date {
  margin: 0 0 12px;
  font-size: 12.5px;
  color: #6b8ba1;
}

.trend-day-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.trend-day-item {
  padding: 12px 8px;
  text-align: center;
  background: rgba(219, 234, 254, 0.42);
  border: 1px solid rgba(148, 183, 209, 0.26);
  border-radius: 12px;
}

.trend-day-item span {
  display: block;
  font-size: 11.5px;
  color: #6b8ba1;
}

.trend-day-item b {
  display: block;
  margin-top: 6px;
  font-size: 22px;
  font-weight: 700;
  color: #1d4ed8;
  font-variant-numeric: tabular-nums;
}

.trend-day-item.done b {
  color: #2563eb;
}

.trend-day-item.audit b {
  color: #7c3aed;
}

.trend-day-note {
  margin: 12px 0 0;
  font-size: 12px;
  color: #5b7a8f;
}

.trend-day-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 16px;
}

/* 下钻名单点开后查看老人详情 */
.drill-table :deep(.el-table__row) {
  cursor: pointer;
}

.detail-drawer-head {
  display: flex;
  align-items: center;
  gap: 10px;
}

.detail-drawer-title {
  font-size: 16px;
  font-weight: 700;
  color: #10293c;
}

.elder-detail {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.info-detail-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 12px;
}

.info-detail-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  background: rgba(219, 234, 254, 0.32);
  border: 1px solid rgba(148, 183, 209, 0.22);
  border-radius: 10px;
}

.info-detail-row span {
  font-size: 11.5px;
  color: #7c98ab;
}

.info-detail-row b {
  font-size: 13px;
  font-weight: 600;
  color: #163243;
}

.info-detail-note {
  margin: 0;
  padding: 10px 12px;
  font-size: 12px;
  line-height: 1.7;
  color: #5b7a8f;
  background: rgba(239, 246, 255, 0.6);
  border: 1px solid rgba(148, 183, 209, 0.22);
  border-radius: 10px;
}

.info-detail-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
}

@media (max-width: 560px) {
  .info-detail-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

/* 首屏骨架：只有还没拿到任何概览数据时出现，手动刷新不会闪 */
.skeleton {
  position: relative;
  overflow: hidden;
  color: transparent !important;
  background: rgba(148, 183, 209, 0.2);
  border-radius: 8px;
}

.skeleton::after {
  content: '';
  position: absolute;
  inset: 0;
  transform: translateX(-100%);
  background: linear-gradient(90deg, transparent, rgba(255, 255, 255, 0.7), transparent);
  animation: skeletonShine 1.2s ease-in-out infinite;
}

.kpi-value.skeleton {
  width: 62%;
  min-height: 36px;
}

.kpi-hint.skeleton {
  width: 78%;
  height: 13px;
  margin-top: 8px;
}

.kpi-mini-value.skeleton {
  width: 46px;
  height: 22px;
}

@keyframes skeletonShine {
  to {
    transform: translateX(100%);
  }
}

@media (prefers-reduced-motion: reduce) {
  .skeleton::after {
    animation: none;
  }
}

/* 次级指标：横向紧凑条 */
.kpi-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-top: 14px;
}

.kpi-mini {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
  padding: 14px 16px;
  background: rgba(255, 255, 255, 0.68);
  border: 1px solid rgba(148, 183, 209, 0.24);
  border-radius: 16px;
  backdrop-filter: blur(12px) saturate(1.15);
  -webkit-backdrop-filter: blur(12px) saturate(1.15);
  transition: border-color var(--app-transition), background var(--app-transition);
}

.kpi-mini:hover {
  background: rgba(255, 255, 255, 0.86);
  border-color: rgba(96, 165, 250, 0.36);
}

.kpi-mini-icon {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  font-size: 16px;
  color: #3d7fb5;
  background: rgba(219, 234, 254, 0.75);
  border-radius: 10px;
}

.kpi-mini-icon.orange {
  color: #b4701f;
  background: rgba(254, 243, 199, 0.8);
}

.kpi-mini-icon.slate {
  color: #5b6b7c;
  background: rgba(233, 238, 245, 0.9);
}

.kpi-mini-main {
  display: flex;
  flex-direction: column;
  line-height: 1.2;
  min-width: 0;
}

.kpi-mini-label {
  font-size: 12px;
  color: #5b7a8f;
  white-space: nowrap;
}

.kpi-mini-value {
  font-size: 20px;
  font-weight: 700;
  color: #10293c;
  font-variant-numeric: tabular-nums;
}

/* 下方双栏面板 */
.ov-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.55fr) minmax(0, 1fr);
  gap: 16px;
  margin-top: 16px;
}

.ov-grid.lower {
  grid-template-columns: minmax(0, 1.25fr) minmax(0, 1fr);
}

.ov-panel {
  padding: 20px 22px;
}

.ov-panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.ov-panel-head h3 {
  margin: 0;
  font-size: 15.5px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: #10293c;
}

.ov-panel-head p {
  margin: 5px 0 0;
  font-size: 12px;
  color: #7c98ab;
}

.ov-link {
  flex: none;
  padding: 4px 2px;
  font-size: 12.5px;
  color: #1d6fb8;
  background: transparent;
  border: none;
  cursor: pointer;
}

.ov-link:hover {
  color: #0b4a85;
  text-decoration: underline;
}

.ov-empty {
  padding: 30px 0;
  font-size: 12.5px;
  text-align: center;
  color: #8ea6b6;
}

.ov-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
}

/* 排行榜 */
.rank-list {
  display: flex;
  flex-direction: column;
  gap: 15px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.rank-item {
  display: flex;
  align-items: center;
  gap: 10px;
}

.rank-no {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  font-size: 11px;
  font-weight: 700;
  color: #5b7a8f;
  background: #eef4f9;
  border-radius: 7px;
}

.rank-no.top {
  color: #ffffff;
  background: linear-gradient(145deg, #60a5fa, #2563eb);
  box-shadow: 0 6px 14px -8px rgba(37, 99, 235, 0.7);
}

.rank-main {
  flex: 1;
  min-width: 0;
}

.rank-line {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
}

.rank-name {
  overflow: hidden;
  font-size: 12.5px;
  font-weight: 600;
  color: #163243;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.rank-meta {
  flex: none;
  font-size: 11px;
  color: #8ea6b6;
  white-space: nowrap;
}

.rank-bar {
  height: 6px;
  overflow: hidden;
  background: rgba(96, 165, 250, 0.14);
  border-radius: 999px;
}

.rank-bar i {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #93c5fd, #2563eb);
  transition: width 0.4s ease;
}

.rank-rate {
  flex: none;
  min-width: 44px;
  font-size: 12.5px;
  font-weight: 650;
  color: #0f766e;
  text-align: right;
}

.rank-rate.low {
  color: #dc2626;
}

/* 审计动态 */
.audit-feed {
  display: flex;
  flex-direction: column;
  margin: 0;
  padding: 0;
  list-style: none;
}

.audit-feed-item {
  display: flex;
  gap: 10px;
  padding: 11px 0;
  border-bottom: 1px dashed rgba(148, 183, 209, 0.26);
}

.audit-feed-item:first-child {
  padding-top: 0;
}

.audit-feed-item:last-child {
  padding-bottom: 0;
  border-bottom: none;
}

.audit-feed-dot {
  flex: none;
  width: 8px;
  height: 8px;
  margin-top: 5px;
  border-radius: 50%;
  background: #34d399;
  box-shadow: 0 0 0 3px rgba(52, 211, 153, 0.14);
}

.audit-feed-dot.risk {
  background: #f87171;
  box-shadow: 0 0 0 3px rgba(248, 113, 113, 0.14);
}

.audit-feed-main {
  flex: 1;
  min-width: 0;
}

.audit-feed-title {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 12.5px;
  color: #4f6f84;
}

.audit-feed-title b {
  font-weight: 650;
  color: #163243;
}

.audit-feed-main p {
  overflow: hidden;
  margin: 3px 0 0;
  font-size: 12px;
  color: #7c98ab;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.audit-feed-item time {
  flex: none;
  padding-top: 1px;
  font-size: 11px;
  color: #8ea6b6;
  white-space: nowrap;
}

/* 预警 */
.ov-alert-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.ov-alert-panel .alert-item {
  align-items: flex-start;
  padding: 11px 13px;
  font-size: 12.5px;
  line-height: 1.6;
  border-radius: 12px;
}

.ov-alert-panel .alert-dot {
  margin-top: 6px;
  flex: none;
}

@media (max-width: 1100px) {
  .ov-hero {
    flex-direction: column;
  }

  .ov-spot {
    width: 100%;
  }

  .kpi-grid,
  .kpi-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .ov-grid,
  .ov-grid.lower {
    grid-template-columns: minmax(0, 1fr);
  }

  .admin-body {
    padding: 20px 20px 40px;
  }
}

/* 顶栏空间不足时先收环境标签，再收用户文字，保证搜索框可用 */
@media (max-width: 1200px) {
  .env-chip {
    display: none;
  }

  .topbar-search {
    max-width: none;
  }
}

@media (max-width: 1024px) {
  .tu-text {
    display: none;
  }

  .topbar-user {
    padding: 4px;
  }
}

@media (max-width: 900px) {
  .search-kbd {
    display: none;
  }
}

@media (max-width: 720px) {
  .ov-hero {
    padding: 22px 20px;
    border-radius: 20px;
  }

  .ov-spot {
    padding: 14px;
  }

  .kpi-grid,
  .kpi-strip {
    grid-template-columns: minmax(0, 1fr);
  }

  .kpi-value {
    font-size: 28px;
  }

  .ov-panel {
    padding: 16px 16px 18px;
  }

  .audit-feed-item time {
    display: none;
  }

  .admin-body {
    padding: 14px 12px 32px;
  }

  .topbar-user {
    display: none;
  }
}

/* 模块切换时轻微淡入上移，避免整页硬切 */
.admin-body > .panel,
.admin-body > .ov-hero {
  animation: adminFade 0.32s cubic-bezier(0.22, 1, 0.36, 1) both;
}

@keyframes adminFade {
  from {
    opacity: 0;
    transform: translateY(8px);
  }
  to {
    opacity: 1;
    transform: none;
  }
}

/* 关闭动效时不做位移与模糊过渡，只保留颜色反馈 */
@media (prefers-reduced-motion: reduce) {
  .stat-card,
  .stat-card:hover {
    transform: none;
  }

  .admin-body > .panel,
  .admin-body > .ov-hero,
  .kpi-card,
  .ov-btn,
  .nav-item,
  .topbar-bell {
    animation: none;
    transform: none;
    transition: none;
  }
}
</style>

<style>
/* 管理端弹窗 / 抽屉会被 teleport 到 body，scoped 样式覆盖不到，这里单独统一冷蓝主题 */
.admin-dialog {
  --el-color-primary: #2563eb;
  --el-color-primary-light-3: #5b8def;
  --el-color-primary-light-5: #8db4f5;
  --el-color-primary-light-7: #bfd5fa;
  --el-color-primary-light-8: #d6e4fc;
  --el-color-primary-light-9: #eaf2fe;
  --el-color-primary-dark-2: #1d4ed8;
  --el-bg-color: #ffffff;
  --el-text-color-primary: #10293c;
  --el-text-color-regular: #3f5b6c;
  background: #ffffff;
  border-radius: 18px;
  box-shadow: 0 30px 70px -32px rgba(12, 52, 82, 0.55);
}

.admin-dialog .el-dialog__header,
.admin-dialog .el-drawer__header {
  margin-right: 0;
  padding-bottom: 14px;
  border-bottom: 1px solid rgba(148, 183, 209, 0.26);
}

.admin-dialog .el-dialog__title,
.admin-dialog .el-drawer__title {
  font-size: 16px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: #10293c;
}

.admin-dialog .el-dialog__body {
  padding-top: 18px;
}

.admin-dialog .el-input__wrapper,
.admin-dialog .el-select__wrapper,
.admin-dialog .el-textarea__inner {
  background: rgba(255, 255, 255, 0.94);
  border-radius: 10px;
  box-shadow: 0 0 0 1px rgba(148, 183, 209, 0.34) inset;
}

.admin-dialog .el-button {
  border-radius: 10px;
}

.admin-dialog .el-button--primary:not(.is-link):not(.is-text) {
  background: linear-gradient(145deg, #3b82f6, #2563eb);
  border-color: transparent;
}

/* 窄屏弹窗统一收进视口：width 是行内样式，必须 !important 才能压住 */
@media (max-width: 560px) {
  .admin-dialog.el-dialog {
    width: calc(100vw - 24px) !important;
    max-width: calc(100vw - 24px);
    margin: 6vh auto;
  }

  .admin-dialog .el-dialog__body {
    padding: 16px 14px;
  }
}
</style>

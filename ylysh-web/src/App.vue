<script setup>
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  AlarmClock,
  ArrowDown,
  Avatar,
  Bell,
  Camera,
  ChatDotRound,
  Collection,
  DataAnalysis,
  DataBoard,
  Document,
  Download,
  EditPen,
  Expand,
  Fold,
  FolderOpened,
  HomeFilled,
  List,
  Location,
  Lock,
  Menu as MenuIcon,
  OfficeBuilding,
  Printer,
  Search,
  Setting,
  Share,
  Sunny,
  Tickets,
  TrendCharts,
  User,
  Warning
} from '@element-plus/icons-vue'
import { USE_MOCK } from './config'
import { clearAuth, getToken, getUser, setAuth } from './utils/auth'
import { consentPrivacy, getMe } from './api/auth'
import PrivacyConsentDialog from './components/PrivacyConsentDialog.vue'
import { PRIVACY_VERSION } from './constants/privacyPolicy'
import { mix, resolvePageTheme } from './utils/pageTheme'
import { clearRobotStorage } from './utils/robotStorage'
import { ackAllNotify, ackNotify, getNotifyInbox, getUnreadNotifyCount } from './api/notify'
import { useCareContext } from './composables/useCareContext'
import { useEventStream } from './composables/useEventStream'
import { triggerIosRefresh } from './composables/useIosRefresh'
import { vIosSwipe } from './utils/motion'
import { useElderStore } from './stores/elder'
import CareContextPanel from './components/CareContextPanel.vue'
import CommandPalette from './components/CommandPalette.vue'
import DemoGuide from './components/DemoGuide.vue'
import EntryTransition from './components/EntryTransition.vue'
import SosAlertWatcher from './components/SosAlertWatcher.vue'
import routerInstance from './router'

// 小机器人不参与首屏渲染：等浏览器空闲后再加载，减小首包体积
const AiRobot = defineAsyncComponent(() => new Promise((resolve) => {
  const load = () => import('./components/AiRobot.vue').then(resolve)
  if (typeof window !== 'undefined' && 'requestIdleCallback' in window) {
    window.requestIdleCallback(load, { timeout: 2500 })
  } else {
    window.setTimeout(load, 1200)
  }
}))

const route = useRoute()
const router = useRouter()
const activeMenu = computed(() => route.path)

/* ---------------------------------------------------------------------------
   家属端 iOS 主题开关
   独立页（登录、老人端、管理端、社区端）默认不加载液态玻璃皮肤，
   避免把 H5 老人端与 B 端后台一起改掉。
   例外：路由 meta.familySkin 的页面（老人端守护空间）虽然是独立布局，
   仍需要 body.ios-family —— 深浅色令牌集中在 ios-family.css，
   缺类名会只剩 ios-dark 的半套样式，路由切换时就会露回深色外壳。
   ------------------------------------------------------------------------- */
const iosThemeEnabled = computed(
  () => !route.meta.requiresAdmin && (route.meta.familySkin === true || !route.meta.standalone)
)

watch(
  iosThemeEnabled,
  (enabled) => {
    if (typeof document === 'undefined') return
    document.body.classList.toggle('ios-family', enabled)
  },
  { immediate: true }
)

/* ---------------------------------------------------------------------------
   页面主题
   每个功能页有自己的主色与背景纹理，避免「所有页面长得一样」的疲劳感。
   变量注入在内容区容器上，全局的标题装饰、卡片描边、按钮光晕都跟着变色。
   ------------------------------------------------------------------------- */
const pageTheme = computed(() => resolvePageTheme(route.path))
const themeVars = computed(() => {
  const theme = pageTheme.value
  return {
    '--page-accent': theme.accent,
    '--page-accent-light': theme.accentLight,
    '--page-accent-soft': theme.accentSoft,
    '--page-accent-border': theme.accentBorder,
    '--page-glow-a': theme.glowA,
    '--page-glow-b': theme.glowB,
    '--page-primary': theme.primary,
    '--page-primary-dark': theme.primaryDark,
    // 主色当「文字」用时（侧栏提示、卡片强调、链接文案）深色外观对比度只有 3.2~4.1:1，
    // 这里单独给一个仅用于文字的提亮色；按钮/开关等底色仍用 --page-accent / --page-primary，
    // 避免提亮后白字压在上面对比度反而不够。
    '--page-ink': isDark.value ? mix(theme.primary, '#ffffff', 0.5) : theme.primary,
    // 可点击卡片悬停时的整块光晕，也跟着页面主色走
    '--glow-primary': `0 0 0 1px ${theme.accentBorder}, 0 14px 34px -14px ${theme.accentBorder}`,
    // 让 Element Plus 的主色也跟着页面走：按钮、标签、开关、分页不再整站同色
    '--el-color-primary': theme.primary,
    '--el-color-primary-light-3': mix(theme.primary, '#ffffff', 0.3),
    '--el-color-primary-light-5': mix(theme.primary, '#ffffff', 0.5),
    '--el-color-primary-light-7': mix(theme.primary, '#ffffff', 0.7),
    '--el-color-primary-light-8': mix(theme.primary, '#ffffff', 0.8),
    '--el-color-primary-light-9': mix(theme.primary, '#ffffff', 0.9),
    '--el-color-primary-dark-2': theme.primaryDark
  }
})
const nickname = computed(() => getUser()?.nickname || getUser()?.username || '家属')
const { elders, activeElder, activeElderId, eldersLoaded, eldersLoading, eldersError, setActiveElder, refreshElders, ensureEldersLoaded, resetElders } = useElderStore()
const avatarText = computed(() => (nickname.value || '家').slice(0, 1))

const todayText = new Date().toLocaleDateString('zh-CN', {
  month: 'long',
  day: 'numeric',
  weekday: 'long'
})

/* ---------------------------------------------------------------------------
   导航：图标栏 + 分组抽屉
   28 个入口平铺在侧栏里扫读成本太高。左侧只留 6 个分组图标，
   点开后在旁边滑出该组页面列表，主内容区因此能多出 160px。
   ------------------------------------------------------------------------- */
const menuGroups = [
  {
    key: 'overview',
    title: '智能指挥中心',
    short: '指挥中心',
    desc: '看板与智能体',
    icon: HomeFilled,
    items: [
      { path: '/dashboard', label: '成人管理总览', icon: DataBoard },
      { path: '/agent', label: 'AI 守护伙伴', icon: ChatDotRound },
      { path: '/tasks', label: '协同任务中心', icon: Tickets },
      { path: '/weekly', label: '健康周报', icon: Document },
      { path: '/medical-report', label: '就诊报告', icon: TrendCharts },
      { path: '/cases', label: '病例档案', icon: FolderOpened },
      { path: '/effect', label: '照护效果', icon: TrendCharts },
      { path: '/depth', label: '决策深度', icon: DataAnalysis }
    ]
  },
  {
    key: 'knowledge',
    title: '循证知识中心',
    short: '知识中心',
    desc: '图谱与演练',
    icon: Collection,
    items: [
      { path: '/kg', label: '用药知识图谱', icon: Share },
      { path: '/kg/library', label: '用药知识库', icon: Collection },
      { path: '/kg/quiz', label: '用药知识测评', icon: EditPen },
      { path: '/kg/review', label: '错题本与成长', icon: Document },
      { path: '/rehearsal', label: '照护沟通演练', icon: ChatDotRound }
    ]
  },
  {
    key: 'care',
    title: '风险与健康管理',
    short: '健康管理',
    desc: '计划与记录',
    icon: AlarmClock,
    items: [
      { path: '/plan', label: '用药计划管理', icon: AlarmClock },
      { path: '/plan/safety', label: '在服用药安全', icon: Warning },
      { path: '/plan/ocr', label: '药品识别确认', icon: Camera },
      { path: '/records', label: '用药记录列表', icon: List },
      { path: '/remind', label: '提醒与关怀', icon: Bell },
      { path: '/health-track', label: '健康跟踪', icon: TrendCharts },
      { path: '/travel-pack', label: '就医随身包', icon: Printer },
      { path: '/location', label: '老人定位轨迹', icon: Location }
    ]
  },
  {
    key: 'alert',
    title: '主动风险干预',
    short: '风险干预',
    desc: '异常与 SOS',
    icon: Warning,
    items: [
      { path: '/alerts', label: '主动风险中心', icon: Warning },
      { path: '/emergency', label: '紧急呼救监控', icon: Bell }
    ]
  },
  {
    key: 'people',
    title: '多角色协同',
    short: '多角色',
    desc: '家庭与隐私',
    icon: User,
    items: [
      { path: '/community-care', label: '社区关怀', icon: OfficeBuilding },
      { path: '/care', label: '家庭协作', icon: User },
      { path: '/caregiver', label: '照护者支持', icon: Sunny },
      { path: '/guardian-modes', label: '守护模式配置', icon: Setting },
      { path: '/notify-settings', label: '通知设置', icon: Setting },
      { path: '/elders', label: '老人绑定', icon: User },
      { path: '/audit', label: '隐私与访问记录', icon: Lock }
    ]
  },
  {
    // 被守护者空间：与成人管理空间在导航上明确分离，入口复用老人端极简守护页
    key: 'guardian',
    title: '被守护者空间',
    short: '守护空间',
    desc: '被守护者视角',
    icon: Avatar,
    items: [{ path: '/home', label: '数字守护空间入口', icon: HomeFilled }]
  }
]

const activeGroupKey = computed(() => {
  const path = route.path
  const group = menuGroups.find((item) =>
    item.items.some((entry) => path === entry.path || path.startsWith(`${entry.path}/`))
  )
  return group?.key || 'overview'
})

// 全部页面（供命令面板与「最近使用」共用，避免两处维护同一份清单）
const allMenuItems = menuGroups.flatMap((group) =>
  group.items.map((item) => ({ ...item, group: group.title }))
)

/* ---------------------------------------------------------------------------
   最近使用 / 常用
   抽屉里按分组找页面仍然要两步；把最近去过的 4 个入口放在顶部，
   高频用户打开抽屉即可直达。访问次数用于最近记录不足时补齐。
   ------------------------------------------------------------------------- */
const RECENT_KEY = 'ylysh-nav-recent'
const VISITS_KEY = 'ylysh-nav-visits'

function readStore(key, fallback) {
  try {
    const raw = localStorage.getItem(key)
    return raw ? JSON.parse(raw) : fallback
  } catch {
    return fallback
  }
}

const recentPaths = ref(readStore(RECENT_KEY, []))
const visitCounts = ref(readStore(VISITS_KEY, {}))

const recentItems = computed(() => {
  const byPath = new Map(allMenuItems.map((item) => [item.path, item]))
  const picked = recentPaths.value.map((path) => byPath.get(path)).filter(Boolean)
  if (picked.length >= 4) return picked.slice(0, 4)
  const frequent = Object.entries(visitCounts.value)
    .sort((a, b) => b[1] - a[1])
    .map(([path]) => byPath.get(path))
    .filter((item) => item && !picked.some((pickedItem) => pickedItem.path === item.path))
  return [...picked, ...frequent].slice(0, 4)
})

/** 只记录真实存在的菜单页，避免把带参数的下钻地址写进最近使用 */
function rememberVisit(path) {
  if (!allMenuItems.some((item) => item.path === path)) return
  recentPaths.value = [path, ...recentPaths.value.filter((item) => item !== path)].slice(0, 5)
  visitCounts.value = {
    ...visitCounts.value,
    [path]: (visitCounts.value[path] || 0) + 1
  }
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(recentPaths.value))
    localStorage.setItem(VISITS_KEY, JSON.stringify(visitCounts.value))
  } catch {
    // 隐私模式写不进去只影响下次是否记得
  }
}

/* ---------------------------------------------------------------------------
   右侧上下文栏折叠
   窄屏已有断点隐藏；宽屏也需要能主动收起，把宽度让给长表格或图表。
   选择写在 localStorage 里，刷新后保持一致。
   ------------------------------------------------------------------------- */
const CONTEXT_KEY = 'ylysh-ctx-collapsed'
const contextCollapsed = ref(readStore(CONTEXT_KEY, false))

function toggleContext() {
  contextCollapsed.value = !contextCollapsed.value
  try {
    localStorage.setItem(CONTEXT_KEY, contextCollapsed.value ? '1' : '0')
  } catch {
    // 同上
  }
}

const contextToggleVisible = computed(() => !route.meta.standalone && !route.meta.hideContext)
const showContext = computed(() => contextToggleVisible.value && !contextCollapsed.value)
// 首页/智能体等页面自带右侧内容，机器人仍要左移；普通页折叠后则要复位
const hasContext = computed(() => !route.meta.standalone && (route.meta.hideContext || showContext.value))

/* ---------------------------------------------------------------------------
   手机端 iOS 悬浮标签栏
   窄屏把五个高频入口固定在拇指可及的位置，替代「汉堡菜单 → 分组 → 页面」两步跳。
   中间的智能体做成抬高的胶囊入口，和 iOS 26 的悬浮 Tab Bar 保持同一语言。
   ------------------------------------------------------------------------- */
const mobileTabs = computed(() => [
  {
    key: 'home',
    label: '首页',
    icon: HomeFilled,
    path: '/home',
    active: route.path === '/home'
  },
  {
    key: 'care',
    label: '用药',
    icon: AlarmClock,
    path: '/records',
    active: ['/records', '/plan', '/plan/safety', '/remind', '/health-track'].some(
      (path) => route.path === path || route.path.startsWith(`${path}/`)
    )
  },
  {
    key: 'agent',
    label: '智能体',
    icon: ChatDotRound,
    path: '/agent',
    center: true,
    active: route.path === '/agent' || route.path === '/tasks'
  },
  {
    key: 'alert',
    label: '预警',
    icon: Warning,
    path: '/alerts',
    active: route.path.startsWith('/alerts') || route.path.startsWith('/emergency'),
    badge: () => sosCount.value + severeCount.value
  },
  {
    key: 'me',
    label: '我的',
    icon: User,
    action: 'account',
    active: false
  }
])

const accountSheet = ref(false)

/** 轻触反馈：Android 生效，iOS Safari 不支持时静默跳过，不影响任何流程 */
function haptic(type = 'light') {
  if (typeof navigator === 'undefined' || typeof navigator.vibrate !== 'function') return
  const duration = type === 'strong' ? 24 : type === 'medium' ? 14 : 8
  try {
    navigator.vibrate(duration)
  } catch {
    // 隐私模式/权限限制下忽略
  }
}

function onMobileTab(tab) {
  haptic(tab.key === 'alert' ? 'medium' : 'light')
  if (tab.action === 'account') {
    accountSheet.value = true
    return
  }
  if (route.path !== tab.path) router.push(tab.path)
}

function closeAccountSheet() {
  accountSheet.value = false
}

/* ---------------------------------------------------------------------------
   外观与字体：iOS 设置式选项
   外观支持「跟随系统 / 浅色 / 深色」，字号三档；都写进 localStorage，
   刷新后保持。深色只在 body.ios-family 上生效，不影响 B 端后台。
   ------------------------------------------------------------------------- */
const APPEARANCE_KEY = 'ylysh-appearance'
const TEXT_SIZE_KEY = 'ylysh-text-size'
const appearance = ref(readStore(APPEARANCE_KEY, 'auto'))
const textSize = ref(readStore(TEXT_SIZE_KEY, 'standard'))
const systemDark = ref(
  typeof window !== 'undefined' && window.matchMedia
    ? window.matchMedia('(prefers-color-scheme: dark)').matches
    : false
)
let darkMediaQuery = null

const isDark = computed(() =>
  appearance.value === 'auto' ? systemDark.value : appearance.value === 'dark'
)
const appearanceLabel = computed(() =>
  appearance.value === 'auto' ? '跟随系统' : appearance.value === 'dark' ? '深色' : '浅色'
)
const textSizeLabel = computed(() =>
  textSize.value === 'large' ? '大' : textSize.value === 'xlarge' ? '特大' : '标准'
)

watch(
  [isDark, textSize, appearance],
  ([dark, size]) => {
    if (typeof document === 'undefined') return
    document.body.classList.toggle('ios-dark', dark)
    document.body.dataset.textSize = size
    document.documentElement.style.colorScheme = dark ? 'dark' : 'light'
    const themeMeta = document.querySelector('meta[name="theme-color"]')
    if (themeMeta) themeMeta.setAttribute('content', dark ? '#000000' : '#f2f2f7')
    try {
      localStorage.setItem(APPEARANCE_KEY, JSON.stringify(appearance.value))
      localStorage.setItem(TEXT_SIZE_KEY, JSON.stringify(size))
    } catch {
      // 隐私模式忽略
    }
  },
  { immediate: true }
)

function cycleAppearance() {
  haptic('light')
  const order = ['auto', 'light', 'dark']
  appearance.value = order[(order.indexOf(appearance.value) + 1) % order.length]
}

function cycleTextSize() {
  haptic('light')
  const order = ['standard', 'large', 'xlarge']
  textSize.value = order[(order.indexOf(textSize.value) + 1) % order.length]
}

function onSystemThemeChange(event) {
  systemDark.value = event.matches
}

function goFromSheet(path) {
  accountSheet.value = false
  router.push(path)
}

/* ---------------------------------------------------------------------------
   Ctrl+K 命令面板
   页面与老人都能搜：页面直达，老人跳到他的用药记录。
   ------------------------------------------------------------------------- */
const paletteOpen = ref(false)

function handlePaletteSelect(item) {
  paletteOpen.value = false
  if (!item) return
  if (item.type === 'elder') {
    router.push({ path: '/records', query: { elderId: item.id, name: item.name } })
    return
  }
  router.push(item.path)
}

const openGroupKey = ref('')
const openGroup = computed(() => menuGroups.find((group) => group.key === openGroupKey.value) || null)

function toggleGroup(key) {
  openGroupKey.value = openGroupKey.value === key ? '' : key
  scheduleGlowSync()
}

function closeMenu() {
  openGroupKey.value = ''
}

function toggleActiveGroup() {
  // 已经打开的是当前页所在分组才收起；打开的是别的分组时直接切到当前页分组，
  // 避免「第一次点击只关掉抽屉、第二次才打开」的两步操作
  openGroupKey.value = openGroupKey.value === activeGroupKey.value ? '' : activeGroupKey.value
  scheduleGlowSync()
}

/* ---------------------------------------------------------------------------
   页面切换方向
   菜单是有顺序的，按顺序往下点 = 前进（新页从右侧推入），往上点 = 后退。
   ------------------------------------------------------------------------- */
const mainRef = ref(null)
const flyoutRef = ref(null)
const scrolled = ref(false)
// 0–1 的滚动进度：驱动顶栏玻璃浓度、模糊半径与标题微缩，做 iOS 的 scroll edge 效果
const scrollRatio = ref(0)
// 只有支持 SVG 折射滤镜的浏览器才挂 lens，其余浏览器继续用普通玻璃
const lensSupported = ref(false)
const menuGlow = ref({ top: 0, height: 0, visible: false })

/* ---------------------------------------------------------------------------
   图标栏近距离放大
   指针在图标栏上下移动时，离指针越近的图标放大越多（最大 8%），
   离开即复位。只改 transform，不触发布局重排。
   ------------------------------------------------------------------------- */
const railRef = ref(null)
let railFrame = 0
let railPointerY = 0

function flushRail() {
  railFrame = 0
  const host = railRef.value
  if (!host) return
  host.querySelectorAll('.rail-item').forEach((item) => {
    const rect = item.getBoundingClientRect()
    const distance = Math.abs(railPointerY - (rect.top + rect.height / 2))
    const influence = Math.max(0, 1 - distance / 96)
    item.style.setProperty('--rail-scale', (1 + influence * 0.08).toFixed(3))
  })
}

function onRailMove(event) {
  if (window.matchMedia('(hover: none)').matches) return
  if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) return
  railPointerY = event.clientY
  if (!railFrame) railFrame = window.requestAnimationFrame(flushRail)
}

function resetRail() {
  if (railFrame) {
    window.cancelAnimationFrame(railFrame)
    railFrame = 0
  }
  const host = railRef.value
  if (!host) return
  host.querySelectorAll('.rail-item').forEach((item) => item.style.removeProperty('--rail-scale'))
}

const menuOrder = menuGroups.flatMap((group) => group.items.map((item) => item.path))
const transitionName = ref('route-forward')
const progressState = ref('')
let previousPath = route.path
let progressTimer = null

watch(
  () => route.path,
  (to) => {
    const fromIndex = menuOrder.indexOf(previousPath)
    const toIndex = menuOrder.indexOf(to)
    const forward = fromIndex < 0 || toIndex < 0 ? true : toIndex >= fromIndex
    transitionName.value = forward ? 'route-forward' : 'route-back'
    previousPath = to
    rememberVisit(to)
    closeMenu()
    // 切页后回到顶部：否则从长表格跳到短页面会停在半空
    nextTick(() => {
      const host = mainRef.value?.$el
      if (host) host.scrollTop = 0
      scrolled.value = false
      scrollRatio.value = 0
    })
  }
)

// 顶部细进度条：路由解析有等待时给一条可见的「正在过去」的线索
routerInstance.beforeEach((to, from) => {
  if (to.path === from.path) return
  if (progressTimer) {
    window.clearTimeout(progressTimer)
    progressTimer = null
  }
  progressState.value = 'running'
})

routerInstance.afterEach(() => {
  if (progressState.value !== 'running') return
  progressState.value = 'done'
  progressTimer = window.setTimeout(() => {
    progressState.value = ''
    progressTimer = null
  }, 420)
})

// 抽屉里的活动光块：跟着当前页高亮，展开/收起时重新量一次位置
function syncMenuGlow() {
  const panel = flyoutRef.value
  if (!panel) return
  const active = panel.querySelector('.side-menu .el-menu-item.is-active')
  if (!active) {
    menuGlow.value = { ...menuGlow.value, visible: false }
    return
  }
  const panelRect = panel.getBoundingClientRect()
  const activeRect = active.getBoundingClientRect()
  menuGlow.value = {
    // 光块是抽屉内容的绝对定位子元素，加上 scrollTop 才能在抽屉滚动后仍对齐
    top: activeRect.top - panelRect.top + panel.scrollTop,
    height: activeRect.height,
    visible: true
  }
}

function scheduleGlowSync() {
  nextTick(() => {
    window.requestAnimationFrame(syncMenuGlow)
  })
}

watch(openGroupKey, scheduleGlowSync)
watch(activeMenu, scheduleGlowSync)

function onMainScroll(event) {
  const top = event.target?.scrollTop || 0
  scrolled.value = top > 8
  scrollRatio.value = Math.min(1, Math.max(0, (top - 4) / 96))
}

/* ---------------------------------------------------------------------------
   手机端下拉刷新
   只在滚动容器到达顶部、且不是首页（首页自身滚动）时接管手势；
   松手超过阈值后广播 ios:pull-refresh，由页面注册的 useIosRefresh 执行刷新。
   ------------------------------------------------------------------------- */
const pullDistance = ref(0)
const pulling = ref(false)
const refreshing = ref(false)
let pullStartY = 0
let pullTracking = false
let refreshTimer = null
// iOS 左边缘右滑返回
let edgeTracking = false
let edgeStartX = 0
let edgeStartY = 0

function canPullRefresh() {
  if (typeof window === 'undefined' || !window.matchMedia) return false
  if (!window.matchMedia('(max-width: 640px)').matches) return false
  if (route.path === '/home') return false
  const host = mainRef.value?.$el
  return Boolean(host && host.scrollTop <= 0)
}

function onPullStart(event) {
  if (event.touches.length !== 1) return
  const touch = event.touches[0]
  // 左边缘 24px 内起手 → 进入返回手势，不参与下拉刷新
  if (touch.clientX <= 24 && route.path !== '/home' && window.history.length > 1) {
    edgeTracking = true
    edgeStartX = touch.clientX
    edgeStartY = touch.clientY
  }
  if (!canPullRefresh()) return
  pullStartY = touch.clientY
  pullTracking = true
}

function onPullMove(event) {
  if (edgeTracking) {
    const touch = event.touches[0]
    const dx = touch.clientX - edgeStartX
    const dy = touch.clientY - edgeStartY
    if (dx > 78 && Math.abs(dy) < 56) {
      edgeTracking = false
      pullTracking = false
      pullDistance.value = 0
      pulling.value = false
      haptic('medium')
      router.back()
    }
    return
  }
  if (!pullTracking) return
  const delta = event.touches[0].clientY - pullStartY
  if (delta <= 0) {
    pullDistance.value = 0
    pulling.value = false
    return
  }
  // 橡皮筋阻力：手指越往下拉，位移增长越慢
  const distance = Math.min(96, Math.pow(delta, 0.82) * 1.35)
  pullDistance.value = distance
  pulling.value = distance > 6
  if (distance > 0 && event.cancelable) event.preventDefault()
}

function onPullEnd() {
  if (edgeTracking) {
    edgeTracking = false
    pullTracking = false
    pullDistance.value = 0
    pulling.value = false
    return
  }
  if (!pullTracking) return
  pullTracking = false
  if (pullDistance.value < 64) {
    pullDistance.value = 0
    pulling.value = false
    return
  }
  haptic('medium')
  pulling.value = false
  refreshing.value = true
  pullDistance.value = 56
  triggerIosRefresh()
  if (refreshTimer) window.clearTimeout(refreshTimer)
  refreshTimer = window.setTimeout(() => {
    refreshing.value = false
    pullDistance.value = 0
    refreshTimer = null
  }, 900)
}

function onKeydown(event) {
  // Ctrl/Cmd + K：页面与老人搜索面板（登录等独立页不占用快捷键）
  if ((event.ctrlKey || event.metaKey) && String(event.key).toLowerCase() === 'k') {
    if (route.meta.standalone) return
    event.preventDefault()
    paletteOpen.value = true
    return
  }
  if (event.key === 'Escape') closeMenu()
}

// 消息中心：紧急呼救 + 严重漏服 + 待确认家属申请 + 未回执通知
const notifyVisible = ref(false)
const unreadNotify = ref(0)
const notifyItems = ref([])
const ackingId = ref(null)
// 待关注三类数量统一走 useCareContext，与首页右侧上下文栏共用同一份状态
const {
  sosCount,
  severeCount,
  pendingCount: pendingBind,
  unknown: notifyUnknown,
  refreshContext,
  resetCareContext
} = useCareContext()
// 角标只统计未回执通知与待审批申请，避免与事件数量重复计数
const notifyTotal = computed(() => unreadNotify.value + pendingBind.value)
let notifyTimer = null
let notifyDebounce = null
let notifyPromise = null
let notifyKey = ''

async function refreshNotify(force = false) {
  if (route.meta.standalone || !getToken()) return
  const key = activeElderId.value == null ? 'all' : String(activeElderId.value)
  if (notifyPromise && notifyKey === key && !force) return notifyPromise
  notifyKey = key
  notifyPromise = (async () => {
    // 待关注走统一上下文，通知收件箱单独取；任一失败都不影响另一块
    refreshContext()
    const [inbox, unread] = await Promise.allSettled([
      getNotifyInbox({ limit: 8, unread: true }),
      getUnreadNotifyCount()
    ])
    if (inbox.status === 'fulfilled') notifyItems.value = inbox.value
    if (unread.status === 'fulfilled') unreadNotify.value = unread.value
  })()
  try {
    await notifyPromise
  } finally {
    notifyPromise = null
  }
}

/** 单条通知回执：表示家属已看到并知晓 */
async function ackItem(item) {
  ackingId.value = item.id
  try {
    await ackNotify(item.id)
    await refreshNotify()
  } catch {
    // 拦截器已提示
  } finally {
    ackingId.value = null
  }
}

async function ackAll() {
  try {
    await ackAllNotify()
    await refreshNotify()
    ElMessage.success('已全部标记为已知晓')
  } catch {
    // 拦截器已提示
  }
}

useEventStream(() => {
  if (notifyDebounce) return
  notifyDebounce = window.setTimeout(() => {
    notifyDebounce = null
    refreshNotify()
  }, 800)
})

function goMessage(path) {
  notifyVisible.value = false
  router.push(path)
}

/** 通知级别文案 */
function severityLabel(severity) {
  if (severity === 'critical') return '紧急'
  if (severity === 'warning') return '警告'
  return '提醒'
}

function logout() {
  // 退出时同步清理机器人本地历史，避免同一台设备上其他账号看到上一人的照护内容
  clearRobotStorage()
  clearAuth()
  // 清空模块级单例：下一个账号不能沿用上一个账号的老人与待关注数字
  resetElders()
  resetCareContext()
  notifyItems.value = []
  unreadNotify.value = 0
  notifyVisible.value = false
  notifyPromise = null
  notifyKey = ''
  ElMessage.success('已退出登录')
  router.replace('/login')
}

// 隐私协议门禁：已登录但未同意的会话（含历史 token）同样阻断
const consentVisible = ref(false)
const consentUser = ref(null)

async function checkPrivacyConsent() {
  if (!getToken() || route.meta.standalone) {
    consentVisible.value = false
    return
  }
  let user = getUser()
  // 旧版本缓存的用户对象没有 privacyConsented 字段，向服务端补一次
  if (!user || typeof user.privacyConsented === 'undefined') {
    try {
      const result = await getMe()
      const payload = result?.data || {}
      if (payload.user) {
        setAuth({ user: payload.user, elders: payload.elders })
        user = payload.user
      }
    } catch {
      return
    }
  }
  consentUser.value = user
  consentVisible.value = user?.privacyConsented === false
}

async function agreePrivacyConsent() {
  try {
    const result = await consentPrivacy(PRIVACY_VERSION)
    if (result?.code !== 0) {
      ElMessage.error(result?.message || '提交隐私协议同意失败')
      return
    }
    const user = { ...(consentUser.value || {}), ...(result.data || {}), privacyConsented: true }
    setAuth({ user })
    consentUser.value = user
    consentVisible.value = false
  } catch {
    // 请求拦截器已统一提示
  }
}

function declinePrivacyConsent() {
  consentVisible.value = false
  consentUser.value = null
  clearAuth()
  ElMessage.warning('未同意隐私协议，无法进入系统')
  router.replace('/login')
}

watch(
  () => route.path,
  () => {
    checkPrivacyConsent()
    // 登录后进入任意家属端页面都补一次：进入 /home、从别的入口返回 /home
    // 或切换账号后，顶栏与右栏使用同一份老人绑定与待关注数据
    if (!route.meta.standalone && getToken()) {
      ensureEldersLoaded()
      // 连续切页时合并刷新，避免每次导航都打一轮通知接口
      if (notifyDebounce) return
      notifyDebounce = window.setTimeout(() => {
        notifyDebounce = null
        refreshNotify()
      }, 800)
    }
  },
  { immediate: true }
)

// 顶栏切换照看对象后，待关注数字立即按新对象重算（无论当前在哪个页面）
watch(activeElderId, () => {
  if (!route.meta.standalone && getToken()) refreshContext({ force: true })
})

function handleUserCommand(command) {
  if (command === 'privacy') {
    router.push('/privacy')
    return
  }
  if (command === 'logout') {
    logout()
    return
  }
  // 桌面端账号菜单里的显示设置，点击轮换到下一档
  if (command === 'appearance') {
    cycleAppearance()
    return
  }
  if (command === 'text-size') {
    cycleTextSize()
    return
  }
  // 手机端从账号菜单切换照看对象
  if (String(command).startsWith('elder:')) {
    setActiveElder(String(command).slice('elder:'.length))
  }
}

// PWA 安装：浏览器支持时可把家属端装到桌面，告警通知更及时
const installPrompt = ref(null)
const canInstall = computed(() => Boolean(installPrompt.value))

function handleBeforeInstall(event) {
  event.preventDefault()
  installPrompt.value = event
}

async function installApp() {
  if (!installPrompt.value) return
  installPrompt.value.prompt()
  await installPrompt.value.userChoice
  installPrompt.value = null
}

// 右侧照护上下文栏：首页自己带门户侧栏，避免重复
function onResize() {
  scheduleGlowSync()
}

/* ---------------------------------------------------------------------------
   光斑跟随
   只写 CSS 变量，不经过响应式系统；每帧最多更新一次，
   鼠标停下后光斑留在原地，不追着指针抖。
   ------------------------------------------------------------------------- */
const workspaceRef = ref(null)
let pointerFrame = 0
let pointerX = 0
let pointerY = 0

function flushPointer() {
  pointerFrame = 0
  const el = workspaceRef.value?.$el || workspaceRef.value
  if (!el?.style) return
  el.style.setProperty('--mx', `${pointerX}px`)
  el.style.setProperty('--my', `${pointerY}px`)
}

function onPointerMove(event) {
  const el = workspaceRef.value?.$el || workspaceRef.value
  if (!el?.getBoundingClientRect) return
  const rect = el.getBoundingClientRect()
  pointerX = event.clientX - rect.left
  pointerY = event.clientY - rect.top
  if (!pointerFrame) pointerFrame = window.requestAnimationFrame(flushPointer)
}

onMounted(() => {
  // 首次进入也记一次，抽屉里的「最近使用」不会是空的
  rememberVisit(route.path)
  refreshElders()
  // 登录后立即拉一次绑定老人：不依赖用户先访问 /elders，首页与顶栏才能显示正确对象
  ensureEldersLoaded()
  refreshNotify()
  notifyTimer = window.setInterval(refreshNotify, 30000)
  window.addEventListener('beforeinstallprompt', handleBeforeInstall)
  window.addEventListener('resize', onResize)
  window.addEventListener('keydown', onKeydown)

  // 跟随系统深浅色（iOS 设置里切外观时实时同步）
  if (typeof window !== 'undefined' && window.matchMedia) {
    darkMediaQuery = window.matchMedia('(prefers-color-scheme: dark)')
    systemDark.value = darkMediaQuery.matches
    darkMediaQuery.addEventListener?.('change', onSystemThemeChange)
  }

  // 液态玻璃折射属于渐进增强：不支持时自动忽略，不影响材质可读性
  try {
    lensSupported.value =
      typeof CSS !== 'undefined' &&
      (CSS.supports('backdrop-filter', 'url(#liquid-lens)') ||
        CSS.supports('-webkit-backdrop-filter', 'url(#liquid-lens)'))
  } catch {
    lensSupported.value = false
  }
})

onBeforeUnmount(() => {
  if (notifyTimer) window.clearInterval(notifyTimer)
  if (notifyDebounce) window.clearTimeout(notifyDebounce)
  if (progressTimer) window.clearTimeout(progressTimer)
  if (refreshTimer) window.clearTimeout(refreshTimer)
  if (railFrame) window.cancelAnimationFrame(railFrame)
  window.removeEventListener('beforeinstallprompt', handleBeforeInstall)
  window.removeEventListener('resize', onResize)
  window.removeEventListener('keydown', onKeydown)
  darkMediaQuery?.removeEventListener?.('change', onSystemThemeChange)
  document.body.classList.remove('ios-family', 'ios-dark')
  document.body.dataset.textSize = ''
})
</script>

<template>
  <!-- 路由进度条：切页时顶部走一条细线，页面在等接口时也有「有反应」的反馈 -->
  <div class="route-progress" :class="progressState" aria-hidden="true"></div>

  <!-- 老人端 H5 等独立页面不套家属看板布局 -->
  <router-view v-if="route.meta.standalone" />

  <el-container v-else class="layout" :class="{ 'has-context': hasContext }">
    <!-- 液态玻璃折射滤镜：只有浏览器支持 backdrop-filter: url() 时才挂到外壳上 -->
    <svg class="liquid-defs" width="0" height="0" aria-hidden="true" focusable="false">
      <defs>
        <filter id="liquid-lens" x="-20%" y="-20%" width="140%" height="140%">
          <feTurbulence type="fractalNoise" baseFrequency="0.008 0.014" numOctaves="2" seed="9" result="noise" />
          <feGaussianBlur in="noise" stdDeviation="2" result="soft" />
          <feDisplacementMap in="SourceGraphic" in2="soft" scale="16" xChannelSelector="R" yChannelSelector="G" />
        </filter>
      </defs>
    </svg>

    <!-- 图标栏：只放分组，详情在抽屉里 -->
    <aside class="sidebar" :class="{ lens: lensSupported }">
      <button type="button" class="brand" title="回到智能入口" @click="router.push('/home')">
        <span class="logo">药</span>
        <span class="brand-text">
          <span class="brand-title">灵犀守护</span>
          <span class="brand-sub">家属看板</span>
        </span>
      </button>

      <nav
        ref="railRef"
        class="rail"
        aria-label="功能分组"
        @pointermove.passive="onRailMove"
        @pointerleave="resetRail"
      >
        <button
          v-for="group in menuGroups"
          :key="group.key"
          type="button"
          class="rail-item"
          :class="{ active: group.key === activeGroupKey, open: group.key === openGroupKey }"
          :title="group.title"
          @click="toggleGroup(group.key)"
        >
          <el-icon><component :is="group.icon" /></el-icon>
          <span class="rail-label">{{ group.short }}</span>
        </button>
      </nav>

      <div class="rail-foot">
        <button
          v-if="canInstall"
          type="button"
          class="rail-item ghost"
          title="安装到桌面"
          @click="installApp"
        >
          <el-icon><Download /></el-icon>
          <span class="rail-label">安装</span>
        </button>
        <span class="status-dot" :class="{ mock: USE_MOCK }" :title="USE_MOCK ? '模拟数据模式' : '已连接后端'"></span>
      </div>
    </aside>

    <!-- 分组抽屉：滑出后展示该组页面，点击遮罩或按 Esc 收起 -->
    <transition name="flyout">
      <div v-if="openGroup" ref="flyoutRef" class="menu-flyout">
        <span
          class="menu-glow"
          :class="{ visible: menuGlow.visible }"
          :style="{ transform: `translateY(${menuGlow.top}px)`, height: `${menuGlow.height}px` }"
          aria-hidden="true"
        ></span>
        <div class="flyout-head">
          <span class="flyout-title">{{ openGroup.title }}</span>
          <span class="flyout-sub">{{ openGroup.desc }} · {{ openGroup.items.length }} 项</span>
        </div>
        <div v-if="recentItems.length" class="flyout-recent">
          <span class="recent-title">最近使用</span>
          <div class="recent-chips">
            <button
              v-for="item in recentItems"
              :key="item.path"
              type="button"
              class="recent-chip"
              @click="router.push(item.path); closeMenu()"
            >
              <el-icon><component :is="item.icon" /></el-icon>
              {{ item.label }}
            </button>
          </div>
        </div>
        <el-menu
          :default-active="activeMenu"
          router
          class="side-menu"
          @select="closeMenu"
        >
          <el-menu-item v-for="item in openGroup.items" :key="item.path" :index="item.path">
            <el-icon><component :is="item.icon" /></el-icon>
            <template #title>{{ item.label }}</template>
          </el-menu-item>
        </el-menu>
      </div>
    </transition>
    <div v-if="openGroup" class="menu-mask" @click="closeMenu"></div>

    <el-container
      ref="workspaceRef"
      class="workspace"
      :style="themeVars"
      :data-page-group="pageTheme.group"
      @pointermove.passive="onPointerMove"
    >
      <!-- 页面氛围层：分组纹理 + 主色柔光，换页时淡入，让每个模块有自己的「气候」 -->
      <div
        :key="pageTheme.key"
        class="page-ambient"
        :class="`ambient-${pageTheme.motif}`"
        aria-hidden="true"
      ></div>
      <!-- 跟随鼠标的极淡光斑：让大面积暖白纸面有呼吸感 -->
      <div class="pointer-glow" aria-hidden="true"></div>

      <!-- 全局呼救强提醒：任意家属端页面收到 SOS 都会弹出红条与警报 -->
      <SosAlertWatcher />

      <el-header
        class="topbar"
        :class="{ scrolled, lens: lensSupported }"
        :style="{ '--scroll-ratio': scrollRatio }"
      >
        <div class="topbar-left">
          <button type="button" class="icon-btn" title="展开功能菜单" @click="toggleActiveGroup">
            <el-icon><MenuIcon /></el-icon>
          </button>
          <button
            v-if="contextToggleVisible"
            type="button"
            class="icon-btn context-toggle"
            :title="contextCollapsed ? '展开照护侧栏' : '收起照护侧栏'"
            @click="toggleContext"
          >
            <el-icon>
              <component :is="contextCollapsed ? Expand : Fold" />
            </el-icon>
          </button>
          <div class="topbar-heading">
            <span class="topbar-title-slot">
              <Transition name="title-swap">
                <span :key="route.path" class="topbar-title">{{ route.meta.title || '家属看板' }}</span>
              </Transition>
            </span>
            <span class="topbar-crumb">
              <i class="crumb-dot"></i>{{ pageTheme.groupLabel }} · 家属端
            </span>
          </div>
        </div>

        <div class="topbar-user">
          <button
            type="button"
            class="command-btn"
            title="搜索页面与老人（Ctrl + K）"
            @click="paletteOpen = true"
          >
            <el-icon><Search /></el-icon>
            <span class="command-text">搜索页面</span>
            <kbd>Ctrl K</kbd>
          </button>

          <span class="date-chip">{{ todayText }}</span>

          <el-badge :value="notifyTotal" :hidden="!notifyTotal" :max="99" class="notify-badge">
            <el-popover v-model:visible="notifyVisible" placement="bottom-end" :width="330" trigger="click">
              <template #reference>
                <button type="button" class="icon-btn notify-btn" title="消息中心">
                  <el-icon :class="{ 'has-alert': notifyTotal }"><Bell /></el-icon>
                </button>
              </template>
              <div class="notify-panel">
                <div class="notify-head">
                  <span>待关注消息</span>
                  <b>{{ notifyTotal }}</b>
                </div>
                <button type="button" class="notify-item" @click="goMessage('/emergency')">
                  <span class="notify-dot danger"></span>
                  <span class="notify-text">
                    <span class="notify-title">待处理紧急呼救</span>
                    <span class="notify-desc">老人触发 SOS 后立即告警，3 分钟未处理自动升级</span>
                  </span>
                  <span class="notify-count">{{ notifyUnknown.sos ? '—' : sosCount }}</span>
                </button>
                <button type="button" class="notify-item" @click="goMessage('/records?status=7')">
                  <span class="notify-dot warn"></span>
                  <span class="notify-text">
                    <span class="notify-title">严重漏服记录</span>
                    <span class="notify-desc">建议立刻电话联系老人确认身体状况</span>
                  </span>
                  <span class="notify-count">{{ notifyUnknown.severe ? '—' : severeCount }}</span>
                </button>
                <button v-if="pendingBind || notifyUnknown.pending" type="button" class="notify-item" @click="goMessage('/care')">
                  <span class="notify-dot info"></span>
                  <span class="notify-text">
                    <span class="notify-title">待确认的家属申请</span>
                    <span class="notify-desc">有家属申请查看老人数据，需主联系人确认</span>
                  </span>
                  <span class="notify-count">{{ notifyUnknown.pending ? '—' : pendingBind }}</span>
                </button>

                <div v-if="notifyItems.length" class="notify-sub">未回执通知</div>
                <div
                  v-for="item in notifyItems.slice(0, 5)"
                  :key="item.id"
                  v-ios-swipe="() => { if (ackingId !== item.id) ackItem(item) }"
                  class="notify-notice"
                >
                  <div class="notice-main">
                    <div class="notify-title">
                      {{ item.title }}
                      <el-tag :type="item.severity === 'critical' ? 'danger' : item.severity === 'warning' ? 'warning' : 'info'" size="small" effect="plain">
                        {{ severityLabel(item.severity) }}
                      </el-tag>
                    </div>
                    <div class="notify-desc">{{ item.content }}</div>
                    <div class="notice-time">{{ item.createdAt }}</div>
                  </div>
                  <button type="button" class="ack-btn" :disabled="ackingId === item.id" @click="ackItem(item)">
                    {{ ackingId === item.id ? '提交中' : '已知晓' }}
                  </button>
                </div>

                <div v-if="!notifyTotal && !notifyItems.length && !notifyUnknown.sos && !notifyUnknown.severe && !notifyUnknown.pending" class="notify-empty">暂无待关注消息</div>
                <div class="notify-foot">
                  <button type="button" class="link-btn" @click="ackAll">全部已知晓</button>
                  <button type="button" class="link-btn" @click="goMessage('/notify-settings')">
                    配置飞书 / 短信通知
                  </button>
                </div>
              </div>
            </el-popover>
          </el-badge>

          <el-dropdown
            v-if="elders.length"
            trigger="click"
            class="elder-switch"
            @command="setActiveElder"
          >
            <button type="button" class="elder-tag" :title="`当前照看：${activeElder?.name || elders[0].name}`">
              <span class="elder-live"></span>
              <span class="elder-prefix">照看</span>
              {{ activeElder?.name || elders[0].name }}
              <el-icon v-if="elders.length > 1" class="elder-caret"><ArrowDown /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item
                  v-for="elder in elders"
                  :key="elder.id"
                  :command="elder.id"
                  :class="{ 'is-current-elder': elder.id === activeElder?.id }"
                >
                  <span class="elder-option-name">{{ elder.name }}</span>
                  <span v-if="elder.id === activeElder?.id" class="elder-option-flag">当前</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>

          <el-dropdown trigger="click" @command="handleUserCommand">
            <button type="button" class="user-chip">
              <span class="avatar">{{ avatarText }}</span>
              <span class="user-name">{{ nickname }}</span>
              <el-icon class="chevron"><ArrowDown /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item disabled>当前账号：{{ nickname }}</el-dropdown-item>
                <!-- 手机窄屏隐藏顶栏胶囊后，老人切换收进账号菜单，避免标题被挤没 -->
                <el-dropdown-item v-if="elders.length > 1" disabled divided>切换照看老人</el-dropdown-item>
                <el-dropdown-item
                  v-for="elder in elders.length > 1 ? elders : []"
                  :key="`menu-elder-${elder.id}`"
                  :command="`elder:${elder.id}`"
                  :disabled="elder.id === activeElder?.id"
                >
                  照看 {{ elder.name }}{{ elder.id === activeElder?.id ? '（当前）' : '' }}
                </el-dropdown-item>
                <!-- 桌面端没有底部「我的」Sheet，显示设置收进账号菜单，点一次换下一档 -->
                <el-dropdown-item command="appearance" divided>
                  外观：{{ appearanceLabel }}（点击切换）
                </el-dropdown-item>
                <el-dropdown-item command="text-size">
                  字体大小：{{ textSizeLabel }}（点击切换）
                </el-dropdown-item>
                <el-dropdown-item command="privacy" divided>隐私协议</el-dropdown-item>
                <el-dropdown-item command="logout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>

      <!-- 下拉刷新指示器：只在手机端、页面滚动到顶部时出现 -->
      <div
        class="ios-pull"
        :class="{ active: pulling || refreshing, refreshing }"
        :style="{ '--pull': `${pullDistance}px` }"
        aria-hidden="true"
      >
        <span class="ios-pull-ring"></span>
      </div>

      <div class="work-body" :class="{ 'context-collapsed': contextCollapsed }">
        <el-main
          ref="mainRef"
          class="main"
          @scroll.passive="onMainScroll"
          @touchstart.passive="onPullStart"
          @touchmove="onPullMove"
          @touchend="onPullEnd"
          @touchcancel="onPullEnd"
        >
          <!-- out-in：旧页先撤、新页再进。图表页容器尺寸在挂载时就是最终值，不会算出 0 宽 -->
          <router-view v-slot="{ Component }">
            <transition :name="transitionName" mode="out-in">
              <component :is="Component" :key="route.path" />
            </transition>
          </router-view>
        </el-main>

        <!-- 右侧上下文栏：换页不变，始终显示当前照护对象与待办 -->
        <aside v-if="showContext" class="context-panel">
          <CareContextPanel />
        </aside>

        <!-- 折叠后留一个竖向拉手，避免「侧栏去哪了」 -->
        <button
          v-if="contextToggleVisible && contextCollapsed"
          type="button"
          class="context-handle"
          title="展开照护侧栏"
          @click="toggleContext"
        >
          照护信息
        </button>
      </div>
    </el-container>

    <DemoGuide />
    <AiRobot />

    <!-- 手机端 iOS 悬浮标签栏 -->
    <nav class="ios-tabbar" aria-label="主导航">
      <button
        v-for="tab in mobileTabs"
        :key="tab.key"
        type="button"
        class="ios-tab"
        :class="{ active: tab.active, center: tab.center }"
        :aria-current="tab.active ? 'page' : undefined"
        @click="onMobileTab(tab)"
      >
        <span class="ios-tab-icon">
          <el-icon><component :is="tab.icon" /></el-icon>
          <span v-if="tab.badge && tab.badge()" class="ios-tab-badge">
            {{ tab.badge() > 99 ? '99+' : tab.badge() }}
          </span>
        </span>
        <span class="ios-tab-label">{{ tab.label }}</span>
      </button>
    </nav>

    <!-- 「我的」底部 Sheet：照看对象、外观、字号与账号操作 -->
    <Transition name="sheet">
      <div v-if="accountSheet" class="sheet-mask" @click.self="closeAccountSheet">
        <section class="ios-sheet" role="dialog" aria-modal="true" aria-label="我的">
          <span class="sheet-grabber" aria-hidden="true"></span>
          <header class="sheet-head">
            <span class="sheet-avatar">{{ avatarText }}</span>
            <span class="sheet-user">
              <strong>{{ nickname }}</strong>
              <small>家属账号 · {{ activeElder?.name || elders[0]?.name || '未绑定老人' }}</small>
            </span>
            <button type="button" class="sheet-close" aria-label="关闭" @click="closeAccountSheet">
              ×
            </button>
          </header>

          <div v-if="elders.length > 1" class="sheet-group">
            <span class="sheet-label">照看对象</span>
            <button
              v-for="elder in elders"
              :key="`sheet-elder-${elder.id}`"
              type="button"
              class="sheet-row"
              @click="setActiveElder(elder.id); haptic('light')"
            >
              <span>{{ elder.name }}</span>
              <span v-if="elder.id === activeElder?.id" class="sheet-check">当前</span>
            </button>
          </div>

          <div class="sheet-group">
            <span class="sheet-label">显示与辅助</span>
            <button type="button" class="sheet-row" @click="cycleAppearance">
              <span>外观</span>
              <span class="sheet-value">{{ appearanceLabel }}</span>
            </button>
            <button type="button" class="sheet-row" @click="cycleTextSize">
              <span>字体大小</span>
              <span class="sheet-value">{{ textSizeLabel }}</span>
            </button>
          </div>

          <div class="sheet-group">
            <button type="button" class="sheet-row" @click="goFromSheet('/care')">
              <span>家庭与账号</span>
              <span class="sheet-chevron">›</span>
            </button>
            <button type="button" class="sheet-row" @click="goFromSheet('/notify-settings')">
              <span>通知设置</span>
              <span class="sheet-chevron">›</span>
            </button>
            <button type="button" class="sheet-row danger" @click="logout">
              <span>退出登录</span>
            </button>
          </div>
        </section>
      </div>
    </Transition>
  </el-container>

  <!-- 登录成功后的入场转场：挂在最外层，登录页卸载时它仍在，直到目标页首屏就绪 -->
  <EntryTransition />

  <!-- Ctrl+K：页面直达 + 老人搜索 -->
  <CommandPalette
    v-model="paletteOpen"
    :pages="allMenuItems"
    :elders="elders"
    @select="handlePaletteSelect"
  />

  <!-- 隐私协议门禁：覆盖在全部主界面之上，未同意前不可操作 -->
  <PrivacyConsentDialog
    v-model="consentVisible"
    @agree="agreePrivacyConsent"
    @decline="declinePrivacyConsent"
  />
</template>

<style scoped>
.layout {
  position: relative;
  height: 100vh;
  background: transparent;
}

/* ---------------------------------------------------------------------------
   左侧图标栏
   ------------------------------------------------------------------------- */
.sidebar {
  position: relative;
  z-index: 35;
  flex: none;
  display: flex;
  flex-direction: column;
  align-items: center;
  width: 76px;
  padding: 16px 8px 14px;
  /* 深墨青玻璃：左上薄荷极光、右下暖金余晖，靠两层柔光避免死黑 */
  background:
    radial-gradient(130% 60% at 0% 0%, rgba(61, 214, 191, 0.16), transparent 60%),
    radial-gradient(100% 55% at 100% 100%, rgba(217, 154, 78, 0.14), transparent 62%),
    linear-gradient(180deg, #0b332e 0%, #082521 58%, #061c19 100%);
  border-right: 1px solid rgba(255, 255, 255, 0.06);
  box-shadow: 8px 0 32px -18px rgba(4, 24, 21, 0.8);
}

.brand {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 9px;
  padding: 2px 4px 16px;
  margin-bottom: 14px;
  width: 100%;
  background: transparent;
  border: none;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
  cursor: pointer;
}

.logo {
  flex: none;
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
    0 10px 22px -8px rgba(61, 214, 191, 0.55),
    inset 0 1px 0 rgba(255, 255, 255, 0.7);
  animation: logoBreathe 5.5s var(--ease-in-out, ease-in-out) infinite;
}

/* 品牌灯牌缓慢呼吸，是侧栏里唯一持续的光源 */
@keyframes logoBreathe {
  0%,
  100% {
    box-shadow:
      0 10px 22px -8px rgba(61, 214, 191, 0.5),
      inset 0 1px 0 rgba(255, 255, 255, 0.7);
  }
  50% {
    box-shadow:
      0 12px 28px -6px rgba(61, 214, 191, 0.78),
      inset 0 1px 0 rgba(255, 255, 255, 0.8);
  }
}

.brand-text {
  display: none;
}

.rail {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 7px;
  width: 100%;
  align-items: center;
}

.rail-item {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 5px;
  width: 58px;
  padding: 10px 0 8px;
  font-size: 10.5px;
  letter-spacing: 0.02em;
  color: rgba(233, 255, 249, 0.6);
  background: transparent;
  border: 1px solid transparent;
  border-radius: 16px;
  cursor: pointer;
  transform: scale(var(--rail-scale, 1));
  transform-origin: center;
  transition:
    color var(--app-transition),
    background-color var(--app-transition),
    border-color var(--app-transition),
    transform 140ms var(--ease-out, ease);
}

.rail-item .el-icon {
  font-size: 19px;
  color: rgba(198, 240, 230, 0.55);
  transition:
    color var(--app-transition),
    transform var(--motion-base, 0.24s) var(--ease-spring, ease);
}

.rail-item:hover {
  color: #f2fffb;
  background: rgba(255, 255, 255, 0.06);
}

.rail-item:hover .el-icon {
  color: #8ff2e2;
  transform: translateY(-2px);
}

.rail-item.active {
  color: #d8fff6;
  background: linear-gradient(155deg, rgba(61, 214, 191, 0.2), rgba(61, 214, 191, 0.05));
  border-color: rgba(61, 214, 191, 0.2);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.08);
}

.rail-item.active .el-icon {
  color: #6ee7d4;
  animation: railPop 0.4s var(--ease-spring, ease);
}

/* 切到新分组时图标轻弹一下，让「我在哪」这件事有个落点 */
@keyframes railPop {
  0% {
    transform: scale(0.86);
  }
  60% {
    transform: scale(1.1);
  }
  100% {
    transform: scale(1);
  }
}

/* 当前分组左侧亮条，和抽屉里的光块呼应 */
.rail-item.active::before {
  content: '';
  position: absolute;
  left: -8px;
  top: 50%;
  width: 3px;
  height: 20px;
  border-radius: 0 3px 3px 0;
  transform: translateY(-50%);
  background: linear-gradient(180deg, #eafffa, #3dd6bf);
  box-shadow: 0 0 14px rgba(61, 214, 191, 0.7);
}

.rail-item.open {
  color: #f2fffb;
}

.rail-item.ghost {
  opacity: 0.72;
}

.rail-label {
  letter-spacing: 0.06em;
  white-space: nowrap;
}

.rail-foot {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding-top: 12px;
  border-top: 1px solid rgba(255, 255, 255, 0.08);
  width: 100%;
}

.status-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #6ee7d4;
  box-shadow: 0 0 0 3px rgba(61, 214, 191, 0.16), 0 0 10px rgba(61, 214, 191, 0.6);
  animation: dotBlink 3.2s var(--ease-in-out, ease-in-out) infinite;
}

@keyframes dotBlink {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.55;
  }
}

.status-dot.mock {
  background: #f0b56a;
  box-shadow: 0 0 0 3px rgba(217, 154, 78, 0.2), 0 0 10px rgba(217, 154, 78, 0.55);
}

/* ---------------------------------------------------------------------------
   分组抽屉
   ------------------------------------------------------------------------- */
.menu-flyout {
  position: absolute;
  left: 76px;
  top: 0;
  bottom: 0;
  z-index: 40;
  width: 238px;
  padding: 20px 13px 18px;
  overflow-y: auto;
  background:
    radial-gradient(120% 42% at 0% 0%, rgba(61, 214, 191, 0.16), transparent 62%),
    radial-gradient(90% 46% at 100% 100%, rgba(217, 154, 78, 0.1), transparent 64%),
    linear-gradient(180deg, #0b332e 0%, #082521 58%, #061c19 100%);
  border-right: 1px solid rgba(255, 255, 255, 0.07);
  border-radius: 0 26px 26px 0;
  box-shadow: 22px 0 60px -26px rgba(4, 24, 21, 0.8);
  backdrop-filter: blur(18px);
}

.menu-glow {
  position: absolute;
  left: 13px;
  right: 13px;
  top: 0;
  z-index: 0;
  border-radius: 14px;
  opacity: 0;
  pointer-events: none;
  background:
    linear-gradient(90deg, rgba(61, 214, 191, 0.2), rgba(61, 214, 191, 0.03)),
    radial-gradient(120% 100% at 0% 50%, rgba(224, 255, 249, 0.14), transparent 72%);
  box-shadow:
    inset 0 0 0 1px rgba(61, 214, 191, 0.16),
    0 10px 26px -14px rgba(0, 0, 0, 0.7);
  transition:
    transform 0.34s var(--ease-spring, ease),
    height 0.26s var(--ease-out, ease),
    opacity var(--motion-base, 0.24s) var(--ease-out, ease);
}

.menu-glow.visible {
  opacity: 1;
}

.flyout-head {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 0 11px 14px;
  margin-bottom: 10px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
}

.flyout-title {
  font-size: 15px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: #f4fffb;
}

.flyout-sub {
  font-size: 11px;
  color: rgba(110, 231, 212, 0.62);
}

/* 最近使用：抽屉顶部的高频入口，不进入 el-menu，避免和分组清单混在一起 */
.flyout-recent {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 0 9px 13px;
  margin-bottom: 9px;
  border-bottom: 1px dashed rgba(255, 255, 255, 0.1);
}

.recent-title {
  font-size: 10px;
  letter-spacing: 0.12em;
  color: rgba(198, 240, 230, 0.5);
}

.recent-chips {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px;
}

.recent-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
  padding: 7px 8px;
  font-size: 11.5px;
  color: rgba(233, 255, 249, 0.78);
  background: rgba(255, 255, 255, 0.05);
  border: 1px solid rgba(255, 255, 255, 0.07);
  border-radius: 10px;
  cursor: pointer;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
  transition:
    background-color var(--app-transition),
    color var(--app-transition),
    border-color var(--app-transition);
}

.recent-chip .el-icon {
  flex: none;
  font-size: 13px;
  color: rgba(143, 242, 226, 0.68);
}

.recent-chip:hover {
  color: #f4fffb;
  background: rgba(61, 214, 191, 0.13);
  border-color: rgba(61, 214, 191, 0.2);
}

.side-menu {
  border-right: none;
  background: transparent;
  --el-menu-bg-color: transparent;
  --el-menu-hover-bg-color: rgba(255, 255, 255, 0.06);
  --el-menu-text-color: rgba(233, 255, 249, 0.72);
  --el-menu-active-color: #6ee7d4;
}

.side-menu .el-menu-item {
  position: relative;
  z-index: 1;
  height: 44px;
  line-height: 44px;
  margin-bottom: 4px;
  border-radius: 12px;
  font-size: 13.5px;
  color: rgba(233, 255, 249, 0.72);
  transition:
    background-color var(--app-transition),
    color var(--app-transition);
}

.side-menu .el-menu-item .el-icon {
  font-size: 16px;
  color: rgba(198, 240, 230, 0.55);
  transition: color var(--app-transition);
}

.side-menu .el-menu-item:hover {
  background: rgba(255, 255, 255, 0.06);
  color: #f4fffb;
}

.side-menu .el-menu-item:hover .el-icon {
  color: #6ee7d4;
}

/* 高亮底交给 .menu-glow，这里不再叠渐变，否则两层半透光会发脏 */
.side-menu .el-menu-item.is-active {
  background: transparent;
  color: #d8fff6;
  font-weight: 650;
}

.side-menu .el-menu-item.is-active .el-icon {
  color: #6ee7d4;
}

.menu-mask {
  position: absolute;
  inset: 0 0 0 76px;
  z-index: 30;
  background: rgba(6, 28, 25, 0.26);
  backdrop-filter: blur(2px);
}

/* 抽屉内容轻微右移入场，和整块的滑出形成两层节奏 */
@keyframes flyoutItemIn {
  from {
    opacity: 0;
    transform: translateX(-8px);
  }
}

.menu-flyout .side-menu .el-menu-item,
.menu-flyout .recent-chip {
  animation: flyoutItemIn 0.32s var(--ease-out, ease) both;
}

.menu-flyout .side-menu .el-menu-item:nth-child(1) { animation-delay: 40ms; }
.menu-flyout .side-menu .el-menu-item:nth-child(2) { animation-delay: 65ms; }
.menu-flyout .side-menu .el-menu-item:nth-child(3) { animation-delay: 90ms; }
.menu-flyout .side-menu .el-menu-item:nth-child(4) { animation-delay: 115ms; }
.menu-flyout .side-menu .el-menu-item:nth-child(5) { animation-delay: 140ms; }
.menu-flyout .side-menu .el-menu-item:nth-child(6) { animation-delay: 165ms; }
.menu-flyout .side-menu .el-menu-item:nth-child(n + 7) { animation-delay: 190ms; }

.menu-flyout .recent-chip:nth-child(1) { animation-delay: 30ms; }
.menu-flyout .recent-chip:nth-child(2) { animation-delay: 55ms; }
.menu-flyout .recent-chip:nth-child(n + 3) { animation-delay: 80ms; }

.flyout-enter-active,
.flyout-leave-active {
  transition:
    transform 0.26s var(--ease-out, ease),
    opacity 0.2s var(--ease-out, ease);
}

.flyout-enter-from,
.flyout-leave-to {
  opacity: 0;
  transform: translateX(-12px);
}

.workspace {
  position: relative;
  min-width: 0;
  overflow: hidden;
}

/* ---------------------------------------------------------------------------
   页面氛围层
   每个功能分组一种纹理：概览=柔光、知识=网格、照护=斜纹、
   预警=同心环、协同=光束、系统=扫描线。放在内容后面，不挡点击。
   ------------------------------------------------------------------------- */
.page-ambient {
  position: absolute;
  inset: 0;
  z-index: 0;
  overflow: hidden;
  pointer-events: none;
  animation: ambientIn 0.5s var(--ease-out, ease-out) both;
}

.page-ambient::before,
.page-ambient::after {
  content: '';
  position: absolute;
  pointer-events: none;
}

.ambient-aurora::before {
  top: -240px;
  right: -200px;
  width: 640px;
  height: 640px;
  border-radius: 50%;
  background: radial-gradient(circle at center, var(--page-glow-a), transparent 68%);
}

.ambient-aurora::after {
  bottom: -280px;
  left: -180px;
  width: 560px;
  height: 560px;
  border-radius: 50%;
  background: radial-gradient(circle at center, var(--page-glow-b), transparent 70%);
}

.ambient-grid::before {
  inset: 0;
  background-image:
    linear-gradient(var(--page-accent-soft) 1px, transparent 1px),
    linear-gradient(90deg, var(--page-accent-soft) 1px, transparent 1px);
  background-size: 44px 44px;
  -webkit-mask-image: radial-gradient(120% 90% at 50% 0%, #000 0%, transparent 70%);
  mask-image: radial-gradient(120% 90% at 50% 0%, #000 0%, transparent 70%);
  opacity: 0.7;
}

.ambient-grid::after {
  top: -220px;
  right: -180px;
  width: 540px;
  height: 540px;
  border-radius: 50%;
  background: radial-gradient(circle, var(--page-glow-a), transparent 70%);
}

.ambient-ribbon::before {
  inset: 0;
  background-image: repeating-linear-gradient(
    118deg,
    var(--page-accent-soft) 0 1px,
    transparent 1px 36px
  );
  -webkit-mask-image: linear-gradient(180deg, #000, transparent 62%);
  mask-image: linear-gradient(180deg, #000, transparent 62%);
  opacity: 0.8;
}

.ambient-ribbon::after {
  bottom: -260px;
  left: -160px;
  width: 560px;
  height: 560px;
  border-radius: 50%;
  background: radial-gradient(circle, var(--page-glow-a), transparent 70%);
}

.ambient-rings::before {
  top: -300px;
  right: -260px;
  width: 720px;
  height: 720px;
  border-radius: 50%;
  background: repeating-radial-gradient(
    circle at center,
    var(--page-accent-soft) 0 1px,
    transparent 1px 48px
  );
  -webkit-mask-image: radial-gradient(circle at center, #000 26%, transparent 70%);
  mask-image: radial-gradient(circle at center, #000 26%, transparent 70%);
  opacity: 0.9;
}

.ambient-rings::after {
  bottom: -260px;
  left: -180px;
  width: 520px;
  height: 520px;
  border-radius: 50%;
  background: radial-gradient(circle, var(--page-glow-b), transparent 72%);
}

.ambient-beam::before {
  inset: 0;
  background: linear-gradient(116deg, transparent 26%, var(--page-accent-soft) 44%, transparent 64%);
  opacity: 0.9;
}

.ambient-beam::after {
  top: -260px;
  right: -160px;
  width: 560px;
  height: 560px;
  border-radius: 50%;
  background: radial-gradient(circle, var(--page-glow-a), transparent 70%);
}

.ambient-scan::before {
  inset: 0;
  background-image: repeating-linear-gradient(
    180deg,
    var(--page-accent-soft) 0 1px,
    transparent 1px 7px
  );
  -webkit-mask-image: linear-gradient(180deg, #000, transparent 55%);
  mask-image: linear-gradient(180deg, #000, transparent 55%);
  opacity: 0.5;
}

.ambient-scan::after {
  top: -240px;
  left: 50%;
  width: 700px;
  height: 520px;
  transform: translateX(-50%);
  border-radius: 50%;
  background: radial-gradient(circle, var(--page-glow-a), transparent 70%);
}

@keyframes ambientIn {
  from {
    opacity: 0;
  }
  to {
    opacity: 0.82;
  }
}

.topbar {
  position: relative;
  z-index: 5;
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: 62px;
  padding: 0 22px;
  /* 暖白玻璃：正文像铺在纸上，导航栏只是纸面的一条压边 */
  background: rgba(247, 245, 239, 0.76);
  border-bottom: 1px solid var(--app-border);
  backdrop-filter: blur(18px) saturate(1.15);
  transition:
    height var(--motion-base, 0.24s) var(--ease-out, ease),
    box-shadow var(--motion-base, 0.24s) var(--ease-out, ease),
    background-color var(--motion-base, 0.24s) var(--ease-out, ease);
}

/* 内容往下滚之后，顶栏只加重阴影；不改高度，避免正文被「抽走」8px 造成跳动 */
.topbar.scrolled {
  background: rgba(250, 248, 242, 0.92);
  box-shadow: 0 12px 30px -24px rgba(10, 47, 43, 0.55);
}

/* 顶栏底边一条主题色光线，换页时颜色跟着变，暗示「已经到另一个模块」 */
.topbar::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 2px;
  pointer-events: none;
  background: linear-gradient(
    90deg,
    transparent,
    var(--page-accent) 20%,
    var(--page-accent-light) 50%,
    var(--page-accent) 80%,
    transparent
  );
  opacity: 0.28;
  transition: opacity var(--app-transition);
}

.topbar.scrolled::after {
  opacity: 0.42;
}

.topbar-left {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
  flex: 1;
}

.icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 35px;
  height: 35px;
  padding: 0;
  color: var(--app-text-sub);
  background: rgba(255, 253, 248, 0.7);
  border: 1px solid var(--app-border);
  border-radius: 12px;
  cursor: pointer;
  transition: all var(--app-transition);
}

.icon-btn:hover {
  color: var(--app-primary);
  background: var(--app-surface);
  border-color: var(--page-accent-border);
  box-shadow: 0 6px 16px -12px var(--page-accent-border);
}

.topbar-heading {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

/* 固定高度 + 绝对定位：切页时新旧标题交叉叠化，
   不会出现「旧标题先撤、面包屑跳上去」的抖动 */
.topbar-title-slot {
  position: relative;
  display: block;
  width: 220px;
  max-width: 100%;
  height: 20px;
  overflow: hidden;
}

.topbar-title {
  position: absolute;
  left: 0;
  top: 0;
  max-width: 100%;
  font-size: 16px;
  font-weight: 750;
  letter-spacing: -0.025em;
  line-height: 20px;
  color: var(--app-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.topbar-crumb {
  font-size: 10.5px;
  letter-spacing: 0.05em;
  color: var(--app-text-muted);
}

/* 切页时标题像翻页一样替换，而不是硬切 */
.title-swap-enter-active,
.title-swap-leave-active {
  transition:
    opacity 140ms var(--ease-out, ease),
    transform 140ms var(--ease-out, ease);
}

.title-swap-enter-from {
  opacity: 0;
  transform: translateY(5px);
}

.title-swap-leave-to {
  opacity: 0;
  transform: translateY(-5px);
}

.crumb-dot {
  display: inline-block;
  width: 5px;
  height: 5px;
  margin-right: 6px;
  border-radius: 50%;
  vertical-align: 1px;
  background: var(--page-accent);
  box-shadow: 0 0 0 3px var(--page-accent-soft);
}

.topbar-user {
  display: flex;
  align-items: center;
  gap: 10px;
  flex: none;
  font-size: 13px;
  color: var(--app-text-muted);
}

/* 顶栏搜索入口：把 Ctrl+K 从隐藏快捷键变成看得见的入口 */
.command-btn {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 32px;
  padding: 0 9px 0 11px;
  font-size: 12px;
  color: var(--app-text-muted);
  background: rgba(255, 253, 248, 0.7);
  border: 1px solid var(--app-border);
  border-radius: 999px;
  cursor: pointer;
  transition: all var(--app-transition);
}

.command-btn .el-icon {
  font-size: 14px;
}

.command-btn kbd {
  padding: 2px 6px;
  font-family: inherit;
  font-size: 10px;
  line-height: 1.2;
  color: var(--app-text-sub);
  background: rgba(16, 39, 36, 0.06);
  border: 1px solid var(--app-border);
  border-radius: 6px;
}

.command-btn:hover {
  color: var(--app-primary);
  background: var(--app-surface);
  border-color: var(--page-accent-border);
  box-shadow: 0 8px 18px -14px var(--page-accent-border);
}

.date-chip {
  padding: 5px 11px;
  font-size: 11.5px;
  color: var(--app-text-sub);
  background: rgba(255, 253, 248, 0.6);
  border: 1px solid var(--app-border);
  border-radius: 999px;
}

.notify-btn {
  position: relative;
}

.elder-tag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  max-width: 220px;
  padding: 5px 11px;
  font-size: 12px;
  font-weight: 600;
  color: #0b5d56;
  background: rgba(233, 244, 241, 0.9);
  border: 1px solid rgba(15, 118, 110, 0.2);
  border-radius: 999px;
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  transition: background-color var(--app-transition), border-color var(--app-transition);
}

.elder-tag:hover {
  background: #e0f4ef;
  border-color: rgba(15, 118, 110, 0.32);
}

.elder-live {
  flex: none;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #14b8a6;
  box-shadow: 0 0 0 3px rgba(20, 184, 166, 0.16);
  animation: liveBreath 2.8s var(--ease-in-out, ease-in-out) infinite;
}

/* 在线状态的小呼吸：告诉家属「数据是活的」，但幅度极小 */
@keyframes liveBreath {
  0%,
  100% {
    box-shadow: 0 0 0 3px rgba(20, 184, 166, 0.14);
  }
  50% {
    box-shadow: 0 0 0 6px rgba(20, 184, 166, 0.03);
  }
}

.elder-prefix {
  flex: none;
}

.elder-caret {
  flex: none;
  font-size: 11px;
  color: #5b8f88;
}

.elder-option-name {
  margin-right: 8px;
}

.elder-option-flag {
  font-size: 11px;
  color: #0d9488;
}

.user-chip {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 9px 4px 4px;
  background: rgba(255, 253, 248, 0.7);
  border: 1px solid var(--app-border);
  border-radius: 999px;
  cursor: pointer;
  transition: all var(--app-transition);
}

.user-chip:hover {
  background: var(--app-surface);
  border-color: var(--page-accent-border);
}

.avatar {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  font-size: 12px;
  font-weight: 700;
  color: #ffffff;
  border-radius: 50%;
  background: linear-gradient(135deg, #2dd4bf, #0f766e);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.4);
}

.user-name {
  max-width: 96px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  font-weight: 500;
  color: var(--app-text);
}

.chevron {
  font-size: 12px;
  color: #9aa7ad;
}

.notify-panel {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.notify-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 8px;
  margin-bottom: 2px;
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text);
  border-bottom: 1px solid var(--app-border);
}

.notify-head b {
  color: #a2661f;
}

.notify-item {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 10px;
  text-align: left;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: 12px;
  cursor: pointer;
  transition: all var(--app-transition);
}

.notify-item:hover {
  background: var(--app-surface);
  border-color: var(--page-accent-border);
}

.notify-dot {
  flex: none;
  width: 8px;
  height: 8px;
  border-radius: 50%;
}

.notify-dot.danger {
  background: var(--app-danger);
}

.notify-dot.warn {
  background: var(--app-accent);
}

.notify-dot.info {
  background: #1d6fb8;
}

.notify-sub {
  margin-top: 6px;
  padding: 6px 2px 0;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--app-text-muted);
}

.notify-notice {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 9px 10px;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: 12px;
}

.notice-main {
  flex: 1;
  min-width: 0;
}

.notice-main .notify-title {
  display: flex;
  align-items: center;
  gap: 6px;
}

.notice-time {
  margin-top: 3px;
  font-size: 11px;
  color: var(--app-text-muted);
}

.ack-btn {
  flex: none;
  padding: 4px 9px;
  font-size: 11.5px;
  color: var(--app-primary);
  background: var(--app-primary-soft);
  border: 1px solid rgba(15, 118, 110, 0.2);
  border-radius: 9px;
  cursor: pointer;
  transition: all var(--app-transition);
}

.ack-btn:hover {
  background: #d9f7f0;
  border-color: var(--page-accent-border);
}

.ack-btn:disabled {
  opacity: 0.6;
  cursor: default;
}

.notify-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  flex: 1;
}

.notify-title {
  font-size: 13px;
  font-weight: 650;
  color: var(--app-text);
}

.notify-desc {
  font-size: 11px;
  line-height: 1.5;
  color: var(--app-text-muted);
}

.notify-count {
  font-size: 16px;
  font-weight: 700;
  color: #a2661f;
}

.notify-empty {
  padding: 18px 0;
  font-size: 12px;
  color: var(--app-text-muted);
  text-align: center;
}

.notify-foot {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed var(--app-border);
  text-align: center;
  display: flex;
  justify-content: center;
  gap: 6px;
}

.link-btn {
  border: none;
  background: transparent;
  font-size: 12px;
  color: var(--app-primary);
  cursor: pointer;
  padding: 2px 6px;
  border-radius: 6px;
  transition: background-color var(--app-transition);
}

.link-btn:hover {
  background: var(--app-primary-soft);
}

/* ---------------------------------------------------------------------------
   内容区：主区 + 右侧上下文栏
   ------------------------------------------------------------------------- */
.work-body {
  position: relative;
  z-index: 1;
  flex: 1;
  min-height: 0;
  display: flex;
}

.main {
  flex: 1;
  min-width: 0;
  padding: 0;
  overflow-y: auto;
  /* 始终预留滚动条位置：数据加载前后内容高度变化时，
     正文不会因为滚动条出现/消失而横向抖一下 */
  scrollbar-gutter: stable;
  background: transparent;
  position: relative;
}

.context-panel {
  flex: none;
  width: 312px;
  padding: 18px 16px 26px;
  overflow-y: auto;
  background: linear-gradient(180deg, rgba(255, 253, 248, 0.72), rgba(250, 247, 239, 0.6));
  border-left: 1px solid var(--app-border);
  backdrop-filter: blur(14px) saturate(1.1);
}

/* 折叠后的竖向拉手 */
.context-handle {
  flex: none;
  align-self: center;
  width: 26px;
  padding: 14px 0;
  writing-mode: vertical-rl;
  letter-spacing: 0.16em;
  font-size: 11.5px;
  color: var(--app-primary);
  background: rgba(255, 253, 248, 0.8);
  border: 1px solid var(--app-border);
  border-right: none;
  border-radius: 12px 0 0 12px;
  cursor: pointer;
  backdrop-filter: blur(10px);
  transition: background-color var(--app-transition);
}

.context-handle:hover {
  background: var(--app-primary-soft);
}

/* 跟随鼠标的光斑：默认停在右上方，指针移动时缓慢跟随 */
.pointer-glow {
  position: absolute;
  inset: 0;
  z-index: 0;
  pointer-events: none;
  background: radial-gradient(
    560px 380px at var(--mx, 72%) var(--my, 8%),
    var(--page-accent-soft),
    transparent 68%
  );
  opacity: 0.55;
  transition: opacity var(--motion-base, 0.24s) ease;
}

/* ---- 路由进度条 ---- */
.route-progress {
  position: fixed;
  top: 0;
  left: 0;
  z-index: 3000;
  width: 100%;
  height: 2px;
  transform: scaleX(0);
  transform-origin: left center;
  opacity: 0;
  pointer-events: none;
  background: linear-gradient(90deg, #2dd4bf 0%, #0d9488 62%, #f59e0b 100%);
  box-shadow: 0 0 10px rgba(13, 148, 136, 0.5);
}

.route-progress.running {
  opacity: 1;
  transform: scaleX(0.9);
  /* 慢速逼近 90%：后续接口再慢也不会走满，避免「明明没完成却到底了」 */
  transition:
    transform 1.6s cubic-bezier(0.16, 1, 0.3, 1),
    opacity 0.12s ease-out;
}

.route-progress.done {
  opacity: 0;
  transform: scaleX(1);
  transition:
    transform 0.3s ease-out,
    opacity 0.32s ease-out 0.1s;
}

@media (max-width: 1440px) {
  .context-panel {
    width: 286px;
  }
}

@media (max-width: 1280px) {
  .date-chip {
    display: none;
  }

  .command-btn kbd {
    display: none;
  }
}

/* 窄屏优先保证正文宽度，右栏整体收起 */
@media (max-width: 1180px) {
  .context-panel {
    display: none;
  }

  /* 右栏已由断点接管，折叠按钮与拉手不再有意义 */
  .context-toggle,
  .context-handle {
    display: none;
  }
}

@media (max-width: 900px) {
  .topbar {
    padding: 0 14px;
  }

  .topbar-crumb,
  .user-name,
  .command-btn {
    display: none;
  }

  .elder-tag {
    max-width: 130px;
  }

  .menu-flyout {
    width: 208px;
  }
}

/* 手机宽度：顶栏胶囊收起，老人切换已放到账号菜单里，把宽度还给页面标题 */
@media (max-width: 640px) {
  /* 多老人家庭在手机上同样需要切换照看对象：
     不隐藏老人胶囊，只压缩宽度；账号名与日期已经在别处收起 */
  .elder-tag {
    max-width: 112px;
    padding: 5px 9px;
    font-size: 11.5px;
  }

  /* 手机上省掉「照看」两个字，把宽度留给老人姓名 */
  .elder-prefix {
    display: none;
  }

  .topbar-heading {
    max-width: 132px;
  }

  /* 手机不再保留 76px 图标栏：导航收进顶栏菜单按钮，
     正文宽度从 314px 回到接近整屏，首页大字与输入区不再被挤成窄条 */
  .sidebar {
    display: none;
  }

  .menu-flyout {
    left: 0;
    width: min(86vw, 300px);
  }

  .menu-mask {
    inset: 0;
  }

  .topbar {
    padding: 0 12px;
    /* 手机上多层 backdrop-filter 会明显拖慢滚动，直接关掉，
       底色本身已经接近不透明，视觉差异很小 */
    backdrop-filter: none;
    background: rgba(247, 245, 239, 0.94);
  }

  .icon-btn {
    width: 38px;
    height: 38px;
  }

  .menu-flyout,
  .context-panel,
  .context-handle {
    backdrop-filter: none;
  }

  .topbar-left {
    gap: 9px;
  }
}
</style>

<style scoped>
/* ============================================================================
   iOS 26 液态玻璃外壳覆盖层
   ----------------------------------------------------------------------------
   本块晚于上方基础样式，专门把家属端的侧栏、顶栏、分组抽屉与右侧上下文栏
   迁移到 iOS 26 的悬浮玻璃材质：半透明、强模糊、顶部高光、连续大圆角。
   只改外观，不动任何交互与布局逻辑。
   ========================================================================== */

.layout {
  position: relative;
  background: transparent;
}

/* SVG 折射滤镜容器不参与布局 */
.liquid-defs {
  position: absolute;
  width: 0;
  height: 0;
  overflow: hidden;
  pointer-events: none;
}

/* 液态玻璃折射：只给侧栏与顶栏开启，避免全站模糊拖慢滚动 */
.sidebar.lens,
.topbar.lens {
  backdrop-filter: url(#liquid-lens) blur(2px) saturate(180%);
  -webkit-backdrop-filter: url(#liquid-lens) blur(2px) saturate(180%);
}

/* 侧栏高光缓慢流动，像玻璃表面随视角变化 */
.sidebar::after {
  content: '';
  position: absolute;
  inset: 0;
  z-index: 1;
  border-radius: inherit;
  pointer-events: none;
  background: linear-gradient(
    125deg,
    rgba(255, 255, 255, 0.32) 0%,
    transparent 32%,
    transparent 62%,
    rgba(255, 255, 255, 0.16) 100%
  );
  opacity: 0.55;
  animation: glassSheen 16s ease-in-out infinite;
}

@keyframes glassSheen {
  0%,
  100% {
    opacity: 0.34;
    transform: translateX(0);
  }
  50% {
    opacity: 0.62;
    transform: translateX(2px);
  }
}

@media (prefers-reduced-motion: reduce) {
  .sidebar::after {
    animation: none;
    opacity: 0.4;
  }
}

/* ---------------------------------------------------------------------------
   左侧图标栏：一块悬浮的玻璃，不再贴死屏幕边缘
   ------------------------------------------------------------------------- */
.sidebar {
  width: 82px;
  margin: 10px 0 10px 10px;
  padding: 14px 8px 12px;
  border-radius: 28px;
  border: 1px solid rgba(255, 255, 255, 0.72);
  background:
    linear-gradient(180deg, rgba(255, 255, 255, 0.82), rgba(255, 255, 255, 0.56));
  box-shadow:
    0 1px 1px rgba(15, 23, 42, 0.03),
    0 22px 54px -32px rgba(15, 23, 42, 0.42),
    inset 0 1px 0 rgba(255, 255, 255, 0.96);
  backdrop-filter: blur(34px) saturate(180%);
  -webkit-backdrop-filter: blur(34px) saturate(180%);
}

.brand {
  padding: 2px 4px 14px;
  margin-bottom: 12px;
  border-bottom: 1px solid rgba(60, 60, 67, 0.12);
}

.logo {
  width: 44px;
  height: 44px;
  border-radius: 15px;
  font-size: 20px;
  color: #ffffff;
  background: linear-gradient(145deg, #7ae7ff 0%, #0a84ff 52%, #5e5ce6 100%);
  box-shadow:
    0 12px 24px -10px rgba(10, 132, 255, 0.6),
    inset 0 1px 0 rgba(255, 255, 255, 0.62);
  animation: none;
}

.rail {
  gap: 6px;
}

.rail-item {
  width: 60px;
  padding: 9px 0 7px;
  border-radius: 18px;
  color: rgba(60, 60, 67, 0.62);
  border: 1px solid transparent;
}

.rail-item .el-icon {
  font-size: 20px;
  color: rgba(60, 60, 67, 0.5);
}

.rail-item:hover {
  color: #1c1c1e;
  background: rgba(118, 118, 128, 0.1);
}

.rail-item:hover .el-icon {
  color: #007aff;
  transform: translateY(-1px);
}

.rail-item.active {
  color: #007aff;
  background: rgba(0, 122, 255, 0.12);
  border-color: rgba(0, 122, 255, 0.08);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.7);
}

.rail-item.active .el-icon {
  color: #007aff;
  animation: railPop 0.42s var(--ios-spring, cubic-bezier(0.32, 1.28, 0.44, 1));
}

.rail-item.active::before {
  left: -10px;
  height: 18px;
  border-radius: 999px;
  background: linear-gradient(180deg, #7cc4ff, #007aff);
  box-shadow: 0 0 12px rgba(0, 122, 255, 0.55);
}

.rail-item.ghost {
  opacity: 0.62;
}

.rail-label {
  letter-spacing: 0.02em;
}

.rail-foot {
  padding-top: 10px;
  border-top-color: rgba(60, 60, 67, 0.12);
}

.status-dot {
  background: #34c759;
  box-shadow: 0 0 0 3px rgba(52, 199, 89, 0.16), 0 0 10px rgba(52, 199, 89, 0.5);
}

.status-dot.mock {
  background: #ff9500;
  box-shadow: 0 0 0 3px rgba(255, 149, 0, 0.18), 0 0 10px rgba(255, 149, 0, 0.45);
}

/* ---------------------------------------------------------------------------
   分组抽屉：iPadOS 风格的悬浮玻璃面板
   ------------------------------------------------------------------------- */
.menu-flyout {
  left: 92px;
  top: 10px;
  bottom: 10px;
  width: 258px;
  padding: 18px 12px 16px;
  border: 1px solid rgba(255, 255, 255, 0.72);
  border-radius: 26px;
  background:
    linear-gradient(180deg, rgba(255, 255, 255, 0.88), rgba(248, 248, 252, 0.9));
  box-shadow:
    0 1px 1px rgba(15, 23, 42, 0.04),
    0 42px 100px -44px rgba(15, 23, 42, 0.52),
    inset 0 1px 0 rgba(255, 255, 255, 0.96);
  backdrop-filter: blur(36px) saturate(180%);
  -webkit-backdrop-filter: blur(36px) saturate(180%);
}

.menu-glow {
  background:
    linear-gradient(90deg, rgba(0, 122, 255, 0.16), rgba(0, 122, 255, 0.02)),
    radial-gradient(120% 100% at 0% 50%, rgba(255, 255, 255, 0.5), transparent 72%);
  box-shadow:
    inset 0 0 0 1px rgba(0, 122, 255, 0.14),
    0 10px 26px -18px rgba(15, 23, 42, 0.35);
}

.flyout-head {
  padding: 0 10px 13px;
  margin-bottom: 10px;
  border-bottom: 1px solid rgba(60, 60, 67, 0.12);
}

.flyout-title {
  font-size: 17px;
  font-weight: 650;
  letter-spacing: -0.02em;
  color: #1c1c1e;
}

.flyout-sub {
  font-size: 11.5px;
  color: rgba(60, 60, 67, 0.5);
}

.flyout-recent {
  padding: 0 8px 12px;
  margin-bottom: 8px;
  border-bottom: 1px solid rgba(60, 60, 67, 0.12);
}

.recent-title {
  font-size: 10.5px;
  letter-spacing: 0.1em;
  color: rgba(60, 60, 67, 0.46);
}

.recent-chip {
  padding: 7px 9px;
  color: rgba(60, 60, 67, 0.8);
  background: rgba(118, 118, 128, 0.08);
  border-color: transparent;
  border-radius: 12px;
}

.recent-chip .el-icon {
  color: #007aff;
}

.recent-chip:hover {
  color: #007aff;
  background: rgba(0, 122, 255, 0.12);
  border-color: transparent;
}

.side-menu {
  --el-menu-bg-color: transparent;
  --el-menu-hover-bg-color: rgba(118, 118, 128, 0.1);
  --el-menu-text-color: rgba(60, 60, 67, 0.78);
  --el-menu-active-color: #007aff;
}

.side-menu .el-menu-item {
  height: 44px;
  line-height: 44px;
  margin-bottom: 3px;
  border-radius: 13px;
  font-size: 13.5px;
  color: rgba(60, 60, 67, 0.78);
}

.side-menu .el-menu-item .el-icon {
  color: rgba(60, 60, 67, 0.45);
}

.side-menu .el-menu-item:hover {
  background: rgba(118, 118, 128, 0.1);
  color: #1c1c1e;
}

.side-menu .el-menu-item:hover .el-icon {
  color: #007aff;
}

.side-menu .el-menu-item.is-active {
  color: #007aff;
  font-weight: 650;
}

.side-menu .el-menu-item.is-active .el-icon {
  color: #007aff;
}

.side-menu .el-menu-item:active {
  transform: scale(0.985);
}

.menu-mask {
  inset: 0 0 0 92px;
  background: rgba(20, 24, 40, 0.16);
  backdrop-filter: blur(6px);
  -webkit-backdrop-filter: blur(6px);
}

.flyout-enter-active,
.flyout-leave-active {
  transition:
    transform 0.4s var(--ios-spring, cubic-bezier(0.32, 1.28, 0.44, 1)),
    opacity 0.24s var(--ios-ease, ease);
}

.flyout-enter-from,
.flyout-leave-to {
  opacity: 0;
  transform: translateX(-14px) scale(0.985);
}

/* ---------------------------------------------------------------------------
   顶栏：iOS 导航栏材质，透明、细描边、无彩色光线
   ------------------------------------------------------------------------- */
.topbar {
  height: 62px;
  padding: 0 18px;
  background: rgba(255, 255, 255, 0.7);
  border-bottom: 1px solid rgba(60, 60, 67, 0.12);
  backdrop-filter: blur(30px) saturate(180%);
  -webkit-backdrop-filter: blur(30px) saturate(180%);
}

.topbar.scrolled {
  background: rgba(255, 255, 255, 0.86);
  box-shadow: 0 1px 0 rgba(60, 60, 67, 0.06), 0 12px 30px -26px rgba(15, 23, 42, 0.4);
}

.topbar::after {
  display: none;
}

.topbar-title {
  font-size: 17px;
  font-weight: 650;
  letter-spacing: -0.02em;
  color: #1c1c1e;
}

.topbar-crumb {
  font-size: 11px;
  color: rgba(60, 60, 67, 0.5);
}

.crumb-dot {
  background: #007aff;
  box-shadow: 0 0 0 3px rgba(0, 122, 255, 0.12);
}

.icon-btn {
  width: 36px;
  height: 36px;
  border-radius: 50%;
  background: rgba(118, 118, 128, 0.1);
  border: none;
  color: rgba(60, 60, 67, 0.72);
}

.icon-btn:hover {
  color: #1c1c1e;
  background: rgba(118, 118, 128, 0.18);
  border-color: transparent;
  box-shadow: none;
}

.icon-btn:active {
  transform: scale(0.94);
}

.command-btn {
  height: 34px;
  padding: 0 12px;
  background: rgba(118, 118, 128, 0.1);
  border: none;
  color: rgba(60, 60, 67, 0.58);
}

.command-btn kbd {
  color: rgba(60, 60, 67, 0.5);
  background: rgba(255, 255, 255, 0.7);
  border-color: transparent;
}

.command-btn:hover {
  color: #1c1c1e;
  background: rgba(118, 118, 128, 0.18);
  border-color: transparent;
  box-shadow: none;
}

.date-chip {
  background: rgba(118, 118, 128, 0.1);
  border: none;
  color: rgba(60, 60, 67, 0.6);
}

.elder-tag {
  color: #1c1c1e;
  background: rgba(118, 118, 128, 0.1);
  border-color: transparent;
}

.elder-tag:hover {
  background: rgba(118, 118, 128, 0.18);
  border-color: transparent;
}

.elder-live {
  background: #34c759;
  box-shadow: 0 0 0 3px rgba(52, 199, 89, 0.16);
}

.elder-caret {
  color: rgba(60, 60, 67, 0.4);
}

.elder-option-flag {
  color: #007aff;
}

.user-chip {
  background: rgba(118, 118, 128, 0.1);
  border: none;
}

.user-chip:hover {
  background: rgba(118, 118, 128, 0.18);
  border-color: transparent;
}

.avatar {
  background: linear-gradient(135deg, #5e5ce6, #0a84ff);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.4);
}

.user-name {
  color: #1c1c1e;
}

.chevron {
  color: rgba(60, 60, 67, 0.4);
}

/* 消息中心：iOS 分组列表风 */
.notify-head {
  font-size: 15px;
  color: #1c1c1e;
  border-bottom: 1px solid rgba(60, 60, 67, 0.12);
}

.notify-head b {
  color: #1c1c1e;
}

.notify-item {
  background: rgba(255, 255, 255, 0.62);
  border: 1px solid rgba(60, 60, 67, 0.08);
  border-radius: 16px;
}

.notify-item:hover {
  background: #ffffff;
  border-color: rgba(0, 122, 255, 0.18);
}

.notify-sub {
  color: rgba(60, 60, 67, 0.5);
}

.notify-notice {
  background: rgba(255, 255, 255, 0.62);
  border: 1px solid rgba(60, 60, 67, 0.08);
  border-radius: 16px;
}

.notify-title {
  color: #1c1c1e;
}

.notify-desc {
  color: rgba(60, 60, 67, 0.55);
}

.notify-count {
  color: #1c1c1e;
}

.notify-empty {
  color: rgba(60, 60, 67, 0.5);
}

.notify-foot {
  border-top-color: rgba(60, 60, 67, 0.12);
}

.ack-btn {
  color: #007aff;
  background: rgba(0, 122, 255, 0.1);
  border-color: transparent;
  border-radius: 999px;
}

.ack-btn:hover {
  background: rgba(0, 122, 255, 0.16);
  border-color: transparent;
}

.link-btn {
  color: #007aff;
}

.link-btn:hover {
  background: rgba(0, 122, 255, 0.1);
}

/* ---------------------------------------------------------------------------
   右侧照护上下文栏：另一块悬浮玻璃
   ------------------------------------------------------------------------- */
.context-panel {
  width: 308px;
  margin: 10px 10px 10px 0;
  padding: 14px;
  border: 1px solid rgba(255, 255, 255, 0.72);
  border-radius: 26px;
  background:
    linear-gradient(180deg, rgba(255, 255, 255, 0.78), rgba(255, 255, 255, 0.52));
  box-shadow:
    0 1px 1px rgba(15, 23, 42, 0.03),
    0 22px 54px -32px rgba(15, 23, 42, 0.42),
    inset 0 1px 0 rgba(255, 255, 255, 0.95);
  backdrop-filter: blur(34px) saturate(180%);
  -webkit-backdrop-filter: blur(34px) saturate(180%);
}

.context-handle {
  margin: 0 8px 0 0;
  color: #007aff;
  background: rgba(255, 255, 255, 0.78);
  border: 1px solid rgba(255, 255, 255, 0.72);
  border-right: none;
  border-radius: 14px 0 0 14px;
  backdrop-filter: blur(24px) saturate(180%);
}

.context-handle:hover {
  background: rgba(0, 122, 255, 0.1);
}

.pointer-glow {
  opacity: 0.34;
}

/* ---------------------------------------------------------------------------
   窄屏：保持原有导航折叠逻辑，只覆盖被本块放大的尺寸
   ------------------------------------------------------------------------- */
@media (max-width: 1440px) {
  .context-panel {
    width: 292px;
  }
}

@media (max-width: 900px) {
  .menu-flyout {
    width: 242px;
  }
}

@media (max-width: 640px) {
  .sidebar {
    display: none;
  }

  .menu-flyout {
    left: 0;
    width: min(86vw, 300px);
  }

  .menu-mask {
    inset: 0;
  }

  .topbar {
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
    background: rgba(255, 255, 255, 0.94);
  }

  .menu-flyout,
  .context-panel,
  .context-handle {
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
  }
}
</style>

<style scoped>
/* ============================================================================
   iOS 26 交互层：滚动联动、悬浮标签栏、底部 Sheet、深色与字号
   ========================================================================== */

/* ---------------------------------------------------------------------------
   顶栏 scroll edge：滚动越深玻璃越实、阴影越明显，标题轻微收缩
   ------------------------------------------------------------------------- */
.topbar,
.topbar.scrolled {
  background: rgba(255, 255, 255, calc(0.58 + 0.3 * var(--scroll-ratio, 0)));
  box-shadow: 0 calc(10px * var(--scroll-ratio, 0)) calc(30px * var(--scroll-ratio, 0))
    calc(-24px * var(--scroll-ratio, 0)) rgba(15, 23, 42, 0.42);
}

.topbar-title {
  transform: translateY(calc(-0.5px * var(--scroll-ratio, 0)))
    scale(calc(1 - 0.018 * var(--scroll-ratio, 0)));
  transform-origin: left center;
  transition: transform 0.18s linear;
}

/* ---------------------------------------------------------------------------
   下拉刷新：顶栏下方悬浮的玻璃圆环
   ------------------------------------------------------------------------- */
.ios-pull {
  display: none;
}

@media (max-width: 640px) {
  .ios-pull {
    position: fixed;
    top: 64px;
    left: 50%;
    z-index: 70;
    display: grid;
    place-items: center;
    width: 42px;
    height: 42px;
    border: 1px solid rgba(255, 255, 255, 0.72);
    border-radius: 50%;
    background: rgba(255, 255, 255, 0.92);
    box-shadow:
      0 14px 30px -18px rgba(15, 23, 42, 0.45),
      inset 0 1px 0 rgba(255, 255, 255, 0.95);
    opacity: 0;
    pointer-events: none;
    transform: translate(-50%, calc(-18px + var(--pull, 0px)));
    transition:
      opacity 0.2s var(--ios-ease, ease),
      transform 0.34s var(--ios-spring, cubic-bezier(0.32, 1.28, 0.44, 1));
  }

  .ios-pull.active {
    opacity: 1;
  }

  .ios-pull.refreshing {
    transform: translate(-50%, 56px);
  }

  .ios-pull-ring {
    width: 20px;
    height: 20px;
    border: 2.5px solid rgba(0, 122, 255, 0.18);
    border-top-color: #007aff;
    border-radius: 50%;
    transform: rotate(calc(var(--pull, 0px) * 3.4));
    transition: transform 0.12s linear;
  }

  .ios-pull.refreshing .ios-pull-ring {
    animation: iosPullSpin 0.8s linear infinite;
  }
}

@keyframes iosPullSpin {
  to {
    transform: rotate(360deg);
  }
}

body.ios-dark .ios-pull {
  border-color: rgba(255, 255, 255, 0.12);
  background: rgba(36, 36, 40, 0.94);
}

/* ---------------------------------------------------------------------------
   手机端悬浮标签栏
   ------------------------------------------------------------------------- */
.ios-tabbar {
  display: none;
}

@media (max-width: 640px) {
  .ios-tabbar {
    position: fixed;
    left: 12px;
    right: 12px;
    bottom: calc(8px + env(safe-area-inset-bottom));
    z-index: 80;
    display: flex;
    align-items: flex-end;
    justify-content: space-around;
    height: 62px;
    padding: 6px 8px 5px;
    border: 1px solid rgba(255, 255, 255, 0.72);
    border-radius: 26px;
    background: rgba(255, 255, 255, 0.8);
    box-shadow:
      0 20px 46px -22px rgba(15, 23, 42, 0.5),
      inset 0 1px 0 rgba(255, 255, 255, 0.96);
    backdrop-filter: blur(30px) saturate(180%);
    -webkit-backdrop-filter: blur(30px) saturate(180%);
  }

  .ios-tab {
    position: relative;
    display: flex;
    flex: 1;
    flex-direction: column;
    align-items: center;
    justify-content: flex-end;
    gap: 2px;
    height: 50px;
    padding: 0;
    color: rgba(60, 60, 67, 0.56);
    background: transparent;
    border: none;
    border-radius: 16px;
    cursor: pointer;
    transition: color 0.24s var(--ios-ease, ease);
  }

  .ios-tab-icon {
    position: relative;
    display: grid;
    place-items: center;
    width: 34px;
    height: 27px;
    font-size: 20px;
    border-radius: 11px;
    transition:
      transform 0.42s var(--ios-spring, cubic-bezier(0.32, 1.28, 0.44, 1)),
      background-color 0.24s var(--ios-ease, ease),
      color 0.24s var(--ios-ease, ease);
  }

  .ios-tab-label {
    font-size: 10px;
    font-weight: 600;
    letter-spacing: 0.02em;
    line-height: 1;
  }

  .ios-tab.active {
    color: #007aff;
  }

  .ios-tab.active .ios-tab-icon {
    color: #007aff;
    background: rgba(0, 122, 255, 0.12);
    transform: translateY(-1px) scale(1.04);
  }

  .ios-tab.center .ios-tab-icon {
    width: 48px;
    height: 48px;
    margin-top: -20px;
    color: #ffffff;
    background: linear-gradient(145deg, #7ae7ff 0%, #0a84ff 52%, #5e5ce6 100%);
    border-radius: 16px;
    box-shadow:
      0 16px 30px -12px rgba(10, 132, 255, 0.8),
      inset 0 1px 0 rgba(255, 255, 255, 0.5);
  }

  .ios-tab.center.active .ios-tab-icon {
    transform: translateY(-3px) scale(1.05);
  }

  .ios-tab.center .ios-tab-label {
    color: rgba(60, 60, 67, 0.6);
  }

  .ios-tab-badge {
    position: absolute;
    top: -3px;
    right: -9px;
    min-width: 17px;
    height: 17px;
    padding: 0 5px;
    font-size: 10px;
    font-weight: 700;
    line-height: 17px;
    color: #ffffff;
    text-align: center;
    background: #ff3b30;
    border-radius: 999px;
    box-shadow: 0 2px 6px rgba(255, 59, 48, 0.4);
  }

  .ios-tab:active .ios-tab-icon {
    transform: scale(0.9);
  }

  /* 选中时像 iOS 符号动效那样弹一下：只播一次，落点由 --tab-pop-end 决定 */
  .ios-tab.active .ios-tab-icon {
    --tab-pop-end: translateY(-1px) scale(1.04);
    animation: iosTabPop 0.46s cubic-bezier(0.34, 1.56, 0.64, 1);
  }

  .ios-tab.center.active .ios-tab-icon {
    --tab-pop-end: translateY(-3px) scale(1.05);
  }
}

@keyframes iosTabPop {
  0% {
    transform: translateY(0) scale(0.86);
  }
  55% {
    transform: translateY(-3px) scale(1.12);
  }
  100% {
    transform: var(--tab-pop-end, translateY(-1px) scale(1.04));
  }
}

@media (prefers-reduced-motion: reduce) {
  body.ios-family .ios-tab.active .ios-tab-icon {
    animation: none;
  }
}

/* ---------------------------------------------------------------------------
   底部 Sheet：我的 / 账号与显示设置
   ------------------------------------------------------------------------- */
.sheet-mask {
  position: fixed;
  inset: 0;
  z-index: 95;
  background: rgba(20, 24, 40, 0.3);
  backdrop-filter: blur(8px);
  -webkit-backdrop-filter: blur(8px);
}

.ios-sheet {
  position: absolute;
  left: 50%;
  bottom: 0;
  width: 100%;
  max-width: 560px;
  max-height: 88vh;
  padding: 8px 16px calc(20px + env(safe-area-inset-bottom));
  overflow-y: auto;
  border: 1px solid rgba(255, 255, 255, 0.72);
  border-bottom: none;
  border-radius: 30px 30px 0 0;
  background: rgba(255, 255, 255, 0.94);
  box-shadow: 0 -30px 80px -30px rgba(15, 23, 42, 0.55);
  backdrop-filter: blur(40px) saturate(180%);
  -webkit-backdrop-filter: blur(40px) saturate(180%);
  transform: translateX(-50%);
}

.sheet-grabber {
  display: block;
  width: 38px;
  height: 5px;
  margin: 4px auto 12px;
  border-radius: 999px;
  background: rgba(60, 60, 67, 0.22);
}

.sheet-head {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 0 4px 14px;
  border-bottom: 1px solid rgba(60, 60, 67, 0.12);
}

.sheet-avatar {
  display: grid;
  place-items: center;
  width: 46px;
  height: 46px;
  font-size: 18px;
  font-weight: 700;
  color: #ffffff;
  border-radius: 16px;
  background: linear-gradient(135deg, #5e5ce6, #0a84ff);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.4);
}

.sheet-user {
  display: flex;
  flex: 1;
  min-width: 0;
  flex-direction: column;
  gap: 3px;
}

.sheet-user strong {
  font-size: 16px;
  font-weight: 650;
  color: #1c1c1e;
}

.sheet-user small {
  font-size: 11.5px;
  color: rgba(60, 60, 67, 0.55);
}

.sheet-close {
  width: 32px;
  height: 32px;
  font-size: 20px;
  line-height: 1;
  color: rgba(60, 60, 67, 0.55);
  background: rgba(118, 118, 128, 0.12);
  border: none;
  border-radius: 50%;
  cursor: pointer;
}

.sheet-group {
  margin-top: 12px;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(60, 60, 67, 0.08);
  border-radius: 18px;
}

.sheet-label {
  display: block;
  padding: 10px 14px 6px;
  font-size: 11.5px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: rgba(60, 60, 67, 0.48);
}

.sheet-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  min-height: 48px;
  padding: 0 14px;
  font-size: 14px;
  color: #1c1c1e;
  text-align: left;
  background: transparent;
  border: none;
  border-top: 1px solid rgba(60, 60, 67, 0.1);
  cursor: pointer;
  transition: background-color 0.18s var(--ios-ease, ease);
}

.sheet-group .sheet-label + .sheet-row,
.sheet-group > .sheet-row:first-child {
  border-top: none;
}

.sheet-row:active {
  background: rgba(118, 118, 128, 0.12);
}

.sheet-row.danger {
  color: #ff3b30;
}

.sheet-value {
  font-size: 13px;
  color: rgba(60, 60, 67, 0.5);
}

.sheet-check {
  padding: 2px 9px;
  font-size: 11px;
  font-weight: 600;
  color: #007aff;
  background: rgba(0, 122, 255, 0.1);
  border-radius: 999px;
}

.sheet-chevron {
  font-size: 18px;
  color: rgba(60, 60, 67, 0.3);
}

.sheet-enter-active .ios-sheet,
.sheet-leave-active .ios-sheet {
  transition: transform 0.48s var(--ios-spring, cubic-bezier(0.32, 1.28, 0.44, 1));
}

.sheet-enter-from .ios-sheet,
.sheet-leave-to .ios-sheet {
  transform: translate(-50%, 100%);
}

.sheet-enter-active,
.sheet-leave-active {
  transition: opacity 0.26s var(--ios-ease, ease);
}

.sheet-enter-from,
.sheet-leave-to {
  opacity: 0;
}

/* ---------------------------------------------------------------------------
   深色模式：外壳部分（页面组件与全局 Toast 由 ios-family.css 统一覆盖）
   ------------------------------------------------------------------------- */
body.ios-dark .sidebar {
  border-color: rgba(255, 255, 255, 0.1);
  background: linear-gradient(180deg, rgba(30, 30, 33, 0.86), rgba(18, 18, 20, 0.74));
  box-shadow:
    0 1px 1px rgba(0, 0, 0, 0.3),
    0 22px 54px -32px rgba(0, 0, 0, 0.8),
    inset 0 1px 0 rgba(255, 255, 255, 0.08);
}

body.ios-dark .brand {
  border-bottom-color: rgba(255, 255, 255, 0.1);
}

body.ios-dark .rail-item {
  color: rgba(235, 235, 245, 0.58);
}

body.ios-dark .rail-item .el-icon {
  color: rgba(235, 235, 245, 0.48);
}

body.ios-dark .rail-item:hover {
  color: #ffffff;
  background: rgba(255, 255, 255, 0.08);
}

body.ios-dark .rail-item.active {
  color: #409cff;
  background: rgba(10, 132, 255, 0.2);
  border-color: rgba(64, 156, 255, 0.18);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.08);
}

body.ios-dark .rail-item.active .el-icon {
  color: #409cff;
}

body.ios-dark .rail-foot {
  border-top-color: rgba(255, 255, 255, 0.1);
}

body.ios-dark .menu-flyout {
  border-color: rgba(255, 255, 255, 0.12);
  background: linear-gradient(180deg, rgba(36, 36, 40, 0.92), rgba(24, 24, 27, 0.94));
  box-shadow:
    0 1px 1px rgba(0, 0, 0, 0.3),
    0 42px 100px -44px rgba(0, 0, 0, 0.9),
    inset 0 1px 0 rgba(255, 255, 255, 0.1);
}

body.ios-dark .flyout-head,
body.ios-dark .flyout-recent {
  border-bottom-color: rgba(255, 255, 255, 0.1);
}

body.ios-dark .flyout-title {
  color: #f2f2f7;
}

body.ios-dark .flyout-sub,
body.ios-dark .recent-title {
  color: rgba(235, 235, 245, 0.48);
}

body.ios-dark .recent-chip {
  color: rgba(235, 235, 245, 0.78);
  background: rgba(120, 120, 128, 0.24);
}

body.ios-dark .recent-chip .el-icon {
  color: #409cff;
}

body.ios-dark .recent-chip:hover {
  color: #409cff;
  background: rgba(10, 132, 255, 0.2);
}

body.ios-dark .side-menu {
  --el-menu-text-color: rgba(235, 235, 245, 0.78);
  --el-menu-hover-bg-color: rgba(120, 120, 128, 0.2);
  --el-menu-active-color: #409cff;
}

body.ios-dark .side-menu .el-menu-item {
  color: rgba(235, 235, 245, 0.78);
}

body.ios-dark .side-menu .el-menu-item .el-icon {
  color: rgba(235, 235, 245, 0.45);
}

body.ios-dark .side-menu .el-menu-item:hover {
  color: #ffffff;
  background: rgba(120, 120, 128, 0.2);
}

body.ios-dark .side-menu .el-menu-item.is-active {
  color: #409cff;
}

body.ios-dark .side-menu .el-menu-item.is-active .el-icon {
  color: #409cff;
}

body.ios-dark .menu-glow {
  background: linear-gradient(90deg, rgba(10, 132, 255, 0.24), rgba(10, 132, 255, 0.03));
  box-shadow:
    inset 0 0 0 1px rgba(64, 156, 255, 0.2),
    0 10px 26px -18px rgba(0, 0, 0, 0.7);
}

body.ios-dark .menu-mask {
  background: rgba(0, 0, 0, 0.4);
}

body.ios-dark .topbar,
body.ios-dark .topbar.scrolled {
  background: rgba(18, 18, 20, calc(0.68 + 0.24 * var(--scroll-ratio, 0)));
  border-bottom-color: rgba(255, 255, 255, 0.1);
  box-shadow: 0 calc(10px * var(--scroll-ratio, 0)) calc(30px * var(--scroll-ratio, 0))
    calc(-24px * var(--scroll-ratio, 0)) rgba(0, 0, 0, 0.7);
}

body.ios-dark .topbar-title {
  color: #f2f2f7;
}

body.ios-dark .topbar-crumb {
  color: rgba(235, 235, 245, 0.5);
}

body.ios-dark .icon-btn,
body.ios-dark .command-btn,
body.ios-dark .date-chip,
body.ios-dark .user-chip,
body.ios-dark .elder-tag {
  color: rgba(235, 235, 245, 0.7);
  background: rgba(120, 120, 128, 0.22);
  border-color: transparent;
}

body.ios-dark .icon-btn:hover,
body.ios-dark .command-btn:hover,
body.ios-dark .user-chip:hover,
body.ios-dark .elder-tag:hover {
  color: #ffffff;
  background: rgba(120, 120, 128, 0.3);
}

body.ios-dark .command-btn kbd {
  color: rgba(235, 235, 245, 0.55);
  background: rgba(255, 255, 255, 0.08);
}

body.ios-dark .user-name {
  color: #f2f2f7;
}

body.ios-dark .notify-item,
body.ios-dark .notify-notice {
  background: rgba(255, 255, 255, 0.06);
  border-color: rgba(255, 255, 255, 0.08);
}

body.ios-dark .notify-item:hover {
  background: rgba(255, 255, 255, 0.1);
  border-color: rgba(64, 156, 255, 0.3);
}

body.ios-dark .notify-head,
body.ios-dark .notify-foot {
  border-color: rgba(255, 255, 255, 0.1);
}

body.ios-dark .notify-head,
body.ios-dark .notify-head b,
body.ios-dark .notify-title,
body.ios-dark .notify-count {
  color: #f2f2f7;
}

body.ios-dark .notify-desc,
body.ios-dark .notify-sub,
body.ios-dark .notify-empty,
body.ios-dark .notice-time {
  color: rgba(235, 235, 245, 0.5);
}

body.ios-dark .ack-btn,
body.ios-dark .link-btn {
  color: #409cff;
  background: rgba(10, 132, 255, 0.18);
}

body.ios-dark .context-panel {
  border-color: rgba(255, 255, 255, 0.1);
  background: linear-gradient(180deg, rgba(30, 30, 33, 0.82), rgba(20, 20, 22, 0.68));
  box-shadow:
    0 1px 1px rgba(0, 0, 0, 0.3),
    0 22px 54px -32px rgba(0, 0, 0, 0.8),
    inset 0 1px 0 rgba(255, 255, 255, 0.08);
}

body.ios-dark .context-handle {
  color: #409cff;
  background: rgba(30, 30, 33, 0.86);
  border-color: rgba(255, 255, 255, 0.1);
}

body.ios-dark .page-ambient {
  opacity: 0.42;
}

body.ios-dark .pointer-glow {
  opacity: 0.28;
}

body.ios-dark .ios-tabbar {
  border-color: rgba(255, 255, 255, 0.12);
  background: rgba(28, 28, 30, 0.82);
  box-shadow:
    0 20px 46px -22px rgba(0, 0, 0, 0.9),
    inset 0 1px 0 rgba(255, 255, 255, 0.1);
}

body.ios-dark .ios-tab {
  color: rgba(235, 235, 245, 0.52);
}

body.ios-dark .ios-tab.active {
  color: #409cff;
}

body.ios-dark .ios-tab.active .ios-tab-icon {
  color: #409cff;
  background: rgba(10, 132, 255, 0.2);
}

body.ios-dark .ios-tab.center .ios-tab-label {
  color: rgba(235, 235, 245, 0.55);
}

body.ios-dark .ios-sheet {
  border-color: rgba(255, 255, 255, 0.12);
  background: rgba(28, 28, 30, 0.96);
  box-shadow: 0 -30px 80px -30px rgba(0, 0, 0, 0.9);
}

body.ios-dark .sheet-grabber {
  background: rgba(235, 235, 245, 0.24);
}

body.ios-dark .sheet-head {
  border-bottom-color: rgba(255, 255, 255, 0.1);
}

body.ios-dark .sheet-user strong {
  color: #f2f2f7;
}

body.ios-dark .sheet-user small,
body.ios-dark .sheet-value,
body.ios-dark .sheet-label {
  color: rgba(235, 235, 245, 0.5);
}

body.ios-dark .sheet-group {
  background: rgba(255, 255, 255, 0.06);
  border-color: rgba(255, 255, 255, 0.08);
}

body.ios-dark .sheet-row {
  color: #f2f2f7;
  border-top-color: rgba(255, 255, 255, 0.1);
}

body.ios-dark .sheet-row:active {
  background: rgba(255, 255, 255, 0.1);
}

body.ios-dark .sheet-row.danger {
  color: #ff6961;
}

body.ios-dark .sheet-close {
  color: rgba(235, 235, 245, 0.6);
  background: rgba(120, 120, 128, 0.24);
}

body.ios-dark .sheet-check {
  color: #409cff;
  background: rgba(10, 132, 255, 0.2);
}

/* 折叠箭头是「可展开」的唯一可见提示，按 WCAG 1.4.11 图形需 ≥3:1，0.3 仅 2.41:1 */
body.ios-dark .sheet-chevron {
  color: rgba(235, 235, 245, 0.5);
}

body.ios-dark .route-progress {
  box-shadow: 0 0 10px rgba(10, 132, 255, 0.6);
}

/* ---------------------------------------------------------------------------
   字号三档：整块内容区等比缩放，图表与表格一起变大，避免只放大一半文字
   ------------------------------------------------------------------------- */
body.ios-family[data-text-size='large'] .work-body {
  zoom: 1.06;
}

body.ios-family[data-text-size='xlarge'] .work-body {
  zoom: 1.12;
}

@media (max-width: 640px) {
  body.ios-family[data-text-size='large'] .work-body {
    zoom: 1.04;
  }

  body.ios-family[data-text-size='xlarge'] .work-body {
    zoom: 1.08;
  }

  body.ios-family[data-text-size='xlarge'] .ios-tab-label {
    font-size: 10.5px;
  }
}
</style>

<style>
/* 右侧上下文栏占用右下角时，悬浮助手与演示按钮整体左移，
   否则会压住栏内的快捷操作。用独立 translate 属性，不干扰组件自身的 hover/动画变换。 */
@media (min-width: 1181px) {
  .layout.has-context .ai-robot,
  .layout.has-context .demo-guide {
    /* 取右侧栏最大宽度（312/300）再加安全间距，保证不同页面都不压住栏内内容 */
    translate: -340px 0;
  }
}
</style>

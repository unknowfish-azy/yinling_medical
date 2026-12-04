<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, ArrowRight, AlarmClock, Clock, DataLine, TrendCharts, UserFilled, Warning } from '@element-plus/icons-vue'
import echarts from '../utils/echarts'
import { getDashboard } from '../api/statistics'
import { createRiskWorkOrder, getRiskPrediction } from '../api/risk'
import { resetDemo, simulateSos } from '../api/demo'
import { vCountUp } from '../utils/motion'

const router = useRouter()
const dashboard = ref(null)
const loading = ref(false)
const updatedAt = ref('')
const riskCardRef = ref(null)
const riskHighlight = ref(false)
let highlightTimer = null

// 页面主色：图表是 JS 渲染的，读不到 CSS 变量，需要显式取一次
function readAccent() {
  const host = document.querySelector('.dashboard')
  const value = host ? getComputedStyle(host).getPropertyValue('--page-accent').trim() : ''
  return value || '#2563eb'
}

// AI 风险预测
const risk = ref(null)
const riskLoading = ref(false)
const riskFailed = ref(false)
const activeElderId = ref(null)
const radarRef = ref(null)
const riskTrendRef = ref(null)
const riskFactorRef = ref(null)
// 风险评分可解释抽屉
const explainVisible = ref(false)
const workOrderLoading = ref(false)
// 风险洞察分页：把未来预测 / 个体基线 / 趋势收进同一块，避免三栏挤在一起
const riskTab = ref('forecast')
const riskTabs = [
  { key: 'forecast', label: '未来 24 小时', icon: Clock },
  { key: 'baseline', label: '个体基线', icon: UserFilled },
  { key: 'trend', label: '14 天趋势', icon: TrendCharts }
]
let radarChart = null
let riskTrendChart = null
let riskFactorChart = null

const today = computed(() => dashboard.value?.today || { total: 0, taken: 0, missed: 0, pending: 0 })

/**
 * 今天是否有任何明确结果（已确认或已标记漏服）。
 * 没有结果时不能算百分比、不能说"都在按时吃"或"还有几次没吃"——
 * 那两句都是在替家属断言老人服药情况，而系统其实只是没收到确认。
 */
const todayHasOutcome = computed(() => (today.value.taken || 0) + (today.value.missed || 0) > 0)
const trend = computed(() => dashboard.value?.trend || [])
const alert = computed(() => dashboard.value?.alert || { total: 0, trend: [] })
const alertTrend = computed(() => alert.value.trend || [])

/**
 * 今日依从率直接读后端：分母口径在 MedicationMetrics（max(应服, 已知结果)），
 * 这里再写一遍 taken/total 就成了第二套算法，无结果时还会算成 0%。
 */
const todayRate = computed(() => (today.value.rate == null ? null : today.value.rate))
const todayRateText = computed(() => (todayRate.value == null ? '—' : todayRate.value))

/** 饼图三段：已确认 / 已标记漏服 / 待确认（含未到点），不再把待确认涂成「未服药」 */
const donutStyle = computed(() => {
  const { total, taken, missed } = today.value
  // 分母与 MedicationMetrics 一致：max(应服, 已知结果)，历史补录时已知结果可能多于计划
  const base = Math.max(Number(total) || 0, (Number(taken) || 0) + (Number(missed) || 0))
  if (!base || !todayHasOutcome.value) return { background: '#ece7db' }
  const takenPct = Math.min(100, Math.max(0, ((Number(taken) || 0) / base) * 100))
  const missedPct = Math.min(100 - takenPct, Math.max(0, ((Number(missed) || 0) / base) * 100))
  const pendingPct = Math.max(0, 100 - takenPct - missedPct)
  return {
    background: `conic-gradient(var(--page-accent) 0 ${takenPct}%, #fca5a5 ${takenPct}% ${takenPct + missedPct}%, #cbd5e1 ${takenPct + missedPct}% ${pendingPct + takenPct + missedPct}%)`
  }
})

const gridLines = [0, 25, 50, 75, 100]

// ---- 首页 Hero：问候、日期、守护概览 ----
const greeting = computed(() => {
  const hour = new Date().getHours()
  if (hour < 6) return '夜深了'
  if (hour < 11) return '早上好'
  if (hour < 14) return '中午好'
  if (hour < 18) return '下午好'
  return '晚上好'
})

const dateText = computed(() => {
  const now = new Date()
  const week = ['周日', '周一', '周二', '周三', '周四', '周五', '周六'][now.getDay()]
  return `${now.getMonth() + 1} 月 ${now.getDate()} 日 · ${week}`
})

/** Hero 深色底上的依从率环 */
const heroRingStyle = computed(() => {
  if (todayRate.value == null) return { background: 'rgba(255, 255, 255, 0.14)' }
  const percent = Math.min(100, Math.max(0, todayRate.value))
  return {
    background: `conic-gradient(var(--page-accent-light) 0 ${percent}%, rgba(255, 255, 255, 0.14) ${percent}% 100%)`
  }
})

/** 风险最高的老人，用于首页焦点卡 */
const topRisk = computed(() => {
  if (!riskElders.value.length) return null
  return [...riskElders.value].sort((a, b) => Number(b.score) - Number(a.score))[0]
})

const guardedCount = computed(() => riskElders.value.length)

const todayStatusText = computed(() => {
  const { total, taken, missed, pending } = today.value
  if (!total) return '今天还没有用药安排'
  if (!taken && !missed) return `今天已提醒 ${total} 次，还没有收到服药确认`
  if (!missed && !pending) return '今天每一次药都按时吃了'
  if (!missed) return `今天已确认 ${taken} 次，还有 ${pending} 次待确认`
  return `今天有 ${missed} 次药标记为漏服，记得提醒一下`
})

/** 折线图坐标：x 取各分类区间中点，y = 100 - 依从率 */
const points = computed(() =>
  trend.value.map((item, index, list) => {
    // 当天没有明确结果时 rate 为 null：折线在此断开，不画成 0%
    if (item.rate == null) return null
    const rate = Math.min(100, Math.max(0, item.rate))
    return {
      date: item.date,
      rate,
      x: ((index + 0.5) / list.length) * 100,
      y: 100 - rate,
      labelBelow: rate > 75
    }
  }).filter(Boolean)
)

const polyline = computed(() => points.value.map((p) => `${p.x},${p.y}`).join(' '))

const areaPolygon = computed(() => {
  if (points.value.length === 0) return ''
  const first = points.value[0]
  const last = points.value[points.value.length - 1]
  return `${first.x},100 ${polyline.value} ${last.x},100`
})

/* ---- 趋势图悬停：跟随鼠标找最近一天，显示十字线与浮层 ---- */
const hoverIndex = ref(-1)
const hoverPoint = computed(() =>
  hoverIndex.value >= 0 ? points.value[hoverIndex.value] || null : null
)

function onLineMove(event) {
  if (!points.value.length) return
  const rect = event.currentTarget.getBoundingClientRect()
  if (!rect.width) return
  const ratio = ((event.clientX - rect.left) / rect.width) * 100
  let nearest = 0
  let distance = Infinity
  points.value.forEach((point, index) => {
    const diff = Math.abs(point.x - ratio)
    if (diff < distance) {
      distance = diff
      nearest = index
    }
  })
  hoverIndex.value = nearest
}

function clearLineHover() {
  hoverIndex.value = -1
}

/** 指标卡「最高风险老人」点击后把风险卡滚到视野中央并短暂高亮 */
function scrollToRisk() {
  riskCardRef.value?.$el?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  riskHighlight.value = true
  if (highlightTimer) window.clearTimeout(highlightTimer)
  highlightTimer = window.setTimeout(() => {
    riskHighlight.value = false
  }, 1400)
}

/** 柱状图：以 7 天内最大预警数为基准换算高度 */
const maxAlert = computed(() => Math.max(1, ...alertTrend.value.map((item) => item.count)))

function barHeight(count) {
  if (!count) return '2px'
  return `${Math.max(8, (count / maxAlert.value) * 100)}%`
}

// 刷新与演示重置可能并发，旧响应后到会覆盖新数据；只接受最新一次
let dashboardSeq = 0

async function loadDashboard() {
  const seq = ++dashboardSeq
  loading.value = true
  try {
    const data = await getDashboard()
    if (seq !== dashboardSeq) return
    dashboard.value = data
    updatedAt.value = new Date().toLocaleTimeString('zh-CN', {
      hour: '2-digit',
      minute: '2-digit'
    })
  } catch {
    if (seq !== dashboardSeq) return
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    if (seq === dashboardSeq) loading.value = false
  }
}

const riskElders = computed(() => risk.value?.elders || [])

const riskCurrent = computed(() => {
  const list = riskElders.value
  if (!list.length) return null
  return list.find((item) => item.elderId === activeElderId.value) || list[0]
})

/** 风险分环形：按分数与等级色渲染 */
const riskRingStyle = computed(() => {
  const score = riskCurrent.value?.score || 0
  const color = riskCurrent.value?.levelColor || '#0d9488'
  return {
    background: `conic-gradient(${color} 0 ${score}%, #ece7db ${score}% 100%)`
  }
})

let riskSeq = 0

async function loadRisk() {
  const seq = ++riskSeq
  riskLoading.value = true
  riskFailed.value = false
  try {
    const data = await getRiskPrediction()
    if (seq !== riskSeq) return
    risk.value = data
    if (!activeElderId.value) {
      activeElderId.value = riskElders.value[0]?.elderId ?? null
    }
    await nextTick()
    if (seq !== riskSeq) return
    renderRadar()
    renderRiskFactors()
    if (riskTab.value === 'trend') renderRiskTrend()
  } catch (error) {
    if (seq !== riskSeq) return
    riskFailed.value = true
  } finally {
    if (seq === riskSeq) riskLoading.value = false
  }
}

/** 高风险老人一键转社区工单，形成预测到干预的闭环 */
async function handleCreateWorkOrder() {
  if (!riskCurrent.value || riskCurrent.value.openWorkOrder) return
  const elder = riskCurrent.value
  try {
    await ElMessageBox.confirm(
      `将为「${elder.elderName}」创建社区工单，风险分 ${elder.score}（${elder.level}），`
        + `未来 24 小时预计漏服 ${elder.forecast?.expectedMissed ?? 0} 次。是否继续？`,
      '转社区工单',
      { type: 'warning', confirmButtonText: '确认转单', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  workOrderLoading.value = true
  try {
    const data = await createRiskWorkOrder(elder.elderId)
    if (data.alreadyCreated) {
      ElMessage.warning(`今天已有未完成的工单 ${data.orderNo}，无需重复转单`)
    } else {
      ElMessage.success(
        `工单 ${data.orderNo} 已派给 ${data.assigneeName || '待抢单'}，SLA ${data.slaMinutes} 分钟`
      )
    }
    await loadRisk()
  } catch (error) {
    ElMessage.error(error?.message || '转工单失败')
  } finally {
    workOrderLoading.value = false
  }
}

/** 雷达图：五个维度均为 0~100 的健康度得分，面积越大越健康 */
function renderRadar() {
  if (!radarRef.value || !riskCurrent.value) return
  if (!radarChart) radarChart = echarts.init(radarRef.value)
  const accent = readAccent()
  const dims = riskCurrent.value.radar || []
  radarChart.setOption(
    {
      tooltip: { trigger: 'item' },
      radar: {
        indicator: dims.map((item) => ({ name: item.name, max: 100 })),
        radius: '64%',
        splitNumber: 4,
        axisName: { color: '#5b6b73', fontSize: 12 },
        splitLine: { lineStyle: { color: '#e8edf2' } },
        splitArea: { areaStyle: { color: ['#ffffff', '#f7fbfa'] } },
        axisLine: { lineStyle: { color: '#e8edf2' } }
      },
      series: [
        {
          type: 'radar',
          symbolSize: 5,
          areaStyle: { color: `${accent}2e` },
          lineStyle: { color: accent, width: 2 },
          itemStyle: { color: accent },
          data: [{ value: dims.map((item) => item.value), name: riskCurrent.value.elderName }]
        }
      ]
    },
    true
  )
  radarChart.resize()
}

/** 近 14 天依从率折线 + 每日漏服次数柱状 */
function renderRiskTrend() {
  if (!riskTrendRef.value || !riskCurrent.value) return
  if (!riskTrendChart) riskTrendChart = echarts.init(riskTrendRef.value)
  const accent = readAccent()
  const points = riskCurrent.value.trend || []
  riskTrendChart.setOption(
    {
      grid: { left: 8, right: 8, top: 16, bottom: 4, containLabel: true },
      tooltip: {
        trigger: 'axis',
        formatter: (items) => {
          const rate = items.find((item) => item.seriesName === '依从率')
          const missed = items.find((item) => item.seriesName === '漏服次数')
          return `${items[0]?.axisValue || ''}<br/>依从率：${rate?.value ?? '—'}%<br/>漏服：${missed?.value ?? 0} 次`
        }
      },
      xAxis: {
        type: 'category',
        data: points.map((point) => point.date),
        axisLine: { lineStyle: { color: '#e8edf2' } },
        axisTick: { show: false },
        axisLabel: { fontSize: 10, color: '#8d9a95', interval: 2 }
      },
      yAxis: [
        {
          type: 'value',
          min: 0,
          max: 100,
          axisLabel: { formatter: '{value}%', fontSize: 10, color: '#8d9a95' },
          splitLine: { lineStyle: { color: 'rgba(15, 118, 110, 0.08)' } }
        },
        {
          type: 'value',
          min: 0,
          minInterval: 1,
          axisLabel: { fontSize: 10, color: '#8d9a95' },
          splitLine: { show: false }
        }
      ],
      series: [
        {
          name: '依从率',
          type: 'line',
          smooth: true,
          connectNulls: true,
          symbolSize: 4,
          data: points.map((point) => point.rate),
          lineStyle: { color: accent, width: 2 },
          itemStyle: { color: accent },
          areaStyle: { color: `${accent}1f` }
        },
        {
          name: '漏服次数',
          type: 'bar',
          yAxisIndex: 1,
          barWidth: 7,
          data: points.map((point) => point.missed),
          itemStyle: { color: '#fca5a5', borderRadius: 3 }
        }
      ]
    },
    true
  )
  riskTrendChart.resize()
}

/** 因子贡献条形图：按扣分贡献从高到低排序，直观看出风险主要来源 */
function renderRiskFactors() {
  if (!riskFactorRef.value || !riskCurrent.value) return
  if (!riskFactorChart) riskFactorChart = echarts.init(riskFactorRef.value)
  const items = [...(riskCurrent.value.explain || [])]
    .sort((a, b) => Number(b.contribution) - Number(a.contribution))
  riskFactorChart.setOption(
    {
      grid: { left: 8, right: 36, top: 8, bottom: 8, containLabel: true },
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'shadow' },
        formatter: (params) => {
          const item = items[params[0]?.dataIndex]
          if (!item) return ''
          return `${item.name}<br/>健康分：${item.health}<br/>权重：${item.weightPercent}%`
            + `<br/>扣分贡献：${item.contribution}<br/>${item.evidence}`
        }
      },
      xAxis: {
        type: 'value',
        max: 40,
        axisLabel: { fontSize: 10, color: '#8d9a95' },
        splitLine: { lineStyle: { color: 'rgba(15, 118, 110, 0.08)' } }
      },
      yAxis: {
        type: 'category',
        data: items.map((item) => item.name),
        axisTick: { show: false },
        axisLine: { show: false },
        axisLabel: { fontSize: 11, color: '#5b6b73' }
      },
      series: [
        {
          type: 'bar',
          barWidth: 10,
          data: items.map((item) => ({
            value: item.contribution,
            itemStyle: {
              color: Number(item.contribution) >= 15 ? '#ef4444' : '#f59e0b',
              borderRadius: [0, 4, 4, 0]
            }
          })),
          label: {
            show: true,
            position: 'right',
            fontSize: 10,
            color: '#6b7280',
            formatter: '{c}'
          }
        }
      ]
    },
    true
  )
  riskFactorChart.resize()
}

function handleResize() {
  radarChart?.resize()
  riskTrendChart?.resize()
  riskFactorChart?.resize()
}

/** 演示工具：模拟呼救 / 重置今日演示数据 */
async function handleDemoCommand(command) {
  if (command === 'sos') {
    try {
      await ElMessageBox.confirm(
        '将立即生成一条未处理 SOS，家属端会弹出强提醒并响铃。是否继续？',
        '模拟呼救',
        { type: 'warning', confirmButtonText: '模拟呼救', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
    try {
      const response = await simulateSos()
      if (response?.data?.code !== 0) {
        ElMessage.error(response?.data?.message || '模拟呼救失败')
        return
      }
      ElMessage.success(`已模拟 ${response?.data?.data?.elderlyName || '老人'} 发起呼救`)
    } catch {
      // 网络/服务异常已由 request 拦截器统一提示
    }
    return
  }

  if (command === 'reset') {
    try {
      await ElMessageBox.confirm(
        '将清空今天的演示语音记录和演示呼救，并重新生成一条待确认提醒。是否继续？',
        '重置演示数据',
        { type: 'warning', confirmButtonText: '重置', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
    try {
      const response = await resetDemo()
      if (response?.data?.code !== 0) {
        ElMessage.error(response?.data?.message || '重置失败')
        return
      }
      const data = response?.data?.data || {}
      ElMessage.success(
        `已重置 ${data.elderName || '老人'} 的今日数据，删除 ${data.removedRecords || 0} 条记录`
      )
      await Promise.all([loadDashboard(), loadRisk()])
    } catch {
      // 网络/服务异常已由 request 拦截器统一提示
    }
  }
}

watch(activeElderId, async () => {
  await nextTick()
  renderRadar()
  renderRiskFactors()
  if (riskTrendChart) renderRiskTrend()
})

// 离开趋势分页时销毁图表，避免下次进入时还画在被移除的 DOM 上
watch(riskTab, (key, oldKey) => {
  if (oldKey === 'trend' && key !== 'trend') {
    riskTrendChart?.dispose()
    riskTrendChart = null
  }
  if (key === 'trend') {
    nextTick(() => renderRiskTrend())
  }
})

// ---- 滚动视差 ----
// 页面由外壳的 .main 滚动，hero 里的两团光斑按不同系数反向位移，
// 制造「背景比内容走得慢」的纵深。位移封顶 420px，hero 滚出后不再重算。
const parallax = ref(0)
let scrollHost = null
let reduceMotion = false

function onHeroScroll(event) {
  // 系统开了「减少动效」就不做视差：背景跟着滚动晃，对前庭敏感的人很难受
  if (reduceMotion) return
  const top = event.target?.scrollTop || 0
  parallax.value = top > 420 ? 420 : top
}

onMounted(() => {
  loadDashboard()
  loadRisk()
  window.addEventListener('resize', handleResize)
  reduceMotion =
    typeof window.matchMedia === 'function' &&
    window.matchMedia('(prefers-reduced-motion: reduce)').matches
  // 找不到滚动容器（如被别处复用时）就不做视差，不影响主流程
  scrollHost = document.querySelector('.main')
  scrollHost?.addEventListener('scroll', onHeroScroll, { passive: true })
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  scrollHost?.removeEventListener('scroll', onHeroScroll)
  scrollHost = null
  if (highlightTimer) window.clearTimeout(highlightTimer)
  radarChart?.dispose()
  radarChart = null
  riskTrendChart?.dispose()
  riskTrendChart = null
  riskFactorChart?.dispose()
  riskFactorChart = null
})
</script>

<template>
  <div v-loading="loading" class="page dashboard">
    <section class="hero" :style="{ '--parallax': parallax + 'px' }">
      <div class="hero-orb orb-a"></div>
      <div class="hero-orb orb-b"></div>

      <div class="hero-main">
        <div class="hero-left">
          <div class="hero-eyebrow">
            <span class="live-dot"></span>
            居家守护中
            <span class="hero-date">{{ dateText }}</span>
            <span class="hero-sync">数据同步于 {{ updatedAt || '—' }}</span>
          </div>
          <h1 class="hero-title">{{ greeting }}，今天也要按时吃药</h1>
          <p class="hero-sub">{{ todayStatusText }}</p>
          <div class="hero-chips">
            <span class="hero-chip">已守护 {{ guardedCount }} 位老人</span>
            <span v-if="today.missed > 0" class="hero-chip warn">
              今日漏服 {{ today.missed }} 次
            </span>
            <span v-else-if="today.pending > 0" class="hero-chip">
              今日待确认 {{ today.pending }} 次
            </span>
            <span class="hero-chip" :class="{ danger: alert.total > 0 }">
              近 7 天关注 {{ alert.total }} 条
            </span>
          </div>
        </div>

        <div class="hero-right">
          <div class="hero-ring" :style="heroRingStyle">
            <div class="hero-ring-hole">
              <div class="hero-rate">{{ todayRateText }}<span v-if="todayRate != null">%</span></div>
              <div class="hero-ring-label">{{ todayRate == null ? '待确认' : '今日依从率' }}</div>
            </div>
          </div>
          <div class="hero-ring-meta">{{ today.taken }} / {{ today.total }} 次已完成</div>
        </div>
      </div>

      <div class="hero-foot">
        <div class="hero-metric">
          <span>今日应服</span>
          <b>{{ today.total }}</b>
          <em>次</em>
        </div>
        <div class="hero-metric">
          <span>今日已服</span>
          <b>{{ today.taken }}</b>
          <em>次</em>
        </div>
        <div class="hero-metric">
          <span>今日待确认</span>
          <b>{{ today.pending }}</b>
          <em>次</em>
        </div>

        <div class="hero-actions">
          <el-button class="hero-btn" @click="router.push('/weekly')">健康周报</el-button>
          <el-button class="hero-btn" :loading="loading" @click="loadDashboard">刷新数据</el-button>
          <el-dropdown trigger="click" @command="handleDemoCommand">
            <el-button class="hero-btn solid">
              演示工具
              <el-icon class="el-icon--right"><ArrowDown /></el-icon>
            </el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="sos">模拟一次 SOS 呼救</el-dropdown-item>
                <el-dropdown-item command="reset">重置今日演示数据</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </div>
    </section>

    <div class="section-head">
      <div>
        <div class="section-eyebrow">TODAY PULSE</div>
        <h2 class="section-title">今日脉搏</h2>
      </div>
      <span class="section-hint">点击卡片查看对应明细</span>
    </div>

    <section class="pulse-grid">
      <button type="button" class="pulse-card accent" @click="router.push('/records')">
        <div class="pulse-head">
          <span class="pulse-icon accent"><el-icon><AlarmClock /></el-icon></span>
          <span class="pulse-label">今日用药完成度</span>
          <span class="pulse-badge">{{ todayRateText }}{{ todayRate == null ? '' : '%' }}</span>
        </div>
        <div class="pulse-value"><b class="pulse-num" v-count-up="today.taken"></b><span>/ {{ today.total }} 次</span></div>
        <div class="pulse-track">
          <i :style="{ width: Math.min(100, todayRate ?? 0) + '%' }"></i>
        </div>
        <div class="pulse-note">
          已确认 {{ today.taken }} 次 · 待确认 {{ today.pending }} 次<template v-if="today.missed > 0"> · 漏服 {{ today.missed }} 次</template>
        </div>
        <span class="pulse-go">查看用药记录<el-icon><ArrowRight /></el-icon></span>
      </button>

      <button type="button" class="pulse-card" @click="router.push('/alerts')">
        <div class="pulse-head">
          <span class="pulse-icon warn"><el-icon><Warning /></el-icon></span>
          <span class="pulse-label">近 7 天需关注</span>
          <span class="pulse-tag warning">{{ alert.total }} 条</span>
        </div>
        <div class="pulse-value"><b class="pulse-num" v-count-up="alert.total"></b><span>条预警</span></div>
        <div class="spark">
          <span
            v-for="item in alertTrend"
            :key="'spark-' + item.date"
            class="spark-bar"
            :class="{ zero: !item.count }"
            :style="{ height: barHeight(item.count) }"
            :title="`${item.date} · ${item.count} 条`"
          ></span>
        </div>
        <div class="pulse-note">按天统计异常预警，柱子越高越需关注</div>
        <span class="pulse-go">查看预警中心<el-icon><ArrowRight /></el-icon></span>
      </button>

      <button type="button" class="pulse-card" @click="scrollToRisk()">
        <div class="pulse-head">
          <span class="pulse-icon danger"><el-icon><UserFilled /></el-icon></span>
          <span class="pulse-label">最高风险老人</span>
          <span v-if="topRisk" class="pulse-tag danger">{{ topRisk.level }}</span>
        </div>
        <template v-if="topRisk">
          <div class="pulse-value">{{ topRisk.elderName }}</div>
          <div class="risk-mini">
            <b :style="{ color: topRisk.levelColor }">{{ topRisk.score }}</b>
            <span>风险分 · 近 {{ topRisk.windowDays }} 天数据</span>
          </div>
          <div class="pulse-note">{{ topRisk.factors?.[0] || '暂无明显风险因子' }}</div>
        </template>
        <div v-else class="pulse-placeholder">暂无风险预测数据</div>
        <span class="pulse-go">查看风险洞察<el-icon><ArrowRight /></el-icon></span>
      </button>
    </section>

    <el-card
      ref="riskCardRef"
      v-loading="riskLoading"
      shadow="never"
      class="risk-card"
      :class="{ 'risk-flash': riskHighlight }"
    >
      <div class="risk-header">
        <div>
          <div class="section-eyebrow">AI PREDICTION</div>
          <div class="chart-title">用药风险预测</div>
          <p class="risk-sub">
            {{ risk?.model || '近 14 天行为数据建模，可替换华为云 ModelArts 在线推理' }}
          </p>
        </div>
        <div class="risk-controls">
          <el-select
            v-if="riskElders.length > 1"
            v-model="activeElderId"
            size="small"
            class="risk-select"
          >
            <el-option
              v-for="item in riskElders"
              :key="item.elderId"
              :label="item.elderName"
              :value="item.elderId"
            />
          </el-select>
          <el-button v-if="riskCurrent" size="small" plain @click="explainVisible = true">
            评分依据
          </el-button>
          <el-button
            v-if="riskCurrent && riskCurrent.score >= 40"
            size="small"
            :type="riskCurrent.openWorkOrder ? 'success' : 'warning'"
            plain
            :disabled="!!riskCurrent.openWorkOrder"
            :loading="workOrderLoading"
            @click="handleCreateWorkOrder"
          >
            {{ riskCurrent.openWorkOrder ? `已转单 ${riskCurrent.openWorkOrder.orderNo}` : '转社区工单' }}
          </el-button>
        </div>
      </div>

      <div v-if="riskCurrent" class="risk-body">
        <div class="risk-score">
          <button
            type="button"
            class="risk-ring-btn"
            title="查看评分依据"
            @click="explainVisible = true"
          >
            <div class="risk-ring" :style="riskRingStyle">
              <div class="risk-ring-hole">
                <div class="risk-score-value" :style="{ color: riskCurrent.levelColor }">
                  {{ riskCurrent.score }}
                </div>
                <div class="risk-score-label">风险分</div>
              </div>
            </div>
          </button>
          <div class="risk-ring-caption">点击圆环查看评分依据</div>
          <el-tag
            class="risk-level"
            :style="{ backgroundColor: riskCurrent.levelColor, color: '#ffffff', border: 'none' }"
          >
            {{ riskCurrent.level }}
          </el-tag>
          <div class="risk-name">{{ riskCurrent.elderName }}</div>
          <div class="risk-window">近 {{ riskCurrent.windowDays }} 天数据</div>
        </div>

        <div class="risk-radar-panel">
          <div class="panel-caption">五维健康画像</div>
          <div ref="radarRef" class="risk-radar"></div>
        </div>

        <div class="risk-detail">
          <div class="risk-block">
            <div class="block-title">风险因子</div>
            <div class="factor-list">
              <el-tag
                v-for="factor in riskCurrent.factors"
                :key="factor"
                type="warning"
                effect="plain"
                size="small"
              >
                {{ factor }}
              </el-tag>
            </div>
            <div class="factor-hint">扣分贡献（条越长影响越大）</div>
            <div ref="riskFactorRef" class="risk-factor-chart"></div>
          </div>
          <div class="risk-block">
            <div class="block-title">AI 干预建议</div>
            <ul class="suggestion-list">
              <li v-for="suggestion in riskCurrent.suggestions" :key="suggestion">
                {{ suggestion }}
              </li>
            </ul>
          </div>
        </div>
      </div>

      <div v-if="riskCurrent" class="risk-insight">
        <div class="insight-tabs" role="tablist" aria-label="风险洞察">
          <button
            v-for="tab in riskTabs"
            :key="tab.key"
            type="button"
            role="tab"
            class="insight-tab"
            :class="{ active: riskTab === tab.key }"
            :aria-selected="riskTab === tab.key"
            @click="riskTab = tab.key"
          >
            <el-icon><component :is="tab.icon" /></el-icon>
            {{ tab.label }}
            <span v-if="tab.key === 'forecast'" class="tab-badge">
              {{ riskCurrent.forecast?.expectedMissed ?? 0 }}
            </span>
          </button>
        </div>

        <div class="insight-panels">
          <div v-show="riskTab === 'forecast'" class="extra-card" role="tabpanel">
            <div class="block-title">
              未来 24 小时漏服预测
              <span class="extra-badge">
                预计 {{ riskCurrent.forecast?.expectedMissed ?? 0 }} 次
              </span>
            </div>
            <div v-if="riskCurrent.forecast?.doses?.length" class="forecast-list">
              <div
                v-for="dose in riskCurrent.forecast.doses.slice(0, 4)"
                :key="dose.planId + dose.remindAt"
                class="forecast-item"
              >
                <div class="forecast-row">
                  <span class="dose-time">{{ dose.remindAt }}</span>
                  <span class="dose-name">{{ dose.medicineName }}</span>
                  <el-tooltip
                    :disabled="!dose.explanation"
                    :content="`主要影响因素：${dose.explanation || ''}`"
                    placement="top"
                  >
                    <el-tag
                      size="small"
                      :type="dose.level === '高' ? 'danger' : dose.level === '中' ? 'warning' : 'info'"
                      effect="plain"
                    >
                      {{ dose.probability }}%
                    </el-tag>
                  </el-tooltip>
                </div>
                <!-- 局部可解释：log-odds 分解，红色推高漏服风险，绿色降低风险 -->
                <div v-if="dose.contributions?.length" class="dose-contrib">
                  <span
                    v-for="factor in dose.contributions"
                    :key="factor.key"
                    class="contrib-chip"
                    :class="factor.contribution >= 0 ? 'up' : 'down'"
                    :title="`${factor.name} 当前取值 ${factor.value}，贡献 ${factor.contribution} log-odds`"
                  >
                    {{ factor.name }}
                    <b>{{ factor.contribution > 0 ? '+' : '' }}{{ factor.contribution }}</b>
                  </span>
                </div>
                <!-- 反事实建议：提醒时间调整后的风险变化，可直接执行 -->
                <div v-if="dose.counterfactual" class="dose-cf">
                  <span class="cf-tag">可执行建议</span>
                  {{ dose.counterfactual.text }}
                </div>
              </div>
              <div class="forecast-peak">
                重点时段：{{ riskCurrent.forecast.peakAt }} · {{ riskCurrent.forecast.peakMedicine }}
                （{{ riskCurrent.forecast.peakProbability }}%）
              </div>
              <p v-if="riskCurrent.forecast.doses.some(dose => dose.contributions?.length)" class="forecast-legend">
                贡献值为 log-odds 分解：正值推高漏服风险，负值降低风险
              </p>
            </div>
            <p v-else class="empty-hint">{{ riskCurrent.forecast?.note }}</p>
          </div>

          <div v-show="riskTab === 'baseline'" class="extra-card" role="tabpanel">
            <div class="block-title">个体基线（与自己比，而不是统一阈值）</div>
            <p class="baseline-text" :class="{ decline: riskCurrent.baseline?.decline }">
              {{ riskCurrent.baseline?.text }}
            </p>
            <div class="baseline-metrics">
              <div>
                <span>前 7 天</span>
                <b>{{ riskCurrent.baseline?.previous7Adherence ?? '—' }}%</b>
              </div>
              <div>
                <span>近 7 天</span>
                <b :class="{ decline: riskCurrent.baseline?.decline }">
                  {{ riskCurrent.baseline?.recent7Adherence ?? '—' }}%
                </b>
              </div>
              <div>
                <span>变化</span>
                <b :class="{ decline: riskCurrent.baseline?.decline }">
                  {{ (riskCurrent.baseline?.delta ?? 0) > 0 ? '+' : '' }}{{ riskCurrent.baseline?.delta ?? 0 }}pp
                </b>
              </div>
            </div>
          </div>

          <div v-if="riskTab === 'trend'" class="extra-card trend-extra" role="tabpanel">
            <div class="block-title">近 14 天依从率趋势</div>
            <div ref="riskTrendRef" class="risk-trend"></div>
          </div>
        </div>
      </div>

      <el-empty
        v-else-if="!riskLoading"
        :description="riskFailed ? '风险模型暂不可用，请确认后端已启动' : '暂无绑定老人，无法生成风险预测'"
        :image-size="60"
      />
    </el-card>

    <div class="section-head charts-head">
      <div>
        <div class="section-eyebrow">MEDICATION INTELLIGENCE</div>
        <h2 class="section-title">用药分析</h2>
      </div>
      <span class="section-hint">趋势图支持悬停查看每日明细</span>
    </div>

    <div class="charts">
      <el-card shadow="never" class="chart-card">
        <div class="chart-title">
          <el-icon class="chart-icon"><DataLine /></el-icon>
          今日用药情况
          <span class="chart-chip">实时</span>
        </div>
        <div class="pie-wrap">
          <div class="donut" :style="donutStyle">
            <div class="donut-hole">
              <div class="donut-rate">{{ todayRateText }}<span v-if="todayRate != null">%</span></div>
              <div class="donut-label">今日依从率</div>
            </div>
          </div>
          <div class="legend">
            <div class="legend-item">
              <span class="legend-dot taken"></span>
              <span class="legend-name">已服药</span>
              <span class="legend-value">{{ today.taken }} 次</span>
            </div>
            <div class="legend-item">
              <span class="legend-dot missed"></span>
              <span class="legend-name">已标记漏服</span>
              <span class="legend-value">{{ today.missed }} 次</span>
            </div>
            <div class="legend-item">
              <span class="legend-dot pending"></span>
              <span class="legend-name">待确认 / 未到点</span>
              <span class="legend-value">{{ today.pending }} 次</span>
            </div>
            <div class="legend-item total">
              <span class="legend-name">应服药合计</span>
              <span class="legend-value">{{ today.total }} 次</span>
            </div>
          </div>
        </div>
        <div v-if="!today.total" class="empty-tip">今日暂无用药计划</div>
      </el-card>

      <el-card shadow="never" class="chart-card">
        <div class="chart-title">
          <el-icon class="chart-icon"><TrendCharts /></el-icon>
          近 7 天服药趋势（依从率）
          <span class="chart-chip">滚动 7 天</span>
        </div>
        <div class="line-chart">
          <div class="line-y">
            <span v-for="line in gridLines" :key="line">{{ 100 - line }}%</span>
          </div>
          <div class="line-main">
            <div
              class="line-body"
              @mousemove="onLineMove"
              @mouseleave="clearLineHover"
            >
              <div
                v-for="line in gridLines"
                :key="'grid-' + line"
                class="grid-line"
                :style="{ top: line + '%' }"
              ></div>
              <svg class="line-svg" viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
                <polygon :points="areaPolygon" class="line-area" />
                <polyline
                  :points="polyline"
                  fill="none"
                  class="line-path"
                  stroke-width="2"
                  stroke-linejoin="round"
                  stroke-linecap="round"
                  vector-effect="non-scaling-stroke"
                />
              </svg>
              <div
                v-if="hoverPoint"
                class="line-cursor"
                :style="{ left: hoverPoint.x + '%' }"
              ></div>
              <div
                v-for="p in points"
                :key="'point-' + p.date"
                class="line-point"
                :class="{ below: p.labelBelow, active: hoverPoint === p }"
                :style="{ left: p.x + '%', top: p.y + '%' }"
                :title="`${p.date} 依从率 ${p.rate}%`"
              >
                <span class="dot"></span>
                <span class="point-value">{{ p.rate }}%</span>
              </div>
              <div
                v-if="hoverPoint"
                class="line-tip"
                :class="{ flip: hoverPoint.x > 70 }"
                :style="{ left: hoverPoint.x + '%', top: hoverPoint.y + '%' }"
              >
                <b>{{ hoverPoint.rate }}%</b>
                <span>{{ hoverPoint.date }}</span>
              </div>
            </div>
            <div class="line-x">
              <span v-for="p in points" :key="'x-' + p.date">{{ p.date }}</span>
            </div>
          </div>
        </div>
        <div v-if="!points.length" class="empty-tip">暂无趋势数据</div>
      </el-card>

      <el-card shadow="never" class="chart-card wide">
        <div class="chart-title">
          <el-icon class="chart-icon"><Warning /></el-icon>
          近 7 天异常预警（需关注）
          <span class="chart-chip">条 / 天</span>
        </div>
        <div class="bar-chart">
          <div v-for="item in alertTrend" :key="'bar-' + item.date" class="bar-item">
            <div class="bar-value">{{ item.count }}</div>
            <div class="bar-track">
              <div
                class="bar"
                :class="{ zero: !item.count }"
                :style="{ height: barHeight(item.count) }"
                :title="`${item.date} 预警 ${item.count} 条`"
              ></div>
            </div>
            <div class="bar-date">{{ item.date }}</div>
          </div>
        </div>
        <div v-if="!alertTrend.length" class="empty-tip">暂无预警数据</div>
      </el-card>
    </div>

    <el-drawer v-model="explainVisible" title="风险评分依据" size="640px" append-to-body>
      <div v-if="riskCurrent" class="explain">
        <div class="explain-summary">
          <div class="explain-score" :style="{ color: riskCurrent.levelColor }">
            {{ riskCurrent.score }}<span>分</span>
          </div>
          <div class="explain-summary-text">
            <div class="explain-level">
              {{ riskCurrent.elderName }} · {{ riskCurrent.level }}
            </div>
            <div class="explain-formula">{{ riskCurrent.formulaText }}</div>
          </div>
        </div>

        <el-table :data="riskCurrent.explain" size="small" class="explain-table">
          <el-table-column prop="name" label="维度" width="86" />
          <el-table-column label="权重" width="64">
            <template #default="{ row }">{{ row.weightPercent }}%</template>
          </el-table-column>
          <el-table-column label="健康分" width="78">
            <template #default="{ row }">
              <span class="explain-health">{{ row.health }}</span>
            </template>
          </el-table-column>
          <el-table-column label="扣分贡献" width="88">
            <template #default="{ row }">
              <span :class="row.contribution > 0 ? 'explain-deduct' : 'explain-zero'">
                {{ row.contribution > 0 ? '+' + row.contribution : '0' }}
              </span>
            </template>
          </el-table-column>
          <el-table-column prop="evidence" label="计算依据（真实数据）" min-width="220" />
        </el-table>

        <div class="explain-note">{{ riskCurrent.modelNote }}</div>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.header-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.stats {
  margin-bottom: 16px;
}

.stat-card {
  border-radius: 12px;
}

.stat-label {
  font-size: 13px;
  color: var(--app-text-muted);
  margin-bottom: 8px;
}

.stat-value {
  font-size: 28px;
  font-weight: 700;
  color: #10302c;
  line-height: 1.2;
}

.stat-value .unit {
  font-size: 13px;
  font-weight: 400;
  color: var(--app-text-muted);
  margin-left: 4px;
}

.stat-value.success {
  color: #0d9488;
}

.stat-value.danger {
  color: #f56c6c;
}

.stat-value.warning {
  color: #e6a23c;
}

.risk-card {
  margin-bottom: 16px;
  border-radius: 12px;
}

.risk-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.risk-sub {
  margin: -10px 0 0;
  font-size: 12px;
  color: #94a3b8;
}

.risk-select {
  width: 160px;
}

.risk-controls {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.explain {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.explain-summary {
  display: flex;
  align-items: center;
  gap: 18px;
  padding: 16px 18px;
  border-radius: 12px;
  background: linear-gradient(135deg, #f8fbfa, #eef7f5);
  border: 1px solid #e0f0ec;
}

.explain-score {
  font-size: 38px;
  font-weight: 700;
  line-height: 1;
}

.explain-score span {
  margin-left: 4px;
  font-size: 13px;
  font-weight: 400;
  color: var(--app-text-muted);
}

.explain-summary-text {
  min-width: 0;
}

.explain-level {
  font-size: 15px;
  font-weight: 600;
  color: #10302c;
}

.explain-formula {
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.6;
  color: #5b6b73;
  word-break: break-all;
}

.explain-table {
  width: 100%;
}

.explain-health {
  font-weight: 600;
  color: #0d9488;
}

.explain-deduct {
  font-weight: 600;
  color: #dc2626;
}

.explain-zero {
  color: #94a3b8;
}

.explain-note {
  padding: 12px 14px;
  border-radius: 10px;
  background: #f7f9fb;
  font-size: 12px;
  line-height: 1.7;
  color: var(--app-text-muted);
}

.risk-body {
  display: grid;
  grid-template-columns: 170px 300px minmax(0, 1fr);
  gap: 20px;
  align-items: center;
  margin-top: 18px;
}

.risk-score {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}

.risk-ring {
  width: 132px;
  height: 132px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
}

.risk-ring-hole {
  width: 96px;
  height: 96px;
  border-radius: 50%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  background: #ffffff;
  box-shadow: inset 0 0 0 1px #f0f3f6;
}

.risk-score-value {
  font-size: 28px;
  font-weight: 700;
  line-height: 1;
}

.risk-score-label {
  margin-top: 4px;
  font-size: 11px;
  color: var(--app-text-muted);
}

.risk-name {
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.risk-window {
  font-size: 11px;
  color: #94a3b8;
}

.risk-radar {
  width: 100%;
  height: 220px;
}

.factor-hint {
  margin-top: 8px;
  font-size: 11px;
  color: #94a3b8;
}

.risk-factor-chart {
  width: 100%;
  height: 150px;
}

.risk-detail {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

.extra-card {
  min-width: 0;
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
}

.extra-badge {
  margin-left: 8px;
  padding: 1px 6px;
  border-radius: 4px;
  background: #fef3c7;
  font-size: 11px;
  font-weight: 500;
  color: #b45309;
}

.baseline-text {
  margin: 0 0 10px;
  font-size: 12px;
  line-height: 1.6;
  color: #4a5560;
}

.baseline-text.decline {
  color: #b91c1c;
}

.baseline-metrics {
  display: flex;
  gap: 16px;
}

.baseline-metrics div {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.baseline-metrics span {
  font-size: 11px;
  color: var(--app-text-muted);
}

.baseline-metrics b {
  font-size: 15px;
  color: #10302c;
}

.baseline-metrics b.decline {
  color: #b91c1c;
}

.forecast-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.forecast-item {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.dose-contrib {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding-left: 90px;
}

.contrib-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  line-height: 1.6;
  border: 1px solid transparent;
  cursor: help;
}

.contrib-chip b {
  font-variant-numeric: tabular-nums;
}

.contrib-chip.up {
  color: #b91c1c;
  background: #fef2f2;
  border-color: #fecaca;
}

.contrib-chip.down {
  color: #15803d;
  background: #f0fdf4;
  border-color: #bbf7d0;
}

.dose-cf {
  margin-top: 4px;
  padding-left: 90px;
  font-size: 11px;
  line-height: 1.7;
  color: #0f766e;
}

.cf-tag {
  display: inline-block;
  margin-right: 6px;
  padding: 1px 6px;
  border-radius: 999px;
  background: #ccfbf1;
  color: #0f766e;
  font-size: 10px;
}

.forecast-legend {
  margin: 2px 0 0;
  font-size: 11px;
  color: #9aa3ab;
}

.forecast-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: #4a5560;
}

.dose-time {
  width: 82px;
  color: var(--app-text-muted);
  font-variant-numeric: tabular-nums;
}

.dose-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.forecast-peak {
  margin-top: 6px;
  font-size: 11px;
  color: #b45309;
}

.empty-hint {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: #9aa3ab;
}

.risk-trend {
  width: 100%;
  height: 150px;
}

@media (max-width: 1100px) {
  .risk-radar-panel {
    width: 100%;
    max-width: 420px;
  }
}

.block-title {
  margin-bottom: 8px;
  font-size: 13px;
  font-weight: 600;
  color: #1f2d3d;
}

.factor-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.suggestion-list {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
  line-height: 1.7;
  color: #4a5560;
}

.charts {
  display: grid;
  grid-template-columns: 360px minmax(0, 1fr);
  gap: 16px;
}

.chart-card {
  border-radius: 12px;
}

.chart-card.wide {
  grid-column: 1 / -1;
}

.chart-title {
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
  margin-bottom: 18px;
}

.pie-wrap {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 22px;
}

.donut {
  width: 180px;
  height: 180px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
}

.donut-hole {
  width: 116px;
  height: 116px;
  border-radius: 50%;
  background: #ffffff;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  box-shadow: inset 0 0 0 1px #f0f3f6;
}

.donut-rate {
  font-size: 26px;
  font-weight: 700;
  color: #10302c;
  line-height: 1.1;
}

.donut-label {
  font-size: 12px;
  color: var(--app-text-muted);
  margin-top: 4px;
}

.legend {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.legend-item {
  display: flex;
  align-items: center;
  font-size: 13px;
  color: #4a5560;
}

.legend-dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  margin-right: 8px;
}

.legend-dot.taken {
  background: var(--page-accent);
}

.legend-dot.missed {
  background: #fca5a5;
}

.legend-dot.pending {
  background: #cbd5e1;
}

.legend-name {
  flex: 1;
}

.legend-value {
  font-weight: 600;
  color: #1f2d3d;
}

.legend-item.total {
  border-top: 1px dashed #e8edf2;
  padding-top: 10px;
  color: var(--app-text-muted);
}

.line-chart {
  display: flex;
  gap: 8px;
}

.line-y {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  height: 220px;
  width: 42px;
  text-align: right;
  font-size: 11px;
  color: #94a3b8;
  padding-bottom: 1px;
}

.line-main {
  flex: 1;
  min-width: 0;
}

.line-body {
  position: relative;
  height: 220px;
  margin: 0 14px;
}

.grid-line {
  position: absolute;
  left: 0;
  right: 0;
  height: 0;
  border-top: 1px dashed #e8edf2;
}

.line-svg {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  overflow: visible;
}

.line-point {
  position: absolute;
  width: 0;
  height: 0;
}

.line-point .dot {
  position: absolute;
  left: 0;
  top: 0;
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background: var(--page-accent);
  border: 2px solid #ffffff;
  box-shadow: 0 0 0 1px var(--page-accent);
  transform: translate(-50%, -50%);
  transition: transform 0.15s ease, box-shadow 0.15s ease;
}

.line-point:hover .dot,
.line-point.active .dot {
  transform: translate(-50%, -50%) scale(1.45);
  box-shadow: 0 0 0 3px var(--page-accent-soft), 0 0 0 1px var(--page-accent);
}

.point-value {
  position: absolute;
  left: 0;
  top: 0;
  transform: translate(-50%, -170%);
  font-size: 11px;
  font-weight: 600;
  color: var(--page-primary);
  white-space: nowrap;
}

.line-point.below .point-value {
  transform: translate(-50%, 70%);
}

.line-x {
  display: flex;
  margin: 10px 14px 0;
  font-size: 11px;
  color: #94a3b8;
}

.line-x span {
  flex: 1;
  text-align: center;
}

.bar-chart {
  display: flex;
  align-items: flex-end;
  gap: 16px;
  padding: 8px 12px 0;
}

.bar-item {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
}

.bar-value {
  font-size: 12px;
  font-weight: 600;
  color: #1f2d3d;
  margin-bottom: 6px;
}

.bar-track {
  width: 100%;
  height: 160px;
  display: flex;
  align-items: flex-end;
  justify-content: center;
}

.bar {
  width: 34px;
  max-width: 60%;
  border-radius: 6px 6px 0 0;
  background: linear-gradient(180deg, #f87171, #f56c6c);
  transition: height 0.3s ease;
}

.bar.zero {
  background: #e8edf2;
  border-radius: 3px 3px 0 0;
}

.bar-item:hover .bar:not(.zero) {
  background: linear-gradient(180deg, #ef4444, #dc2626);
}

.bar-date {
  margin-top: 8px;
  font-size: 11px;
  color: #94a3b8;
}

.empty-tip {
  margin-top: 12px;
  text-align: center;
  font-size: 12px;
  color: #b3bcc6;
}

@media (max-width: 1100px) {
  .charts {
    grid-template-columns: 1fr;
  }

  .risk-body {
    grid-template-columns: 1fr;
    justify-items: center;
  }

  .risk-score {
    width: 100%;
    max-width: 360px;
  }

  .risk-detail {
    width: 100%;
  }

  .pie-wrap {
    flex-direction: row;
    justify-content: center;
    gap: 32px;
  }

  .legend {
    width: 200px;
  }
}
</style>

<style scoped>
/* ===== 首页视觉稿：深色 Hero + 焦点指标 + 精细化卡片 ===== */
.dashboard {
  --hero-ink: #eafffb;
}

/* Hero */
.hero {
  position: relative;
  overflow: hidden;
  margin-bottom: 18px;
  padding: 28px 32px 0;
  border-radius: 28px;
  color: var(--hero-ink);
  background:
    radial-gradient(90% 120% at 92% -10%, rgba(96, 165, 250, 0.28), transparent 58%),
    radial-gradient(120% 165% at 88% -20%, #1d4ed8 0%, #17307a 46%, #08142e 100%);
  box-shadow: 0 30px 70px -24px rgba(8, 20, 46, 0.62),
    inset 0 1px 0 rgba(255, 255, 255, 0.08);
  animation: heroIn 0.5s cubic-bezier(0.22, 0.61, 0.36, 1) both;
}

@keyframes heroIn {
  from {
    opacity: 0;
    transform: translateY(10px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

.hero::after {
  content: '';
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.045) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.045) 1px, transparent 1px);
  background-size: 36px 36px;
  -webkit-mask-image: radial-gradient(80% 80% at 72% 8%, #000 20%, transparent 76%);
  mask-image: radial-gradient(80% 80% at 72% 8%, #000 20%, transparent 76%);
}

.hero-orb {
  position: absolute;
  border-radius: 50%;
  pointer-events: none;
  will-change: transform;
}

/* 两团光按不同系数走：右上那团更快（像更远），左下那团反向（更近），
   位移只吃 transform，不改 background-position，滚动时不触发重绘 */
.orb-a {
  width: 340px;
  height: 340px;
  right: -90px;
  top: -150px;
  background: radial-gradient(circle, rgba(96, 165, 250, 0.34), transparent 65%);
  transform: translate3d(0, calc(var(--parallax, 0px) * 0.34), 0);
}

.orb-b {
  width: 280px;
  height: 280px;
  left: -110px;
  bottom: -170px;
  background: radial-gradient(circle, rgba(245, 158, 11, 0.14), transparent 65%);
  transform: translate3d(0, calc(var(--parallax, 0px) * -0.26), 0);
}

.hero-main {
  position: relative;
  z-index: 1;
  display: flex;
  justify-content: space-between;
  gap: 30px;
  padding-bottom: 24px;
}

.hero-eyebrow {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 11.5px;
  letter-spacing: 0.14em;
  color: rgba(234, 255, 251, 0.68);
}

.live-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #93c5fd;
  animation: livePulse 2.2s ease-in-out infinite;
}

@keyframes livePulse {
  0%,
  100% {
    box-shadow: 0 0 0 3px rgba(147, 197, 253, 0.2);
  }
  50% {
    box-shadow: 0 0 0 7px rgba(147, 197, 253, 0.04);
  }
}

.hero-date {
  padding-left: 10px;
  border-left: 1px solid rgba(255, 255, 255, 0.18);
  letter-spacing: 0.04em;
  color: rgba(234, 255, 251, 0.52);
}

.hero-sync {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-left: auto;
  padding-left: 14px;
  font-size: 11px;
  letter-spacing: 0.04em;
  color: rgba(234, 255, 251, 0.46);
  white-space: nowrap;
}

.hero-sync::before {
  content: '';
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: #4ade80;
  box-shadow: 0 0 0 3px rgba(74, 222, 128, 0.14);
}

.hero-title {
  margin: 15px 0 8px;
  font-size: clamp(24px, 2.3vw, 33px);
  font-weight: 680;
  line-height: 1.28;
  letter-spacing: -0.6px;
}

.hero-sub {
  margin: 0;
  font-size: 13.5px;
  color: rgba(234, 255, 251, 0.6);
}

.hero-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 18px;
}

.hero-chip {
  padding: 5px 11px;
  font-size: 12px;
  color: rgba(234, 255, 251, 0.82);
  background: rgba(255, 255, 255, 0.075);
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 999px;
  backdrop-filter: blur(6px);
}

.hero-chip.warn {
  color: #fde68a;
  background: rgba(245, 158, 11, 0.14);
  border-color: rgba(245, 158, 11, 0.3);
}

.hero-chip.danger {
  color: #fecaca;
  background: rgba(239, 68, 68, 0.16);
  border-color: rgba(239, 68, 68, 0.32);
}

.hero-right {
  flex: none;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding-top: 4px;
}

.hero-ring {
  width: 150px;
  height: 150px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  transition: background 0.6s ease;
  filter: drop-shadow(0 18px 28px rgba(0, 0, 0, 0.28));
}

.hero-ring-hole {
  width: 116px;
  height: 116px;
  border-radius: 50%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  background: linear-gradient(160deg, #122a5c, #08142e);
  box-shadow: inset 0 0 0 1px rgba(255, 255, 255, 0.08);
}

.hero-rate {
  font-size: 32px;
  font-weight: 700;
  letter-spacing: -1px;
  font-variant-numeric: tabular-nums;
  color: #f0fffc;
}

.hero-rate span {
  margin-left: 2px;
  font-size: 14px;
  color: rgba(234, 255, 251, 0.6);
}

.hero-ring-label {
  margin-top: 2px;
  font-size: 11px;
  letter-spacing: 0.08em;
  color: rgba(234, 255, 251, 0.5);
}

.hero-ring-meta {
  font-size: 12px;
  color: rgba(234, 255, 251, 0.55);
}

.hero-foot {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 34px;
  padding: 16px 0 18px;
  border-top: 1px solid rgba(255, 255, 255, 0.1);
}

.hero-metric {
  display: flex;
  align-items: baseline;
  gap: 5px;
}

.hero-metric span {
  font-size: 12px;
  color: rgba(234, 255, 251, 0.55);
}

.hero-metric b {
  font-size: 22px;
  font-weight: 700;
  letter-spacing: -0.5px;
  font-variant-numeric: tabular-nums;
}

.hero-metric b.warn {
  color: #fbbf24;
}

.hero-metric em {
  font-style: normal;
  font-size: 11px;
  color: rgba(234, 255, 251, 0.45);
}

.hero-actions {
  margin-left: auto;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.hero-actions :deep(.el-button) {
  color: rgba(240, 255, 252, 0.9);
  background: rgba(255, 255, 255, 0.07);
  border-color: rgba(255, 255, 255, 0.16);
  box-shadow: none;
}

.hero-actions :deep(.el-button:hover) {
  color: #ffffff;
  background: rgba(255, 255, 255, 0.14);
  border-color: rgba(255, 255, 255, 0.28);
}

.hero-actions :deep(.el-button.solid) {
  color: #0b1e3f;
  font-weight: 600;
  background: #bfdbfe;
  border-color: #bfdbfe;
}

.hero-actions :deep(.el-button.solid:hover) {
  color: #0b1e3f;
  background: #dbeafe;
  border-color: #dbeafe;
}

/* 分组标题：给内容分区一个明确的层级，避免整页卡片平铺 */
.section-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  margin: 6px 2px 12px;
}

.section-title {
  margin: 0;
  font-size: 17px;
  font-weight: 680;
  letter-spacing: -0.2px;
  color: var(--app-text);
}

.section-head .section-eyebrow {
  margin-bottom: 4px;
}

.section-hint {
  font-size: 12px;
  color: var(--app-text-muted);
}

/* 焦点指标 */
.pulse-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
  margin-bottom: 18px;
}

.pulse-card {
  position: relative;
  display: block;
  width: 100%;
  padding: 18px 20px 44px;
  text-align: left;
  font: inherit;
  color: inherit;
  background: #ffffff;
  border: 1px solid var(--app-border);
  border-radius: 18px;
  box-shadow: var(--app-shadow-sm);
  cursor: pointer;
  transition: transform var(--app-transition), box-shadow var(--app-transition),
    border-color var(--app-transition);
}

.pulse-card:hover {
  transform: translateY(-3px);
  border-color: var(--page-accent-border);
  box-shadow: var(--app-shadow-md);
}

.dashboard .pulse-grid button.pulse-card:active {
  transform: translateY(-1px) scale(0.997);
}

.pulse-card:focus-visible {
  outline: none;
  border-color: var(--page-accent);
  box-shadow: 0 0 0 3px var(--page-accent-soft), var(--app-shadow-md);
}

/* 三块指标卡依次抬起，和页面整体的错峰节奏对齐 */
.pulse-grid > .pulse-card {
  animation: pulseRise 0.5s var(--ease-out, ease) backwards;
}

.pulse-grid > .pulse-card:nth-child(1) {
  animation-delay: 40ms;
}

.pulse-grid > .pulse-card:nth-child(2) {
  animation-delay: 90ms;
}

.pulse-grid > .pulse-card:nth-child(3) {
  animation-delay: 140ms;
}

@keyframes pulseRise {
  from {
    opacity: 0;
    transform: translateY(14px);
  }
}

.pulse-card.accent {
  background: linear-gradient(150deg, #f3f7ff, #ffffff 65%);
  border-color: #d7e3fb;
}

.pulse-head {
  display: flex;
  align-items: center;
  gap: 10px;
}

.pulse-icon {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: 10px;
  font-size: 16px;
}

.pulse-icon.accent {
  color: var(--page-primary);
  background: var(--page-accent-soft);
}

.pulse-icon.warn {
  color: #b45309;
  background: #fef3c7;
}

.pulse-icon.danger {
  color: #b91c1c;
  background: #fee2e2;
}

.pulse-go {
  position: absolute;
  left: 20px;
  bottom: 14px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  font-weight: 500;
  color: var(--page-primary);
  opacity: 0;
  transform: translateX(-4px);
  transition: opacity var(--app-transition), transform var(--app-transition);
}

.pulse-go .el-icon {
  font-size: 12px;
}

.pulse-card:hover .pulse-go,
.pulse-card:focus-visible .pulse-go {
  opacity: 1;
  transform: translateX(0);
}

.pulse-label {
  flex: 1;
  min-width: 0;
  font-size: 12.5px;
  letter-spacing: 0.02em;
  color: var(--app-text-muted);
}

.pulse-badge {
  padding: 2px 8px;
  font-size: 12px;
  font-weight: 600;
  color: var(--page-primary);
  background: var(--page-accent-soft);
  border-radius: 999px;
}

.pulse-tag {
  padding: 2px 8px;
  font-size: 11px;
  border-radius: 999px;
}

.pulse-tag.warning {
  color: #b45309;
  background: #fef3c7;
}

.pulse-tag.danger {
  color: #b91c1c;
  background: #fee2e2;
}

.pulse-value {
  margin: 10px 0 8px;
  font-size: 30px;
  font-weight: 700;
  letter-spacing: -1px;
  color: var(--app-text);
  font-variant-numeric: tabular-nums;
}

.pulse-value span {
  margin-left: 6px;
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 0;
  color: var(--app-text-muted);
}

/* 数字滚动的载体，必须继承外层字号，否则会被 span 规则误伤 */
.pulse-value .pulse-num {
  font: inherit;
  letter-spacing: inherit;
  color: inherit;
}

.pulse-track {
  height: 6px;
  overflow: hidden;
  background: #eef4f3;
  border-radius: 999px;
}

.pulse-track i {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, var(--page-accent-light), var(--page-accent));
  transition: width 0.6s cubic-bezier(0.22, 0.61, 0.36, 1);
}

.pulse-note {
  margin-top: 10px;
  font-size: 11.5px;
  color: var(--app-text-muted);
}

.spark {
  display: flex;
  align-items: flex-end;
  gap: 6px;
  height: 42px;
}

.spark-bar {
  flex: 1;
  min-height: 6px;
  border-radius: 4px 4px 2px 2px;
  background: linear-gradient(180deg, #fbbf24, #f59e0b);
  opacity: 0.85;
}

.spark-bar.zero {
  background: #e8eef1;
}

.risk-mini {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.risk-mini b {
  font-size: 26px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.risk-mini span {
  font-size: 11.5px;
  color: var(--app-text-muted);
}

.pulse-placeholder {
  padding: 14px 0 6px;
  font-size: 12.5px;
  color: var(--app-text-muted);
}

/* 风险与图表卡精修 */
.risk-card {
  margin-bottom: 18px;
  border-radius: 22px;
}

.risk-card :deep(.el-card__body) {
  padding: 24px 26px;
}

.risk-header {
  padding-bottom: 16px;
  margin-bottom: 18px;
  border-bottom: 1px solid var(--app-border);
}

.section-eyebrow {
  margin-bottom: 6px;
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.16em;
  color: var(--page-primary);
}

/* 指标卡点击后滚到风险卡：短暂高亮，给一个「到了」的落点反馈 */
.risk-card.risk-flash {
  animation: riskFlash 1.4s var(--ease-out, ease);
}

@keyframes riskFlash {
  0%,
  100% {
    box-shadow: var(--app-shadow-sm);
  }
  18% {
    box-shadow: 0 0 0 3px var(--page-accent-soft), 0 18px 40px -18px var(--page-accent-border);
  }
}

/* 风险区：评分、画像、因子三层信息分区，不再挤成一条 */
.risk-body {
  grid-template-columns: 196px 290px minmax(0, 1fr);
  gap: 20px;
  align-items: stretch;
}

.risk-score {
  padding: 18px 14px 16px;
  border: 1px solid var(--app-border);
  border-radius: 18px;
  background: linear-gradient(165deg, #f7faff, #ffffff 62%);
}

.risk-ring-btn {
  padding: 0;
  border: none;
  border-radius: 50%;
  background: transparent;
  cursor: pointer;
}

.risk-ring-btn:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--page-accent-soft);
}

.risk-ring-btn .risk-ring {
  transition: transform var(--app-transition), filter var(--app-transition);
}

.risk-ring-btn:hover .risk-ring {
  transform: scale(1.035);
  filter: drop-shadow(0 14px 24px var(--page-accent-border));
}

.risk-ring-caption {
  margin-top: -4px;
  font-size: 10.5px;
  color: var(--app-text-muted);
}

.risk-radar-panel {
  padding: 12px 10px 6px;
  border: 1px solid var(--app-border);
  border-radius: 18px;
  background: linear-gradient(180deg, #f7faff, #ffffff 55%);
}

.panel-caption {
  padding: 0 8px 4px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--app-text-muted);
}

.risk-radar {
  height: 226px;
}

/* 风险洞察分页：未来预测 / 个体基线 / 趋势 */
.risk-insight {
  margin-top: 18px;
  padding-top: 16px;
  border-top: 1px dashed var(--app-border);
}

.insight-tabs {
  display: inline-flex;
  gap: 4px;
  padding: 4px;
  background: #f2f6fb;
  border: 1px solid var(--app-border);
  border-radius: 12px;
}

.insight-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 14px;
  font-size: 12.5px;
  font-weight: 500;
  color: var(--app-text-muted);
  background: transparent;
  border: none;
  border-radius: 9px;
  cursor: pointer;
}

.insight-tab .el-icon {
  font-size: 13px;
}

.insight-tab:hover {
  color: var(--app-text);
}

.insight-tab.active {
  color: var(--page-primary);
  background: #ffffff;
  box-shadow: 0 2px 8px rgba(16, 48, 44, 0.08);
}

.tab-badge {
  padding: 0 6px;
  font-size: 10.5px;
  font-weight: 600;
  line-height: 16px;
  color: #b45309;
  background: #fef3c7;
  border-radius: 999px;
}

.insight-panels {
  margin-top: 12px;
}

.insight-panels .extra-card {
  padding: 16px 18px;
  background: #fbfdff;
}

/* 风险因子与建议的文字层级 */
.insight-panels .forecast-list {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(320px, 1fr));
  gap: 14px 26px;
}

.forecast-peak,
.forecast-legend {
  grid-column: 1 / -1;
}

.trend-extra .risk-trend {
  height: 190px;
}

.chart-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 17px;
  letter-spacing: -0.2px;
}

.chart-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  font-size: 13px;
  color: var(--page-primary);
  background: var(--page-accent-soft);
  border-radius: 8px;
}

.chart-title .chart-chip {
  margin-left: auto;
}

.chart-chip {
  padding: 3px 9px;
  font-size: 11px;
  font-weight: 500;
  letter-spacing: 0;
  color: var(--app-text-muted);
  background: #f4f8f9;
  border: 1px solid var(--app-border);
  border-radius: 999px;
}

.risk-sub {
  line-height: 1.6;
}

.risk-score .risk-ring {
  filter: drop-shadow(0 10px 20px rgba(16, 48, 44, 0.08));
}

.extra-card {
  transition: border-color var(--app-transition), box-shadow var(--app-transition);
}

.extra-card:hover {
  border-color: var(--page-accent-border);
  box-shadow: var(--app-shadow-sm);
}

.charts {
  grid-template-columns: 380px minmax(0, 1fr);
  gap: 18px;
  margin-top: 18px;
}

.chart-card {
  border-radius: 20px;
}

.chart-card :deep(.el-card__body) {
  padding: 22px 24px;
}

.chart-card:hover {
  border-color: var(--page-accent-border);
  box-shadow: var(--app-shadow-md);
}

/* 趋势图悬停：十字线 + 浮层，读每天的具体值不用再猜 */
.line-body {
  cursor: crosshair;
}

.line-area {
  fill: var(--page-accent-soft);
}

.line-path {
  stroke: var(--page-accent);
  transition: stroke var(--app-transition);
}

.line-cursor {
  position: absolute;
  top: 0;
  bottom: 0;
  width: 0;
  border-left: 1px dashed var(--page-accent-border);
  pointer-events: none;
  z-index: 2;
}

.line-tip {
  position: absolute;
  z-index: 3;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 1px;
  padding: 6px 10px;
  color: #ffffff;
  background: rgba(10, 24, 48, 0.92);
  border-radius: 10px;
  box-shadow: 0 10px 22px rgba(10, 24, 48, 0.28);
  pointer-events: none;
  white-space: nowrap;
  transform: translate(-50%, -138%);
  backdrop-filter: blur(4px);
}

.line-tip.flip {
  transform: translate(-50%, 42%);
}

.line-tip b {
  font-size: 14px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.line-tip span {
  font-size: 10.5px;
  color: rgba(255, 255, 255, 0.62);
}

.legend-item {
  font-variant-numeric: tabular-nums;
}

@media (max-width: 1100px) {
  .pulse-grid {
    grid-template-columns: 1fr;
  }

  .insight-tabs {
    flex-wrap: wrap;
  }

  .hero-sync {
    display: none;
  }

  .hero-main {
    flex-direction: column;
  }

  .hero-right {
    flex-direction: row;
    justify-content: flex-start;
    gap: 16px;
  }

  .hero-ring {
    width: 116px;
    height: 116px;
  }

  .hero-ring-hole {
    width: 90px;
    height: 90px;
  }

  .hero-rate {
    font-size: 24px;
  }

  .hero-foot {
    flex-wrap: wrap;
    gap: 20px;
  }

  .hero-actions {
    width: 100%;
    margin-left: 0;
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* Hero 收敛为深墨青，去掉高饱和蓝紫渐变 */
.dashboard .hero {
  border-radius: var(--app-radius-lg, 22px);
  background: radial-gradient(90% 120% at 92% -10%, rgba(61, 214, 191, 0.22), transparent 58%),
    linear-gradient(150deg, #0d3b36 0%, #0a2f2b 48%, #082521 100%);
  box-shadow: var(--app-shadow-lg, 0 30px 72px -34px rgba(10, 47, 43, 0.48)),
    inset 0 1px 0 rgba(255, 255, 255, 0.06);
}
.orb-a { background: radial-gradient(circle, rgba(61, 214, 191, 0.24), transparent 65%); }
.orb-b { background: radial-gradient(circle, rgba(217, 154, 78, 0.16), transparent 65%); }
.live-dot { background: var(--app-mint, #3dd6bf); }
.hero-eyebrow,
.hero-sub,
.hero-ring-meta { color: rgba(234, 255, 251, 0.6); }
.hero-title { font-weight: 750; letter-spacing: -0.03em; }
.hero-ring-hole { background: linear-gradient(160deg, #0d3b36, #082521); }
.hero-actions :deep(.el-button.solid) {
  color: #06322c;
  background: var(--app-mint, #3dd6bf);
  border-color: var(--app-mint, #3dd6bf);
}
.hero-actions :deep(.el-button.solid:hover) {
  color: #06322c;
  background: #6be7d4;
  border-color: #6be7d4;
}

/* 指标卡：暖白卡面，仅可交互卡片保留 hover 抬升 */
.pulse-card { background: var(--app-surface, #fffdf8); border-radius: var(--app-radius-lg, 22px); }
.pulse-card.accent {
  background: linear-gradient(150deg, var(--page-accent-soft, rgba(15, 118, 110, 0.1)), var(--app-surface, #fffdf8) 68%);
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
}
.pulse-value { font-size: 32px; font-weight: 750; letter-spacing: -0.03em; }
.pulse-label { font-size: 12px; letter-spacing: 0; }
.pulse-icon.warn { color: #8a5a1e; background: var(--app-accent-soft, #fbf2e4); }
.pulse-icon.danger { color: #a63a47; background: var(--app-danger-soft, #fbeef0); }
.pulse-track { background: rgba(16, 39, 36, 0.07); }
.spark-bar { background: linear-gradient(180deg, #e7b96b, var(--app-accent, #d99a4e)); }

/* 风险与图表面板：暖色内衬，标题收紧字距 */
.risk-card { border-radius: var(--app-radius-lg, 22px); }
.risk-score,
.risk-radar-panel,
.insight-panels .extra-card { background: var(--app-surface-2, #faf7ef); border-color: var(--app-border); }
.risk-ring-hole,
.donut-hole { background: var(--app-surface, #fffdf8); box-shadow: inset 0 0 0 1px var(--app-border); }
.block-title { font-weight: 700; letter-spacing: -0.01em; color: var(--app-text); }
.extra-card { border-radius: var(--app-radius-md, 14px); }
.insight-tabs { background: var(--app-surface-2, #faf7ef); border-color: var(--app-border); }
.insight-tab.active { background: var(--app-surface, #fffdf8); box-shadow: var(--app-shadow-sm); }
.chart-card { border-radius: 20px; }
.chart-title { font-size: 16px; font-weight: 700; letter-spacing: -0.02em; color: var(--app-text); }
.chart-chip { background: var(--app-surface-2, #faf7ef); }
.donut-rate { font-size: 32px; font-weight: 750; letter-spacing: -0.03em; }

/* 图表内衬：只加底色与圆角，不改尺寸与定位 */
.line-body,
.bar-chart {
  background: var(--app-surface-2, #faf7ef);
  border-radius: var(--app-radius-md, 14px);
  box-shadow: inset 0 0 0 1px var(--app-border);
}
.line-tip { background: rgba(8, 37, 33, 0.94); }
.legend-value { font-weight: 700; font-variant-numeric: tabular-nums; }
</style>

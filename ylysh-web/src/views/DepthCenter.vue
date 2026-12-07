<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import echarts from '../utils/echarts'
import { getUncertainty, getCausal, getAllocation, getKnowledge } from '../api/depth'
import { getEffectReport } from '../api/statistics'
import { createRiskWorkOrder } from '../api/risk'
import { getMyElders, sendFamilyCareMessage } from '../api/family'

const tab = ref('uncertainty')
const loading = ref(false)
const uncertainty = ref({})
const causal = ref({})
const allocation = ref({})
const knowledge = ref({})
const elders = ref([])
const elderId = ref(null)

const pct = (value) => (value == null ? '—' : `${Math.round(Number(value) * 100)}%`)
const num = (value, digits = 1) =>
  value == null || Number.isNaN(Number(value)) ? '—' : Number(value).toFixed(digits)

const verdictMap = {
  robust: { label: '稳健', type: 'success' },
  moderate: { label: '中等', type: 'warning' },
  fragile: { label: '脆弱', type: 'danger' },
  inconclusive: { label: '不显著', type: 'info' },
  unknown: { label: '信息不足', type: 'info' }
}
const verdict = computed(() => verdictMap[causal.value?.verdict] || { label: '—', type: 'info' })

const levelMap = { high: 'danger', medium: 'warning', low: 'info' }
const levelText = { high: '高', medium: '中', low: '低', none: '无' }

const uncertaintyRows = computed(() => uncertainty.value?.items || [])
const abstainedCount = computed(() => uncertainty.value?.abstained ?? 0)

const optimalItems = computed(() => allocation.value?.optimal?.items || [])
const lift = computed(() => Number(allocation.value?.liftVsRisk ?? 0))

const knowledgeConflicts = computed(() => knowledge.value?.conflicts || [])
const knowledgePaths = computed(() => (knowledge.value?.paths || []).slice(0, 12))

// ---------------------------------------------------------------------------
// 1. 参数沙盘：把后端已经开放、过去被写死的参数交给用户
// ---------------------------------------------------------------------------
const causalWindow = ref(7)
const capacityMinutes = ref(360)
const visitMinutes = ref(20)

// 每调一次参就留一个点：曲线由用户自己"走"出来，而不是预设的示意
const causalSweep = ref([])
const allocSweep = ref([])
const causalChartRef = ref(null)
const allocChartRef = ref(null)
const projectionChartRef = ref(null)
let causalChart = null
let allocChart = null
let projectionChart = null

let causalTimer = null
let allocTimer = null

function queueCausal(delay = 360) {
  if (causalTimer) clearTimeout(causalTimer)
  causalTimer = setTimeout(() => loadCausal(), delay)
}

function queueAllocation(delay = 360) {
  if (allocTimer) clearTimeout(allocTimer)
  allocTimer = setTimeout(() => loadAllocation(), delay)
}

function recordCausalPoint(windowDays, data) {
  if (!data?.available || data.effect == null) return
  const point = {
    windowDays,
    effect: Number(data.effect),
    eValue: data.eValue == null ? null : Number(data.eValue),
    verdict: data.verdict || 'unknown'
  }
  const rest = causalSweep.value.filter((item) => item.windowDays !== windowDays)
  causalSweep.value = [...rest, point].sort((a, b) => a.windowDays - b.windowDays)
}

function recordAllocPoint(capacity, visit, data) {
  if (!data?.optimal) return
  const point = {
    capacity,
    visit,
    optimal: Number(data.optimal.totalGain ?? 0),
    riskFirst: Number(data.riskFirst?.totalGain ?? 0),
    covered: data.optimal.count ?? 0
  }
  const key = `${capacity}/${visit}`
  const rest = allocSweep.value.filter((item) => `${item.capacity}/${item.visit}` !== key)
  allocSweep.value = [...rest, point].sort((a, b) => a.capacity - b.capacity)
}

/** 窗口敏感性的一句话结论：直接说结论会不会被窗口推翻 */
const causalSensitivity = computed(() => {
  const points = causalSweep.value.filter((item) => item.windowDays >= 7)
  if (points.length < 2) return ''
  const effects = points.map((item) => item.effect)
  const spread = Math.max(...effects) - Math.min(...effects)
  const fragile = points.filter((item) => item.verdict === 'fragile' || item.verdict === 'inconclusive')
  const parts = [
    `在 ${points[0].windowDays}~${points[points.length - 1].windowDays} 天范围内，净效应在 ${num(Math.min(...effects))} ~ ${num(Math.max(...effects))} 个百分点之间波动`
  ]
  if (spread >= 3) {
    parts.push(`跨度 ${num(spread)} 个百分点，结论对窗口长度比较敏感，换窗口就换说法时要谨慎引用`)
  } else {
    parts.push(`跨度仅 ${num(spread)} 个百分点，结论对窗口长度不敏感`)
  }
  if (fragile.length) {
    parts.push(
      `其中 ${fragile.map((item) => `${item.windowDays} 天`).join('、')} 的窗口判定为${verdictMap[item.verdict]?.label || item.verdict}，引用结论前建议先说明用的是哪个窗口`
    )
  }
  return `${parts.join('；')}。`
})

const allocSensitivity = computed(() => {
  const points = allocSweep.value
  if (points.length < 2) return ''
  const first = points[0]
  const last = points[points.length - 1]
  if (last.capacity === first.capacity) return ''
  const gainDelta = last.optimal - first.optimal
  return `人力从 ${first.capacity} 分钟加到 ${last.capacity} 分钟，最优方案总收益从 ${num(first.optimal)} 升到 ${num(last.optimal)}（多 ${num(gainDelta)}），边际收益${gainDelta <= 0 ? '已趋近饱和，再加人也换不来更多改善' : '仍有增量，值得继续投入'}。`
})

// ---------------------------------------------------------------------------
// 2. 下钻 + 4. 分析转行动
// ---------------------------------------------------------------------------
const drawer = ref({ visible: false, type: '', title: '', row: null })

function openDrawer(type, row) {
  drawer.value = {
    visible: true,
    type,
    title: row?.elderName || '明细',
    row
  }
}

function closeDrawer() {
  drawer.value.visible = false
}

/** 下钻面板里「为什么是这个数」的解释：直接引用后端字段，不另算一套口径 */
const drawerFacts = computed(() => {
  const row = drawer.value.row
  if (!row) return []
  if (drawer.value.type === 'uncertainty') {
    return [
      { label: '风险分区间', value: `${num(row.lower, 2)} ~ ${num(row.upper, 2)}（点估计 ${num(row.point, 2)}）` },
      { label: '依从率区间', value: `${pct(row.adherenceLower)} ~ ${pct(row.adherenceUpper)}` },
      { label: '已知结果剂次', value: `${row.known ?? 0} 剂，其中已确认 ${row.confirmed ?? 0} 剂` },
      { label: '置信度', value: String(row.confidence ?? '—') },
      { label: '阈值', value: num(row.threshold, 2) }
    ]
  }
  if (drawer.value.type === 'allocation') {
    return [
      { label: '预期收益', value: num(row.gain, 2) },
      { label: '风险分', value: num(row.riskScore, 3) },
      { label: '占用时长', value: `${row.cost ?? '—'} 分钟` },
      { label: '收益 / 分钟', value: num(row.efficiency, 4) },
      {
        label: '当前容量',
        value: `${allocation.value.capacityMinutes ?? '—'} 分钟可覆盖 ${allocation.value.capacitySlots ?? 0} 人次`
      }
    ]
  }
  if (drawer.value.type === 'knowledge') {
    return [
      { label: '风险等级', value: levelText[row.level] || row.level || '—' },
      {
        label: '推理路径',
        value: (row.path || []).map((step) => `${step.from} → ${step.to}`).join('；') || '知识库未收录直接路径'
      }
    ]
  }
  return []
})

async function dispatchWorkOrder(row) {
  if (!row?.elderId) {
    ElMessage.warning('这一行没有对应的老人档案，无法转工单')
    return
  }
  try {
    await ElMessageBox.confirm(
      `为「${row.elderName}」生成社区随访工单？工单会按社区 SLA 自动派单。`,
      '转随访工单',
      { type: 'info', confirmButtonText: '生成工单', cancelButtonText: '再想想' }
    )
  } catch (error) {
    return
  }
  try {
    await createRiskWorkOrder(row.elderId)
    ElMessage.success(`已为「${row.elderName}」生成随访工单，可在社区工作台跟进`)
  } catch (error) {
    ElMessage.error(error.friendlyMessage || error.message || '转工单失败')
  }
}

async function remindElder(row) {
  if (!row?.elderId) {
    ElMessage.warning('这一行没有对应的老人档案，无法发送提醒')
    return
  }
  let content = ''
  try {
    const result = await ElMessageBox.prompt('提醒会出现在老人端，措辞尽量具体、口语化', `给「${row.elderName}」留一条提醒`, {
      confirmButtonText: '发送',
      cancelButtonText: '取消',
      inputType: 'textarea',
      inputValue: '今天记得按时吃药，吃完跟小犀说一声。'
    })
    content = (result.value || '').trim()
  } catch (error) {
    return
  }
  if (!content) {
    ElMessage.warning('提醒内容不能为空')
    return
  }
  try {
    await sendFamilyCareMessage(row.elderId, content)
    ElMessage.success('提醒已发送到老人端')
  } catch (error) {
    ElMessage.error(error.friendlyMessage || error.message || '发送失败')
  }
}

// ---------------------------------------------------------------------------
// 3. 假设推演：只用后端给出的效应量，不自己编数
// ---------------------------------------------------------------------------
const effectReport = ref({})
const assumeEffect = ref(0)
const assumeTouched = ref(false)

const baselineRate = computed(() => effectReport.value?.period?.current?.adherence ?? null)
const backendEffect = computed(() =>
  causal.value?.available && causal.value.effect != null ? Number(causal.value.effect) : null
)
const assumeSe = computed(() => Math.abs(Number(causal.value?.stdError) || 0))

const clampPct = (value) => Math.max(0, Math.min(100, Math.round(value * 10) / 10))

/**
 * 14 天推演：基线取后端本期依从率，增量取用户假设的净效应，
 * 覆盖爬坡（第 7 天铺满）是人为设定，只为比较量级，页面必须标明是示意。
 */
const projection = computed(() => {
  const base = baselineRate.value
  if (base == null) return []
  const delta = Number(assumeEffect.value) || 0
  const se = assumeSe.value
  const rows = []
  for (let day = 0; day <= 14; day += 1) {
    const ramp = Math.min(1, day / 7)
    rows.push({
      day,
      none: clampPct(Number(base)),
      mid: clampPct(Number(base) + delta * ramp),
      low: clampPct(Number(base) + (delta - se) * ramp),
      high: clampPct(Number(base) + (delta + se) * ramp)
    })
  }
  return rows
})

const projectionSummary = computed(() => {
  const rows = projection.value
  if (!rows.length) return ''
  const last = rows[rows.length - 1]
  const base = rows[0].none
  const diff = Math.round((last.mid - base) * 10) / 10
  if (diff === 0) return '净效应设为 0 时推演曲线与现状重合，可以拖动上方滑块看不同效应假设的差别。'
  return `按净效应 ${num(assumeEffect)} 个百分点推演，第 14 天依从率约 ${last.mid}%，比维持现状的 ${base}% ${diff > 0 ? '高' : '低'} ${Math.abs(diff)} 个百分点。`
})

async function loadEffectBaseline() {
  try {
    effectReport.value = await getEffectReport()
  } catch (error) {
    // 基线拿不到时推演页显示占位说明，不影响其他四个面板
    effectReport.value = {}
  }
  // 基线是推演曲线的一部分，拿到后要重画一次
  await nextTick()
  renderProjectionChart()
}

/** 手动拖假设效应时，之后不再被后端值覆盖 */
function onAssumeInput() {
  assumeTouched.value = true
  renderProjectionChart()
}

// ---------------------------------------------------------------------------
// 数据加载
// ---------------------------------------------------------------------------
async function loadUncertainty() {
  loading.value = true
  try {
    uncertainty.value = await getUncertainty()
  } catch (error) {
    ElMessage.error(error.friendlyMessage || '加载不确定性数据失败')
  } finally {
    loading.value = false
  }
}

async function loadCausal() {
  loading.value = true
  try {
    causal.value = await getCausal({ windowDays: causalWindow.value })
    recordCausalPoint(causalWindow.value, causal.value)
    if (!assumeTouched.value && backendEffect.value != null) {
      assumeEffect.value = Math.max(-10, Math.min(20, Math.round(backendEffect.value * 10) / 10))
    }
    await nextTick()
    renderCausalChart()
    renderProjectionChart()
  } catch (error) {
    ElMessage.error(error.friendlyMessage || '加载因果稳健性失败')
  } finally {
    loading.value = false
  }
}

async function loadAllocation() {
  loading.value = true
  try {
    allocation.value = await getAllocation({
      capacityMinutes: capacityMinutes.value,
      visitMinutes: visitMinutes.value
    })
    recordAllocPoint(capacityMinutes.value, visitMinutes.value, allocation.value)
    await nextTick()
    renderAllocChart()
  } catch (error) {
    ElMessage.error(error.friendlyMessage || '加载分配方案失败')
  } finally {
    loading.value = false
  }
}

async function loadKnowledge() {
  if (!elderId.value) return
  loading.value = true
  try {
    knowledge.value = await getKnowledge(elderId.value)
  } catch (error) {
    ElMessage.error(error.friendlyMessage || '加载知识推理失败')
  } finally {
    loading.value = false
  }
}

async function loadElders() {
  try {
    const list = await getMyElders()
    elders.value = list || []
    if (!elderId.value && elders.value.length) {
      elderId.value = elders.value[0].id
      await loadKnowledge()
    }
  } catch (error) {
    // 老人列表失败不阻塞其他面板
    elders.value = []
  }
}

function switchTab(name) {
  if (name === 'causal') {
    if (!causal.value?.generatedAt) loadCausal()
    else nextTick(renderCausalChart)
  }
  if (name === 'allocation') {
    if (!allocation.value?.generatedAt) loadAllocation()
    else nextTick(renderAllocChart)
  }
  if (name === 'knowledge' && !knowledge.value?.generatedAt) loadKnowledge()
  if (name === 'projection') nextTick(renderProjectionChart)
}

// ---------------------------------------------------------------------------
// 图表
// ---------------------------------------------------------------------------
/**
 * 图表配色跟随深浅色切换。
 * 深色页面下原来的 #64748b 轴标签、浅色网格与白底 tooltip 几乎不可读，
 * 所以轴、网格、图例、标注线和 tooltip 都从同一份调色板取色。
 */
function chartTheme() {
  const dark = typeof document !== 'undefined' && document.body.classList.contains('ios-dark')
  if (dark) {
    return {
      axisLabel: 'rgba(235,235,245,.72)',
      axisLine: 'rgba(255,255,255,.18)',
      splitLine: 'rgba(255,255,255,.09)',
      name: 'rgba(235,235,245,.5)',
      legend: 'rgba(235,235,245,.85)',
      mark: 'rgba(235,235,245,.55)',
      main: '#2dd4bf',
      mainSoft: 'rgba(45,212,191,.45)',
      mainArea: 'rgba(45,212,191,.14)',
      alt: '#fbbf24',
      secondary: '#7dd3fc',
      baseline: '#94a3b8',
      danger: '#f87171',
      dangerSoft: 'rgba(248,113,113,.42)',
      tooltip: {
        backgroundColor: 'rgba(28,28,30,.96)',
        borderColor: 'rgba(255,255,255,.12)',
        textStyle: { color: '#f5f5f7' }
      }
    }
  }
  return {
    axisLabel: '#64748b',
    axisLine: '#e2e8f0',
    splitLine: 'rgba(15,23,42,.06)',
    name: '#94a3b8',
    legend: '#475569',
    mark: '#94a3b8',
    main: '#0d9488',
    mainSoft: 'rgba(13,148,136,.45)',
    mainArea: 'rgba(13,148,136,.10)',
    alt: '#f59e0b',
    secondary: '#38bdf8',
    baseline: '#94a3b8',
    danger: '#dc2626',
    dangerSoft: 'rgba(220,38,38,.40)',
    tooltip: {
      backgroundColor: 'rgba(255,255,255,.98)',
      borderColor: 'rgba(15,23,42,.12)',
      textStyle: { color: '#102724' }
    }
  }
}

function renderCausalChart() {
  if (!causalChartRef.value) return
  const points = causalSweep.value
  if (!points.length) return
  const c = chartTheme()
  if (!causalChart) causalChart = echarts.init(causalChartRef.value)
  // tab 隐藏时容器宽高为 0，init 出来的实例需要等容器可见后再校正
  if (causalChartRef.value.clientWidth > 0) causalChart.resize()
  causalChart.setOption(
    {
      grid: { left: 46, right: 52, top: 34, bottom: 28 },
      tooltip: {
        trigger: 'axis',
        ...c.tooltip,
        formatter: (items) => {
          const head = items[0]?.axisValue ?? ''
          return [head, ...items.map((item) => `${item.marker}${item.seriesName} ${item.value}`)].join('<br/>')
        }
      },
      legend: {
        data: ['净效应', 'E-value'],
        right: 0,
        top: 0,
        itemWidth: 10,
        itemHeight: 10,
        textStyle: { fontSize: 11, color: c.legend }
      },
      xAxis: {
        type: 'category',
        data: points.map((item) => `${item.windowDays}天`),
        axisLabel: { fontSize: 11, color: c.axisLabel },
        axisLine: { lineStyle: { color: c.axisLine } }
      },
      yAxis: [
        {
          type: 'value',
          name: '百分点',
          nameTextStyle: { fontSize: 10, color: c.name },
          axisLabel: { fontSize: 11, color: c.axisLabel },
          splitLine: { lineStyle: { color: c.splitLine } }
        },
        {
          type: 'value',
          name: 'E-value',
          nameTextStyle: { fontSize: 10, color: c.name },
          axisLabel: { fontSize: 11, color: c.axisLabel },
          splitLine: { show: false }
        }
      ],
      series: [
        {
          name: '净效应',
          type: 'line',
          smooth: true,
          symbolSize: 6,
          data: points.map((item) => item.effect),
          lineStyle: { width: 2, color: c.main },
          itemStyle: { color: c.main },
          markLine: {
            silent: true,
            symbol: 'none',
            label: { formatter: '当前', fontSize: 10, color: c.mark },
            lineStyle: { color: c.mark, type: 'dashed' },
            data: [{ xAxis: `${causalWindow.value}天` }]
          }
        },
        {
          name: 'E-value',
          type: 'line',
          yAxisIndex: 1,
          smooth: true,
          symbolSize: 6,
          data: points.map((item) => item.eValue),
          lineStyle: { width: 2, color: c.alt },
          itemStyle: { color: c.alt }
        }
      ]
    },
    true
  )
}

function renderAllocChart() {
  if (!allocChartRef.value) return
  const points = allocSweep.value
  if (!points.length) return
  const c = chartTheme()
  if (!allocChart) allocChart = echarts.init(allocChartRef.value)
  if (allocChartRef.value.clientWidth > 0) allocChart.resize()
  allocChart.setOption(
    {
      grid: { left: 46, right: 20, top: 34, bottom: 28 },
      tooltip: { trigger: 'axis', ...c.tooltip },
      legend: {
        data: ['最优方案', '按风险排序'],
        right: 0,
        top: 0,
        itemWidth: 10,
        itemHeight: 10,
        textStyle: { fontSize: 11, color: c.legend }
      },
      xAxis: {
        type: 'category',
        data: points.map((item) => `${item.capacity}`),
        name: '分钟',
        nameTextStyle: { fontSize: 10, color: c.name },
        axisLabel: { fontSize: 11, color: c.axisLabel },
        axisLine: { lineStyle: { color: c.axisLine } }
      },
      yAxis: {
        type: 'value',
        name: '总收益',
        nameTextStyle: { fontSize: 10, color: c.name },
        axisLabel: { fontSize: 11, color: c.axisLabel },
        splitLine: { lineStyle: { color: c.splitLine } }
      },
      series: [
        {
          name: '最优方案',
          type: 'line',
          smooth: true,
          symbolSize: 6,
          data: points.map((item) => item.optimal),
          lineStyle: { width: 2, color: c.main },
          itemStyle: { color: c.main },
          areaStyle: { color: c.mainArea },
          markLine: {
            silent: true,
            symbol: 'none',
            label: { formatter: '当前', fontSize: 10, color: c.mark },
            lineStyle: { color: c.mark, type: 'dashed' },
            data: [{ xAxis: `${capacityMinutes.value}` }]
          }
        },
        {
          name: '按风险排序',
          type: 'line',
          smooth: true,
          symbolSize: 6,
          data: points.map((item) => item.riskFirst),
          lineStyle: { width: 2, color: c.secondary, type: 'dashed' },
          itemStyle: { color: c.secondary }
        }
      ]
    },
    true
  )
}

function renderProjectionChart() {
  if (!projectionChartRef.value) return
  const rows = projection.value
  if (!rows.length) return
  const c = chartTheme()
  if (!projectionChart) projectionChart = echarts.init(projectionChartRef.value)
  if (projectionChartRef.value.clientWidth > 0) projectionChart.resize()
  projectionChart.setOption(
    {
      grid: { left: 46, right: 20, top: 34, bottom: 28 },
      tooltip: { trigger: 'axis', ...c.tooltip },
      legend: {
        data: ['维持现状', '乐观（+1 个标准误）', '推演', '悲观（−1 个标准误）'],
        right: 0,
        top: 0,
        itemWidth: 10,
        itemHeight: 10,
        textStyle: { fontSize: 11, color: c.legend }
      },
      xAxis: {
        type: 'category',
        data: rows.map((item) => `第${item.day}天`),
        axisLabel: { fontSize: 10, color: c.axisLabel, interval: 2 },
        axisLine: { lineStyle: { color: c.axisLine } }
      },
      yAxis: {
        type: 'value',
        name: '依从率 %',
        min: (value) => Math.max(0, Math.floor(value.min - 5)),
        max: (value) => Math.min(100, Math.ceil(value.max + 5)),
        nameTextStyle: { fontSize: 10, color: c.name },
        axisLabel: { fontSize: 11, color: c.axisLabel },
        splitLine: { lineStyle: { color: c.splitLine } }
      },
      series: [
        {
          name: '维持现状',
          type: 'line',
          symbol: 'none',
          data: rows.map((item) => item.none),
          lineStyle: { width: 2, color: c.baseline, type: 'dashed' }
        },
        {
          name: '乐观（+1 个标准误）',
          type: 'line',
          symbol: 'none',
          data: rows.map((item) => item.high),
          lineStyle: { width: 1, color: c.mainSoft },
          itemStyle: { color: c.main }
        },
        {
          name: '推演',
          type: 'line',
          smooth: true,
          symbolSize: 4,
          data: rows.map((item) => item.mid),
          lineStyle: { width: 2.5, color: c.main },
          itemStyle: { color: c.main },
          areaStyle: { color: c.mainArea }
        },
        {
          name: '悲观（−1 个标准误）',
          type: 'line',
          symbol: 'none',
          data: rows.map((item) => item.low),
          lineStyle: { width: 1, color: c.dangerSoft },
          itemStyle: { color: c.danger }
        }
      ]
    },
    true
  )
}

function handleResize() {
  causalChart?.resize()
  allocChart?.resize()
  projectionChart?.resize()
}

/** 切深浅色时 body 的 class 变化，三张图跟着换配色重画 */
function rerenderCharts() {
  renderCausalChart()
  renderAllocChart()
  renderProjectionChart()
}

let themeObserver = null

onMounted(async () => {
  await Promise.all([loadUncertainty(), loadCausal(), loadAllocation(), loadElders(), loadEffectBaseline()])
  window.addEventListener('resize', handleResize)
  themeObserver = new MutationObserver(rerenderCharts)
  themeObserver.observe(document.body, { attributes: true, attributeFilter: ['class'] })
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  themeObserver?.disconnect()
  if (causalTimer) clearTimeout(causalTimer)
  if (allocTimer) clearTimeout(allocTimer)
  causalChart?.dispose()
  allocChart?.dispose()
  projectionChart?.dispose()
})
</script>

<template>
  <div class="depth-page page">
    <header class="page-header">
      <div>
        <h2>决策深度</h2>
        <p class="sub">
          四个方法论层面的能力：说清有多确定、结论经不经得起质疑、资源怎么分最优、知识能不能推出来。
          参数都能拖——拖动后重新算的是后端，曲线记的是你自己走过的路径。
        </p>
      </div>
      <div class="header-actions">
        <el-select v-model="elderId" placeholder="选择老人" style="width: 140px" :disabled="!elders.length" @change="loadKnowledge">
          <el-option v-for="elder in elders" :key="elder.id" :label="elder.name" :value="elder.id" />
        </el-select>
        <el-button :loading="loading" @click="loadUncertainty(); loadCausal(); loadAllocation(); if (elderId) loadKnowledge()">
          刷新
        </el-button>
      </div>
    </header>

    <el-tabs v-model="tab" class="depth-tabs" @tab-change="switchTab">
      <el-tab-pane label="不确定性" name="uncertainty">
        <el-alert
          v-if="uncertainty.summary"
          :title="uncertainty.summary"
          type="info"
          :closable="false"
          show-icon
          class="summary"
        />
        <el-empty v-if="!uncertaintyRows.length" description="暂无可评估的老人" />
        <el-table
          v-else
          :data="uncertaintyRows"
          size="small"
          stripe
          class="clickable-table"
          @row-click="(row) => openDrawer('uncertainty', row)"
        >
          <el-table-column prop="elderName" label="老人" width="90">
            <template #default="{ row }">
              <span class="drill-link">{{ row.elderName }}</span>
            </template>
          </el-table-column>
          <el-table-column label="依从率区间" width="130">
            <template #default="{ row }">{{ pct(row.adherenceLower) }} ~ {{ pct(row.adherenceUpper) }}</template>
          </el-table-column>
          <el-table-column label="风险分区间" width="150">
            <template #default="{ row }">
              {{ num(row.lower, 0) }} ~ {{ num(row.upper, 0) }} · 点 {{ num(row.point, 0) }}
            </template>
          </el-table-column>
          <el-table-column label="证据" width="80">
            <template #default="{ row }">{{ row.known }} 剂</template>
          </el-table-column>
          <el-table-column prop="confidence" label="置信度" width="80" />
          <el-table-column label="结论" width="104">
            <template #default="{ row }">
              <el-tag :type="row.abstain ? 'warning' : 'success'" size="small">
                {{ row.abstain ? '建议弃权' : '可参考' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="说明" min-width="260">
            <template #default="{ row }">
              <div class="cell-text">{{ row.text }}</div>
              <div v-for="reason in row.reasons" :key="reason" class="reason">· {{ reason }}</div>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="100" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" size="small" @click.stop="openDrawer('uncertainty', row)">看明细</el-button>
            </template>
          </el-table-column>
        </el-table>
        <p v-if="uncertaintyRows.length" class="table-hint">
          点任意一行展开：这个区间是怎么来的、证据够不够、下一步该找谁。
        </p>
      </el-tab-pane>

      <el-tab-pane label="因果稳健性" name="causal">
        <div v-if="causal.available === false" class="unavailable">
          <el-alert :title="causal.note || '暂无可用的干预效应'" type="warning" :closable="false" show-icon />
          <div class="unavailable-body">
            <h4>算不出效应，缺的是对照样本，不是窗口</h4>
            <p class="cell-text">
              稳健性检验要拿「转成工单的预警」和「同期被忽略的预警」做对照。当前窗口内没有已处置的预警，
              所以无论窗口调到几天都算不出净效应——这里显示空，是诚实的结果，不是页面坏了。
            </p>
            <h4>要让它算出来，需要</h4>
            <ul class="unavailable-list">
              <li>近 42 天内有主动巡检预警被转成社区工单（干预组）</li>
              <li>同期还存在被忽略、但条件相近的预警（对照组）</li>
              <li>两组在干预前都有可用的服药记录，否则匹配不上</li>
            </ul>
            <el-button type="primary" plain size="small" @click="$router.push('/alerts')">去异常预警监控处置预警</el-button>
          </div>
        </div>
        <template v-else>
          <div class="tuner">
            <div class="tuner-head">
              <span class="tuner-label">前后观察窗口</span>
              <span class="tuner-value">{{ causalWindow }} 天</span>
            </div>
            <el-slider
              v-model="causalWindow"
              :min="7"
              :max="30"
              :step="1"
              :show-tooltip="false"
              @input="queueCausal(400)"
              @change="queueCausal(0)"
            />
            <p class="tuner-hint">
              窗口拉长，样本变多但会把更早的状态混进来。下面的曲线是你拖过的每一个窗口的真实结果——结论稳不稳，一眼能看出来。
            </p>
          </div>

          <div class="chart-card">
            <div class="chart-title">
              <span>窗口敏感性</span>
              <span class="chart-sub">{{ causalSweep.length }} 个窗口已试算</span>
            </div>
            <div ref="causalChartRef" class="chart-box" />
          </div>

          <el-alert
            v-if="causalSensitivity"
            :title="causalSensitivity"
            type="warning"
            :closable="false"
            show-icon
            class="summary"
          />

          <div class="metric-grid">
            <div class="metric-card">
              <span class="metric-label">干预净效应</span>
              <span class="metric-value">{{ num(causal.effect) }}<small> 个百分点</small></span>
              <span class="metric-hint">标准误 {{ num(causal.stdError, 2) }}</span>
            </div>
            <div class="metric-card">
              <span class="metric-label">E-value</span>
              <span class="metric-value">{{ num(causal.eValue, 2) }}</span>
              <span class="metric-hint">推翻结论所需的未观测混杂强度</span>
            </div>
            <div class="metric-card">
              <span class="metric-label">效应 / 标准误</span>
              <span class="metric-value">{{ num(causal.biasSe, 2) }}</span>
              <span class="metric-hint">低于 1.96 表示本身不显著</span>
            </div>
            <div class="metric-card">
              <span class="metric-label">结论强度</span>
              <span class="metric-value"><el-tag :type="verdict.type">{{ verdict.label }}</el-tag></span>
              <span class="metric-hint">结合 E-value 与显著性</span>
            </div>
          </div>
          <el-alert :title="causal.summary" type="success" :closable="false" show-icon class="summary" />
          <div v-if="causal.negativeControl" class="block">
            <h4>负对照检验</h4>
            <p class="cell-text">{{ causal.negativeControl.text }}</p>
          </div>
          <div v-if="causal.warnings?.length" class="block">
            <h4>口径提醒</h4>
            <p v-for="item in causal.warnings" :key="item" class="reason">· {{ item }}</p>
          </div>
        </template>
      </el-tab-pane>

      <el-tab-pane label="最优分配" name="allocation">
        <div v-if="allocation.available === false" class="unavailable">
          <el-alert :title="allocation.note || '暂无分配方案'" type="info" :closable="false" show-icon />
          <div class="unavailable-body">
            <h4>为什么算不出方案</h4>
            <p class="cell-text">
              分配要先有「谁值得先上门」的收益估计。名单只收「窗口内既有应服、又有服药结果」的老人：
              只有应服没有结果，分不清是没吃还是没确认，排进名单只会挤掉真正需要的人。
            </p>
            <h4>补齐这两件事就会有方案</h4>
            <ul class="unavailable-list">
              <li>老人有启用中的用药计划（否则没有应服剂次）</li>
              <li>窗口内有已确认或已标记漏服的记录（否则算不出依从缺口）</li>
            </ul>
            <el-button type="primary" plain size="small" @click="$router.push('/records')">去补服药确认</el-button>
          </div>
        </div>
        <template v-else>
          <div class="tuner-grid">
            <div class="tuner">
              <div class="tuner-head">
                <span class="tuner-label">本周可用人力</span>
                <span class="tuner-value">{{ capacityMinutes }} 分钟</span>
              </div>
              <el-slider
                v-model="capacityMinutes"
                :min="60"
                :max="720"
                :step="30"
                :show-tooltip="false"
                @input="queueAllocation(400)"
                @change="queueAllocation(0)"
              />
            </div>
            <div class="tuner">
              <div class="tuner-head">
                <span class="tuner-label">单次上门时长</span>
                <span class="tuner-value">{{ visitMinutes }} 分钟</span>
              </div>
              <el-slider
                v-model="visitMinutes"
                :min="10"
                :max="60"
                :step="5"
                :show-tooltip="false"
                @input="queueAllocation(400)"
                @change="queueAllocation(0)"
              />
            </div>
          </div>
          <p class="tuner-hint">
            人力变了，最优方案就会换人。拖动看总收益曲线怎么走——曲线由后端每次重新求解，前端不自己算。
          </p>

          <div class="chart-card">
            <div class="chart-title">
              <span>人力—收益曲线</span>
              <span class="chart-sub">{{ allocSweep.length }} 个配置已试算</span>
            </div>
            <div ref="allocChartRef" class="chart-box" />
          </div>

          <el-alert v-if="allocSensitivity" :title="allocSensitivity" type="info" :closable="false" show-icon class="summary" />

          <div class="metric-grid">
            <div class="metric-card">
              <span class="metric-label">按风险排序</span>
              <span class="metric-value">{{ num(allocation.riskFirst?.totalGain) }}</span>
              <span class="metric-hint">覆盖 {{ allocation.riskFirst?.count || 0 }} 位</span>
            </div>
            <div class="metric-card highlight">
              <span class="metric-label">按总收益最优</span>
              <span class="metric-value">{{ num(allocation.optimal?.totalGain) }}</span>
              <span class="metric-hint">覆盖 {{ allocation.optimal?.count || 0 }} 位</span>
            </div>
            <div class="metric-card">
              <span class="metric-label">收益提升</span>
              <span class="metric-value">{{ num(lift) }}<small>%</small></span>
              <span class="metric-hint">相对"按风险"方案</span>
            </div>
            <div class="metric-card">
              <span class="metric-label">容量</span>
              <span class="metric-value">{{ allocation.capacitySlots }}<small> 人次</small></span>
              <span class="metric-hint">{{ allocation.capacityMinutes }} 分钟 / 每人 {{ allocation.visitMinutes }} 分钟</span>
            </div>
          </div>
          <el-alert :title="allocation.text" type="info" :closable="false" show-icon class="summary" />
          <el-table
            :data="optimalItems"
            size="small"
            stripe
            class="clickable-table"
            @row-click="(row) => openDrawer('allocation', row)"
          >
            <el-table-column prop="elderName" label="老人" width="100">
              <template #default="{ row }">
                <span class="drill-link">{{ row.elderName }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="gain" label="预期收益" width="100" />
            <el-table-column prop="riskScore" label="风险分" width="90" />
            <el-table-column prop="cost" label="占用分钟" width="100" />
            <el-table-column prop="efficiency" label="收益/分钟" width="110" />
            <el-table-column label="操作" min-width="180">
              <template #default="{ row }">
                <el-button link type="primary" size="small" @click.stop="dispatchWorkOrder(row)">转随访工单</el-button>
                <el-button link type="primary" size="small" @click.stop="remindElder(row)">发提醒</el-button>
              </template>
            </el-table-column>
          </el-table>
          <p class="table-hint">这张表能直接行动：点名字看依据，右侧按钮把「该联系谁」变成真的联系。</p>
        </template>
      </el-tab-pane>

      <el-tab-pane label="知识推理" name="knowledge">
        <el-empty v-if="!elderId" description="请先绑定老人" />
        <el-empty v-else-if="knowledge.available === false" :description="knowledge.note || '暂无可推理的药物'" />
        <template v-else>
          <el-alert
            :title="knowledge.summary"
            :type="knowledge.riskLevel === 'high' ? 'error' : 'info'"
            :closable="false"
            show-icon
            class="summary"
          />
          <div class="block">
            <h4>在服药物</h4>
            <el-tag v-for="name in knowledge.medicines" :key="name" class="drug-tag" type="info">{{ name }}</el-tag>
          </div>
          <div class="block">
            <h4>冲突与风险</h4>
            <el-empty v-if="!knowledgeConflicts.length" description="知识库范围内未发现冲突" />
            <div
              v-for="(item, index) in knowledgeConflicts"
              :key="index"
              class="conflict clickable"
              @click="
                openDrawer('knowledge', {
                  ...item,
                  elderId,
                  elderName: elders.find((elder) => elder.id === elderId)?.name || '当前老人'
                })
              "
            >
              <div class="conflict-head">
                <el-tag :type="levelMap[item.level] || 'info'" size="small">{{ levelText[item.level] || item.level }}</el-tag>
                <strong>{{ item.title }}</strong>
                <span class="drill-link">看明细 →</span>
              </div>
              <p class="cell-text">{{ item.detail }}</p>
              <p v-if="item.path?.length" class="path">
                {{ item.path.map((step) => `${step.from} → ${step.to}`).join('；') }}
              </p>
            </div>
          </div>
          <div v-if="knowledgePaths.length" class="block">
            <h4>多跳推理路径（前 12 条）</h4>
            <p v-for="(step, index) in knowledgePaths" :key="index" class="path">
              {{ step.from }} —{{ step.relation }}→ {{ step.to }}（第 {{ step.depth }} 跳）
            </p>
          </div>
          <el-alert :title="knowledge.note" type="warning" :closable="false" class="summary" />
        </template>
      </el-tab-pane>

      <el-tab-pane label="策略推演" name="projection">
        <el-empty v-if="baselineRate == null" description="还没有可用的本期依从率基线，无法推演" />
        <template v-else>
          <div class="tuner">
            <div class="tuner-head">
              <span class="tuner-label">假设净效应</span>
              <span class="tuner-value">{{ num(assumeEffect) }} 个百分点</span>
            </div>
            <el-slider
              v-model="assumeEffect"
              :min="-10"
              :max="20"
              :step="0.5"
              :show-tooltip="false"
              @input="onAssumeInput"
            />
            <p class="tuner-hint">
              默认值是后端算出的干预净效应 {{ num(backendEffect) }} 个百分点。拖动它，看不同假设下 14 天后的差别。
            </p>
          </div>

          <div class="chart-card">
            <div class="chart-title">
              <span>未来 14 天依从率推演</span>
              <span class="chart-sub">基线 {{ baselineRate }}%（本期实测）</span>
            </div>
            <div ref="projectionChartRef" class="chart-box tall" />
          </div>

          <el-alert :title="projectionSummary" type="success" :closable="false" show-icon class="summary" />
          <div class="disclaimer">
            推演口径：基线取本期实测依从率，增量取上面假设的净效应，假设干预第 1 天起效、第 7 天铺满，上下两条线为 ±1 个标准误。
            这是把已有效应量外推出来的比较，不是模型对这位老人的预测，也不能替代医嘱。
          </div>
        </template>
      </el-tab-pane>
    </el-tabs>

    <el-drawer v-model="drawer.visible" :title="drawer.title" size="420px" @close="closeDrawer">
      <div v-if="drawer.row" class="drawer-body">
        <div class="drawer-facts">
          <div v-for="fact in drawerFacts" :key="fact.label" class="drawer-fact">
            <span class="fact-label">{{ fact.label }}</span>
            <span class="fact-value">{{ fact.value }}</span>
          </div>
        </div>
        <div v-if="drawer.row.text" class="drawer-block">
          <h4>结论</h4>
          <p class="cell-text">{{ drawer.row.text }}</p>
        </div>
        <div v-if="drawer.row.reasons?.length" class="drawer-block">
          <h4>依据</h4>
          <p v-for="reason in drawer.row.reasons" :key="reason" class="reason">· {{ reason }}</p>
        </div>
        <div v-if="drawer.row.detail" class="drawer-block">
          <h4>说明</h4>
          <p class="cell-text">{{ drawer.row.detail }}</p>
        </div>
        <div class="drawer-actions">
          <el-button type="primary" @click="dispatchWorkOrder(drawer.row)">转随访工单</el-button>
          <el-button @click="remindElder(drawer.row)">发提醒给老人</el-button>
        </div>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.depth-page {
  padding-bottom: 32px;
}
.header-actions {
  display: flex;
  gap: 10px;
  align-items: center;
}
.depth-tabs {
  margin-top: 8px;
}
.summary {
  margin: 10px 0 16px;
}
.metric-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}
.metric-card {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 14px 16px;
  border: 1px solid rgba(15, 23, 42, 0.08);
  border-radius: 12px;
  background: #ffffff;
}
.metric-card.highlight {
  border-color: rgba(13, 148, 136, 0.35);
  background: #f0fdfa;
}
.metric-label {
  font-size: 12px;
  color: #64748b;
}
.metric-value {
  font-size: 24px;
  font-weight: 600;
  color: #0f172a;
}
.metric-value small {
  font-size: 12px;
  font-weight: 400;
  color: #64748b;
}
.metric-hint {
  font-size: 12px;
  color: #94a3b8;
  line-height: 1.5;
}
.block {
  margin-bottom: 18px;
}
.block h4 {
  margin: 0 0 8px;
  font-size: 14px;
  font-weight: 500;
  color: #334155;
}
.cell-text {
  font-size: 13px;
  line-height: 1.6;
  color: #475569;
  margin: 0;
}
.reason {
  font-size: 12px;
  line-height: 1.6;
  color: #94a3b8;
}
.drug-tag {
  margin: 0 8px 8px 0;
}
.conflict {
  padding: 10px 12px;
  border-left: 3px solid #e2e8f0;
  margin-bottom: 10px;
  background: #f8fafc;
  border-radius: 0 8px 8px 0;
}
.conflict.clickable {
  cursor: pointer;
  transition: border-color 0.18s ease, background 0.18s ease;
}
.conflict.clickable:hover {
  border-left-color: #0d9488;
  background: #f0fdfa;
}
.conflict-head {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-bottom: 6px;
  font-size: 13px;
  color: #0f172a;
}
.path {
  margin: 6px 0 0;
  font-size: 12px;
  color: #0f766e;
  line-height: 1.6;
  word-break: break-all;
}

/* 参数沙盘 */
.unavailable {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.unavailable-body {
  padding: 14px 16px;
  border: 1px solid rgba(15, 23, 42, 0.08);
  border-radius: 12px;
  background: #ffffff;
}
.unavailable-body h4 {
  margin: 0 0 6px;
  font-size: 13px;
  font-weight: 500;
  color: #334155;
}
.unavailable-body h4:not(:first-child) {
  margin-top: 14px;
}
.unavailable-body .el-button {
  margin-top: 4px;
}
.unavailable-list {
  margin: 0 0 14px;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.9;
  color: #64748b;
}
.tuner,
.chart-card {
  padding: 14px 16px;
  border: 1px solid rgba(15, 23, 42, 0.08);
  border-radius: 12px;
  background: #ffffff;
  margin-bottom: 12px;
}
.tuner-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}
.tuner-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 2px;
}
.tuner-label {
  font-size: 13px;
  font-weight: 500;
  color: #334155;
}
.tuner-value {
  font-size: 15px;
  font-weight: 600;
  color: #0d9488;
  font-variant-numeric: tabular-nums;
}
.tuner-hint {
  margin: 2px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: #94a3b8;
}
.chart-title {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 6px;
  font-size: 13px;
  font-weight: 500;
  color: #334155;
}
.chart-sub {
  font-size: 11px;
  font-weight: 400;
  color: #94a3b8;
  font-variant-numeric: tabular-nums;
}
.chart-box {
  width: 100%;
  height: 220px;
}
.chart-box.tall {
  height: 280px;
}
.disclaimer {
  padding: 10px 12px;
  border-radius: 8px;
  background: #f8fafc;
  border: 1px dashed #cbd5e1;
  font-size: 12px;
  line-height: 1.7;
  color: #64748b;
}

/* 下钻 */
.clickable-table :deep(tbody tr) {
  cursor: pointer;
}
.drill-link {
  color: #0d9488;
  font-weight: 500;
}
.table-hint {
  margin: 8px 0 0;
  font-size: 12px;
  color: #94a3b8;
}
.drawer-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.drawer-facts {
  display: flex;
  flex-direction: column;
  border: 1px solid rgba(15, 23, 42, 0.08);
  border-radius: 10px;
  overflow: hidden;
}
.drawer-fact {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 9px 12px;
  font-size: 13px;
  border-bottom: 1px solid rgba(15, 23, 42, 0.06);
}
.drawer-fact:last-child {
  border-bottom: none;
}
.fact-label {
  color: #64748b;
  flex: none;
}
.fact-value {
  color: #0f172a;
  text-align: right;
  font-variant-numeric: tabular-nums;
}
.drawer-block h4 {
  margin: 0 0 6px;
  font-size: 13px;
  font-weight: 500;
  color: #334155;
}
.drawer-actions {
  display: flex;
  gap: 10px;
  padding-top: 4px;
}
@media (max-width: 768px) {
  .metric-grid {
    grid-template-columns: 1fr 1fr;
  }
  .tuner-grid {
    grid-template-columns: 1fr;
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
.depth-tabs { margin-top: 12px; }
.metric-grid { gap: 14px; }

/* 指标卡：暖白卡面 + 大圆角，重点卡用主色柔光 */
.metric-card {
  padding: 16px 18px;
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm);
}
.metric-card.highlight {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  background: linear-gradient(135deg, var(--page-accent-soft, rgba(15, 118, 110, 0.1)), var(--app-surface, #fffdf8) 70%);
}
.metric-label { font-size: 11.5px; letter-spacing: 0.01em; color: var(--app-text-muted, #8a9a94); }
.metric-value {
  font-size: 28px;
  font-weight: 750;
  letter-spacing: -0.03em;
  font-variant-numeric: tabular-nums;
  color: var(--app-text, #102724);
}
.metric-value small { font-size: 12px; color: var(--app-text-muted, #8a9a94); }
.metric-hint { font-size: 11.5px; line-height: 1.6; color: var(--app-text-muted, #8a9a94); }

/* 分组标题：加重字重，下方加 1px 分隔线 */
.block h4,
.unavailable-body h4,
.drawer-block h4 {
  padding-bottom: 8px;
  margin-bottom: 10px;
  font-size: 14px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--app-text, #102724);
  border-bottom: 1px solid var(--app-border);
}
.cell-text { font-size: 13px; line-height: 1.7; color: var(--app-text-sub, #4d605b); }
.reason { font-size: 12px; line-height: 1.7; color: var(--app-text-muted, #8a9a94); }

/* 冲突卡片：块状浅底，主色只在左缘 */
.conflict {
  padding: 12px 14px;
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border);
  border-left: 3px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  border-radius: var(--app-radius-md, 14px);
}
.conflict.clickable:hover {
  border-left-color: var(--page-accent, #0f766e);
  background: var(--app-surface, #fffdf8);
  box-shadow: var(--app-shadow-sm);
}
.conflict-head { font-size: 13px; color: var(--app-text, #102724); }
.conflict-head strong { font-weight: 700; }
.path { font-size: 12px; line-height: 1.7; color: var(--app-primary, #0f766e); }

/* 沙盘：调参器与图表面板统一卡面 */
.tuner,
.chart-card,
.unavailable-body {
  padding: 16px 18px;
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm);
}
.tuner-label { font-size: 12.5px; color: var(--app-text-sub, #4d605b); }
.tuner-value { font-size: 15px; font-weight: 750; letter-spacing: -0.02em; color: var(--app-primary, #0f766e); }
.tuner-hint { font-size: 11.5px; line-height: 1.7; color: var(--app-text-muted, #8a9a94); }
.chart-title {
  padding-bottom: 10px;
  margin-bottom: 8px;
  font-size: 14.5px;
  font-weight: 700;
  letter-spacing: -0.015em;
  color: var(--app-text, #102724);
  border-bottom: 1px solid var(--app-border);
}
.chart-sub { font-size: 11px; font-weight: 600; color: var(--app-text-muted, #8a9a94); }
.chart-box {
  background: var(--app-surface-2, #faf7ef);
  border-radius: var(--app-radius-md, 14px);
  box-shadow: inset 0 0 0 1px var(--app-border);
}
.disclaimer {
  padding: 12px 14px;
  background: var(--app-surface-2, #faf7ef);
  border: 1px dashed var(--app-border-strong);
  border-radius: var(--app-radius-md, 14px);
  font-size: 12px;
  line-height: 1.7;
  color: var(--app-text-muted, #8a9a94);
}
.drill-link { color: var(--page-accent, #0f766e); font-weight: 600; }
.table-hint { font-size: 12px; line-height: 1.7; color: var(--app-text-muted, #8a9a94); }

/* 下钻抽屉 */
.drawer-facts { border: 1px solid var(--app-border); border-radius: var(--app-radius-md, 14px); }
.drawer-fact { border-bottom: 1px solid var(--app-border); }
.fact-label { color: var(--app-text-muted, #8a9a94); }
.fact-value { color: var(--app-text, #102724); font-weight: 600; }
</style>

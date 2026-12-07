<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import echarts from '../utils/echarts'
import { getBigBoard } from '../api/statistics'
import { useEventStream } from '../composables/useEventStream'

const router = useRouter()

/**
 * 图表统一配色：
 * 以品牌青绿为主色，天蓝作为信息色，琥珀 / 玫红只用于风险提示，
 * 三个图表共享同一套色板，避免蓝橙撞色与高饱和杂色。
 */
const PALETTE = {
  primary: '#2dd4bf',
  primaryLight: '#5eead4',
  sky: '#38bdf8',
  amber: '#fbbf24',
  orange: '#fb923c',
  rose: '#fb7185'
}

/* 大屏统一深色图表口径：深墨青底上，轴与网格用低透明浅色，提示框反过来做成深色卡片 */
const CHART_INK = {
  tooltipBg: 'rgba(8, 37, 33, 0.96)',
  tooltipBorder: 'rgba(94, 234, 212, 0.28)',
  tooltipText: '#eafffb',
  axisLabel: 'rgba(233, 255, 249, 0.55)',
  axisLabelStrong: 'rgba(233, 255, 249, 0.72)',
  axisLine: 'rgba(255, 255, 255, 0.16)',
  splitLine: 'rgba(255, 255, 255, 0.07)',
  panelInk: '#0a2b27',
  tooltipShadow: 'box-shadow: 0 18px 44px -18px rgba(0, 0, 0, 0.7); border-radius: 12px;'
}

const board = ref(null)
const loading = ref(true)
const failed = ref(false)
const clock = ref('')

const trendRef = ref(null)
const distRef = ref(null)
const rankRef = ref(null)
let trendChart = null
let distChart = null
let rankChart = null

let pollTimer = null
let clockTimer = null
// SSE 触发刷新去抖：多次事件合并为一次请求
let refreshTimer = null
// 排行当前展示的数据（与图表 y 轴顺序一致，用于下钻）
let rankItems = []
// KPI 数字滚动
const rollValues = ref([0, 0, 0, 0, 0, 0])
let rollFrame = null

const summary = computed(() => board.value?.summary || {})
const events = computed(() => board.value?.events || [])

/** 顶部 KPI 卡：compare 为环比值，goodWhenUp 表示数值上升是否为好事 */
const kpis = computed(() => {
  const cmp = summary.value.compare || {}
  return [
    { label: '绑定老人', value: summary.value.elders ?? 0, unit: '位', tone: 'cyan' },
    { label: '今日应服药', value: summary.value.todayDue ?? 0, unit: '次', tone: 'cyan' },
    {
      label: '今日已服药',
      value: summary.value.todayTaken ?? 0,
      unit: '次',
      tone: 'teal',
      compare: cmp.todayTakenDelta,
      compareLabel: '较昨日',
      goodWhenUp: true
    },
    {
      label: '7 日依从率',
      // 后端无证据时返回 null：这里补 0 会把「没有确认记录」说成「依从率 0%」
      value: summary.value.rate7d == null ? '—' : summary.value.rate7d,
      unit: summary.value.rate7d == null ? '' : '%',
      tone: 'teal',
      compare: cmp.rate7dDelta,
      compareLabel: '较上周',
      compareSuffix: 'pp',
      goodWhenUp: true
    },
    {
      label: '7 日严重漏服',
      value: summary.value.severe7d ?? 0,
      unit: '次',
      tone: 'red',
      compare: cmp.severe7dDelta,
      compareLabel: '较上周',
      goodWhenUp: false
    },
    {
      label: '待处理呼救',
      value: summary.value.pendingSos ?? 0,
      unit: '条',
      tone: 'amber',
      compare: cmp.pendingSosDelta,
      compareLabel: '较昨日新增',
      goodWhenUp: false
    }
  ]
})

function hasCompare(item) {
  return item.compare !== undefined && item.compare !== null
}

/** 环比文案：↑/↓ + 差值，0 显示持平 */
function deltaText(item) {
  if (!hasCompare(item)) return ''
  const diff = Number(item.compare)
  if (!diff) return `${item.compareLabel} 持平`
  return `${item.compareLabel} ${diff > 0 ? '↑' : '↓'} ${Math.abs(diff)}${item.compareSuffix || ''}`
}

/** 环比颜色：变好为绿、变差为红 */
function deltaClass(item) {
  if (!hasCompare(item) || !Number(item.compare)) return 'flat'
  return Number(item.compare) > 0 === item.goodWhenUp ? 'good' : 'bad'
}

function updateClock() {
  const now = new Date()
  const pad = (n) => String(n).padStart(2, '0')
  clock.value = `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())} ${pad(
    now.getHours()
  )}:${pad(now.getMinutes())}:${pad(now.getSeconds())}`
}

function shortTime(value) {
  if (!value) return '--:--:--'
  const text = String(value)
  return text.length >= 19 ? text.slice(11, 19) : text
}

/** KPI 数字滚动：从旧值缓动到新值 */
function rollTo(targets) {
  if (rollFrame) cancelAnimationFrame(rollFrame)
  const from = rollValues.value.slice()
  const start = performance.now()
  const duration = 900
  const step = (now) => {
    const progress = Math.min(1, (now - start) / duration)
    const eased = 1 - Math.pow(1 - progress, 3)
    rollValues.value = targets.map((target, index) => {
      const origin = from[index] ?? 0
      return Math.round(origin + (target - origin) * eased)
    })
    if (progress < 1) rollFrame = requestAnimationFrame(step)
  }
  rollFrame = requestAnimationFrame(step)
}

function renderTrend() {
  if (!trendRef.value) return
  if (!trendChart) trendChart = echarts.init(trendRef.value)
  const list = board.value?.trend || []
  trendChart.setOption(
    {
      grid: { left: 46, right: 22, top: 34, bottom: 30 },
      tooltip: {
        trigger: 'axis',
        backgroundColor: CHART_INK.tooltipBg,
        borderColor: CHART_INK.tooltipBorder,
        borderWidth: 1,
        textStyle: { color: CHART_INK.tooltipText },
        extraCssText: CHART_INK.tooltipShadow
      },
      xAxis: {
        type: 'category',
        data: list.map((item) => item.date),
        axisLine: { lineStyle: { color: CHART_INK.axisLine } },
        axisTick: { show: false },
        axisLabel: { color: CHART_INK.axisLabel }
      },
      yAxis: {
        type: 'value',
        min: 0,
        max: 100,
        axisLabel: { color: CHART_INK.axisLabel, formatter: '{value}%' },
        splitLine: { lineStyle: { color: CHART_INK.splitLine } }
      },
      series: [
        {
          type: 'line',
          smooth: true,
          data: list.map((item) => item.rate),
          symbolSize: 9,
          lineStyle: { width: 3, color: PALETTE.primary },
          itemStyle: { color: PALETTE.primary, borderColor: CHART_INK.panelInk, borderWidth: 2 },
          areaStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: 'rgba(45, 212, 191, 0.34)' },
              { offset: 1, color: 'rgba(45, 212, 191, 0)' }
            ])
          },
          label: { show: true, color: '#7ff0de', fontWeight: 600, formatter: '{c}%' }
        }
      ]
    },
    true
  )
  trendChart.resize()
}

function renderDist() {
  if (!distRef.value) return
  if (!distChart) distChart = echarts.init(distRef.value)
  const colors = {
    已按时: PALETTE.primary,
    待确认: PALETTE.sky,
    需关注: PALETTE.amber,
    疑似漏服: PALETTE.orange,
    严重漏服: PALETTE.rose
  }
  const list = board.value?.statusDist || []
  const total = list.reduce((sum, item) => sum + (Number(item.value) || 0), 0)
  const valueMap = Object.fromEntries(list.map((item) => [item.name, item.value]))
  distChart.setOption(
    {
      tooltip: {
        trigger: 'item',
        backgroundColor: CHART_INK.tooltipBg,
        borderColor: CHART_INK.tooltipBorder,
        borderWidth: 1,
        textStyle: { color: CHART_INK.tooltipText },
        extraCssText: CHART_INK.tooltipShadow
      },
      legend: {
        bottom: 0,
        icon: 'circle',
        itemWidth: 8,
        itemHeight: 8,
        itemGap: 9,
        textStyle: { color: 'rgba(233, 255, 249, 0.62)', fontSize: 11 },
        formatter: (name) => `${name} ${valueMap[name] ?? 0}`
      },
      /* 圆环中心放总数：比把五个标签堆在环外更克制，也更适合远看 */
      title: {
        text: String(total),
        subtext: '今日用药',
        left: 'center',
        top: '35%',
        textAlign: 'center',
        textStyle: { color: '#f2fffb', fontSize: 26, fontWeight: 700, lineHeight: 30 },
        subtextStyle: { color: 'rgba(233, 255, 249, 0.5)', fontSize: 11 }
      },
      series: [
        {
          type: 'pie',
          radius: ['50%', '72%'],
          center: ['50%', '44%'],
          avoidLabelOverlap: true,
          itemStyle: { borderColor: CHART_INK.panelInk, borderWidth: 3 },
          label: { show: false },
          labelLine: { show: false },
          emphasis: {
            label: { show: true, color: 'rgba(233, 255, 249, 0.9)', formatter: '{b}\n{c}' }
          },
          data: list.map((item) => ({
            name: item.name,
            value: item.value,
            itemStyle: { color: colors[item.name] || '#94a3b8' }
          }))
        }
      ]
    },
    true
  )
  distChart.resize()
}

function renderRank() {
  if (!rankRef.value) return
  if (!rankChart) rankChart = echarts.init(rankRef.value)
  const list = (board.value?.ranking || []).slice().reverse()
  rankItems = list
  rankChart.setOption(
    {
      grid: { left: 76, right: 52, top: 20, bottom: 26 },
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'shadow' },
        backgroundColor: CHART_INK.tooltipBg,
        borderColor: CHART_INK.tooltipBorder,
        borderWidth: 1,
        textStyle: { color: CHART_INK.tooltipText },
        extraCssText: CHART_INK.tooltipShadow
      },
      xAxis: {
        type: 'value',
        minInterval: 1,
        axisLabel: { color: CHART_INK.axisLabel },
        splitLine: { lineStyle: { color: CHART_INK.splitLine } }
      },
      yAxis: {
        type: 'category',
        data: list.map((item) => item.elderName),
        axisLine: { lineStyle: { color: CHART_INK.axisLine } },
        axisTick: { show: false },
        axisLabel: { color: CHART_INK.axisLabelStrong }
      },
      series: [
        {
          type: 'bar',
          data: list.map((item) => item.missed),
          barWidth: 14,
          itemStyle: {
            borderRadius: [0, 7, 7, 0],
            color: new echarts.graphic.LinearGradient(0, 0, 1, 0, [
              { offset: 0, color: PALETTE.primaryLight },
              { offset: 1, color: PALETTE.amber }
            ])
          },
          label: { show: true, position: 'right', color: '#fcd34d', formatter: '{c} 次' }
        }
      ]
    },
    true
  )
  rankChart.resize()
  rankChart.off('click')
  rankChart.on('click', (params) => {
    const item = rankItems[params.dataIndex]
    if (!item?.elderId) return
    router.push({
      path: '/records',
      query: { elderId: item.elderId, status: 7, name: item.elderName }
    })
  })
}

function renderCharts() {
  renderTrend()
  renderDist()
  renderRank()
}

async function load(silent = false) {
  if (!silent) loading.value = true
  try {
    board.value = await getBigBoard(silent)
    failed.value = false
    rollTo(kpis.value.map((item) => Number(item.value) || 0))
    await nextTick()
    renderCharts()
  } catch (error) {
    if (!silent) failed.value = true
  } finally {
    if (!silent) loading.value = false
  }
}

function handleResize() {
  trendChart?.resize()
  distChart?.resize()
  rankChart?.resize()
}

function back() {
  router.push('/dashboard')
}

/** 页面不可见时暂停轮询，回到大屏立即刷新一次 */
function handleVisibility() {
  if (!document.hidden) load(true)
}

// SSE：呼救 / 用药状态变化时去抖刷新，5 秒轮询降级为 30 秒兜底
useEventStream(() => {
  if (refreshTimer) return
  refreshTimer = window.setTimeout(() => {
    refreshTimer = null
    if (!document.hidden) load(true)
  }, 600)
})

onMounted(() => {
  updateClock()
  load()
  clockTimer = window.setInterval(updateClock, 1000)
  pollTimer = window.setInterval(() => {
    if (!document.hidden) load(true)
  }, 30000)
  window.addEventListener('resize', handleResize)
  document.addEventListener('visibilitychange', handleVisibility)
})

onBeforeUnmount(() => {
  if (clockTimer) window.clearInterval(clockTimer)
  if (pollTimer) window.clearInterval(pollTimer)
  if (refreshTimer) window.clearTimeout(refreshTimer)
  if (rollFrame) cancelAnimationFrame(rollFrame)
  window.removeEventListener('resize', handleResize)
  document.removeEventListener('visibilitychange', handleVisibility)
  trendChart?.dispose()
  distChart?.dispose()
  rankChart?.dispose()
  trendChart = null
  distChart = null
  rankChart = null
})
</script>

<template>
  <div class="screen">
    <header class="screen-header">
      <div class="title-wrap">
        <span class="brand-mark">药</span>
        <div class="title-text">
          <h1>灵犀守护 · 全人群健康照护与用药安全态势驾驶舱</h1>
          <p class="title-sub">多模态 AI 主动照护 · 居家 / 社区 / 机构全场景实时监测</p>
        </div>
        <span class="title-tag">Huawei Cloud ICT</span>
      </div>
      <div class="header-right">
        <span class="clock">{{ clock }}</span>
        <button type="button" class="exit-btn" @click="back">返回看板</button>
      </div>
    </header>

    <main v-loading="loading" class="screen-body">
      <el-alert
        v-if="failed"
        class="screen-alert"
        type="error"
        :closable="false"
        show-icon
        title="大屏数据加载失败，请确认后端 8080 已启动"
      />

      <section class="kpi-grid">
        <div
          v-for="(item, index) in kpis"
          :key="item.label"
          class="kpi-card"
          :class="item.tone"
        >
          <div class="kpi-label">{{ item.label }}</div>
          <div class="kpi-value">
            {{ rollValues[index] ?? 0 }}<span class="kpi-unit">{{ item.unit }}</span>
          </div>
          <div v-if="hasCompare(item)" class="kpi-delta" :class="deltaClass(item)">
            {{ deltaText(item) }}
          </div>
        </div>
      </section>

      <section class="panel-grid">
        <div class="panel">
          <div class="panel-title">近 7 天用药依从率</div>
          <div ref="trendRef" class="chart"></div>
        </div>
        <div class="panel">
          <div class="panel-title">近 7 天用药状态分布</div>
          <div ref="distRef" class="chart"></div>
        </div>
        <div class="panel">
          <div class="panel-title">
            近 14 天漏服排行
            <span class="panel-hint">点击柱子查看该老人漏服记录</span>
          </div>
          <div ref="rankRef" class="chart chart-clickable"></div>
        </div>
      </section>

      <section class="panel event-panel">
        <div class="panel-title">
          实时呼救与响应
          <span class="live-tag">LIVE · 实时推送</span>
        </div>
        <div v-if="events.length" class="event-list">
          <div v-for="item in events" :key="item.id" class="event-item">
            <span class="event-dot" :class="{ danger: item.status === 0 }"></span>
            <span class="event-name">{{ item.elderlyName || '老人' }}</span>
            <span class="event-type">{{ item.eventType || 'SOS' }}</span>
            <span class="event-level" :class="{ escalated: item.notifyLevel >= 2 }">
              {{ item.notifyLevel >= 2 ? '已升级第二联系人' : '家属已通知' }}
            </span>
            <span class="event-time">{{ shortTime(item.createTime) }}</span>
            <span class="event-status" :class="item.status === 0 ? 'pending' : 'done'">
              {{ item.status === 0 ? '待处理' : '已处理' }}
            </span>
          </div>
        </div>
        <div v-else class="app-empty screen-empty">
          <span class="app-empty__icon">✓</span>
          <span>暂无呼救事件，一切正常</span>
        </div>
      </section>
    </main>
  </div>
</template>

<style scoped>
.screen {
  position: relative;
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  color: #eafffb;
  background:
    radial-gradient(1100px 520px at 8% -14%, rgba(45, 212, 191, 0.2), transparent 62%),
    radial-gradient(900px 460px at 96% -12%, rgba(56, 189, 248, 0.14), transparent 60%),
    radial-gradient(900px 520px at 50% 120%, rgba(217, 154, 78, 0.1), transparent 62%),
    linear-gradient(180deg, #082e2a 0%, #06231f 48%, #041815 100%);
}

/* 指挥中心网格：只在顶部与边缘若隐若现，给深色底一点结构感 */
.screen::before {
  content: '';
  position: fixed;
  inset: 0;
  z-index: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(94, 234, 212, 0.06) 1px, transparent 1px),
    linear-gradient(90deg, rgba(94, 234, 212, 0.06) 1px, transparent 1px);
  background-size: 52px 52px;
  -webkit-mask-image: radial-gradient(120% 80% at 50% -10%, #000 10%, transparent 72%);
  mask-image: radial-gradient(120% 80% at 50% -10%, #000 10%, transparent 72%);
}

.screen > * {
  position: relative;
  z-index: 1;
}

.screen-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 18px 34px;
  background: rgba(8, 37, 33, 0.55);
  border-bottom: 1px solid rgba(94, 234, 212, 0.14);
  backdrop-filter: blur(16px);
}

.title-wrap {
  display: flex;
  align-items: center;
  gap: 15px;
}

.brand-mark {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  border-radius: 14px;
  font-size: 20px;
  font-weight: 700;
  color: #05332d;
  background: linear-gradient(145deg, #b8ffee 0%, #6ee7d4 48%, #3dd6bf 100%);
  box-shadow:
    0 12px 26px -10px rgba(61, 214, 191, 0.7),
    inset 0 1px 0 rgba(255, 255, 255, 0.7);
}

.title-wrap h1 {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  letter-spacing: 0.06em;
  color: #f2fffb;
}

.title-sub {
  margin: 5px 0 0;
  font-size: 12px;
  letter-spacing: 0.16em;
  color: rgba(198, 240, 230, 0.55);
}

.title-tag {
  padding: 4px 11px;
  font-size: 10.5px;
  letter-spacing: 0.12em;
  color: #7ff0de;
  background: rgba(61, 214, 191, 0.1);
  border: 1px solid rgba(94, 234, 212, 0.26);
  border-radius: 999px;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 16px;
}

.clock {
  font-size: 14px;
  letter-spacing: 0.12em;
  color: rgba(233, 255, 249, 0.7);
  font-variant-numeric: tabular-nums;
}

.exit-btn {
  padding: 8px 18px;
  font-size: 13px;
  color: #d8fff6;
  background: rgba(255, 255, 255, 0.06);
  border: 1px solid rgba(94, 234, 212, 0.24);
  border-radius: 10px;
  cursor: pointer;
  transition: all 0.2s ease;
}

.exit-btn:hover {
  color: #ffffff;
  background: rgba(61, 214, 191, 0.14);
  border-color: rgba(94, 234, 212, 0.4);
  box-shadow: 0 8px 20px -12px rgba(61, 214, 191, 0.8);
}

.screen-body {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 22px 34px 30px;
}

.screen-alert {
  border-radius: 12px;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 16px;
}

.kpi-card {
  --kpi-accent: #38bdf8;
  position: relative;
  padding: 18px 20px;
  border-radius: 18px;
  background: rgba(255, 255, 255, 0.035);
  border: 1px solid rgba(94, 234, 212, 0.14);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.04);
  backdrop-filter: blur(10px);
  overflow: hidden;
  transition:
    transform 0.2s ease,
    box-shadow 0.2s ease,
    border-color 0.2s ease;
}

.kpi-card:hover {
  transform: translateY(-3px);
  border-color: rgba(94, 234, 212, 0.3);
  box-shadow: 0 22px 44px -26px rgba(0, 0, 0, 0.8);
}

.kpi-card::after {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  width: 4px;
  height: 100%;
  background: var(--kpi-accent);
  opacity: 0.9;
  box-shadow: 0 0 18px var(--kpi-accent);
}

.kpi-card.teal {
  --kpi-accent: #2dd4bf;
}

.kpi-card.red {
  --kpi-accent: #fb7185;
}

.kpi-card.amber {
  --kpi-accent: #fbbf24;
}

.kpi-label {
  font-size: 12px;
  letter-spacing: 0.08em;
  color: rgba(233, 255, 249, 0.55);
}

.kpi-value {
  margin-top: 9px;
  font-size: 32px;
  font-weight: 750;
  letter-spacing: -1px;
  color: #f2fffb;
  font-variant-numeric: tabular-nums;
  line-height: 1;
}

.kpi-unit {
  margin-left: 5px;
  font-size: 12px;
  font-weight: 400;
  color: rgba(233, 255, 249, 0.5);
}

.kpi-delta {
  margin-top: 9px;
  font-size: 12px;
  font-weight: 500;
  color: rgba(233, 255, 249, 0.42);
}

.kpi-delta.good {
  color: #5eead4;
}

.kpi-delta.bad {
  color: #fb7185;
}

.panel-grid {
  display: grid;
  grid-template-columns: 1.15fr 1fr 1fr;
  gap: 16px;
  flex: 1 1 auto;
  min-height: 330px;
}

.panel {
  position: relative;
  display: flex;
  flex-direction: column;
  padding: 18px;
  border-radius: 18px;
  background: rgba(255, 255, 255, 0.03);
  border: 1px solid rgba(94, 234, 212, 0.12);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.035);
  backdrop-filter: blur(10px);
  min-height: 0;
  transition: border-color 0.25s ease, box-shadow 0.25s ease;
}

.panel:hover {
  border-color: rgba(94, 234, 212, 0.22);
  box-shadow: 0 26px 52px -34px rgba(0, 0, 0, 0.85);
}

/* 顶部渐变细线：轻量强调，替代原来的深色流光边框 */
.panel::before {
  content: '';
  position: absolute;
  left: 20px;
  right: 20px;
  top: 0;
  height: 3px;
  border-radius: 0 0 4px 4px;
  background: linear-gradient(90deg, #2dd4bf, #38bdf8 70%, transparent);
  opacity: 0.7;
  pointer-events: none;
}

.panel > * {
  position: relative;
  z-index: 1;
}

.panel-title {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 15px;
  font-weight: 650;
  letter-spacing: 0.04em;
  color: #eafffb;
}

.panel-title::before {
  content: '';
  width: 4px;
  height: 14px;
  border-radius: 2px;
  background: linear-gradient(180deg, #5eead4, #38bdf8);
}

.live-tag {
  margin-left: auto;
  padding: 3px 9px;
  font-size: 10px;
  letter-spacing: 0.1em;
  color: #7ff0de;
  background: rgba(61, 214, 191, 0.1);
  border: 1px solid rgba(94, 234, 212, 0.24);
  border-radius: 999px;
}

.chart {
  flex: 1;
  width: 100%;
  min-height: 260px;
}

.event-panel {
  flex: 0 0 auto;
  min-height: 200px;
}

.event-list {
  margin-top: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  overflow-y: auto;
}

.event-item {
  display: grid;
  grid-template-columns: 14px 120px 90px 170px 100px 1fr;
  align-items: center;
  padding: 11px 14px;
  font-size: 13px;
  color: rgba(233, 255, 249, 0.68);
  border-radius: 11px;
  background: rgba(255, 255, 255, 0.025);
  border: 1px solid rgba(94, 234, 212, 0.1);
}

.event-item:nth-child(odd) {
  background: rgba(255, 255, 255, 0.055);
  border-color: rgba(94, 234, 212, 0.14);
}

.event-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #2dd4bf;
  box-shadow: 0 0 10px rgba(45, 212, 191, 0.7);
}

.event-dot.danger {
  background: #fb7185;
  box-shadow: 0 0 12px rgba(251, 113, 133, 0.8);
  animation: blink 1.1s ease-in-out infinite;
}

@keyframes blink {
  50% {
    opacity: 0.3;
  }
}

.event-name {
  font-weight: 650;
  color: #f2fffb;
}

.event-type {
  color: #7dd3fc;
}

.event-level {
  color: rgba(233, 255, 249, 0.5);
}

.event-level.escalated {
  color: #fb7185;
}

.event-time {
  color: rgba(233, 255, 249, 0.45);
  font-variant-numeric: tabular-nums;
}

.event-status {
  justify-self: end;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
}

.event-status.pending {
  color: #fecdd3;
  background: rgba(251, 113, 133, 0.12);
  border: 1px solid rgba(251, 113, 133, 0.34);
}

.event-status.done {
  color: #99f6e4;
  background: rgba(45, 212, 191, 0.12);
  border: 1px solid rgba(94, 234, 212, 0.28);
}

.screen-empty {
  flex: 1;
  color: rgba(233, 255, 249, 0.5);
}

.screen-empty .app-empty__icon {
  color: #7ff0de;
  background: rgba(61, 214, 191, 0.12);
}

.panel-hint {
  margin-left: 10px;
  font-size: 12px;
  font-weight: 400;
  color: rgba(233, 255, 249, 0.42);
}

.chart-clickable {
  cursor: pointer;
}

/* 1920 及以上：放大字号与间距 */
@media (min-width: 1680px) {
  .screen-header {
    padding: 24px 44px 16px;
  }

  .title-wrap h1 {
    font-size: 30px;
  }

  .screen-body {
    padding: 0 44px 30px;
    gap: 18px;
  }

  .kpi-card {
    padding: 18px 20px;
  }

  .kpi-value {
    font-size: 38px;
  }

  .panel-grid {
    min-height: 380px;
  }

  .chart {
    min-height: 300px;
  }

  .panel-title {
    font-size: 17px;
  }
}

/* 2560 超宽大屏：整体等比放大，避免中间留白过多、字号偏小 */
@media (min-width: 2200px) {
  .screen-header {
    padding: 30px 64px 20px;
  }

  .title-wrap h1 {
    font-size: clamp(30px, 1.6vw, 44px);
  }

  .title-sub {
    font-size: clamp(13px, 0.7vw, 18px);
  }

  .clock {
    font-size: clamp(16px, 0.85vw, 22px);
  }

  .screen-body {
    padding: 0 64px 40px;
    gap: 24px;
  }

  .kpi-card {
    padding: 24px 28px;
  }

  .kpi-value {
    font-size: clamp(38px, 2vw, 56px);
  }

  .kpi-label {
    font-size: clamp(14px, 0.7vw, 18px);
  }

  .panel-grid {
    min-height: 460px;
  }

  .chart {
    min-height: 380px;
  }

  .panel-title {
    font-size: clamp(17px, 0.85vw, 22px);
  }

  .event-item {
    font-size: clamp(14px, 0.7vw, 18px);
  }
}

/* 1366 / 1440 笔记本：压缩留白，保证一屏可见 */
@media (max-width: 1500px) {
  .screen-header {
    padding: 14px 20px 10px;
  }

  .title-wrap h1 {
    font-size: 20px;
    letter-spacing: 2px;
  }

  .screen-body {
    padding: 0 20px 16px;
    gap: 10px;
  }

  .kpi-grid {
    gap: 10px;
  }

  .kpi-card {
    padding: 12px 14px;
  }

  .kpi-value {
    margin-top: 6px;
    font-size: 26px;
  }

  .panel-grid {
    gap: 10px;
    min-height: 290px;
  }

  .chart {
    min-height: 220px;
  }

  .event-panel {
    min-height: 160px;
  }

  .event-item {
    grid-template-columns: 14px 90px 70px 1fr 90px 80px;
  }
}

@media (max-height: 800px) {
  .panel-grid {
    min-height: 250px;
  }

  .chart {
    min-height: 190px;
  }

  .event-panel {
    min-height: 140px;
  }
}

@media (max-width: 1180px) {
  .kpi-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .panel-grid {
    grid-template-columns: 1fr;
  }
}
</style>

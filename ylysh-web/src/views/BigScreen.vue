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
  primary: '#0d9488',
  primaryLight: '#2dd4bf',
  sky: '#38bdf8',
  amber: '#fbbf24',
  orange: '#fb923c',
  rose: '#fb7185'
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
      value: summary.value.rate7d ?? 0,
      unit: '%',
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
        backgroundColor: '#ffffff',
        borderColor: '#e5edf2',
        borderWidth: 1,
        textStyle: { color: '#334155' },
        extraCssText: 'box-shadow: 0 8px 24px rgba(16, 48, 44, 0.12); border-radius: 10px;'
      },
      xAxis: {
        type: 'category',
        data: list.map((item) => item.date),
        axisLine: { lineStyle: { color: '#dfe8ed' } },
        axisTick: { show: false },
        axisLabel: { color: '#8a99a3' }
      },
      yAxis: {
        type: 'value',
        min: 0,
        max: 100,
        axisLabel: { color: '#8a99a3', formatter: '{value}%' },
        splitLine: { lineStyle: { color: '#eef4f7' } }
      },
      series: [
        {
          type: 'line',
          smooth: true,
          data: list.map((item) => item.rate),
          symbolSize: 9,
          lineStyle: { width: 3, color: PALETTE.primary },
          itemStyle: { color: PALETTE.primary, borderColor: '#ffffff', borderWidth: 2 },
          areaStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: 'rgba(13, 148, 136, 0.26)' },
              { offset: 1, color: 'rgba(13, 148, 136, 0)' }
            ])
          },
          label: { show: true, color: '#0f766e', fontWeight: 600, formatter: '{c}%' }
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
  distChart.setOption(
    {
      tooltip: {
        trigger: 'item',
        backgroundColor: '#ffffff',
        borderColor: '#e5edf2',
        borderWidth: 1,
        textStyle: { color: '#334155' },
        extraCssText: 'box-shadow: 0 8px 24px rgba(16, 48, 44, 0.12); border-radius: 10px;'
      },
      legend: {
        bottom: 0,
        icon: 'circle',
        itemWidth: 9,
        itemHeight: 9,
        textStyle: { color: '#6b7c86', fontSize: 12 }
      },
      series: [
        {
          type: 'pie',
          radius: ['52%', '74%'],
          center: ['50%', '45%'],
          avoidLabelOverlap: true,
          itemStyle: { borderColor: '#ffffff', borderWidth: 3 },
          label: { color: '#475569', formatter: '{b}\n{c}' },
          labelLine: { lineStyle: { color: '#cfdde4' } },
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
        backgroundColor: '#ffffff',
        borderColor: '#e5edf2',
        borderWidth: 1,
        textStyle: { color: '#334155' },
        extraCssText: 'box-shadow: 0 8px 24px rgba(16, 48, 44, 0.12); border-radius: 10px;'
      },
      xAxis: {
        type: 'value',
        minInterval: 1,
        axisLabel: { color: '#8a99a3' },
        splitLine: { lineStyle: { color: '#eef4f7' } }
      },
      yAxis: {
        type: 'category',
        data: list.map((item) => item.elderName),
        axisLine: { lineStyle: { color: '#dfe8ed' } },
        axisTick: { show: false },
        axisLabel: { color: '#52616a' }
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
          label: { show: true, position: 'right', color: '#a16207', formatter: '{c} 次' }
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
          <h1>银铃药守 · 智慧用药数据驾驶舱</h1>
          <p class="title-sub">智慧养老用药安全 · 实时数据监测</p>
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
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  color: var(--app-text);
  background:
    radial-gradient(900px 420px at 6% -10%, rgba(13, 148, 136, 0.1), transparent 62%),
    radial-gradient(820px 380px at 96% -8%, rgba(56, 189, 248, 0.12), transparent 60%),
    linear-gradient(180deg, #f6faf9 0%, #eef4f6 100%);
}

.screen-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 30px;
  background: rgba(255, 255, 255, 0.78);
  border-bottom: 1px solid var(--app-border);
  backdrop-filter: blur(10px);
}

.title-wrap {
  display: flex;
  align-items: center;
  gap: 14px;
}

.brand-mark {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 42px;
  height: 42px;
  border-radius: 12px;
  font-size: 20px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #14b8a6, #0ea5e9);
  box-shadow: 0 6px 16px rgba(13, 148, 136, 0.26);
}

.title-wrap h1 {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  letter-spacing: 1px;
  color: var(--app-text);
}

.title-sub {
  margin: 4px 0 0;
  font-size: 12px;
  letter-spacing: 1px;
  color: var(--app-text-muted);
}

.title-tag {
  padding: 4px 10px;
  font-size: 11px;
  letter-spacing: 1px;
  color: #0f766e;
  background: var(--app-primary-soft);
  border: 1px solid #cceae4;
  border-radius: 999px;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 16px;
}

.clock {
  font-size: 14px;
  letter-spacing: 1px;
  color: var(--app-text-sub);
  font-variant-numeric: tabular-nums;
}

.exit-btn {
  padding: 8px 18px;
  font-size: 13px;
  color: #0f766e;
  background: #ffffff;
  border: 1px solid #cfe6e2;
  border-radius: 9px;
  cursor: pointer;
  transition: all 0.2s ease;
}

.exit-btn:hover {
  background: var(--app-primary-soft);
  border-color: #9fd8cf;
  box-shadow: 0 4px 12px rgba(13, 148, 136, 0.12);
}

.screen-body {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 20px 30px 26px;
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
  --kpi-accent: #0ea5e9;
  position: relative;
  padding: 16px 18px;
  border-radius: 16px;
  background: #ffffff;
  border: 1px solid var(--app-border);
  box-shadow: var(--app-shadow-sm);
  overflow: hidden;
  transition:
    transform 0.2s ease,
    box-shadow 0.2s ease;
}

.kpi-card:hover {
  transform: translateY(-2px);
  box-shadow: var(--app-shadow-md);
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
}

.kpi-card.teal {
  --kpi-accent: #0d9488;
}

.kpi-card.red {
  --kpi-accent: #ef4444;
}

.kpi-card.amber {
  --kpi-accent: #f59e0b;
}

.kpi-label {
  font-size: 12px;
  letter-spacing: 0.5px;
  color: #7b8a93;
}

.kpi-value {
  margin-top: 8px;
  font-size: 30px;
  font-weight: 700;
  color: var(--app-text);
  font-variant-numeric: tabular-nums;
  line-height: 1;
}

.kpi-unit {
  margin-left: 5px;
  font-size: 12px;
  font-weight: 400;
  color: var(--app-text-muted);
}

.kpi-delta {
  margin-top: 8px;
  font-size: 12px;
  font-weight: 500;
  color: #8a99a3;
}

.kpi-delta.good {
  color: #0d9488;
}

.kpi-delta.bad {
  color: #e11d48;
}

.panel-grid {
  display: grid;
  grid-template-columns: 1.15fr 1fr 1fr;
  gap: 16px;
  min-height: 330px;
}

.panel {
  position: relative;
  display: flex;
  flex-direction: column;
  padding: 18px;
  border-radius: 16px;
  background: #ffffff;
  border: 1px solid var(--app-border);
  box-shadow: var(--app-shadow-sm);
  min-height: 0;
  transition: box-shadow 0.25s ease;
}

.panel:hover {
  box-shadow: var(--app-shadow-md);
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
  background: linear-gradient(90deg, #14b8a6, #38bdf8 70%, transparent);
  opacity: 0.75;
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
  font-weight: 600;
  letter-spacing: 0.5px;
  color: var(--app-text);
}

.panel-title::before {
  content: '';
  width: 4px;
  height: 14px;
  border-radius: 2px;
  background: linear-gradient(180deg, #14b8a6, #38bdf8);
}

.live-tag {
  margin-left: auto;
  padding: 3px 9px;
  font-size: 10px;
  letter-spacing: 1px;
  color: #0f766e;
  background: var(--app-primary-soft);
  border: 1px solid #cceae4;
  border-radius: 999px;
}

.chart {
  flex: 1;
  width: 100%;
  min-height: 260px;
}

.event-panel {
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
  padding: 10px 14px;
  font-size: 13px;
  color: var(--app-text-sub);
  border-radius: 10px;
  background: #f8fbfc;
  border: 1px solid #eef4f6;
}

.event-item:nth-child(odd) {
  background: #ffffff;
  border-color: var(--app-border);
}

.event-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #14b8a6;
}

.event-dot.danger {
  background: #ef4444;
  box-shadow: 0 0 10px rgba(239, 68, 68, 0.65);
  animation: blink 1.1s ease-in-out infinite;
}

@keyframes blink {
  50% {
    opacity: 0.3;
  }
}

.event-name {
  font-weight: 600;
  color: var(--app-text);
}

.event-type {
  color: #0e7490;
}

.event-level {
  color: #64748b;
}

.event-level.escalated {
  color: #dc2626;
}

.event-time {
  color: var(--app-text-muted);
  font-variant-numeric: tabular-nums;
}

.event-status {
  justify-self: end;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
}

.event-status.pending {
  color: #b91c1c;
  background: #fef2f2;
  border: 1px solid #fecaca;
}

.event-status.done {
  color: #0f766e;
  background: #ecfdf5;
  border: 1px solid #a7f3d0;
}

.screen-empty {
  flex: 1;
  color: var(--app-text-muted);
}

.screen-empty .app-empty__icon {
  color: #0f766e;
  background: var(--app-primary-soft);
}

.panel-hint {
  margin-left: 10px;
  font-size: 12px;
  font-weight: 400;
  color: var(--app-text-muted);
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

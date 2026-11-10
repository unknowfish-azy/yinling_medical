<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import echarts from '../utils/echarts'
import { getEffectReport } from '../api/statistics'

const report = ref(null)
const loading = ref(false)
const monthlyRef = ref(null)
const compareRef = ref(null)
let monthlyChart = null
let compareChart = null

const current = computed(() => report.value?.period?.current || {})
const previous = computed(() => report.value?.period?.previous || {})
const delta = computed(() => report.value?.delta || {})
const rangeText = computed(() => {
  const period = report.value?.period
  if (!period) return ''
  return `本周期 ${period.currentRange} ／ 对比期 ${period.previousRange}`
})

const kpis = computed(() => [
  {
    label: '用药依从率',
    value: current.value.adherence ?? 0,
    suffix: '%',
    delta: delta.value.adherence ?? 0,
    deltaSuffix: ' 个百分点',
    higherBetter: true,
    color: '#0d9488'
  },
  {
    label: '漏服次数',
    value: current.value.missed ?? 0,
    suffix: ' 次',
    delta: delta.value.missed ?? 0,
    deltaSuffix: ' 次',
    higherBetter: false,
    color: '#dc2626'
  },
  {
    label: '紧急呼救',
    value: current.value.sos ?? 0,
    suffix: ' 次',
    delta: delta.value.sos ?? 0,
    deltaSuffix: ' 次',
    higherBetter: false,
    color: '#ea580c'
  },
  {
    label: '平均响应时长',
    value: current.value.avgResponseMinutes ?? 0,
    suffix: ' 分钟',
    delta: delta.value.avgResponseMinutes ?? 0,
    deltaSuffix: ' 分钟',
    higherBetter: false,
    color: '#2563eb'
  }
])

const rows = computed(() => [
  { name: '用药依从率', current: `${current.value.adherence ?? 0}%`, previous: `${previous.value.adherence ?? 0}%`, delta: delta.value.adherence },
  { name: '漏服次数', current: `${current.value.missed ?? 0} 次`, previous: `${previous.value.missed ?? 0} 次`, delta: delta.value.missed },
  { name: '需关注记录', current: `${current.value.alert ?? 0} 条`, previous: `${previous.value.alert ?? 0} 条` },
  { name: '紧急呼救次数', current: `${current.value.sos ?? 0} 次`, previous: `${previous.value.sos ?? 0} 次`, delta: delta.value.sos },
  { name: '呼救处置率', current: `${current.value.interventionRate ?? 0}%`, previous: `${previous.value.interventionRate ?? 0}%`, delta: delta.value.interventionRate },
  { name: '平均响应时长', current: `${current.value.avgResponseMinutes ?? 0} 分钟`, previous: `${previous.value.avgResponseMinutes ?? 0} 分钟`, delta: delta.value.avgResponseMinutes },
  { name: '社区工单完成率', current: `${current.value.workOrderCompletionRate ?? 0}%`, previous: `${previous.value.workOrderCompletionRate ?? 0}%`, delta: delta.value.workOrderCompletionRate },
  { name: '工单数量', current: `${current.value.workOrders ?? 0} 单`, previous: `${previous.value.workOrders ?? 0} 单` }
])

function isImproved(item) {
  if (typeof item.delta !== 'number' || item.delta === 0) return null
  if (item.higherBetter) return item.delta > 0
  return item.delta < 0
}

function deltaText(item) {
  if (typeof item.delta !== 'number') return '—'
  if (item.delta === 0) return '持平'
  const sign = item.delta > 0 ? '+' : ''
  return `${sign}${item.delta}${item.deltaSuffix}`
}

async function load() {
  loading.value = true
  try {
    report.value = await getEffectReport()
    await nextTick()
    renderCharts()
  } catch {
    // 拦截器已提示
  } finally {
    loading.value = false
  }
}

function renderCharts() {
  const monthly = report.value?.monthly || []
  if (monthlyRef.value) {
    if (!monthlyChart) monthlyChart = echarts.init(monthlyRef.value)
    monthlyChart.setOption({
      grid: { left: 42, right: 42, top: 38, bottom: 28 },
      tooltip: { trigger: 'axis' },
      legend: { data: ['依从率', '漏服次数'], top: 0, textStyle: { fontSize: 11 } },
      xAxis: { type: 'category', data: monthly.map((item) => item.month) },
      yAxis: [
        { type: 'value', max: 100, name: '依从率 %', axisLabel: { formatter: '{value}%' }, splitLine: { lineStyle: { color: '#f1f5f9' } } },
        { type: 'value', name: '漏服', minInterval: 1, splitLine: { show: false } }
      ],
      series: [
        {
          name: '依从率',
          type: 'line',
          smooth: true,
          symbolSize: 7,
          data: monthly.map((item) => item.adherence),
          itemStyle: { color: '#0d9488' },
          areaStyle: { color: 'rgba(13,148,136,0.1)' }
        },
        {
          name: '漏服次数',
          type: 'bar',
          yAxisIndex: 1,
          barWidth: 16,
          data: monthly.map((item) => item.missed),
          itemStyle: { color: '#f59e0b', borderRadius: [4, 4, 0, 0] }
        }
      ]
    })
  }

  if (compareRef.value) {
    if (!compareChart) compareChart = echarts.init(compareRef.value)
    compareChart.setOption({
      grid: { left: 42, right: 16, top: 38, bottom: 28 },
      tooltip: { trigger: 'axis' },
      legend: { data: ['本周期', '上一周期'], top: 0, textStyle: { fontSize: 11 } },
      xAxis: {
        type: 'category',
        data: ['用药依从率', '呼救处置率', '工单完成率'],
        axisLabel: { fontSize: 11 }
      },
      yAxis: { type: 'value', max: 100, axisLabel: { formatter: '{value}%' }, splitLine: { lineStyle: { color: '#f1f5f9' } } },
      series: [
        {
          name: '本周期',
          type: 'bar',
          barWidth: 22,
          data: [current.value.adherence, current.value.interventionRate, current.value.workOrderCompletionRate],
          itemStyle: { color: '#0d9488', borderRadius: [4, 4, 0, 0] }
        },
        {
          name: '上一周期',
          type: 'bar',
          barWidth: 22,
          data: [previous.value.adherence, previous.value.interventionRate, previous.value.workOrderCompletionRate],
          itemStyle: { color: '#cbd5e1', borderRadius: [4, 4, 0, 0] }
        }
      ]
    })
  }
}

function exportCsv() {
  if (!report.value) {
    ElMessage.warning('暂无可导出的数据')
    return
  }
  const lines = [
    ['指标', '本周期', '上一周期'],
    ...rows.value.map((row) => [row.name, row.current, row.previous])
  ]
  const csv = lines.map((line) => line.map((cell) => `"${String(cell).replace(/"/g, '""')}"`).join(',')).join('\r\n')
  const blob = new Blob([`\ufeff${csv}`], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `银铃药守效果评估_${new Date().toISOString().slice(0, 10)}.csv`
  link.click()
  URL.revokeObjectURL(url)
}

function handleResize() {
  monthlyChart?.resize()
  compareChart?.resize()
}

onMounted(() => {
  load()
  window.addEventListener('resize', handleResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  if (monthlyChart) monthlyChart.dispose()
  if (compareChart) compareChart.dispose()
})
</script>

<template>
  <div class="effect page" v-loading="loading">
    <div class="page-header">
      <div>
        <h2>效果评估中心</h2>
        <p class="sub">{{ rangeText || '对比近 30 天与上一个 30 天的用药依从、漏服与社区干预效果' }}</p>
      </div>
      <div class="head-actions">
        <el-button size="small" plain @click="load">刷新数据</el-button>
        <el-button size="small" type="primary" plain @click="exportCsv">导出 CSV</el-button>
      </div>
    </div>

    <section class="kpi-grid">
      <div v-for="item in kpis" :key="item.label" class="kpi-card">
        <div class="kpi-label">{{ item.label }}</div>
        <div class="kpi-value" :style="{ color: item.color }">
          {{ item.value }}<span class="kpi-suffix">{{ item.suffix }}</span>
        </div>
        <div
          class="kpi-delta"
          :class="{ good: isImproved(item) === true, bad: isImproved(item) === false }"
        >
          {{ deltaText(item) }} 较上一周期
        </div>
      </div>
    </section>

    <section class="chart-grid">
      <div class="panel">
        <div class="panel-title">近 6 个月效果趋势</div>
        <div ref="monthlyRef" class="chart"></div>
      </div>
      <div class="panel">
        <div class="panel-title">本周期 vs 上一周期</div>
        <div ref="compareRef" class="chart"></div>
      </div>
    </section>

    <section class="bottom-grid">
      <div class="panel">
        <div class="panel-title">指标对比明细</div>
        <el-table :data="rows" size="small" empty-text="暂无数据">
          <el-table-column prop="name" label="指标" min-width="130" />
          <el-table-column prop="current" label="本周期" width="110" />
          <el-table-column prop="previous" label="上一周期" width="110" />
        </el-table>
      </div>

      <div class="panel">
        <div class="panel-title">结论摘要</div>
        <ul class="highlights">
          <li v-for="(line, index) in report?.highlights || []" :key="index">
            <span class="bullet"></span>
            <span>{{ line }}</span>
          </li>
        </ul>
        <div class="generated">数据生成时间：{{ report?.generatedAt || '—' }}</div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.effect {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.head-actions {
  display: flex;
  gap: 8px;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.kpi-card {
  position: relative;
  overflow: hidden;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
  padding: 16px 18px;
  transition: box-shadow var(--app-transition), transform var(--app-transition),
    border-color var(--app-transition);
}

.kpi-card::after {
  content: '';
  position: absolute;
  top: -40px;
  right: -40px;
  width: 110px;
  height: 110px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(13, 148, 136, 0.08), transparent 70%);
  pointer-events: none;
}

.kpi-card:hover {
  transform: translateY(-2px);
  border-color: var(--app-border-strong);
  box-shadow: var(--app-shadow-md);
}

.kpi-label {
  font-size: 12px;
  color: #8a9199;
}

.kpi-value {
  margin-top: 6px;
  font-size: 27px;
  font-weight: 700;
  line-height: 1.15;
}

.kpi-suffix {
  margin-left: 3px;
  font-size: 12px;
  font-weight: 400;
  color: #8a9199;
}

.kpi-delta {
  margin-top: 5px;
  font-size: 12px;
  color: #8a9199;
}

.kpi-delta.good {
  color: #0d9488;
}

.kpi-delta.bad {
  color: #dc2626;
}

.chart-grid,
.bottom-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 16px;
}

.panel {
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
  padding: 16px 18px;
  transition: box-shadow var(--app-transition), border-color var(--app-transition);
}

.panel:hover {
  border-color: var(--app-border-strong);
  box-shadow: var(--app-shadow-md);
}

.panel-title {
  font-size: 14px;
  font-weight: 600;
  color: #1e293b;
  margin-bottom: 8px;
}

.chart {
  height: 260px;
}

.highlights {
  list-style: none;
  margin: 5px 0 0;
  padding: 0;
}

.highlights li {
  display: flex;
  gap: 9px;
  padding: 8px 0;
  font-size: 13px;
  color: #334155;
  line-height: 1.55;
  border-bottom: 1px dashed #f1f5f9;
}

.bullet {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #0d9488;
  margin-top: 7px;
  flex-shrink: 0;
}

.generated {
  margin-top: 12px;
  font-size: 11px;
  color: #9aa5b1;
}

@media (max-width: 1100px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .chart-grid,
  .bottom-grid {
    grid-template-columns: 1fr;
  }
}
</style>

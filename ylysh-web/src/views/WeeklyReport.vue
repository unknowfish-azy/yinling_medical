<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import echarts from '../utils/echarts'
import { getWeeklyReport } from '../api/report'
import { getElders } from '../utils/auth'

const elders = ref(getElders())
const elderId = ref(elders.value[0]?.id ?? null)
const report = ref(null)
const loading = ref(false)
const trendRef = ref(null)
let trendChart = null

const stats = computed(() => report.value?.stats || {})
const risk = computed(() => report.value?.risk)
const riskLevelColor = computed(() => risk.value?.levelColor || '#0d9488')
const explainItems = computed(() =>
  [...(risk.value?.explain || [])].sort(
    (a, b) => Number(b.contribution) - Number(a.contribution)
  )
)

async function load() {
  loading.value = true
  try {
    report.value = await getWeeklyReport(elderId.value)
    await nextTick()
    renderTrend()
  } catch (error) {
    ElMessage.error(error?.message || '周报加载失败')
  } finally {
    loading.value = false
  }
}

/** 近 7 天确认/漏服柱状 + 依从率折线 */
function renderTrend() {
  if (!trendRef.value || !report.value) return
  if (!trendChart) trendChart = echarts.init(trendRef.value)
  const points = report.value.daily || []
  trendChart.setOption(
    {
      grid: { left: 10, right: 12, top: 28, bottom: 6, containLabel: true },
      legend: { data: ['已确认', '漏服', '依从率'], top: 0, itemWidth: 12, itemHeight: 8, textStyle: { fontSize: 11 } },
      tooltip: { trigger: 'axis' },
      xAxis: {
        type: 'category',
        data: points.map((point) => point.date),
        axisTick: { show: false },
        axisLine: { lineStyle: { color: '#e5e7eb' } },
        axisLabel: { fontSize: 11, color: '#6b7280' }
      },
      yAxis: [
        {
          type: 'value',
          minInterval: 1,
          axisLabel: { fontSize: 10, color: '#9ca3af' },
          splitLine: { lineStyle: { color: '#f1f5f9' } }
        },
        {
          type: 'value',
          min: 0,
          max: 100,
          axisLabel: { formatter: '{value}%', fontSize: 10, color: '#9ca3af' },
          splitLine: { show: false }
        }
      ],
      series: [
        { name: '已确认', type: 'bar', barWidth: 10, itemStyle: { color: '#0d9488', borderRadius: [3, 3, 0, 0] }, data: points.map((p) => p.confirmed) },
        { name: '漏服', type: 'bar', barWidth: 10, itemStyle: { color: '#f87171', borderRadius: [3, 3, 0, 0] }, data: points.map((p) => p.missed) },
        { name: '依从率', type: 'line', yAxisIndex: 1, smooth: true, symbolSize: 4, lineStyle: { color: '#f59e0b', width: 2 }, itemStyle: { color: '#f59e0b' }, data: points.map((p) => p.rate) }
      ]
    },
    true
  )
  trendChart.resize()
}

function printReport() {
  window.print()
}

function onResize() {
  trendChart?.resize()
}

watch(elderId, load)

onMounted(() => {
  load()
  window.addEventListener('resize', onResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  trendChart?.dispose()
  trendChart = null
})
</script>

<template>
  <div class="report-page page">
    <div class="report-toolbar page-header no-print">
      <div>
        <h2>健康周报</h2>
        <p class="sub">聚合近 7 天用药记录、AI 风险解读与社区干预，可打印或导出 PDF。</p>
      </div>
      <div class="toolbar-actions">
        <el-select v-model="elderId" placeholder="选择老人" style="width: 150px" :disabled="!elders.length">
          <el-option v-for="elder in elders" :key="elder.id" :label="elder.name" :value="elder.id" />
        </el-select>
        <el-button :loading="loading" @click="load">刷新</el-button>
        <el-button type="primary" :disabled="!report" @click="printReport">打印 / 导出 PDF</el-button>
      </div>
    </div>

    <div v-loading="loading" class="report-paper">
      <template v-if="report && report.elderName">
        <header class="report-header">
          <div>
            <div class="brand">银铃药守 · MedGuard</div>
            <h1>{{ report.elderName }} 的健康周报</h1>
            <div class="period">{{ report.startDate }} 至 {{ report.endDate }}</div>
          </div>
          <div class="report-score" :style="{ borderColor: riskLevelColor, color: riskLevelColor }">
            <span class="score-value">{{ risk?.score ?? '—' }}</span>
            <span class="score-label">AI 风险分 · {{ risk?.level || '暂无' }}</span>
          </div>
        </header>

        <section class="stat-grid">
          <div class="stat-card">
            <span class="stat-value">{{ stats.adherence }}%</span>
            <span class="stat-label">服药依从率</span>
          </div>
          <div class="stat-card">
            <span class="stat-value">{{ stats.confirmed }}</span>
            <span class="stat-label">已确认次数</span>
          </div>
          <div class="stat-card warn">
            <span class="stat-value">{{ (stats.suspected || 0) + (stats.severe || 0) }}</span>
            <span class="stat-label">疑似 / 严重漏服</span>
          </div>
          <div class="stat-card">
            <span class="stat-value">{{ report.workOrderCount }}</span>
            <span class="stat-label">本周社区干预工单</span>
          </div>
        </section>

        <section class="section">
          <h3>近 7 天服药趋势</h3>
          <div ref="trendRef" class="trend-chart"></div>
        </section>

        <section class="section risk-section">
          <h3>AI 风险解读</h3>
          <div class="risk-head">
            <span class="risk-level" :style="{ backgroundColor: riskLevelColor }">{{ risk?.level }}</span>
            <span class="risk-baseline">{{ risk?.baseline?.text }}</span>
          </div>
          <div v-if="risk?.factors?.length" class="factor-tags">
            <span v-for="factor in risk.factors" :key="factor" class="factor-tag">{{ factor }}</span>
          </div>
          <div class="explain-list">
            <div v-for="item in explainItems" :key="item.name" class="explain-row">
              <span class="explain-name">{{ item.name }}</span>
              <div class="explain-bar">
                <div
                  class="explain-fill"
                  :style="{
                    width: (Number(item.contribution) / 40) * 100 + '%',
                    background: Number(item.contribution) >= 15 ? '#ef4444' : '#f59e0b'
                  }"
                ></div>
              </div>
              <span class="explain-value">{{ item.contribution }}</span>
            </div>
          </div>
          <ul v-if="risk?.suggestions?.length" class="suggestion-list">
            <li v-for="suggestion in risk.suggestions" :key="suggestion">{{ suggestion }}</li>
          </ul>
        </section>

        <section class="section">
          <h3>当前用药计划</h3>
          <table v-if="report.plans?.length" class="report-table">
            <thead>
              <tr><th>药品</th><th>单次剂量</th><th>提醒时间</th><th>剩余库存</th></tr>
            </thead>
            <tbody>
              <tr v-for="plan in report.plans" :key="plan.medicineName + plan.remindTime">
                <td>{{ plan.medicineName }}</td>
                <td>{{ plan.dosage || '-' }}</td>
                <td>{{ plan.remindTime || '--:--' }}</td>
                <td>{{ plan.stockQuantity == null ? '未管理' : plan.stockQuantity }}</td>
              </tr>
            </tbody>
          </table>
          <p v-else class="empty-hint">暂无启用的用药计划</p>
        </section>

        <section class="section">
          <h3>本周社区干预</h3>
          <div v-if="report.workOrders?.length" class="order-list">
            <div v-for="order in report.workOrders" :key="order.orderNo" class="order-row">
              <span class="order-no">{{ order.orderNo }}</span>
              <span class="order-title">{{ order.title }}</span>
              <span class="order-time">{{ order.createTime }}</span>
            </div>
          </div>
          <p v-else class="empty-hint">本周暂无社区干预工单</p>
        </section>

        <footer class="report-footer">
          生成时间：{{ report.generatedAt }} · 数据来源：{{ report.model }}
        </footer>
      </template>

      <el-empty v-else-if="!loading" description="暂无绑定老人，无法生成周报" :image-size="80" />
    </div>
  </div>
</template>

<style scoped>
.report-toolbar {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 18px;
}

.toolbar-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.report-paper {
  max-width: 900px;
  margin: 0 auto;
  padding: 34px 38px 28px;
  background: #ffffff;
  border-radius: 16px;
  box-shadow: 0 10px 40px rgba(15, 23, 42, 0.08);
}

.report-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  padding-bottom: 20px;
  border-bottom: 2px solid #0d9488;
}

.brand {
  font-size: 12px;
  letter-spacing: 2px;
  color: #0d9488;
}

.report-header h1 {
  margin: 8px 0 6px;
  font-size: 26px;
  color: #0f172a;
}

.period {
  font-size: 13px;
  color: #64748b;
}

.report-score {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  min-width: 130px;
  padding: 10px 14px;
  border: 2px solid #0d9488;
  border-radius: 14px;
}

.score-value {
  font-size: 32px;
  font-weight: 700;
  line-height: 1.1;
}

.score-label {
  margin-top: 2px;
  font-size: 11px;
  color: #64748b;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 12px;
  margin: 20px 0 6px;
}

.stat-card {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 14px 16px;
  background: #f0fdfa;
  border-radius: 12px;
}

.stat-card.warn {
  background: #fff7ed;
}

.stat-value {
  font-size: 24px;
  font-weight: 700;
  color: #0f766e;
}

.stat-card.warn .stat-value {
  color: #c2410c;
}

.stat-label {
  font-size: 12px;
  color: #64748b;
}

.section {
  margin-top: 24px;
}

.section h3 {
  margin: 0 0 12px;
  font-size: 16px;
  color: #0f172a;
  padding-left: 10px;
  border-left: 4px solid #0d9488;
}

.trend-chart {
  width: 100%;
  height: 220px;
}

.risk-head {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 10px;
}

.risk-level {
  padding: 3px 12px;
  border-radius: 999px;
  font-size: 12px;
  color: #ffffff;
}

.risk-baseline {
  font-size: 13px;
  color: #475569;
}

.factor-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}

.factor-tag {
  padding: 3px 10px;
  font-size: 12px;
  color: #92400e;
  background: #fef3c7;
  border-radius: 999px;
}

.explain-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.explain-row {
  display: grid;
  grid-template-columns: 70px 1fr 44px;
  align-items: center;
  gap: 10px;
}

.explain-name {
  font-size: 12px;
  color: #475569;
}

.explain-bar {
  height: 8px;
  background: #f1f5f9;
  border-radius: 999px;
  overflow: hidden;
}

.explain-fill {
  height: 100%;
  border-radius: 999px;
}

.explain-value {
  font-size: 12px;
  color: #64748b;
  text-align: right;
}

.suggestion-list {
  margin: 12px 0 0;
  padding-left: 20px;
  color: #334155;
  font-size: 13px;
  line-height: 1.8;
}

.report-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}

.report-table th,
.report-table td {
  padding: 9px 10px;
  text-align: left;
  border-bottom: 1px solid #e2e8f0;
}

.report-table th {
  color: #64748b;
  font-weight: 600;
  background: #f8fafc;
}

.order-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.order-row {
  display: grid;
  grid-template-columns: 150px 1fr 150px;
  gap: 10px;
  font-size: 12px;
  padding: 8px 10px;
  background: #f8fafc;
  border-radius: 8px;
}

.order-no {
  color: #0f766e;
  font-weight: 600;
}

.order-title {
  color: #334155;
}

.order-time {
  color: #94a3b8;
  text-align: right;
}

.empty-hint {
  margin: 0;
  font-size: 13px;
  color: #94a3b8;
}

.report-footer {
  margin-top: 26px;
  padding-top: 14px;
  border-top: 1px dashed #cbd5e1;
  font-size: 11px;
  color: #94a3b8;
  text-align: center;
}

@media print {
  :global(.sidebar),
  :global(.topbar),
  :global(.app-header),
  :global(.no-print) {
    display: none !important;
  }

  :global(.main),
  :global(.main-content) {
    padding: 0 !important;
    overflow: visible !important;
  }

  .report-page {
    padding: 0;
  }

  .report-paper {
    max-width: none;
    margin: 0;
    padding: 0;
    box-shadow: none;
    border-radius: 0;
  }
}
</style>

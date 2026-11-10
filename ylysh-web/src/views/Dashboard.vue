<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown } from '@element-plus/icons-vue'
import echarts from '../utils/echarts'
import { getDashboard } from '../api/statistics'
import { createRiskWorkOrder, getRiskPrediction } from '../api/risk'
import { resetDemo, simulateSos } from '../api/demo'

const router = useRouter()
const dashboard = ref(null)
const loading = ref(false)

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
let radarChart = null
let riskTrendChart = null
let riskFactorChart = null

const today = computed(() => dashboard.value?.today || { total: 0, taken: 0, missed: 0 })
const trend = computed(() => dashboard.value?.trend || [])
const alert = computed(() => dashboard.value?.alert || { total: 0, trend: [] })
const alertTrend = computed(() => alert.value.trend || [])

/** 今日依从率，上限 100% */
const todayRate = computed(() => {
  const { total, taken } = today.value
  if (!total) return 0
  return Math.round(Math.min(100, (taken / total) * 100) * 10) / 10
})

/** 饼图：已服药占比用主色，剩余部分为未服药 */
const donutStyle = computed(() => {
  const { total, taken } = today.value
  if (!total) return { background: '#eef2f6' }
  const percent = Math.min(100, Math.max(0, (taken / total) * 100))
  return {
    background: `conic-gradient(#0d9488 0 ${percent}%, #fca5a5 ${percent}% 100%)`
  }
})

const gridLines = [0, 25, 50, 75, 100]

/** 折线图坐标：x 取各分类区间中点，y = 100 - 依从率 */
const points = computed(() =>
  trend.value.map((item, index, list) => {
    const rate = Math.min(100, Math.max(0, item.rate))
    return {
      date: item.date,
      rate,
      x: ((index + 0.5) / list.length) * 100,
      y: 100 - rate,
      labelBelow: rate > 75
    }
  })
)

const polyline = computed(() => points.value.map((p) => `${p.x},${p.y}`).join(' '))

const areaPolygon = computed(() => {
  if (points.value.length === 0) return ''
  const first = points.value[0]
  const last = points.value[points.value.length - 1]
  return `${first.x},100 ${polyline.value} ${last.x},100`
})

/** 柱状图：以 7 天内最大预警数为基准换算高度 */
const maxAlert = computed(() => Math.max(1, ...alertTrend.value.map((item) => item.count)))

function barHeight(count) {
  if (!count) return '2px'
  return `${Math.max(8, (count / maxAlert.value) * 100)}%`
}

async function loadDashboard() {
  loading.value = true
  try {
    dashboard.value = await getDashboard()
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    loading.value = false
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
    background: `conic-gradient(${color} 0 ${score}%, #eef2f6 ${score}% 100%)`
  }
})

async function loadRisk() {
  riskLoading.value = true
  riskFailed.value = false
  try {
    risk.value = await getRiskPrediction()
    if (!activeElderId.value) {
      activeElderId.value = riskElders.value[0]?.elderId ?? null
    }
    await nextTick()
    renderRadar()
    renderRiskTrend()
    renderRiskFactors()
  } catch (error) {
    riskFailed.value = true
  } finally {
    riskLoading.value = false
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
          areaStyle: { color: 'rgba(13, 148, 136, 0.18)' },
          lineStyle: { color: '#0d9488', width: 2 },
          itemStyle: { color: '#0d9488' },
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
        axisLabel: { fontSize: 10, color: '#8a9199', interval: 2 }
      },
      yAxis: [
        {
          type: 'value',
          min: 0,
          max: 100,
          axisLabel: { formatter: '{value}%', fontSize: 10, color: '#8a9199' },
          splitLine: { lineStyle: { color: '#eef2f6' } }
        },
        {
          type: 'value',
          min: 0,
          minInterval: 1,
          axisLabel: { fontSize: 10, color: '#8a9199' },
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
          lineStyle: { color: '#0d9488', width: 2 },
          itemStyle: { color: '#0d9488' },
          areaStyle: { color: 'rgba(13, 148, 136, 0.12)' }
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
        axisLabel: { fontSize: 10, color: '#8a9199' },
        splitLine: { lineStyle: { color: '#eef2f6' } }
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
  renderRiskTrend()
  renderRiskFactors()
})

onMounted(() => {
  loadDashboard()
  loadRisk()
  window.addEventListener('resize', handleResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  radarChart?.dispose()
  radarChart = null
  riskTrendChart?.dispose()
  riskTrendChart = null
  riskFactorChart?.dispose()
  riskFactorChart = null
})
</script>

<template>
  <div v-loading="loading" class="page">
    <div class="page-header">
      <div>
        <h2>用药健康看板</h2>
        <p class="sub">数据来自后端 /api/statistics/dashboard，按当前账号绑定的老人聚合。</p>
      </div>
      <div class="header-actions">
        <el-button plain @click="router.push('/weekly')">健康周报</el-button>
        <el-button :loading="loading" @click="loadDashboard">刷新数据</el-button>
        <el-dropdown trigger="click" @command="handleDemoCommand">
          <el-button type="primary" plain>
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

    <el-row :gutter="16" class="stats">
      <el-col :xs="12" :sm="6">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">今日应服药</div>
          <div class="stat-value">{{ today.total }}<span class="unit">次</span></div>
        </el-card>
      </el-col>
      <el-col :xs="12" :sm="6">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">今日已服药</div>
          <div class="stat-value success">{{ today.taken }}<span class="unit">次</span></div>
        </el-card>
      </el-col>
      <el-col :xs="12" :sm="6">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">今日未服药</div>
          <div class="stat-value danger">{{ today.missed }}<span class="unit">次</span></div>
        </el-card>
      </el-col>
      <el-col :xs="12" :sm="6">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">近 7 天需关注</div>
          <div class="stat-value warning">{{ alert.total }}<span class="unit">条</span></div>
        </el-card>
      </el-col>
    </el-row>

    <el-card v-loading="riskLoading" shadow="never" class="risk-card">
      <div class="risk-header">
        <div>
          <div class="chart-title">AI 用药风险预测</div>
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
          <div class="risk-ring" :style="riskRingStyle">
            <div class="risk-ring-hole">
              <div class="risk-score-value" :style="{ color: riskCurrent.levelColor }">
                {{ riskCurrent.score }}
              </div>
              <div class="risk-score-label">风险分</div>
            </div>
          </div>
          <el-tag
            class="risk-level"
            :style="{ backgroundColor: riskCurrent.levelColor, color: '#ffffff', border: 'none' }"
          >
            {{ riskCurrent.level }}
          </el-tag>
          <div class="risk-name">{{ riskCurrent.elderName }}</div>
          <div class="risk-window">近 {{ riskCurrent.windowDays }} 天数据</div>
        </div>

        <div ref="radarRef" class="risk-radar"></div>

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

      <div v-if="riskCurrent" class="risk-extras">
        <div class="extra-card">
          <div class="block-title">个体基线</div>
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

        <div class="extra-card">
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
              class="forecast-row"
            >
              <span class="dose-time">{{ dose.remindAt }}</span>
              <span class="dose-name">{{ dose.medicineName }}</span>
              <el-tag
                size="small"
                :type="dose.level === '高' ? 'danger' : dose.level === '中' ? 'warning' : 'info'"
                effect="plain"
              >
                {{ dose.probability }}%
              </el-tag>
            </div>
            <div class="forecast-peak">
              重点时段：{{ riskCurrent.forecast.peakAt }} · {{ riskCurrent.forecast.peakMedicine }}
              （{{ riskCurrent.forecast.peakProbability }}%）
            </div>
          </div>
          <p v-else class="empty-hint">{{ riskCurrent.forecast?.note }}</p>
        </div>

        <div class="extra-card trend-extra">
          <div class="block-title">近 14 天依从率趋势</div>
          <div ref="riskTrendRef" class="risk-trend"></div>
        </div>
      </div>

      <el-empty
        v-else-if="!riskLoading"
        :description="riskFailed ? '风险模型暂不可用，请确认后端已启动' : '暂无绑定老人，无法生成风险预测'"
        :image-size="60"
      />
    </el-card>

    <div class="charts">
      <el-card shadow="never" class="chart-card">
        <div class="chart-title">今日用药情况</div>
        <div class="pie-wrap">
          <div class="donut" :style="donutStyle">
            <div class="donut-hole">
              <div class="donut-rate">{{ todayRate }}%</div>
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
              <span class="legend-name">未服药</span>
              <span class="legend-value">{{ today.missed }} 次</span>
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
        <div class="chart-title">近 7 天服药趋势（依从率）</div>
        <div class="line-chart">
          <div class="line-y">
            <span v-for="line in gridLines" :key="line">{{ 100 - line }}%</span>
          </div>
          <div class="line-main">
            <div class="line-body">
              <div
                v-for="line in gridLines"
                :key="'grid-' + line"
                class="grid-line"
                :style="{ top: line + '%' }"
              ></div>
              <svg class="line-svg" viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
                <polygon :points="areaPolygon" fill="rgba(13, 148, 136, 0.12)" />
                <polyline
                  :points="polyline"
                  fill="none"
                  stroke="#0d9488"
                  stroke-width="2"
                  stroke-linejoin="round"
                  stroke-linecap="round"
                  vector-effect="non-scaling-stroke"
                />
              </svg>
              <div
                v-for="p in points"
                :key="'point-' + p.date"
                class="line-point"
                :class="{ below: p.labelBelow }"
                :style="{ left: p.x + '%', top: p.y + '%' }"
                :title="`${p.date} 依从率 ${p.rate}%`"
              >
                <span class="dot"></span>
                <span class="point-value">{{ p.rate }}%</span>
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
        <div class="chart-title">近 7 天异常预警（需关注）</div>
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
  color: #8a9199;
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
  color: #8a9199;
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
  color: #8a9199;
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
  color: #8a9199;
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
  color: #8a9199;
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

.risk-extras {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.2fr) minmax(0, 1.5fr);
  gap: 14px;
  margin-top: 18px;
  padding-top: 16px;
  border-top: 1px dashed #e8edf2;
}

.extra-card {
  min-width: 0;
  padding: 12px 14px;
  border-radius: 10px;
  background: #f8fafc;
  border: 1px solid #eef2f6;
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
  color: #8a9199;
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
  gap: 6px;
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
  color: #8a9199;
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
  .risk-extras {
    grid-template-columns: minmax(0, 1fr);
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
  color: #8a9199;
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
  background: #0d9488;
}

.legend-dot.missed {
  background: #fca5a5;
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
  color: #8a9199;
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
  background: #0d9488;
  border: 2px solid #ffffff;
  box-shadow: 0 0 0 1px #0d9488;
  transform: translate(-50%, -50%);
  transition: transform 0.15s ease;
}

.line-point:hover .dot {
  transform: translate(-50%, -50%) scale(1.35);
}

.point-value {
  position: absolute;
  left: 0;
  top: 0;
  transform: translate(-50%, -170%);
  font-size: 11px;
  font-weight: 600;
  color: #0f766e;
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
/* 家属端视觉精修：KPI 卡、风险卡与图表卡的层次、留白与微交互 */
.stats {
  margin-bottom: 18px;
}

.stat-card {
  position: relative;
  overflow: hidden;
}

.stat-card::after {
  content: '';
  position: absolute;
  right: -28px;
  top: -32px;
  width: 92px;
  height: 92px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(13, 148, 136, 0.1), transparent 68%);
  pointer-events: none;
}

.stat-card:hover {
  transform: translateY(-2px);
  box-shadow: var(--app-shadow-md);
  border-color: #d5eae7;
}

.stat-label {
  font-size: 12.5px;
  letter-spacing: 0.4px;
  color: var(--app-text-muted);
}

.stat-value {
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.5px;
}

.stat-value .unit {
  margin-left: 4px;
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 0;
  color: var(--app-text-muted);
}

.risk-card {
  margin-bottom: 18px;
}

.risk-header {
  padding-bottom: 14px;
  margin-bottom: 16px;
  border-bottom: 1px dashed var(--app-border);
}

.risk-sub {
  line-height: 1.6;
}

.risk-score .risk-ring {
  filter: drop-shadow(0 10px 20px rgba(16, 48, 44, 0.08));
}

.risk-level {
  letter-spacing: 0.3px;
}

.extra-card {
  transition: border-color var(--app-transition), box-shadow var(--app-transition);
}

.extra-card:hover {
  border-color: #d5eae7;
  box-shadow: var(--app-shadow-sm);
}

.charts {
  margin-top: 18px;
}

.chart-card:hover {
  border-color: #d5eae7;
  box-shadow: var(--app-shadow-md);
}

.chart-title {
  letter-spacing: 0.2px;
}

.legend-item {
  font-variant-numeric: tabular-nums;
}
</style>

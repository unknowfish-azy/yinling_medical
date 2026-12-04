<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import echarts from '../utils/echarts'
import {
  activateModelVersion,
  getDriftHistory,
  getModelCard,
  getModelTrainStatus,
  startModelTrain
} from '../api/model'

defineProps({
  readonly: { type: Boolean, default: false }
})

const card = ref(null)
const driftHistory = ref(null)
const loading = ref(false)
const training = ref(false)
const trainStatus = ref(null)
const rocRef = ref(null)
const importanceRef = ref(null)
const lossRef = ref(null)
const calibrationRef = ref(null)
const driftRef = ref(null)
let rocChart = null
let importanceChart = null
let lossChart = null
let calibrationChart = null
let driftChart = null

const model = computed(() => card.value?.model || null)
const trained = computed(() => Boolean(card.value?.trained && model.value))
const metrics = computed(() => model.value?.bestMetrics || model.value?.metrics || null)
const dataset = computed(() => model.value?.dataset || null)
const crossValidation = computed(() => model.value?.crossValidation || null)
const calibration = computed(() => model.value?.calibration || null)
const benchmark = computed(() => model.value?.benchmark || null)
const groupEvaluation = computed(() => model.value?.groupEvaluation || null)
const dataQuality = computed(() => model.value?.dataQuality || null)
const drift = computed(() => card.value?.drift || null)
const driftTrend = computed(() => {
  const points = driftHistory.value?.points || []
  return points.filter((point) => point.available)
})
const validationRows = computed(() => {
  const validation = model.value?.validation || {}
  return ['stratified', 'group', 'temporal']
    .map((key) => validation[key])
    .filter((item) => item && item.available)
})
const aucHint = computed(() => {
  const lower = model.value?.aucCiLower
  const upper = model.value?.aucCiUpper
  if (lower == null || upper == null) return '越接近 1 越好'
  return `95% CI ${lower} ~ ${upper}，样本量越小区间越宽`
})
const confusion = computed(() => {
  const metric = metrics.value
  if (!metric) return null
  return {
    tp: metric.tp,
    fn: metric.fn,
    fp: metric.fp,
    tn: metric.tn,
    total: metric.tp + metric.fn + metric.fp + metric.tn
  }
})
const kpis = computed(() => {
  const metric = metrics.value
  if (!metric) return []
  return [
    { label: '测试集 AUC', value: metric.auc, suffix: '', hint: aucHint.value },
    { label: '召回率', value: toPercent(metric.recall), suffix: '%', hint: '漏服样本被提前发现的比例' },
    { label: '精确率', value: toPercent(metric.precision), suffix: '%', hint: '预警中真实漏服的比例' },
    { label: 'F1 分数', value: metric.f1, suffix: '', hint: '精确率与召回率的调和平均' }
  ]
})

/**
 * 首屏判读：业务方只需要知道「这模型能不能用来做预警」，
 * AUC/校准/漂移这些是评测细节，收进折叠区，不在第一屏抢视线。
 * 门禁未过直接说不能用，不拿一个漂亮的 AUC 掩盖它。
 */
const verdict = computed(() => {
  if (!trained.value) {
    return {
      tone: 'unknown',
      badge: '未训练',
      title: '模型还没训练，现在没有预警分数',
      detail: '先用最近 90 天真实用药记录训练一次，下面的评测指标才会有数。',
      conclusion: ''
    }
  }
  const gate = card.value?.lastGate
  const d = drift.value
  const m = metrics.value || {}
  const recall = m.recall == null ? '—' : `${toPercent(m.recall)}%`
  const stable = !d?.available || d.overall === '分布稳定'

  if (gate && !gate.passed) {
    return {
      tone: 'bad',
      badge: '门禁未过',
      title: '这一版模型没通过质量门禁',
      detail: `${gate.reason || '指标未达标'}。它只保留为候选，不会替换线上模型。`,
      conclusion: '线上仍旧版本'
    }
  }

  const parts = []
  if (gate) parts.push('质量门禁通过')
  if (stable) parts.push('最近特征分布稳定，不用重训')
  else parts.push(`最近特征出现偏移（${d.maxFeature || '某项'}），需要关注`)

  return {
    tone: stable ? 'good' : 'bad',
    badge: stable ? '可用于预警' : '建议重训',
    title: `测试集 AUC ${m.auc ?? '—'}，漏服召回 ${recall}`,
    detail: parts.length ? `${parts.join('，')}。` : '',
    conclusion: `覆盖 ${dataQuality.value?.elderCount ?? '—'} 位老人、${dataset.value?.total ?? '—'} 条样本`
  }
})

/** 评测细节默认收起；用 v-show 让图表 DOM 常驻，展开后再 resize 修正零宽 */
const showDetail = ref(false)
function toggleDetail() {
  showDetail.value = !showDetail.value
  if (showDetail.value) nextTick(handleResize)
}

function toPercent(value) {
  return Math.round((Number(value) || 0) * 1000) / 10
}

async function load() {
  loading.value = true
  try {
    card.value = await getModelCard()
    try {
      driftHistory.value = await getDriftHistory(8)
    } catch {
      // 漂移趋势为增强指标，失败不影响模型卡主体
      driftHistory.value = null
    }
    await nextTick()
    renderCharts()
    renderCalibration()
  } catch (error) {
    ElMessage.error(error?.message || '模型卡加载失败')
  } finally {
    loading.value = false
  }
}

async function handleTrain() {
  if (training.value) return
  training.value = true
  trainStatus.value = null
  try {
    const start = await startModelTrain()
    if (!start?.started) {
      ElMessage.warning(start?.message || '已有训练任务正在运行')
      return
    }
    await pollTrainStatus()
  } catch (error) {
    ElMessage.error(error?.message || '模型训练失败')
  } finally {
    training.value = false
  }
}

/** 轮询异步训练状态，训练完成后刷新模型卡 */
async function pollTrainStatus() {
  for (let attempt = 0; attempt < 150; attempt++) {
    const status = await getModelTrainStatus()
    trainStatus.value = status
    if (status?.status !== 'running') {
      if (status?.status === 'success') {
        ElMessage.success(status.message || '模型训练完成')
        if (status.activated === false) {
          ElMessage.warning('新模型未通过质量门禁，仅保留为候选版本，线上模型未变更')
        }
      } else {
        ElMessage.warning(status?.message || '训练未完成，请检查历史数据')
      }
      await load()
      return
    }
    await new Promise((resolve) => setTimeout(resolve, 800))
  }
  ElMessage.warning('训练任务仍在后台运行，可稍后刷新查看结果')
}

/** 切换/回滚到指定模型版本 */
async function activateVersion(row) {
  try {
    await ElMessageBox.confirm(
      `确认将「${row.version}」切换为线上模型？当前线上版本会自动归档，可随时回滚。`,
      '切换模型版本',
      { type: 'warning', confirmButtonText: '确认切换', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    const result = await activateModelVersion(row.id)
    if (result?.code === 0) {
      ElMessage.success(result?.data?.message || '版本切换成功')
      await load()
    } else {
      ElMessage.warning(result?.message || '切换失败')
    }
  } catch (error) {
    ElMessage.error(error?.message || '切换失败')
  }
}

function renderCharts() {
  renderRoc()
  renderImportance()
  renderLoss()
  renderDriftHistory()
}

/** 漂移趋势：连续几周最大 SMD/PSI 的变化，便于判断是偶发波动还是持续恶化 */
function renderDriftHistory() {
  const points = driftHistory.value?.points || []
  if (!driftRef.value) return
  if (!driftChart) driftChart = echarts.init(driftRef.value)
  driftChart.setOption(
    {
      grid: { left: 46, right: 24, top: 36, bottom: 36 },
      tooltip: {
        trigger: 'axis',
        formatter: (params) => {
          const label = params?.[0]?.axisValue || ''
          const rows = params.map((item) => `${item.seriesName}：${item.value ?? '样本不足'}`)
          return `${label}<br/>${rows.join('<br/>')}`
        }
      },
      legend: { show: true, top: 0, textStyle: { fontSize: 11 } },
      xAxis: {
        type: 'category',
        data: points.map((point) => point.label),
        axisLabel: { fontSize: 10 }
      },
      yAxis: {
        type: 'value',
        name: 'SMD / PSI',
        nameTextStyle: { fontSize: 11, color: '#8d9a95' },
        axisLabel: { fontSize: 10 },
        splitLine: { lineStyle: { color: 'rgba(15, 118, 110, 0.08)' } }
      },
      series: [
        {
          name: '最大 SMD',
          type: 'line',
          smooth: true,
          connectNulls: true,
          data: points.map((point) => point.maxSmd),
          itemStyle: { color: '#0f8a6a' },
          areaStyle: { color: 'rgba(13,148,136,0.08)' },
          markLine: {
            silent: true,
            symbol: 'none',
            lineStyle: { type: 'dashed', color: '#f59e0b' },
            data: [
              { yAxis: 0.5, label: { formatter: '关注 0.5', fontSize: 10 } },
              { yAxis: 1.0, label: { formatter: '漂移 1.0', fontSize: 10 } }
            ]
          }
        },
        {
          name: '最大 PSI',
          type: 'line',
          smooth: true,
          connectNulls: true,
          data: points.map((point) => point.maxPsi),
          itemStyle: { color: '#6366f1' }
        }
      ]
    },
    true
  )
}

function renderRoc() {
  const points = model.value?.roc || []
  if (!rocRef.value) return
  if (!rocChart) rocChart = echarts.init(rocRef.value)
  const data = points.map((point) => [toPercent(point.fpr), toPercent(point.tpr)])
  rocChart.setOption(
    {
      grid: { left: 46, right: 24, top: 34, bottom: 34 },
      tooltip: {
        trigger: 'axis',
        formatter: (params) => {
          const item = params?.[0]
          return item ? `假阳性率 ${item.value[0]}%<br/>召回率 ${item.value[1]}%` : ''
        }
      },
      xAxis: {
        type: 'value',
        min: 0,
        max: 100,
        name: '假阳性率 %',
        nameTextStyle: { fontSize: 11, color: '#8d9a95' },
        axisLabel: { formatter: '{value}', fontSize: 10 },
        splitLine: { lineStyle: { color: 'rgba(15, 118, 110, 0.08)' } }
      },
      yAxis: {
        type: 'value',
        min: 0,
        max: 100,
        name: '召回率 %',
        nameTextStyle: { fontSize: 11, color: '#8d9a95' },
        axisLabel: { formatter: '{value}', fontSize: 10 },
        splitLine: { lineStyle: { color: 'rgba(15, 118, 110, 0.08)' } }
      },
      series: [
        {
          name: 'ROC',
          type: 'line',
          smooth: true,
          symbolSize: 5,
          data,
          itemStyle: { color: '#0f8a6a' },
          areaStyle: { color: 'rgba(13,148,136,0.08)' },
          markLine: {
            silent: true,
            symbol: 'none',
            lineStyle: { type: 'dashed', color: '#cbd5e1' },
            data: [[{ coord: [0, 0] }, { coord: [100, 100] }]]
          }
        }
      ]
    },
    true
  )
}

function renderImportance() {
  const items = (model.value?.importance || []).slice(0, 10).reverse()
  if (!importanceRef.value) return
  if (!importanceChart) importanceChart = echarts.init(importanceRef.value)
  importanceChart.setOption(
    {
      grid: { left: 108, right: 42, top: 20, bottom: 20 },
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'shadow' },
        formatter: (params) => {
          const item = params?.[0]
          const row = items[item.dataIndex]
          return row ? `${row.name}<br/>重要度 ${row.importance}%<br/>权重 ${row.weight}（${row.direction}）` : ''
        }
      },
      xAxis: {
        type: 'value',
        axisLabel: { formatter: '{value}%', fontSize: 10 },
        splitLine: { lineStyle: { color: 'rgba(15, 118, 110, 0.08)' } }
      },
      yAxis: {
        type: 'category',
        data: items.map((item) => item.name),
        axisLabel: { fontSize: 11 },
        axisTick: { show: false }
      },
      series: [
        {
          type: 'bar',
          barWidth: 14,
          data: items.map((item) => ({
            value: item.importance,
            itemStyle: {
              color: item.weight >= 0 ? '#dc2626' : '#0f8a6a',
              borderRadius: [0, 4, 4, 0]
            }
          })),
          label: { show: true, position: 'right', formatter: '{c}%', fontSize: 10, color: '#7a8a84' }
        }
      ]
    },
    true
  )
}

function renderLoss() {
  const points = model.value?.lossCurve || []
  if (!lossRef.value) return
  if (!lossChart) lossChart = echarts.init(lossRef.value)
  lossChart.setOption(
    {
      grid: { left: 48, right: 24, top: 30, bottom: 30 },
      tooltip: { trigger: 'axis' },
      xAxis: {
        type: 'category',
        data: points.map((point) => point.epoch),
        name: '迭代轮次',
        nameTextStyle: { fontSize: 11, color: '#8d9a95' },
        axisLabel: { fontSize: 10 }
      },
      yAxis: {
        type: 'value',
        name: '损失',
        nameTextStyle: { fontSize: 11, color: '#8d9a95' },
        axisLabel: { fontSize: 10 },
        splitLine: { lineStyle: { color: 'rgba(15, 118, 110, 0.08)' } }
      },
      series: [
        {
          name: '训练损失',
          type: 'line',
          smooth: true,
          symbolSize: 6,
          data: points.map((point) => point.loss),
          itemStyle: { color: '#0f8a6a' },
          areaStyle: { color: 'rgba(15, 138, 106, 0.10)' }
        }
      ]
    },
    true
  )
}

function exportReport() {
  if (!trained.value) {
    ElMessage.warning('请先训练模型再导出评测报告')
    return
  }
  const info = model.value
  const metric = metrics.value
  const normal = info.metrics || {}
  const lines = [
    '# 用药风险预测模型评测报告',
    '',
    `- 模型版本：${info.version}`,
    `- 算法：${info.algorithm}`,
    `- 训练时间：${info.trainedAt}`,
    `- 数据来源：${info.dataSource}`,
    `- 特征数量：${(info.featureKeys || []).length}`,
    `- 样本总数：${info.dataset?.total}（正样本 ${info.dataset?.positives} / 负样本 ${info.dataset?.negatives}，正样本占比 ${(info.positiveRate * 100).toFixed(1)}%）`,
    `- 训练/校准/测试切分：${info.dataset?.trainSize} / ${info.dataset?.calibrationSize ?? '—'} / ${info.dataset?.testSize}（测试集全程不参与拟合与调参）`,
    `- AUC 95% 置信区间：${info.aucCiLower != null ? `${info.aucCiLower} ~ ${info.aucCiUpper}` : '—'}（Bootstrap 1000 次）`,
    `- 5 折分层交叉验证：AUC ${info.crossValidation?.meanAuc ?? '—'} ± ${info.crossValidation?.stdAuc ?? '—'}，区间 ${info.crossValidation?.minAuc ?? '—'} ~ ${info.crossValidation?.maxAuc ?? '—'}`,
    `- 多口径验证：${(info.validation ? Object.values(info.validation).filter((item) => item?.available).map((item) => `${item.label} ${item.auc}`).join('；') : '—')}`,
    `- 概率校准：${info.calibration?.method ?? '—'}，Brier ${info.calibration?.brierBefore ?? '—'} → ${info.calibration?.brierAfter ?? '—'}，ECE ${info.calibration?.eceBefore ?? '—'} → ${info.calibration?.eceAfter ?? '—'}`,
    '',
    '## 测试集指标',
    '',
    '| 指标 | 阈值 0.5 | 最优阈值 ' + info.bestThreshold + ' |',
    '| --- | --- | --- |',
    `| AUC | ${normal.auc ?? '—'} | ${metric.auc ?? '—'} |`,
    `| 准确率 | ${normal.accuracy ?? '—'} | ${metric.accuracy ?? '—'} |`,
    `| 精确率 | ${normal.precision ?? '—'} | ${metric.precision ?? '—'} |`,
    `| 召回率 | ${normal.recall ?? '—'} | ${metric.recall ?? '—'} |`,
    `| 特异度 | ${normal.specificity ?? '—'} | ${metric.specificity ?? '—'} |`,
    `| F1 | ${normal.f1 ?? '—'} | ${metric.f1 ?? '—'} |`,
    '',
    `## 混淆矩阵（最优阈值 ${info.bestThreshold}）`,
    '',
    '|  | 预测漏服 | 预测正常 |',
    '| --- | --- | --- |',
    `| 实际漏服 | TP ${metric.tp} | FN ${metric.fn} |`,
    `| 实际正常 | FP ${metric.fp} | TN ${metric.tn} |`,
    '',
    '## 特征重要度',
    '',
    '| 特征 | 标准化权重 | 重要度 | 方向 |',
    '| --- | --- | --- | --- |',
    ...(info.importance || []).map(
      (item) => `| ${item.name} | ${item.weight} | ${item.importance}% | ${item.direction} |`
    ),
    '',
    '## 训练配置',
    '',
    ...Object.entries(card.value?.config || {}).map(([key, value]) => `- ${key}: ${value}`),
    '',
    '## 数据口径与说明',
    '',
    ...(card.value?.notes || []).map((note) => `- ${note}`),
    ...(info.warnings || []).map((warning) => `- 注意：${warning}`),
    ''
  ]
  const blob = new Blob([lines.join('\r\n')], { type: 'text/markdown;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `用药风险模型评测报告_${new Date().toISOString().slice(0, 10)}.md`
  link.click()
  URL.revokeObjectURL(url)
}

function renderCalibration() {
  const points = (calibration.value?.curve || []).filter(
    (point) => point.predictedMean != null && point.actualRate != null
  )
  if (!calibrationRef.value) return
  if (!calibrationChart) calibrationChart = echarts.init(calibrationRef.value)
  calibrationChart.setOption(
    {
      grid: { left: 48, right: 24, top: 30, bottom: 36 },
      tooltip: { trigger: 'item' },
      xAxis: {
        type: 'value',
        min: 0,
        max: 1,
        name: '预测概率',
        nameTextStyle: { fontSize: 11, color: '#8d9a95' },
        axisLabel: { fontSize: 10 },
        splitLine: { lineStyle: { color: 'rgba(15, 118, 110, 0.08)' } }
      },
      yAxis: {
        type: 'value',
        min: 0,
        max: 1,
        name: '实际漏服率',
        nameTextStyle: { fontSize: 11, color: '#8d9a95' },
        axisLabel: { fontSize: 10 },
        splitLine: { lineStyle: { color: 'rgba(15, 118, 110, 0.08)' } }
      },
      series: [
        {
          name: '理想校准',
          type: 'line',
          data: [[0, 0], [1, 1]],
          symbol: 'none',
          lineStyle: { color: '#cbd5e1', type: 'dashed' }
        },
        {
          name: '实际校准',
          type: 'line',
          symbolSize: 8,
          data: points.map((point) => [point.predictedMean, point.actualRate]),
          itemStyle: { color: '#0f8a6a' },
          lineStyle: { color: '#0f8a6a' }
        }
      ]
    },
    true
  )
}

function handleResize() {
  rocChart?.resize()
  importanceChart?.resize()
  lossChart?.resize()
  calibrationChart?.resize()
  driftChart?.resize()
}

onMounted(() => {
  load()
  window.addEventListener('resize', handleResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  if (rocChart) rocChart.dispose()
  if (importanceChart) importanceChart.dispose()
  if (lossChart) lossChart.dispose()
  if (calibrationChart) calibrationChart.dispose()
  if (driftChart) driftChart.dispose()
})
</script>

<template>
  <div class="model-center page" v-loading="loading">
    <div class="page-header">
      <div>
        <h2>AI 模型中心</h2>
        <p class="sub">{{ card?.summary || '基于真实用药记录的离线训练与可解释评测' }}</p>
      </div>
      <div class="head-actions">
        <el-button size="small" plain :disabled="training" @click="load">刷新</el-button>
        <el-button size="small" plain :disabled="!trained" @click="exportReport">导出评测报告</el-button>
        <el-button v-if="!readonly" size="small" type="primary" :loading="training" @click="handleTrain">
          {{ training ? '训练中…' : trained ? '重新训练' : '训练模型' }}
        </el-button>
      </div>
    </div>

    <template v-if="trained">
      <!-- 第一层：先说清这模型能不能用，别让 12 个评测面板自己说话 -->
      <section class="verdict" :class="verdict.tone">
        <div class="verdict-text">
          <span class="verdict-badge">{{ verdict.badge }}</span>
          <h3>{{ verdict.title }}</h3>
          <p>{{ verdict.detail }}</p>
        </div>
        <div class="verdict-side">
          <span class="verdict-conclusion">{{ verdict.conclusion }}</span>
          <div class="verdict-actions">
            <el-button size="small" type="primary" @click="toggleDetail">
              {{ showDetail ? '收起评测细节' : '看评测细节' }}
            </el-button>
            <el-button size="small" plain @click="exportReport">导出评测报告</el-button>
          </div>
        </div>
      </section>

      <section class="kpi-grid">
        <div
          v-for="(item, index) in kpis"
          :key="item.label"
          class="kpi-card"
          :class="{ primary: index === 0 }"
        >
          <div class="kpi-label">{{ item.label }}</div>
          <div class="kpi-value">{{ item.value }}<span class="kpi-suffix">{{ item.suffix }}</span></div>
          <div class="kpi-hint">{{ item.hint }}</div>
        </div>
      </section>

      <!-- 第二层：首屏只留一张和业务最相关的图——到底哪些情况在推高漏服风险 -->
      <section class="panel hero-chart">
        <div class="panel-title">哪些情况最容易推高漏服风险</div>
        <p class="panel-sub">红色表示提高风险，绿色表示降低风险，长度是标准化后的相对权重</p>
        <div ref="importanceRef" class="chart chart-tall"></div>
      </section>

      <!-- 第三层：算法自检明细全部折叠，用 v-show 保留 DOM 以便展开后 resize -->
      <button class="more-bar" :class="{ open: showDetail }" @click="toggleDetail">
        <span class="more-main">{{ showDetail ? '收起评测细节' : '展开评测细节' }}</span>
        <span class="more-sub">
          ROC 曲线 · 概率校准 · 多口径验证 · 混淆矩阵 · 训练收敛 · 版本记录 · 漂移监控 · 数据质量
        </span>
        <span class="more-arrow">⌄</span>
      </button>

      <div v-show="showDetail" class="detail-stack">
        <section class="panel">
          <div class="panel-title">ROC 曲线</div>
          <p class="panel-sub">按 0.05 步长扫描阈值，曲线越靠左上角，区分漏服与非漏服的能力越强</p>
          <div ref="rocRef" class="chart"></div>
        </section>

      <section class="chart-grid">
        <div class="panel">
          <div class="panel-title">概率校准曲线</div>
          <p class="panel-sub">Platt 校准后预测概率与实际漏服率的贴合程度，越接近对角线说明概率越可信</p>
          <div ref="calibrationRef" class="chart"></div>
          <div v-if="calibration" class="calib-metrics">
            <span>Brier：{{ calibration.brierBefore }} → <strong>{{ calibration.brierAfter }}</strong></span>
            <span>ECE：{{ calibration.eceBefore }} → <strong>{{ calibration.eceAfter }}</strong></span>
            <span>校准集 {{ calibration.calibrationSize }} 条</span>
          </div>
        </div>
        <div class="panel">
          <div class="panel-title">验证可信度</div>
          <p class="panel-sub">多口径验证，避免单次随机切分和测试集调参带来的乐观偏差</p>
          <div class="verify-list">
            <div v-for="item in validationRows" :key="item.label" class="verify-item">
              <div class="verify-label">{{ item.label }}</div>
              <div class="verify-value">{{ item.auc }}</div>
              <div class="verify-meta">
                {{ item.testSize }} 条 · 召回 {{ toPercent(item.recall) }}%
                <span v-if="item.testGroups"> · {{ item.testGroups }} 位老人</span>
              </div>
            </div>
            <div v-if="crossValidation" class="verify-item">
              <div class="verify-label">5 折交叉验证</div>
              <div class="verify-value">{{ crossValidation.meanAuc }} ± {{ crossValidation.stdAuc }}</div>
              <div class="verify-meta">
                各折 {{ crossValidation.minAuc }} ~ {{ crossValidation.maxAuc }} · 平均召回
                {{ toPercent(crossValidation.meanRecall) }}%
              </div>
            </div>
          </div>
        </div>
      </section>

      <section class="bottom-grid">
        <div class="panel">
          <div class="panel-title">混淆矩阵</div>
          <p class="panel-sub">最优阈值 {{ model.bestThreshold }} 下测试集 {{ confusion.total }} 条样本的判定结果</p>
          <div class="matrix">
            <div class="matrix-corner"></div>
            <div class="matrix-head">预测漏服</div>
            <div class="matrix-head">预测正常</div>
            <div class="matrix-side">实际漏服</div>
            <div class="matrix-cell good">
              <strong>{{ confusion.tp }}</strong>
              <span>TP 正确预警</span>
            </div>
            <div class="matrix-cell warn">
              <strong>{{ confusion.fn }}</strong>
              <span>FN 漏报</span>
            </div>
            <div class="matrix-side">实际正常</div>
            <div class="matrix-cell warn">
              <strong>{{ confusion.fp }}</strong>
              <span>FP 误报</span>
            </div>
            <div class="matrix-cell good">
              <strong>{{ confusion.tn }}</strong>
              <span>TN 正确排除</span>
            </div>
          </div>
        </div>
        <div class="panel">
          <div class="panel-title">训练损失收敛曲线</div>
          <p class="panel-sub">类别加权对数损失，随迭代下降说明梯度下降正常收敛</p>
          <div ref="lossRef" class="chart"></div>
        </div>
      </section>

      <section class="panel version-panel">
        <div class="panel-title">模型版本与回滚</div>
        <p class="panel-sub">训练产物自动入库；门禁未通过的版本只保留为候选，不会替换线上模型，可随时切换回历史版本</p>
        <el-table :data="card?.versions || []" size="small" class="version-table" empty-text="暂无版本记录">
          <el-table-column prop="version" label="版本" min-width="180" show-overflow-tooltip />
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag :type="row.status === 'active' ? 'success' : row.status === 'rejected' ? 'danger' : 'info'" size="small">
                {{ row.statusLabel }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="测试 AUC" width="90">
            <template #default="{ row }">{{ row.auc ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="5 折 CV" width="120">
            <template #default="{ row }">
              {{ row.cvMeanAuc != null ? `${row.cvMeanAuc} ± ${row.cvStdAuc}` : '—' }}
            </template>
          </el-table-column>
          <el-table-column prop="sampleTotal" label="样本" width="70" />
          <el-table-column prop="gateResult" label="门禁结论" min-width="200" show-overflow-tooltip />
          <el-table-column prop="createdAt" label="训练时间" width="160" />
          <el-table-column label="操作" width="120" fixed="right">
            <template #default="{ row }">
              <el-button
                v-if="!readonly && row.status !== 'active'"
                link
                type="primary"
                size="small"
                @click="activateVersion(row)"
              >
                切换到此版本
              </el-button>
              <span v-else class="muted">当前线上</span>
            </template>
          </el-table-column>
        </el-table>
      </section>

      <section class="chart-grid">
        <div class="panel">
          <div class="panel-title">算法对比实验</div>
          <p class="panel-sub">同一 5 折交叉验证口径下比较逻辑回归与 GBDT 树桩，模型选型有据可查</p>
          <div class="algo-list">
            <div class="algo-item">
              <span>逻辑回归（线上）</span>
              <strong>
                AUC {{ crossValidation ? `${crossValidation.meanAuc} ± ${crossValidation.stdAuc}` : '—' }}
                <em>召回 {{ crossValidation?.meanRecall ?? '—' }}</em>
              </strong>
            </div>
            <div class="algo-item">
              <span>GBDT 树桩（对比）</span>
              <strong>
                AUC {{ benchmark?.available ? `${benchmark.meanAuc} ± ${benchmark.stdAuc}` : '—' }}
                <em>
                  校准后召回 {{ benchmark?.available ? (benchmark.meanRecallCalibrated ?? '—') : '—' }}
                  · precision@k {{ benchmark?.available ? (benchmark.meanPrecisionAtK ?? '—') : '—' }}
                </em>
              </strong>
            </div>
          </div>
          <p class="algo-note">{{ benchmark?.note || '训练后生成对比结果' }}</p>
          <p v-if="benchmark?.available && benchmark.meanRecallCalibrated != null && benchmark.meanRecallCalibrated < (crossValidation?.meanRecall ?? 1)" class="algo-note warn">
            树桩经 Platt 校准后召回仍低于逻辑回归，说明在当前样本量下线性模型更稳健，线上继续以逻辑回归为准。
          </p>
        </div>
        <div class="panel">
          <div class="panel-title">特征漂移监控</div>
          <p class="panel-sub">SMD 衡量最近 7 天特征均值与训练基线的标准化偏移：≥0.5 关注，≥1.0 建议重训</p>
          <template v-if="drift?.available">
            <div class="drift-summary">
              <el-tag
                :type="drift.overall === '分布稳定' ? 'success' : drift.overall === '需要关注' ? 'warning' : 'danger'"
                size="small"
              >
                {{ drift.overall }}
              </el-tag>
              <span>最大偏移 {{ drift.maxSmd }}（{{ drift.maxFeature }}）</span>
            </div>
            <div class="drift-list">
              <div v-for="item in drift.features.slice(0, 5)" :key="item.key" class="drift-row">
                <span class="drift-name">{{ item.name }}</span>
                <span class="drift-value">{{ item.smd ?? '—' }}</span>
                <el-tag
                  size="small"
                  effect="plain"
                  :type="item.status === '稳定' ? 'success' : item.status === '关注' ? 'warning' : 'danger'"
                >
                  {{ item.status }}
                </el-tag>
              </div>
            </div>
            <p class="algo-note">{{ drift.advice }}</p>
            <p v-if="drift.psiAvailable === false" class="algo-note">{{ drift.note }}</p>
            <div v-if="drift.retrainRecommended" class="retrain-row">
              <span>{{ drift.retrainReason }}</span>
              <el-button size="small" type="primary" :loading="training" @click="train">
                立即重训
              </el-button>
            </div>
            <div v-if="driftTrend.length" ref="driftRef" class="chart drift-chart"></div>
          </template>
          <p v-else class="algo-note">{{ drift?.message || '暂无漂移数据' }}</p>
        </div>
      </section>

      <section v-if="groupEvaluation || dataQuality" class="panel info-panel">
        <div class="panel-title">分群评估与数据质量</div>
        <p class="panel-sub">{{ groupEvaluation?.note || '训练后生成分群指标' }}</p>
        <div v-if="groupEvaluation?.groups?.length" class="group-grid">
          <div v-for="group in groupEvaluation.groups" :key="group.name" class="group-item">
            <span>{{ group.name }}</span>
            <strong>{{ group.auc ?? '—' }}</strong>
            <em>
              {{ group.samples }} 条 · 召回
              {{ group.recall != null ? `${toPercent(group.recall)}%` : '—' }}
            </em>
            <el-tag v-if="!group.reliable" size="small" effect="plain" type="info">样本偏少</el-tag>
          </div>
        </div>
        <div v-if="dataQuality" class="quality-grid">
          <div class="info-item">
            <span>正样本 / 负样本</span>
            <strong>{{ dataQuality.positives }} / {{ dataQuality.negatives }}</strong>
          </div>
          <div class="info-item">
            <span>时间跨度</span>
            <strong>{{ dataQuality.start || '—' }} ~ {{ dataQuality.end || '—' }}</strong>
          </div>
          <div class="info-item">
            <span>重复样本</span>
            <strong>{{ dataQuality.duplicateCount }} 条</strong>
          </div>
          <div class="info-item">
            <span>覆盖老人</span>
            <strong>{{ dataQuality.elderCount }} 人</strong>
          </div>
        </div>
        <p class="algo-note">标签口径：{{ dataQuality?.labelDefinition || '训练后生成' }}</p>
        <p class="algo-note">防泄漏：{{ dataQuality?.leakageGuard || '训练后生成' }}</p>
        <p v-for="warning in dataQuality?.warnings || []" :key="warning" class="algo-note warn">
          {{ warning }}
        </p>
      </section>

      <section class="panel info-panel">
        <div class="panel-title">模型卡与数据口径</div>
        <div class="info-grid">
          <div class="info-item"><span>模型版本</span><strong>{{ model.version }}</strong></div>
          <div class="info-item"><span>训练时间</span><strong>{{ model.trainedAt }}</strong></div>
          <div class="info-item"><span>样本总数</span><strong>{{ dataset.total }} 条</strong></div>
          <div class="info-item"><span>正样本占比</span><strong>{{ toPercent(model.positiveRate) }}%</strong></div>
          <div class="info-item"><span>训练 / 校准 / 测试</span><strong>{{ dataset.trainSize }} / {{ dataset.calibrationSize ?? '—' }} / {{ dataset.testSize }}</strong></div>
          <div class="info-item"><span>AUC 95% 置信区间</span><strong>{{ model.aucCiLower != null ? `${model.aucCiLower} ~ ${model.aucCiUpper}` : '—' }}</strong></div>
          <div class="info-item"><span>判定阈值</span><strong>{{ model.bestThreshold }}</strong></div>
        </div>
        <p class="algorithm">{{ model.algorithm }}</p>
        <ul class="notes">
          <li v-for="(note, index) in card?.notes || []" :key="index">{{ note }}</li>
          <li v-for="(warning, index) in model.warnings || []" :key="`w-${index}`" class="warning">
            {{ warning }}
          </li>
        </ul>
      </section>
      </div>
    </template>

    <div v-else class="panel empty-panel">
      <el-empty description="尚未训练风险模型">
        <template #image>
          <div class="empty-icon">AI</div>
        </template>
        <p class="empty-text">
          {{ card?.hint || '点击下方按钮，读取最近 90 天真实用药记录完成一次离线训练。' }}
        </p>
        <el-button v-if="!readonly" type="primary" :loading="training" @click="handleTrain">开始训练</el-button>
        <p v-else class="empty-text">平台管理员仅可查看模型状态，训练与版本切换请使用社区管理员账号。</p>
      </el-empty>
    </div>
  </div>
</template>

<style scoped>
.model-center {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.head-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

/* 首屏判读：先说能不能用，再说指标。门禁没过时漂亮 AUC 不能当结论 */
.verdict {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  padding: 18px 20px 18px 22px;
  border: 1px solid var(--app-border);
  border-left: 4px solid var(--app-border-strong);
  border-radius: var(--app-radius-lg);
  background: var(--app-surface);
  box-shadow: var(--app-shadow-sm);
}

.verdict.bad {
  border-left-color: #dc2626;
  background: linear-gradient(90deg, #fef2f2 0%, var(--app-surface) 46%);
}

.verdict.good {
  border-left-color: var(--app-primary);
  background: linear-gradient(90deg, #f0fdfa 0%, var(--app-surface) 46%);
}

.verdict.unknown {
  border-left-color: #f59e0b;
  background: linear-gradient(90deg, #fffbeb 0%, var(--app-surface) 46%);
}

.verdict-badge {
  display: inline-block;
  padding: 1px 9px;
  border-radius: 999px;
  font-size: 11px;
  line-height: 18px;
  color: #fff;
  background: var(--app-text-muted);
}

.verdict.bad .verdict-badge {
  background: #dc2626;
}

.verdict.good .verdict-badge {
  background: var(--app-primary);
}

.verdict.unknown .verdict-badge {
  background: #f59e0b;
}

.verdict h3 {
  margin: 9px 0 0;
  font-size: 22px;
  font-weight: 700;
  color: var(--app-text);
}

.verdict p {
  margin: 6px 0 0;
  max-width: 66ch;
  font-size: 13px;
  line-height: 1.75;
  color: #5b6670;
}

.verdict-side {
  display: flex;
  flex-shrink: 0;
  flex-direction: column;
  align-items: flex-end;
  gap: 10px;
  padding-top: 4px;
}

.verdict-conclusion {
  font-size: 12px;
  color: var(--app-text-muted);
}

.verdict-actions {
  display: flex;
  gap: 8px;
}

/* 折叠条：标题里就把 8 类细节列清，不点开也知道里面是什么 */
.more-bar {
  display: flex;
  align-items: baseline;
  gap: 12px;
  width: 100%;
  padding: 12px 16px;
  border: 1px dashed var(--app-border);
  border-radius: var(--app-radius-lg);
  background: var(--app-surface-2);
  cursor: pointer;
  text-align: left;
  transition: border-color var(--app-transition), background var(--app-transition);
}

.more-bar:hover {
  border-color: var(--app-primary);
  background: #f0fdfa;
}

.more-main {
  flex-shrink: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--app-primary);
}

.more-sub {
  flex: 1;
  overflow: hidden;
  font-size: 12px;
  color: var(--app-text-muted);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.more-arrow {
  font-size: 14px;
  color: var(--app-text-muted);
  transition: transform var(--app-transition);
}

.more-bar.open .more-arrow {
  transform: rotate(180deg);
}

.detail-stack {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.kpi-grid {
  display: grid;
  grid-template-columns: 1.7fr 1fr 1fr 1fr;
  gap: 12px;
}

/* 主指标单独放大：四个卡等宽时，眼睛没有落点 */
.kpi-card.primary {
  border-color: #b6e3dd;
  background: linear-gradient(135deg, #f0fdfa 0%, var(--app-surface) 64%);
}

.kpi-card.primary .kpi-value {
  font-size: 46px;
  letter-spacing: -0.02em;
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
  background: radial-gradient(circle, rgba(13, 148, 136, 0.09), transparent 70%);
  pointer-events: none;
}

.kpi-card:hover {
  transform: translateY(-2px);
  border-color: var(--app-border-strong);
  box-shadow: var(--app-shadow-md);
}

.kpi-label {
  font-size: 12px;
  color: var(--app-text-muted);
}

.kpi-value {
  margin-top: 6px;
  font-size: 27px;
  font-weight: 700;
  line-height: 1.15;
  color: #0f766e;
}

.kpi-suffix {
  margin-left: 3px;
  font-size: 12px;
  font-weight: 400;
  color: var(--app-text-muted);
}

.kpi-hint {
  margin-top: 5px;
  font-size: 12px;
  color: var(--app-text-muted);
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
  color: var(--app-text);
}

.panel-sub {
  margin: 4px 0 8px;
  font-size: 12px;
  color: var(--app-text-muted);
  line-height: 1.6;
}

.chart {
  height: 260px;
}

/* 首屏主图独占一行，比原来并排时更高 */
.chart-tall {
  height: 320px;
}

.matrix {
  display: grid;
  grid-template-columns: 76px minmax(0, 1fr) minmax(0, 1fr);
  gap: 8px;
  margin-top: 12px;
}

.matrix-corner {
  min-height: 24px;
}

.matrix-head,
.matrix-side {
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  color: var(--app-text-muted);
}

.matrix-cell {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  min-height: 84px;
  border-radius: var(--app-radius-md);
  border: 1px solid var(--app-border);
  background: var(--app-surface-2);
}

.matrix-cell strong {
  font-size: 24px;
  line-height: 1;
}

.matrix-cell span {
  font-size: 11px;
  color: var(--app-text-muted);
}

.matrix-cell.good {
  background: rgba(13, 148, 136, 0.08);
  border-color: rgba(13, 148, 136, 0.25);
  color: #0f766e;
}

.matrix-cell.warn {
  background: rgba(220, 38, 38, 0.07);
  border-color: rgba(220, 38, 38, 0.2);
  color: #b91c1c;
}

.info-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.info-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.info-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  border-radius: var(--app-radius-md);
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
}

.info-item span {
  font-size: 12px;
  color: var(--app-text-muted);
}

.info-item strong {
  font-size: 13px;
  color: var(--app-text);
  word-break: break-all;
}

.algorithm {
  margin: 0;
  font-size: 12px;
  color: var(--app-text-muted);
}

.notes {
  margin: 0;
  padding-left: 18px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: var(--app-text-muted);
  line-height: 1.7;
}

.notes .warning {
  color: #b45309;
}

.empty-panel {
  padding: 32px 18px;
}

.empty-icon {
  width: 72px;
  height: 72px;
  margin: 0 auto;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  background: rgba(13, 148, 136, 0.08);
  color: var(--app-primary);
  font-size: 22px;
  font-weight: 700;
  letter-spacing: 1px;
}

.empty-text {
  margin: 0 0 14px;
  font-size: 13px;
  color: var(--app-text-muted);
  max-width: 460px;
  line-height: 1.7;
}

@media (max-width: 1100px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .chart-grid,
  .bottom-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .info-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .kpi-grid,
  .info-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
.calib-metrics {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 8px;
  font-size: 12px;
  color: var(--app-text-muted);
}

.calib-metrics strong {
  color: var(--app-primary);
}

.verify-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-top: 8px;
}

.verify-item {
  padding: 12px;
  border: 1px solid var(--app-border);
  border-radius: 10px;
  background: var(--app-surface-2);
}

.verify-label {
  font-size: 12px;
  color: var(--app-text-muted);
}

.verify-value {
  margin-top: 4px;
  font-size: 20px;
  font-weight: 700;
  color: var(--app-text);
}

.verify-meta {
  margin-top: 2px;
  font-size: 11px;
  color: var(--app-text-muted);
}

.gate-alert {
  margin-bottom: 14px;
}

.version-panel {
  margin-bottom: 16px;
}

.version-table {
  margin-top: 10px;
}

.algo-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 8px;
}

.algo-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  font-size: 13px;
  color: #475569;
}

.algo-item strong {
  font-size: 15px;
  color: var(--app-text);
  text-align: right;
  line-height: 1.5;
}

.algo-item em {
  display: block;
  font-style: normal;
  font-size: 12px;
  font-weight: 400;
  color: var(--app-text-muted);
}

.algo-note {
  margin-top: 10px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--app-text-muted);
}

.algo-note.warn {
  margin-top: 6px;
  color: #b45309;
}

.drift-summary {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 8px 0 4px;
  font-size: 12px;
  color: var(--app-text-muted);
}

.drift-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.drift-row {
  display: grid;
  grid-template-columns: 1fr 60px 64px;
  align-items: center;
  gap: 8px;
  padding: 7px 10px;
  border-radius: 8px;
  background: var(--app-surface-2);
  font-size: 12px;
  color: #475569;
}

.drift-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.drift-value {
  font-weight: 600;
  color: var(--app-text);
}

.drift-chart {
  height: 190px;
  margin-top: 8px;
}

.group-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 10px;
  margin-bottom: 14px;
}

.group-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 10px 12px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
}

.group-item strong {
  font-size: 18px;
  color: var(--app-text);
}

.group-item em {
  font-style: normal;
  font-size: 11px;
  color: var(--app-text-muted);
}

.quality-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: 8px 16px;
  margin-bottom: 10px;
}

.retrain-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 8px;
  padding: 8px 10px;
  border-radius: 8px;
  background: #ecfdf5;
  color: #0f766e;
  font-size: 12px;
}

@media (max-width: 768px) {
  .verify-list {
    grid-template-columns: 1fr;
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 技术型页面：底色回暖白，状态收敛为浅底胶囊，指标数字统一等宽 */
.verdict {
  background: var(--app-surface, #fffdf8);
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.04), 0 18px 40px -30px rgba(10, 47, 43, 0.36);
}

.verdict.bad {
  border-left-color: var(--app-danger, #d95563);
  background: linear-gradient(90deg, rgba(217, 85, 99, 0.07), rgba(255, 253, 248, 0.96) 52%);
}

.verdict.good {
  border-left-color: var(--app-primary, #0f766e);
  background: linear-gradient(90deg, rgba(61, 214, 191, 0.12), rgba(255, 253, 248, 0.96) 52%);
}

.verdict.unknown {
  border-left-color: var(--app-accent, #d99a4e);
  background: linear-gradient(90deg, rgba(217, 154, 78, 0.1), rgba(255, 253, 248, 0.96) 52%);
}

.verdict-badge {
  padding: 2px 10px;
  font-size: 11px;
  font-weight: 650;
  letter-spacing: 0.02em;
  color: var(--app-text-sub, #4d605b);
  background: var(--app-surface-2, #faf7ef);
  box-shadow: inset 0 0 0 1px var(--app-border, rgba(16, 39, 36, 0.09));
}

.verdict.bad .verdict-badge {
  color: #a83b47;
  background: rgba(217, 85, 99, 0.1);
  box-shadow: inset 0 0 0 1px rgba(217, 85, 99, 0.22);
}

.verdict.good .verdict-badge {
  color: #0b5751;
  background: rgba(61, 214, 191, 0.14);
  box-shadow: inset 0 0 0 1px rgba(15, 118, 110, 0.22);
}

.verdict.unknown .verdict-badge {
  color: #8a5a1e;
  background: rgba(217, 154, 78, 0.14);
  box-shadow: inset 0 0 0 1px rgba(217, 154, 78, 0.26);
}

.verdict h3 {
  font-size: 23px;
  font-weight: 750;
  letter-spacing: -0.02em;
}

.verdict p {
  color: var(--app-text-sub, #4d605b);
  line-height: 1.8;
}

.verdict-conclusion {
  color: var(--app-text-muted, #8a9a94);
  font-variant-numeric: tabular-nums;
}

.more-bar {
  padding: 13px 18px;
  background: var(--app-surface-2, #faf7ef);
}

.more-bar:hover {
  border-color: rgba(15, 118, 110, 0.35);
  background: var(--app-primary-soft, #e9f4f1);
}

.more-main {
  color: var(--app-primary, #0f766e);
  font-weight: 700;
}

.more-sub,
.more-arrow {
  color: var(--app-text-muted, #8a9a94);
}

.kpi-card {
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.04), 0 16px 34px -26px rgba(10, 47, 43, 0.34);
}

.kpi-card.primary {
  border-color: rgba(15, 118, 110, 0.22);
  background: linear-gradient(140deg, rgba(61, 214, 191, 0.14), rgba(255, 253, 248, 0.98) 62%);
}

.kpi-card::after {
  background: radial-gradient(circle, rgba(61, 214, 191, 0.12), transparent 70%);
}

.kpi-label {
  font-size: 11.5px;
  letter-spacing: 0.04em;
  color: var(--app-text-muted, #8a9a94);
}

.kpi-value {
  font-size: 30px;
  font-weight: 750;
  letter-spacing: -0.02em;
  font-variant-numeric: tabular-nums;
  color: var(--app-primary, #0f766e);
}

.kpi-card.primary .kpi-value {
  font-size: 44px;
}

.kpi-suffix,
.kpi-hint {
  color: var(--app-text-muted, #8a9a94);
}

.kpi-hint {
  font-size: 11.5px;
  line-height: 1.5;
}

.panel {
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.04), 0 14px 30px -26px rgba(10, 47, 43, 0.3);
}

.panel-title {
  font-size: 15px;
  font-weight: 720;
  letter-spacing: -0.01em;
  color: var(--app-ink, #082521);
}

.panel-sub {
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--app-text-muted, #8a9a94);
}

.chart,
.chart-tall,
.drift-chart {
  background: var(--app-surface-2, #faf7ef);
  border-radius: var(--app-radius-md, 14px);
  box-shadow: inset 0 0 0 1px var(--app-border, rgba(16, 39, 36, 0.09));
}

.matrix-cell {
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-surface-2, #faf7ef);
}

.matrix-cell strong {
  font-size: 26px;
  font-weight: 750;
  font-variant-numeric: tabular-nums;
}

.matrix-cell.good {
  background: rgba(61, 214, 191, 0.1);
  border-color: rgba(15, 118, 110, 0.2);
  color: #0b5751;
}

.matrix-cell.warn {
  background: rgba(217, 85, 99, 0.08);
  border-color: rgba(217, 85, 99, 0.18);
  color: #a83b47;
}

.matrix-head,
.matrix-side {
  font-size: 11.5px;
  color: var(--app-text-muted, #8a9a94);
}

.info-item,
.verify-item,
.algo-item,
.drift-row {
  background: var(--app-surface-2, #faf7ef);
  border-color: var(--app-border, rgba(16, 39, 36, 0.09));
}

.info-item strong,
.verify-value,
.algo-item strong,
.drift-value {
  font-variant-numeric: tabular-nums;
}

.verify-value {
  font-size: 21px;
  font-weight: 750;
}

.retrain-row {
  border: 1px solid rgba(15, 118, 110, 0.18);
  background: var(--app-primary-soft, #e9f4f1);
  color: #0b5751;
}

.algo-note {
  line-height: 1.7;
  color: var(--app-text-muted, #8a9a94);
}

.empty-icon {
  background: var(--app-primary-soft, #e9f4f1);
  color: var(--app-primary, #0f766e);
  font-weight: 750;
  letter-spacing: 0.06em;
}

.empty-text {
  line-height: 1.8;
  color: var(--app-text-sub, #4d605b);
}

.calib-metrics {
  color: var(--app-text-sub, #4d605b);
}

.calib-metrics strong {
  color: var(--app-primary, #0f766e);
  font-variant-numeric: tabular-nums;
}

.group-item {
  border-color: var(--app-border, rgba(16, 39, 36, 0.09));
  background: var(--app-surface-2, #faf7ef);
}

.group-item strong {
  font-weight: 750;
  font-variant-numeric: tabular-nums;
  color: var(--app-ink, #082521);
}
</style>

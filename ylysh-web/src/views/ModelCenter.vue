<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import echarts from '../utils/echarts'
import { getModelCard, trainModel } from '../api/model'

const card = ref(null)
const loading = ref(false)
const training = ref(false)
const rocRef = ref(null)
const importanceRef = ref(null)
const lossRef = ref(null)
let rocChart = null
let importanceChart = null
let lossChart = null

const model = computed(() => card.value?.model || null)
const trained = computed(() => Boolean(card.value?.trained && model.value))
const metrics = computed(() => model.value?.bestMetrics || model.value?.metrics || null)
const dataset = computed(() => model.value?.dataset || null)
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
    { label: '测试集 AUC', value: metric.auc, suffix: '', hint: '越接近 1 越好' },
    { label: '召回率', value: toPercent(metric.recall), suffix: '%', hint: '漏服样本被提前发现的比例' },
    { label: '精确率', value: toPercent(metric.precision), suffix: '%', hint: '预警中真实漏服的比例' },
    { label: 'F1 分数', value: metric.f1, suffix: '', hint: '精确率与召回率的调和平均' }
  ]
})

function toPercent(value) {
  return Math.round((Number(value) || 0) * 1000) / 10
}

async function load() {
  loading.value = true
  try {
    card.value = await getModelCard()
    await nextTick()
    renderCharts()
  } catch (error) {
    ElMessage.error(error?.message || '模型卡加载失败')
  } finally {
    loading.value = false
  }
}

async function handleTrain() {
  training.value = true
  try {
    const result = await trainModel()
    card.value = result
    if (result?.trained) {
      ElMessage.success(result?.message || '模型训练完成')
    } else {
      ElMessage.warning(result?.hint || result?.message || '训练未完成，请检查历史数据')
    }
    await nextTick()
    renderCharts()
  } catch (error) {
    ElMessage.error(error?.message || '模型训练失败')
  } finally {
    training.value = false
  }
}

function renderCharts() {
  renderRoc()
  renderImportance()
  renderLoss()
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
        nameTextStyle: { fontSize: 11, color: '#94a3b8' },
        axisLabel: { formatter: '{value}', fontSize: 10 },
        splitLine: { lineStyle: { color: '#f1f5f9' } }
      },
      yAxis: {
        type: 'value',
        min: 0,
        max: 100,
        name: '召回率 %',
        nameTextStyle: { fontSize: 11, color: '#94a3b8' },
        axisLabel: { formatter: '{value}', fontSize: 10 },
        splitLine: { lineStyle: { color: '#f1f5f9' } }
      },
      series: [
        {
          name: 'ROC',
          type: 'line',
          smooth: true,
          symbolSize: 5,
          data,
          itemStyle: { color: '#0d9488' },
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
        splitLine: { lineStyle: { color: '#f1f5f9' } }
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
              color: item.weight >= 0 ? '#dc2626' : '#0d9488',
              borderRadius: [0, 4, 4, 0]
            }
          })),
          label: { show: true, position: 'right', formatter: '{c}%', fontSize: 10, color: '#64748b' }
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
        nameTextStyle: { fontSize: 11, color: '#94a3b8' },
        axisLabel: { fontSize: 10 }
      },
      yAxis: {
        type: 'value',
        name: '损失',
        nameTextStyle: { fontSize: 11, color: '#94a3b8' },
        axisLabel: { fontSize: 10 },
        splitLine: { lineStyle: { color: '#f1f5f9' } }
      },
      series: [
        {
          name: '训练损失',
          type: 'line',
          smooth: true,
          symbolSize: 6,
          data: points.map((point) => point.loss),
          itemStyle: { color: '#2563eb' },
          areaStyle: { color: 'rgba(37,99,235,0.08)' }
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
    `- 训练/测试切分：${info.dataset?.trainSize} / ${info.dataset?.testSize}（分层留出 20%）`,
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

function handleResize() {
  rocChart?.resize()
  importanceChart?.resize()
  lossChart?.resize()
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
        <el-button size="small" type="primary" :loading="training" @click="handleTrain">
          {{ trained ? '重新训练' : '训练模型' }}
        </el-button>
      </div>
    </div>

    <template v-if="trained">
      <section class="kpi-grid">
        <div v-for="item in kpis" :key="item.label" class="kpi-card">
          <div class="kpi-label">{{ item.label }}</div>
          <div class="kpi-value">{{ item.value }}<span class="kpi-suffix">{{ item.suffix }}</span></div>
          <div class="kpi-hint">{{ item.hint }}</div>
        </div>
      </section>

      <section class="chart-grid">
        <div class="panel">
          <div class="panel-title">ROC 曲线</div>
          <p class="panel-sub">按 0.05 步长扫描阈值，曲线越靠左上角，区分漏服与非漏服的能力越强</p>
          <div ref="rocRef" class="chart"></div>
        </div>
        <div class="panel">
          <div class="panel-title">特征重要度</div>
          <p class="panel-sub">标准化权重绝对值归一化，红色表示提高漏服风险，绿色表示降低漏服风险</p>
          <div ref="importanceRef" class="chart"></div>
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

      <section class="panel info-panel">
        <div class="panel-title">模型卡与数据口径</div>
        <div class="info-grid">
          <div class="info-item"><span>模型版本</span><strong>{{ model.version }}</strong></div>
          <div class="info-item"><span>训练时间</span><strong>{{ model.trainedAt }}</strong></div>
          <div class="info-item"><span>样本总数</span><strong>{{ dataset.total }} 条</strong></div>
          <div class="info-item"><span>正样本占比</span><strong>{{ toPercent(model.positiveRate) }}%</strong></div>
          <div class="info-item"><span>训练 / 测试</span><strong>{{ dataset.trainSize }} / {{ dataset.testSize }}</strong></div>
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
    </template>

    <div v-else class="panel empty-panel">
      <el-empty description="尚未训练风险模型">
        <template #image>
          <div class="empty-icon">AI</div>
        </template>
        <p class="empty-text">
          {{ card?.hint || '点击下方按钮，读取最近 90 天真实用药记录完成一次离线训练。' }}
        </p>
        <el-button type="primary" :loading="training" @click="handleTrain">开始训练</el-button>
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
  color: #8a9199;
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
  color: #8a9199;
}

.kpi-hint {
  margin-top: 5px;
  font-size: 12px;
  color: #8a9199;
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
}

.panel-sub {
  margin: 4px 0 8px;
  font-size: 12px;
  color: #8a9199;
  line-height: 1.6;
}

.chart {
  height: 260px;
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
  color: #64748b;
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
  background: #f8fafc;
}

.matrix-cell strong {
  font-size: 24px;
  line-height: 1;
}

.matrix-cell span {
  font-size: 11px;
  color: #64748b;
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
  background: #f8fafc;
  border: 1px solid var(--app-border);
}

.info-item span {
  font-size: 12px;
  color: #8a9199;
}

.info-item strong {
  font-size: 13px;
  color: #1e293b;
  word-break: break-all;
}

.algorithm {
  margin: 0;
  font-size: 12px;
  color: #64748b;
}

.notes {
  margin: 0;
  padding-left: 18px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: #64748b;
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
  color: #0d9488;
  font-size: 22px;
  font-weight: 700;
  letter-spacing: 1px;
}

.empty-text {
  margin: 0 0 14px;
  font-size: 13px;
  color: #64748b;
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
</style>

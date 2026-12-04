<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import echarts from '../utils/echarts'
import { useElderStore } from '../stores/elder'
import { createVital, deleteVital, getVitalSummary, getVitals } from '../api/familyExt'
import {
  VITAL_TYPES,
  buildVitalPayload,
  emptyDraft,
  formatVital,
  nowText,
  shortTime,
  typeMeta,
  validateDraft
} from '../utils/vitals'

const { activeElderId, activeElder } = useElderStore()

const loading = ref(false)
const submitting = ref(false)
const summary = ref({ types: [], total: 0 })
const recent = ref([])
const selectedType = ref('bp')
const draft = reactive(emptyDraft())

const chartRef = ref(null)
let chart = null

const current = computed(() =>
  summary.value.types.find((item) => item.type === selectedType.value) || null
)
const hasAny = computed(() => (summary.value.types?.length || 0) > 0)

function typeStat(type) {
  return summary.value.types.find((item) => item.type === type) || null
}

function levelClass(level) {
  if (level === 'high') return 'lv-high'
  if (level === 'low') return 'lv-low'
  return 'lv-normal'
}

function currentValueOf(item) {
  if (!item?.latest) return '—'
  return formatVital(item.latest)
}

// 快速切换老人时，旧请求可能后到；用序号丢弃过期响应，避免A老人的数据写进B老人页面
let loadSeq = 0

function clearSummary() {
  summary.value = { types: [], total: 0 }
  recent.value = []
  chart?.clear()
}

async function load() {
  const elderId = activeElderId.value
  const seq = ++loadSeq
  if (!elderId) {
    clearSummary()
    loading.value = false
    return
  }
  loading.value = true
  try {
    const [summaryData, list] = await Promise.all([
      getVitalSummary(elderId, 30),
      getVitals(elderId, { days: 30 })
    ])
    if (seq !== loadSeq) return
    summary.value = { types: summaryData.types || [], total: summaryData.total || 0 }
    recent.value = Array.isArray(list) ? list.slice(0, 20) : []
    // 当前选中的类型没有数据时自动切到第一个有数据的类型，避免图表空着
    if (!summary.value.types.some((item) => item.type === selectedType.value) && hasAny.value) {
      selectedType.value = summary.value.types[0].type
    }
    await nextTick()
    if (seq !== loadSeq) return
    renderChart()
  } catch (error) {
    if (seq !== loadSeq) return
    // 失败时清空，避免把上一位老人的体征留在新老人名下
    clearSummary()
    ElMessage.error(error?.friendlyMessage || '体征数据加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function renderChart() {
  if (!chartRef.value) return
  if (!chart) chart = echarts.init(chartRef.value)
  const item = current.value
  if (!item || !item.points?.length) {
    chart.clear()
    return
  }
  const times = item.points.map((point) => point.time)
  const isBp = item.type === 'bp'
  const series = isBp
    ? [
        {
          name: '收缩压',
          type: 'line',
          smooth: true,
          symbolSize: 6,
          data: item.points.map((point) => point.systolic),
          lineStyle: { width: 2.5, color: '#0f766e' },
          itemStyle: { color: '#0f766e' },
          areaStyle: { color: 'rgba(15, 118, 110, 0.08)' }
        },
        {
          name: '舒张压',
          type: 'line',
          smooth: true,
          symbolSize: 5,
          data: item.points.map((point) => point.diastolic),
          lineStyle: { width: 2, color: '#d9822b' },
          itemStyle: { color: '#d9822b' }
        }
      ]
    : [
        {
          name: item.typeText,
          type: 'line',
          smooth: true,
          symbolSize: 6,
          data: item.points.map((point) => Number(point.value)),
          lineStyle: { width: 2.5, color: '#0f766e' },
          itemStyle: { color: '#0f766e' },
          areaStyle: { color: 'rgba(15, 118, 110, 0.08)' }
        }
      ]
  chart.setOption(
    {
      grid: { left: 44, right: 18, top: 36, bottom: 34 },
      tooltip: { trigger: 'axis' },
      legend: isBp ? { top: 4, right: 8, itemWidth: 12, itemHeight: 8 } : { show: false },
      xAxis: {
        type: 'category',
        data: times,
        boundaryGap: false,
        axisLine: { lineStyle: { color: '#d8e3df' } },
        axisLabel: { color: '#7b8c87', fontSize: 11 }
      },
      yAxis: {
        type: 'value',
        scale: true,
        name: item.unit,
        nameTextStyle: { color: '#94a5a0', fontSize: 11 },
        splitLine: { lineStyle: { color: '#eef4f1' } },
        axisLabel: { color: '#7b8c87', fontSize: 11 }
      },
      series
    },
    true
  )
}

function pickType(type) {
  selectedType.value = type
  renderChart()
}

function onResize() {
  chart?.resize()
}

async function submit() {
  const elderId = activeElderId.value
  if (!elderId) {
    ElMessage.warning('请先绑定老人')
    return
  }
  const error = validateDraft(draft)
  if (error) {
    ElMessage.warning(error)
    return
  }
  submitting.value = true
  try {
    await createVital(buildVitalPayload(elderId, draft))
    ElMessage.success('已记录')
    const type = draft.type
    Object.assign(draft, emptyDraft())
    draft.type = type
    // 记录后自动切到刚录入的类型，让家属马上看到趋势变化
    selectedType.value = type
    await load()
  } catch (err) {
    ElMessage.error(err?.friendlyMessage || '记录失败，请稍后重试')
  } finally {
    submitting.value = false
  }
}

async function remove(vital) {
  try {
    await ElMessageBox.confirm(
      `删除 ${vital.typeText} ${formatVital(vital)}（${shortTime(vital.measuredAt)}）？`,
      '删除体征记录',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await deleteVital(vital.id)
    ElMessage.success('已删除')
    await load()
  } catch (err) {
    ElMessage.error(err?.friendlyMessage || '删除失败')
  }
}

watch(activeElderId, () => {
  // 先清空上一人的数据与图表，加载期间不展示错人的体征
  clearSummary()
  selectedType.value = 'bp'
  load()
})
watch(selectedType, renderChart)

onMounted(async () => {
  Object.assign(draft, emptyDraft())
  await load()
  window.addEventListener('resize', onResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  chart?.dispose()
  chart = null
})
</script>

<template>
  <div v-loading="loading" class="vitals-panel">
    <div v-if="!activeElderId" class="empty-state">
      还没有绑定老人，先到
      <el-link type="primary" underline="never" @click="$router.push('/elders')">老人绑定</el-link>
      完成绑定。
    </div>

    <template v-else>
      <div class="summary-row">
        <button
          v-for="item in VITAL_TYPES"
          :key="item.value"
          type="button"
          class="summary-card"
          :class="{ active: selectedType === item.value, empty: !typeStat(item.value) }"
          @click="pickType(item.value)"
        >
          <span class="summary-label">{{ item.label }}</span>
          <span class="summary-value">{{ currentValueOf(typeStat(item.value)) }}</span>
          <span
            v-if="typeStat(item.value)?.latest"
            class="summary-level"
            :class="levelClass(typeStat(item.value).latest.level)"
          >
            {{ typeStat(item.value).latest.levelText }}
            <em v-if="typeStat(item.value).abnormalCount">
              · 近30天 {{ typeStat(item.value).abnormalCount }} 次越界
            </em>
          </span>
          <span v-else class="summary-hint">还没有记录</span>
        </button>
      </div>

      <div class="chart-card">
        <div class="chart-head">
          <div>
            <span class="chart-title">{{ typeMeta(selectedType).label }}趋势</span>
            <span class="chart-sub">
              {{ current?.reference ? `参考范围 ${current.reference}` : '近 30 天记录' }}
            </span>
          </div>
          <span v-if="current" class="chart-meta">
            <template v-if="current.type === 'bp'">
              平均 {{ current.avgSystolic ?? '—' }}/{{ current.avgDiastolic ?? '—' }} mmHg
            </template>
            <template v-else>
              平均 {{ current.avgValue ?? '—' }} {{ current.unit }}
            </template>
          </span>
        </div>
        <div v-show="current?.points?.length" ref="chartRef" class="chart"></div>
        <div v-if="!current?.points?.length" class="chart-empty">还没有{{ typeMeta(selectedType).label }}记录，先录入一条。</div>
      </div>

      <div class="grid">
        <el-card shadow="never" class="panel">
          <div class="panel-head">
            <span class="panel-title">录入{{ activeElder?.name || '老人' }}的体征</span>
            <span class="panel-sub">测量后尽快录入，趋势才准</span>
          </div>
          <el-form label-position="top" class="vital-form" @submit.prevent>
            <el-form-item label="类型">
              <el-radio-group v-model="draft.type">
                <el-radio-button v-for="item in VITAL_TYPES" :key="item.value" :value="item.value">
                  {{ item.label }}
                </el-radio-button>
              </el-radio-group>
            </el-form-item>
            <el-form-item v-if="draft.type === 'bp'" label="血压（收缩压 / 舒张压 mmHg）">
              <div class="bp-inputs">
                <el-input-number v-model="draft.systolic" :min="40" :max="280" :controls="false" placeholder="收缩压" />
                <span class="bp-slash">/</span>
                <el-input-number v-model="draft.diastolic" :min="20" :max="180" :controls="false" placeholder="舒张压" />
              </div>
            </el-form-item>
            <el-form-item v-else :label="`${typeMeta(draft.type).label}（${typeMeta(draft.type).unit}）`">
              <el-input-number
                v-model="draft.value"
                :controls="false"
                :precision="draft.type === 'weight' ? 1 : draft.type === 'glucose' ? 1 : 0"
                :placeholder="typeMeta(draft.type).placeholder"
                style="width: 100%"
              />
            </el-form-item>
            <el-form-item label="测量时间">
              <el-date-picker
                v-model="draft.measuredAt"
                type="datetime"
                value-format="YYYY-MM-DD HH:mm:ss"
                format="MM-DD HH:mm"
                :clearable="false"
                style="width: 100%"
              />
            </el-form-item>
            <el-form-item label="备注（可选）">
              <el-input v-model="draft.note" maxlength="200" placeholder="如：晨起空腹 / 餐后2小时 / 服药后" />
            </el-form-item>
            <div class="form-actions">
              <el-button type="primary" :loading="submitting" @click="submit">保存记录</el-button>
              <el-button text @click="Object.assign(draft, emptyDraft())">清空</el-button>
            </div>
            <p class="form-hint">当前时间：{{ nowText().slice(0, 16) }}</p>
          </el-form>
        </el-card>

        <el-card shadow="never" class="panel">
          <div class="panel-head">
            <span class="panel-title">最近记录</span>
            <span class="panel-sub">近 30 天 {{ summary.total }} 条</span>
          </div>
          <div v-if="!recent.length" class="empty">还没有体征记录。</div>
          <ul v-else class="record-list">
            <li v-for="item in recent" :key="item.id" class="record-row">
              <span class="record-type">{{ item.typeText }}</span>
              <span class="record-value">{{ formatVital(item) }}</span>
              <span class="record-level" :class="levelClass(item.level)">{{ item.levelText }}</span>
              <span class="record-time">{{ shortTime(item.measuredAt) }}</span>
              <button type="button" class="record-del" title="删除" @click="remove(item)">删除</button>
            </li>
          </ul>
        </el-card>
      </div>
    </template>
  </div>
</template>

<style scoped>
.vitals-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.summary-row {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 10px;
}

.summary-card {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 14px 16px;
  text-align: left;
  border: 1px solid var(--app-border, #e3ebe8);
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-card, #fffdf8);
  cursor: pointer;
  transition: transform 0.18s ease, border-color 0.18s ease, box-shadow 0.18s ease;
}

.summary-card:hover {
  transform: translateY(-1px);
  border-color: var(--app-primary, #0f766e);
}

.summary-card.active {
  border-color: var(--app-primary, #0f766e);
  box-shadow: 0 0 0 3px rgba(15, 118, 110, 0.1);
}

.summary-card.empty {
  opacity: 0.72;
}

.summary-label {
  font-size: 12px;
  color: var(--app-text-sub, #5c6f6a);
}

.summary-value {
  font-size: 20px;
  font-weight: 700;
  color: var(--app-text, #1f2f2b);
  font-variant-numeric: tabular-nums;
}

.summary-level {
  font-size: 11.5px;
  font-weight: 600;
}

.summary-level em {
  font-style: normal;
  font-weight: 400;
  color: var(--app-text-sub, #6b7d78);
}

.summary-hint {
  font-size: 11.5px;
  color: var(--app-text-sub, #8a9a95);
}

.lv-normal { color: #0f766e; }
.lv-high { color: #c2410c; }
.lv-low { color: #1d6fb8; }

.chart-card {
  padding: 14px 16px 8px;
  border: 1px solid var(--app-border, #e3ebe8);
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-card, #fffdf8);
}

.chart-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 6px;
}

.chart-title {
  font-size: 14px;
  font-weight: 650;
  color: var(--app-text, #1f2f2b);
}

.chart-sub,
.chart-meta {
  margin-left: 8px;
  font-size: 11.5px;
  color: var(--app-text-sub, #7b8c87);
}

.chart {
  width: 100%;
  height: 240px;
}

.chart-empty {
  padding: 70px 0;
  text-align: center;
  font-size: 12.5px;
  color: var(--app-text-sub, #8a9a95);
}

.grid {
  display: grid;
  grid-template-columns: minmax(0, 0.95fr) minmax(0, 1.05fr);
  gap: 14px;
}

.panel {
  border-radius: var(--app-radius-md, 14px);
}

.panel-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 12px;
}

.panel-title {
  font-size: 13.5px;
  font-weight: 650;
  color: var(--app-text, #1f2f2b);
}

.panel-sub {
  font-size: 11.5px;
  color: var(--app-text-sub, #7b8c87);
}

.bp-inputs {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}

.bp-inputs :deep(.el-input-number) {
  flex: 1;
}

.bp-slash {
  color: var(--app-text-sub, #7b8c87);
}

.form-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.form-hint {
  margin: 8px 0 0;
  font-size: 11px;
  color: var(--app-text-sub, #8a9a95);
}

.empty,
.empty-state {
  padding: 28px 8px;
  text-align: center;
  font-size: 12.5px;
  color: var(--app-text-sub, #7b8c87);
}

.record-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.record-row {
  display: grid;
  grid-template-columns: 52px minmax(0, 1fr) 48px 92px 44px;
  align-items: center;
  gap: 6px;
  padding: 8px 4px;
  border-bottom: 1px dashed var(--app-border, #eef3f1);
  font-size: 12.5px;
}

.record-row:last-child {
  border-bottom: none;
}

.record-type {
  color: var(--app-text-sub, #5c6f6a);
}

.record-value {
  font-weight: 600;
  color: var(--app-text, #1f2f2b);
  font-variant-numeric: tabular-nums;
}

.record-level {
  font-size: 11.5px;
  font-weight: 600;
}

.record-time {
  color: var(--app-text-sub, #8a9a95);
  font-size: 11.5px;
}

.record-del {
  border: none;
  background: transparent;
  color: #b45b5b;
  font-size: 11.5px;
  cursor: pointer;
  padding: 2px;
}

.record-del:hover {
  text-decoration: underline;
}

@media (max-width: 1080px) {
  .summary-row {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 720px) {
  .summary-row {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .record-row {
    grid-template-columns: 46px minmax(0, 1fr) 44px 78px;
  }

  .record-del {
    display: none;
  }
}
</style>

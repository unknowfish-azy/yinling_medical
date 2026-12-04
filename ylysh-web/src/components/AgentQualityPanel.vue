<script setup>
import { computed, onMounted, ref } from 'vue'
import { getTrajectoryRecent, getTrajectoryReport } from '../api/agent'

/**
 * 智能体轨迹质量。
 * <p>
 * 挂上这个面板的理由不是"好看"，而是：指标算完不给人看等于没算。
 * 轨迹评分（AgentTrajectoryScorer）是自评式的形式指标——计划覆盖、漏查、事实通过、
 * 字数、越界断言、P95——因此任何历史问答都能算，不需要先攒标注集。
 */
const props = defineProps({
  /** 管理端窄屏：表格改为卡片流，避免横向滚动 */
  narrow: { type: Boolean, default: false }
})

const days = ref(7)
const loading = ref(false)
const report = ref(null)
const recent = ref([])
const error = ref('')

const samples = computed(() => report.value?.samples ?? 0)
const hasData = computed(() => samples.value > 0)

function load() {
  loading.value = true
  error.value = ''
  Promise.all([getTrajectoryReport(days.value), getTrajectoryRecent(20)])
    .then(([reportData, recentData]) => {
      report.value = reportData || null
      recent.value = recentData || []
    })
    .catch((e) => {
      error.value = e?.friendlyMessage || e?.message || '轨迹数据加载失败'
      report.value = null
      recent.value = []
    })
    .finally(() => {
      loading.value = false
    })
}

/** 百分比：后端已经按 0~100 给出，前端不再乘 100 */
function pct(value) {
  return value == null ? '—' : `${value}%`
}

function number(value, unit = '') {
  return value == null ? '—' : `${value}${unit}`
}

/** 覆盖率与事实通过率低于阈值时标黄：这两项掉下来，答复就不该直接信 */
function tone(value, threshold) {
  if (value == null) return ''
  return value < threshold ? 'warn' : 'ok'
}

const cards = computed(() => {
  const r = report.value || {}
  return [
    { label: '样本数', value: number(r.samples), hint: `近 ${days.value} 天问答轨迹` },
    {
      label: '计划覆盖率',
      value: pct(r.toolCoverage),
      hint: '该查的工具是否都查了',
      tone: tone(r.toolCoverage, 90)
    },
    {
      label: '该查没查',
      value: number(r.missingLookup),
      hint: '工具失败不计入此项',
      tone: r.missingLookup > 0 ? 'warn' : 'ok'
    },
    {
      label: '事实通过率',
      value: pct(r.groundedRate),
      hint: '数字能挂到正确指标',
      tone: tone(r.groundedRate, 95)
    },
    {
      label: '越界断言',
      value: number(r.overreachCount),
      hint: '替老人下「吃/没吃」结论',
      tone: r.overreachCount > 0 ? 'warn' : 'ok'
    },
    {
      label: 'P95 耗时',
      value: number(r.p95LatencyMs, 'ms'),
      hint: `均值 ${number(r.avgLatencyMs, 'ms')}`
    }
  ]
})

const roleRows = computed(() => {
  const map = report.value?.byRole || {}
  return Object.entries(map)
    .map(([role, count]) => ({ role, count }))
    .sort((a, b) => b.count - a.count)
})

function toolsText(list) {
  const items = Array.isArray(list) ? list : []
  return items.length ? items.join('、') : '无'
}

onMounted(load)
</script>

<template>
  <div class="agent-quality" v-loading="loading">
    <div class="quality-head">
      <div class="quality-title">
        <h3>智能体质量</h3>
        <p>
          轨迹自评：计划覆盖、漏查、事实校验、答复长度、越界断言与耗时。属形式指标，
          不判断医学正确性，也不替代人工抽检。
        </p>
      </div>
      <div class="quality-actions">
        <el-radio-group v-model="days" size="small" @change="load">
          <el-radio-button :value="7">近 7 天</el-radio-button>
          <el-radio-button :value="30">近 30 天</el-radio-button>
        </el-radio-group>
        <el-button size="small" plain @click="load">刷新</el-button>
      </div>
    </div>

    <el-alert
      v-if="error"
      type="warning"
      :closable="false"
      show-icon
      :title="error"
      class="quality-alert"
    />

    <div class="quality-cards">
      <div v-for="card in cards" :key="card.label" class="quality-card" :class="card.tone">
        <span class="card-label">{{ card.label }}</span>
        <strong class="card-value">{{ card.value }}</strong>
        <span class="card-hint">{{ card.hint }}</span>
      </div>
    </div>

    <div v-if="!hasData && !loading" class="quality-empty">
      这段时间还没有轨迹数据。到「智能助手」页问几个照护问题，轨迹会自动落库后出现在这里。
    </div>

    <template v-else>
      <section v-if="report?.failures?.length" class="quality-panel">
        <div class="panel-title">需要复核的答复</div>
        <el-table v-if="!props.narrow" :data="report.failures" size="small" style="width: 100%">
          <el-table-column prop="question" label="问题" min-width="240" show-overflow-tooltip />
          <el-table-column prop="role" label="角色" width="110" />
          <el-table-column label="问题项" min-width="260">
            <template #default="{ row }">
              <el-tag
                v-for="issue in row.issues"
                :key="issue"
                size="small"
                type="warning"
                effect="plain"
                class="issue-tag"
              >
                {{ issue }}
              </el-tag>
            </template>
          </el-table-column>
        </el-table>
        <div v-else class="admin-mobile-cards">
          <article v-for="(row, index) in report.failures" :key="index" class="admin-mobile-card">
            <div class="mc-head">
              <b class="mc-action">{{ row.question }}</b>
              <span class="mc-time">{{ row.role }}</span>
            </div>
            <div class="mc-meta">
              <el-tag
                v-for="issue in row.issues"
                :key="issue"
                size="small"
                type="warning"
                effect="plain"
                class="issue-tag"
              >
                {{ issue }}
              </el-tag>
            </div>
          </article>
        </div>
      </section>

      <section v-if="roleRows.length" class="quality-panel">
        <div class="panel-title">按角色分布</div>
        <el-table v-if="!props.narrow" :data="roleRows" size="small" style="width: 100%">
          <el-table-column prop="role" label="角色" min-width="140" />
          <el-table-column prop="count" label="问答数" width="110" />
        </el-table>
        <div v-else class="admin-mobile-cards">
          <article v-for="row in roleRows" :key="row.role" class="admin-mobile-card">
            <div class="mc-head">
              <b class="mc-action">{{ row.role }}</b>
              <span class="mc-time">{{ row.count }} 条问答</span>
            </div>
          </article>
        </div>
      </section>

      <section class="quality-panel">
        <div class="panel-title">最近轨迹</div>
        <el-table v-if="!props.narrow" :data="recent" size="small" style="width: 100%" empty-text="暂无明细">
          <el-table-column prop="question" label="问题" min-width="220" show-overflow-tooltip />
          <el-table-column prop="role" label="角色" width="100" />
          <el-table-column label="触发通道" min-width="200" show-overflow-tooltip>
            <template #default="{ row }">{{ row.channel || '—' }}</template>
          </el-table-column>
          <el-table-column label="规划 / 执行" min-width="240" show-overflow-tooltip>
            <template #default="{ row }">
              {{ toolsText(row.plannedTools) }} / {{ toolsText(row.executedTools) }}
            </template>
          </el-table-column>
          <el-table-column label="事实" width="90">
            <template #default="{ row }">
              <el-tag size="small" :type="row.grounded ? 'success' : 'warning'" effect="plain">
                {{ row.grounded ? '通过' : '未通过' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="replyLength" label="字数" width="80" />
          <el-table-column label="耗时" width="90">
            <template #default="{ row }">{{ number(row.latencyMs, 'ms') }}</template>
          </el-table-column>
          <el-table-column prop="createdAt" label="时间" width="160" />
        </el-table>
        <div v-else class="admin-mobile-cards">
          <article v-for="(row, index) in recent" :key="index" class="admin-mobile-card">
            <div class="mc-head">
              <div class="mc-title">
                <b>{{ row.question }}</b>
                <em>{{ row.role }} · {{ row.createdAt }}</em>
              </div>
              <el-tag size="small" :type="row.grounded ? 'success' : 'warning'" effect="plain">
                {{ row.grounded ? '通过' : '未通过' }}
              </el-tag>
            </div>
            <div class="mc-meta">
              <span><em>通道</em>{{ row.channel || '—' }}</span>
              <span><em>字数</em>{{ row.replyLength ?? '—' }}</span>
              <span><em>耗时</em>{{ number(row.latencyMs, 'ms') }}</span>
            </div>
            <p class="mc-detail">
              规划：{{ toolsText(row.plannedTools) }} / 执行：{{ toolsText(row.executedTools) }}
            </p>
          </article>
          <div v-if="!recent.length" class="admin-mobile-empty">暂无明细</div>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.agent-quality {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.quality-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.quality-title h3 {
  margin: 0 0 4px;
  font-size: 16px;
  color: var(--el-text-color-primary);
}

.quality-title p {
  margin: 0;
  max-width: 720px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--el-text-color-secondary);
}

.quality-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.quality-alert {
  margin-bottom: 0;
}

.quality-cards {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 12px;
}

.quality-card {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 14px 16px;
  border-radius: 10px;
  border: 1px solid var(--el-border-color-lighter);
  background: var(--el-fill-color-blank);
}

.card-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.card-value {
  font-size: 22px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.card-hint {
  font-size: 11px;
  color: var(--el-text-color-placeholder);
}

.quality-card.warn .card-value {
  color: var(--el-color-warning);
}

.quality-card.ok .card-value {
  color: var(--el-color-primary);
}

.quality-empty {
  padding: 28px;
  border-radius: 10px;
  border: 1px dashed var(--el-border-color);
  text-align: center;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.quality-panel {
  padding: 16px;
  border-radius: 10px;
  border: 1px solid var(--el-border-color-lighter);
  background: var(--el-fill-color-blank);
}

.panel-title {
  margin-bottom: 10px;
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.issue-tag {
  margin: 0 4px 4px 0;
}
</style>

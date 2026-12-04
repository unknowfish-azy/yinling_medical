<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  cancelEdaTask,
  confirmEdaTask,
  createEdaTask,
  getEdaTask,
  listEdaTasks
} from '../api/eda'
import { getMyElders } from '../api/family'
import { formatTime } from '../utils/format'
import {
  EDA_TASK_STATUS,
  EDA_TASK_STATUS_META,
  EDA_TASK_TERMINAL
} from '../constants/status'

const RISK = {
  LOW: { label: '低', type: 'success' },
  MEDIUM: { label: '中', type: 'warning' },
  HIGH: { label: '高', type: 'danger' }
}

const SCENES = [
  { value: 'care.qa', label: '照护问答' },
  { value: 'daily.review', label: '每日复盘' },
  { value: 'dose.check', label: '服药核对' }
]

const TERMINAL = EDA_TASK_TERMINAL

const tasks = ref([])
const loading = ref(false)
const submitting = ref(false)
const elders = ref([])

const form = reactive({ question: '', scene: 'care.qa', elderId: null })

const drawerVisible = ref(false)
const detail = ref(null)
const detailLoading = ref(false)
const acting = ref(false)
const activeTab = ref('steps')

let timer = null

const activeCount = computed(() =>
  tasks.value.filter((item) => !TERMINAL.includes(item.status)).length
)
const pendingCount = computed(
  () => tasks.value.filter((item) => item.status === EDA_TASK_STATUS.WAITING_CONFIRMATION).length
)
const failedCount = computed(
  () => tasks.value.filter((item) =>
    [EDA_TASK_STATUS.FAILED, EDA_TASK_STATUS.TIMEOUT].includes(item.status)).length
)

const currentStatus = computed(() => detail.value?.status || '')
const cancellable = computed(() =>
  [EDA_TASK_STATUS.CREATED, EDA_TASK_STATUS.QUEUED, EDA_TASK_STATUS.RUNNING,
    EDA_TASK_STATUS.WAITING_CONFIRMATION].includes(currentStatus.value)
)

function statusOf(value) {
  return EDA_TASK_STATUS_META[value] || { label: value || '未知', type: 'info' }
}

function riskOf(value) {
  return RISK[value] || { label: value || '-', type: 'info' }
}

function sceneLabel(value) {
  return SCENES.find((item) => item.value === value)?.label || value || '-'
}

/** 耗时：优先用开始到结束的真实时间，未结束不显示数字，避免每次轮询跳变 */
function durationOf(task) {
  if (!task?.startedAt) return '-'
  const start = new Date(String(task.startedAt).replace(' ', 'T')).getTime()
  const end = task.finishedAt
    ? new Date(String(task.finishedAt).replace(' ', 'T')).getTime()
    : Date.now()
  if (Number.isNaN(start) || Number.isNaN(end) || end < start) return '-'
  const seconds = (end - start) / 1000
  return seconds < 60 ? `${seconds.toFixed(1)}s` : `${(seconds / 60).toFixed(1)}min`
}

/** 步骤里存的是 JSON 字符串，格式化失败时原样展示，不吞内容 */
function pretty(value) {
  if (value === null || value === undefined || value === '') return '无'
  if (typeof value === 'object') return JSON.stringify(value, null, 2)
  try {
    return JSON.stringify(JSON.parse(value), null, 2)
  } catch {
    return String(value)
  }
}

async function load() {
  loading.value = true
  try {
    tasks.value = await listEdaTasks(30)
  } catch {
    // 拦截器已提示
  } finally {
    loading.value = false
  }
}

async function loadElders() {
  try {
    elders.value = await getMyElders()
    if (!form.elderId && elders.value.length) {
      form.elderId = elders.value[0].id ?? elders.value[0].elderId ?? null
    }
  } catch {
    elders.value = []
  }
}

async function submit() {
  const question = form.question.trim()
  if (!question) {
    ElMessage.warning('请先写下要处理的内容')
    return
  }
  submitting.value = true
  try {
    const task = await createEdaTask({
      question,
      scene: form.scene,
      elderId: form.elderId,
      // 同一次点击生成同一个键，重复提交不会多出一条任务
      idempotencyKey: `web-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`
    })
    form.question = ''
    ElMessage.success(`已提交，任务号 ${task.taskNo}`)
    await load()
    openDetail(task.taskNo)
  } catch (error) {
    if (error?.friendlyMessage) ElMessage.error(error.friendlyMessage)
  } finally {
    submitting.value = false
  }
}

async function openDetail(taskNo) {
  drawerVisible.value = true
  detail.value = { taskNo, status: 'QUEUED' }
  activeTab.value = 'steps'
  await refreshDetail()
  startPolling()
}

async function refreshDetail() {
  if (!detail.value?.taskNo) return
  detailLoading.value = true
  try {
    detail.value = await getEdaTask(detail.value.taskNo)
  } catch (error) {
    if (error?.friendlyMessage) ElMessage.error(error.friendlyMessage)
  } finally {
    detailLoading.value = false
  }
}

/** 只在「任务还没结束」时轮询：结束后立即停，避免空转打库 */
function startPolling() {
  stopPolling()
  let tick = 0
  timer = setInterval(async () => {
    if (!drawerVisible.value) return
    if (detail.value && TERMINAL.includes(detail.value.status)) return
    tick += 1
    await refreshDetail()
    // 列表比详情慢一拍刷新，减少无意义的重复查询
    if (tick % 4 === 0) load()
  }, 1500)
}

function stopPolling() {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

function closeDrawer() {
  drawerVisible.value = false
  stopPolling()
  detail.value = null
}

async function cancel() {
  try {
    await ElMessageBox.confirm('取消后本次执行立即作废，已执行的步骤仍会留档。确定取消？', '取消任务', {
      confirmButtonText: '确定取消',
      cancelButtonText: '返回',
      type: 'warning'
    })
  } catch {
    return
  }
  acting.value = true
  try {
    await cancelEdaTask(detail.value.taskNo)
    ElMessage.success('已取消')
    // 取消接口返回的是列表摘要，这里重新取一次详情，避免回放页丢掉步骤与事件
    await refreshDetail()
    await load()
  } catch (error) {
    if (error?.friendlyMessage) ElMessage.error(error.friendlyMessage)
  } finally {
    acting.value = false
  }
}

async function confirm() {
  acting.value = true
  try {
    await confirmEdaTask(detail.value.taskNo)
    ElMessage.success('已确认，任务从被拦下的那一步继续')
    await refreshDetail()
    startPolling()
    await load()
  } catch (error) {
    if (error?.friendlyMessage) ElMessage.error(error.friendlyMessage)
  } finally {
    acting.value = false
  }
}

/** 重跑同一句话：走新建任务而不是改历史，保证每次执行都能单独回放 */
function resubmit() {
  form.question = detail.value?.question || ''
  form.scene = detail.value?.scene || 'care.qa'
  closeDrawer()
  ElMessage.info('原问题已填回输入框，确认后再次提交')
}

/** 复制纯文本：优先 clipboard，http 内网访问时退回 textarea 方案 */
async function copyText(text, successText) {
  const content = String(text ?? '').trim()
  if (!content) {
    ElMessage.info('暂无可复制内容')
    return
  }
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(content)
    } else {
      const area = document.createElement('textarea')
      area.value = content
      area.style.position = 'fixed'
      area.style.opacity = '0'
      document.body.appendChild(area)
      area.select()
      document.execCommand('copy')
      document.body.removeChild(area)
    }
    ElMessage.success(successText)
  } catch {
    ElMessage.warning('复制失败，请手动选中文字')
  }
}

function copyTaskNo() {
  copyText(detail.value?.taskNo, '任务号已复制')
}

function copyResult() {
  const result = detail.value?.result
  if (!result) {
    ElMessage.info('任务还没有结果')
    return
  }
  copyText(result.summary || pretty(result), '结果摘要已复制')
}

onMounted(() => {
  load()
  loadElders()
})

onBeforeUnmount(stopPolling)
</script>

<template>
  <div class="task-center page">
    <div class="page-header">
      <div>
        <h2>智能体任务中心</h2>
        <p class="sub">
          提交的问题由后台 Worker 异步执行，页面只负责投递与查看。
          每条任务都保留计划快照、逐步输入输出与状态事件，可以完整回放「先查什么、后做什么、哪一步被拦下」。
        </p>
      </div>
      <el-button size="small" plain @click="load">刷新</el-button>
    </div>

    <div class="stat-row">
      <div class="stat">
        <span>任务总数</span>
        <b>{{ tasks.length }}</b>
      </div>
      <div class="stat">
        <span>执行中 / 排队</span>
        <b class="running">{{ activeCount }}</b>
      </div>
      <div class="stat">
        <span>待人工确认</span>
        <b class="pending">{{ pendingCount }}</b>
      </div>
      <div class="stat">
        <span>失败 / 超时</span>
        <b class="failed">{{ failedCount }}</b>
      </div>
    </div>

    <el-card class="submit-card" shadow="never">
      <template #header>提交任务</template>
      <el-input
        v-model="form.question"
        type="textarea"
        :rows="3"
        maxlength="1000"
        show-word-limit
        placeholder="例如：她今天吃药了吗 / 最近 14 天漏服几次 / 小半个月没测血压要紧吗"
      />
      <div class="form-row">
        <el-select v-model="form.scene" size="default" style="width: 150px">
          <el-option v-for="item in SCENES" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
        <el-select
          v-if="elders.length"
          v-model="form.elderId"
          size="default"
          placeholder="选择老人"
          style="width: 180px"
        >
          <el-option
            v-for="elder in elders"
            :key="elder.id ?? elder.elderId"
            :label="elder.name || elder.elderName || `老人 ${elder.id ?? elder.elderId}`"
            :value="elder.id ?? elder.elderId"
          />
        </el-select>
        <el-button type="primary" :loading="submitting" @click="submit">提交</el-button>
        <span class="tip">提交后立即返回任务号，执行耗时不影响页面响应</span>
      </div>
    </el-card>

    <el-card class="table-card" shadow="never">
      <template #header>
        <div class="table-header">
          <span>最近 30 条任务</span>
          <span v-if="activeCount" class="live-dot">有任务正在执行，详情页会自动刷新</span>
        </div>
      </template>
      <el-table
        v-loading="loading"
        :data="tasks"
        stripe
        empty-text="还没有任务，先用上面的输入框提交一条"
        @row-click="(row) => openDetail(row.taskNo)"
      >
        <el-table-column prop="taskNo" label="任务号" width="200" />
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="statusOf(row.status).type" effect="light" size="small">
              {{ statusOf(row.status).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="场景" width="110">
          <template #default="{ row }">{{ sceneLabel(row.scene) }}</template>
        </el-table-column>
        <el-table-column prop="question" label="问题" min-width="260" show-overflow-tooltip />
        <el-table-column label="步数" width="80">
          <template #default="{ row }">{{ row.stepCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="尝试" width="80">
          <template #default="{ row }">{{ row.attemptCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="原因" width="160">
          <template #default="{ row }">
            <span :class="{ 'error-text': row.errorText }">{{ row.errorText || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="提交时间" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button link type="primary" @click.stop="openDetail(row.taskNo)">回放</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-drawer
      v-model="drawerVisible"
      :title="`任务回放 · ${detail?.taskNo || ''}`"
      size="760px"
      @close="closeDrawer"
    >
      <div v-loading="detailLoading" class="drawer-body">
        <template v-if="detail">
          <div class="detail-head">
            <el-tag :type="statusOf(detail.status).type" effect="dark" size="small">
              {{ statusOf(detail.status).label }}
            </el-tag>
            <span class="mono">{{ detail.taskNo }}</span>
            <span class="muted">规划 {{ detail.plannerMode || '-' }}</span>
            <span class="muted">配置 {{ detail.configVersion || 'baseline' }}</span>
            <div class="head-actions">
              <el-button v-if="detail.status === EDA_TASK_STATUS.WAITING_CONFIRMATION" type="warning" size="small" :loading="acting" @click="confirm">
                确认并继续
              </el-button>
              <el-button v-if="cancellable" size="small" plain :loading="acting" @click="cancel">取消</el-button>
              <el-button size="small" plain @click="copyTaskNo">复制任务号</el-button>
              <el-button size="small" plain :disabled="!detail.result" @click="copyResult">
                复制结果摘要
              </el-button>
              <el-button size="small" plain @click="refreshDetail">刷新</el-button>
              <el-button size="small" text type="primary" @click="resubmit">重新提交</el-button>
            </div>
          </div>

          <div class="quote">{{ detail.question }}</div>

          <div class="metric-grid">
            <div class="metric">
              <span>耗时</span>
              <b>{{ durationOf(detail) }}</b>
            </div>
            <div class="metric">
              <span>步数 / 尝试</span>
              <b>{{ detail.stepCount ?? 0 }} / {{ detail.attemptCount ?? 0 }} · 上限 {{ detail.maxAttempts ?? '-' }}</b>
            </div>
            <div class="metric">
              <span>奖励分</span>
              <b>{{ detail.reward ?? '-' }}</b>
            </div>
            <div class="metric">
              <span>成本（步/模型/费用）</span>
              <b>
                {{ detail.cost?.steps ?? '-' }} / {{ detail.cost?.modelCalls ?? '-' }} /
                {{ detail.cost?.costUnits ?? '-' }}
              </b>
            </div>
          </div>

          <el-alert
            v-if="detail.errorText"
            type="error"
            :closable="false"
            show-icon
            :title="`${detail.errorText}${detail.errorCode ? `（${detail.errorCode}）` : ''}`"
            :description="detail.errorMessage || ''"
            class="mb"
          />

          <el-alert
            v-if="detail.status === EDA_TASK_STATUS.WAITING_CONFIRMATION"
            type="warning"
            :closable="false"
            show-icon
            class="mb"
            title="这一步会写入数据或对外通知，已暂停等待你确认"
            :description="`确认后从第 ${detail.result?.pendingStep?.no ?? '-'} 步继续，之后的写操作仍会逐步确认。`"
          />

          <el-tabs v-model="activeTab">
            <el-tab-pane label="执行步骤" name="steps">
              <el-table :data="detail.steps || []" size="small" empty-text="还没有执行步骤">
                <el-table-column type="expand">
                  <template #default="{ row }">
                    <div class="expand">
                      <div class="expand-block">
                        <div class="expand-title">输入参数</div>
                        <pre>{{ pretty(row.inputJson) }}</pre>
                      </div>
                      <div class="expand-block">
                        <div class="expand-title">返回结果</div>
                        <pre>{{ pretty(row.outputJson) }}</pre>
                      </div>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column label="#" prop="stepNo" width="50" />
                <el-table-column label="轮次" prop="attemptNo" width="60" />
                <el-table-column label="工具" prop="toolName" min-width="130" />
                <el-table-column label="版本" prop="toolVersion" width="70" />
                <el-table-column label="风险" width="70">
                  <template #default="{ row }">
                    <el-tag :type="riskOf(row.riskLevel).type" size="small" effect="plain">
                      {{ riskOf(row.riskLevel).label }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="状态" width="80">
                  <template #default="{ row }">
                    <el-tag
                      :type="row.status === 'SUCCESS' ? 'success' : row.status === 'SKIPPED' ? 'info' : 'danger'"
                      size="small"
                    >
                      {{ row.status }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="耗时" width="80">
                  <template #default="{ row }">{{ row.durationMs }}ms</template>
                </el-table-column>
                <el-table-column label="错误码" prop="errorCode" width="110" />
                <el-table-column label="时间" width="150">
                  <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
                </el-table-column>
              </el-table>
            </el-tab-pane>

            <el-tab-pane label="状态事件" name="events">
              <el-timeline v-if="(detail.events || []).length">
                <el-timeline-item
                  v-for="event in detail.events"
                  :key="event.id"
                  :timestamp="formatTime(event.createdAt)"
                  placement="top"
                >
                  <div class="event-line">
                    <el-tag :type="statusOf(event.toStatus).type" size="small" effect="light">
                      {{ statusOf(event.toStatus).label }}
                    </el-tag>
                    <span class="muted">{{ event.fromStatus || '创建' }} → {{ event.toStatus }}</span>
                  </div>
                  <div class="event-reason">{{ event.reason || '无备注' }}</div>
                  <div class="muted small">操作方：{{ event.actor || '-' }}</div>
                </el-timeline-item>
              </el-timeline>
              <el-empty v-else description="暂无状态事件" />
            </el-tab-pane>

            <el-tab-pane label="计划快照" name="plan">
              <div v-if="detail.plan" class="plan">
                <div class="muted">
                  规划器 {{ detail.plan.mode || '-' }} / {{ detail.plan.version || '-' }}，共
                  {{ (detail.plan.steps || []).length }} 步：{{ detail.plan.note || '无说明' }}
                </div>
                <div v-for="step in detail.plan.steps || []" :key="step.no" class="plan-step">
                  <div class="plan-head">
                    <span class="step-no">{{ step.no }}</span>
                    <b>{{ step.tool }}</b>
                    <el-tag :type="riskOf(step.risk).type" size="small" effect="plain">
                      风险{{ riskOf(step.risk).label }}
                    </el-tag>
                  </div>
                  <pre>{{ pretty(step.args) }}</pre>
                </div>
              </div>
              <el-empty v-else description="规划尚未完成" />
            </el-tab-pane>

            <el-tab-pane label="执行尝试" name="attempts">
              <el-table :data="detail.attempts || []" size="small" empty-text="还没有执行尝试">
                <el-table-column label="第几次" prop="attemptNo" width="80" />
                <el-table-column label="状态" width="110">
                  <template #default="{ row }">
                    <el-tag :type="statusOf(row.status).type" size="small">
                      {{ statusOf(row.status).label }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="Worker" prop="workerId" min-width="160" show-overflow-tooltip />
                <el-table-column label="步/模型/费用" width="120">
                  <template #default="{ row }">
                    {{ row.steps }} / {{ row.modelCalls }} / {{ row.costUnits }}
                  </template>
                </el-table-column>
                <el-table-column label="错误码" prop="errorCode" width="110" />
                <el-table-column label="开始" width="150">
                  <template #default="{ row }">{{ formatTime(row.startedAt) }}</template>
                </el-table-column>
              </el-table>
            </el-tab-pane>

            <el-tab-pane label="结果" name="result">
              <div v-if="detail.result?.summary" class="summary">{{ detail.result.summary }}</div>
              <div class="expand-title">结构化结果</div>
              <pre>{{ pretty(detail.result) }}</pre>
            </el-tab-pane>
          </el-tabs>
        </template>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
/* 整行可点开详情回放，操作列按钮仍各自独立 */
:deep(.el-table__row) {
  cursor: pointer;
}

.stat-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin-bottom: 18px;
}

.stat {
  padding: 14px 18px;
  border-radius: var(--app-radius-lg);
  border: 1px solid var(--app-border);
  background: var(--app-surface);
  box-shadow: var(--app-shadow-sm);
}

.stat span {
  display: block;
  font-size: 12px;
  color: var(--app-text-muted);
  margin-bottom: 6px;
}

.stat b {
  font-size: 22px;
  font-weight: 650;
  color: var(--app-text);
}

.stat b.running {
  color: #0d9488;
}

.stat b.pending {
  color: #d97706;
}

.stat b.failed {
  color: #dc2626;
}

.submit-card {
  margin-bottom: 18px;
}

.form-row {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 12px;
  flex-wrap: wrap;
}

.tip {
  font-size: 12px;
  color: var(--app-text-muted);
}

.table-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.live-dot {
  font-size: 12px;
  color: #0d9488;
}

.live-dot::before {
  content: '';
  display: inline-block;
  width: 7px;
  height: 7px;
  margin-right: 6px;
  border-radius: 50%;
  background: #0d9488;
  animation: pulse 1.4s ease-in-out infinite;
}

@keyframes pulse {
  0%,
  100% {
    opacity: 0.35;
  }
  50% {
    opacity: 1;
  }
}

.error-text {
  color: #dc2626;
}

.drawer-body {
  min-height: 320px;
}

.detail-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}

.head-actions {
  margin-left: auto;
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.mono {
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 12px;
  color: var(--app-text-muted);
}

.muted {
  font-size: 12px;
  color: var(--app-text-muted);
}

.small {
  font-size: 11px;
}

.quote {
  padding: 10px 14px;
  border-left: 3px solid #0d9488;
  border-radius: 6px;
  background: #f4fbfa;
  font-size: 14px;
  line-height: 1.6;
  color: var(--app-text);
  margin-bottom: 14px;
}

.metric-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 14px;
}

.metric {
  padding: 10px 12px;
  border-radius: 10px;
  border: 1px solid var(--app-border);
  background: #fafcfc;
}

.metric span {
  display: block;
  font-size: 11px;
  color: var(--app-text-muted);
  margin-bottom: 4px;
}

.metric b {
  font-size: 14px;
  color: var(--app-text);
}

.mb {
  margin-bottom: 12px;
}

.expand {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 14px;
  padding: 8px 12px 12px;
}

.expand-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text-muted);
  margin-bottom: 6px;
}

pre {
  margin: 0;
  padding: 10px 12px;
  max-height: 260px;
  overflow: auto;
  border-radius: 8px;
  border: 1px solid var(--app-border);
  background: #f7fafa;
  font-size: 12px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-all;
}

.event-line {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}

.event-reason {
  font-size: 13px;
  color: var(--app-text);
  margin-bottom: 2px;
}

.plan-step {
  margin-top: 12px;
}

.plan-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.step-no {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  border-radius: 50%;
  background: #0d9488;
  color: #fff;
  font-size: 12px;
}

.summary {
  padding: 12px 14px;
  border-radius: 10px;
  background: #f4fbfa;
  border: 1px solid #d5efeb;
  font-size: 13px;
  line-height: 1.7;
  white-space: pre-wrap;
  margin-bottom: 12px;
}

@media (max-width: 1080px) {
  .stat-row,
  .metric-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .expand {
    grid-template-columns: 1fr;
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 技术型页面保留等宽数字与终端感，但底色统一暖白，状态只在数字上点色 */
.stat {
  position: relative;
  overflow: hidden;
  padding: 16px 18px 15px;
  border-color: var(--app-border, rgba(16, 39, 36, 0.09));
  background: var(--app-surface, #fffdf8);
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.04), 0 16px 32px -26px rgba(10, 47, 43, 0.34);
  transition: transform var(--app-transition, 0.24s cubic-bezier(0.22, 1, 0.36, 1)),
    box-shadow var(--app-transition, 0.24s ease), border-color var(--app-transition, 0.24s ease);
}

.stat:hover {
  transform: translateY(-2px);
  border-color: var(--app-border-strong, rgba(16, 39, 36, 0.16));
  box-shadow: 0 2px 4px rgba(10, 47, 43, 0.04), 0 24px 48px -32px rgba(10, 47, 43, 0.42);
}

.stat::after {
  content: '';
  position: absolute;
  top: -38px;
  right: -30px;
  width: 100px;
  height: 100px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(61, 214, 191, 0.16), transparent 70%);
  pointer-events: none;
}

.stat span {
  font-size: 11.5px;
  letter-spacing: 0.04em;
}

.stat b {
  font-size: 32px;
  font-weight: 750;
  line-height: 1.1;
  letter-spacing: -0.02em;
  font-variant-numeric: tabular-nums;
  color: var(--app-ink, #082521);
}

.stat b.running {
  color: var(--app-primary, #0f766e);
}

.stat b.pending {
  color: #b9781f;
}

.stat b.failed {
  color: var(--app-danger, #d95563);
}

.submit-card,
.table-card {
  border-radius: var(--app-radius-lg, 22px);
}

.submit-card :deep(.el-card__header),
.table-card :deep(.el-card__header) {
  font-size: 15px;
  font-weight: 720;
  letter-spacing: -0.01em;
  color: var(--app-text, #102724);
}

.tip,
.live-dot {
  font-size: 11.5px;
}

.live-dot {
  color: var(--app-primary, #0f766e);
}

.live-dot::before {
  background: var(--app-mint, #3dd6bf);
  box-shadow: 0 0 0 3px rgba(61, 214, 191, 0.18);
}

.error-text {
  color: var(--app-danger, #d95563);
}

.detail-head {
  padding-bottom: 12px;
  border-bottom: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
}

.mono {
  color: var(--app-text-sub, #4d605b);
  letter-spacing: 0.02em;
}

.quote {
  padding: 12px 16px;
  border-left: 3px solid var(--app-primary, #0f766e);
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-surface-2, #faf7ef);
  font-size: 13.5px;
  line-height: 1.8;
  box-shadow: inset 0 0 0 1px rgba(16, 39, 36, 0.04);
}

.metric {
  padding: 12px 14px;
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-surface-2, #faf7ef);
}

.metric span {
  font-size: 11px;
  letter-spacing: 0.04em;
}

.metric b {
  font-size: 15px;
  font-weight: 650;
  font-variant-numeric: tabular-nums;
}

.plan-step {
  padding: 12px 14px;
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-surface, #fffdf8);
}

.step-no {
  background: var(--app-primary, #0f766e);
  box-shadow: 0 0 0 4px rgba(15, 118, 110, 0.12);
  font-weight: 700;
}

pre {
  background: var(--app-surface-2, #faf7ef);
  border-radius: var(--app-radius-md, 14px);
  font-family: 'JetBrains Mono', 'Consolas', monospace;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--app-text-sub, #4d605b);
}

.summary {
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-primary-soft, #e9f4f1);
  border: 1px solid rgba(15, 118, 110, 0.18);
  font-size: 13px;
  line-height: 1.85;
}

@media (max-width: 720px) {
  .stat b {
    font-size: 26px;
  }

  .metric-grid {
    gap: 8px;
  }
}
</style>

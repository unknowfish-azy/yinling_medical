<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useElderStore } from '../stores/elder'
import { useEventStream } from '../composables/useEventStream'
import { getPlanList } from '../api/plan'
import { createReminder, getReminders } from '../api/familyExt'

const { elders, activeElderId, activeElder, setActiveElder } = useElderStore()

const plans = ref([])
const reminders = ref([])
const loading = ref(false)
const sending = ref(false)
const selectedPlanId = ref('')
const message = ref('')
const lastAck = ref(null)

const quickNotes = [
  { label: '该吃药了', text: '该吃药了，吃完记得按大按钮告诉我。' },
  { label: '记得喝水', text: '记得喝点温水，慢慢来，别着急。' },
  { label: '起来活动', text: '坐久了就起来走两步，扶着桌子慢慢活动一下。' },
  { label: '不舒服就说', text: '有哪里不舒服随时告诉我，别自己忍着。' }
]

const selected = computed({
  get: () => (activeElderId.value ? String(activeElderId.value) : ''),
  set: (value) => setActiveElder(Number(value))
})

const elderOptions = computed(() =>
  elders.value.map((elder) => ({ id: String(elder.id), label: elder.name || `老人${elder.id}` }))
)

const activePlans = computed(() => plans.value.filter((item) => Number(item.status) === 1))

const selectedPlan = computed(() =>
  activePlans.value.find((item) => String(item.id) === String(selectedPlanId.value)) || null
)

const preview = computed(() => {
  if (message.value.trim()) return message.value.trim()
  if (selectedPlan.value) {
    const dosage = selectedPlan.value.dosage ? `，${selectedPlan.value.dosage}` : ''
    return `该吃${selectedPlan.value.medicineName}了${dosage}，记得按时服药。`
  }
  return ''
})

const ackedCount = computed(() => reminders.value.filter((item) => item.status === 1).length)
const pendingCount = computed(() => reminders.value.filter((item) => item.status === 0).length)

// 轮询/SSE/手动刷新可能并发，旧响应后到会覆盖新老人数据；用序号只接受最新一次
let loadSeq = 0

async function load() {
  const elderId = activeElderId.value
  const seq = ++loadSeq
  if (!elderId) {
    reminders.value = []
    plans.value = []
    loading.value = false
    return
  }
  loading.value = true
  try {
    const [list, planList] = await Promise.all([
      getReminders(elderId, 20),
      getPlanList().catch(() => [])
    ])
    if (seq !== loadSeq) return
    reminders.value = Array.isArray(list) ? list : []
    plans.value = Array.isArray(planList) ? planList : []
  } catch (error) {
    if (seq !== loadSeq) return
    reminders.value = []
    plans.value = []
    ElMessage.error(error?.friendlyMessage || '提醒记录加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function useQuick(item) {
  message.value = item.text
}

async function send() {
  const elderId = activeElderId.value
  if (!elderId) {
    ElMessage.warning('请先绑定老人')
    return
  }
  if (!preview.value) {
    ElMessage.warning('请选择药品或填写提醒内容')
    return
  }
  sending.value = true
  try {
    const data = await createReminder({
      elderId,
      planId: selectedPlan.value?.id || null,
      medicineName: selectedPlan.value?.medicineName || null,
      dosage: selectedPlan.value?.dosage || null,
      message: message.value.trim() || null
    })
    // 发送期间切换了老人：不要清空新页面的输入，也不要把回执插到新老人列表
    if (String(activeElderId.value) !== String(elderId)) return
    ElMessage.success(`已提醒${activeElder.value?.name || '老人'}，老人端数字健康助手会朗读`)
    lastAck.value = null
    message.value = ''
    reminders.value = [data, ...reminders.value].slice(0, 20)
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '提醒发送失败')
  } finally {
    sending.value = false
  }
}

function statusClass(status) {
  if (status === 1) return 'acked'
  if (status === 2) return 'expired'
  return 'pending'
}

function statusText(item) {
  if (item.status === 1) return item.ackAt ? `已确认 ${item.ackAt}` : '老人已确认'
  if (item.status === 2) return '已过期'
  return '等待老人确认'
}

useEventStream((event) => {
  if (event.type !== 'reminder') return
  const reminder = event.reminder
  if (!reminder || String(reminder.elderId) !== String(activeElderId.value)) return
  if (event.action === 'acked') {
    lastAck.value = reminder
    ElMessage.success(`${reminder.elderName || '老人'}已确认提醒`)
  }
  load()
})

watch(activeElderId, () => {
  selectedPlanId.value = ''
  message.value = ''
  // 先清空上一人的提醒与可选计划，加载期间不展示错人数据
  reminders.value = []
  plans.value = []
  load()
})

onMounted(load)
</script>

<template>
  <div class="page reminder-page">
    <div class="page-header">
      <div>
        <h2>提醒与关怀</h2>
        <p class="sub">
          不止是事后看告警：这里可以直接提醒老人吃药或说一句话，老人端数字健康助手会朗读，
          老人点「我知道了」后您会收到回执。只保留最近 12 小时内的待确认提醒，避免第二天重复打扰。
        </p>
      </div>
      <div class="actions">
        <el-select v-model="selected" placeholder="选择老人" style="width: 150px" :disabled="!elderOptions.length">
          <el-option v-for="item in elderOptions" :key="item.id" :label="item.label" :value="item.id" />
        </el-select>
        <el-button :loading="loading" @click="load">刷新</el-button>
      </div>
    </div>

    <div class="reminder-grid">
      <el-card shadow="never" class="compose">
        <div class="panel-head">
          <div>
            <span class="panel-title">给{{ activeElder?.name || '老人' }}发一条提醒</span>
            <span class="panel-sub">数字健康助手会念给他听</span>
          </div>
          <span class="live-badge">实时回执</span>
        </div>

        <el-form label-position="top" @submit.prevent>
          <el-form-item label="关联用药（可选）">
            <el-select v-model="selectedPlanId" clearable placeholder="选择一条在服用药，自动带出药名和剂量" style="width: 100%">
              <el-option
                v-for="plan in activePlans"
                :key="plan.id"
                :label="`${plan.remindTime ? String(plan.remindTime).slice(0, 5) + ' · ' : ''}${plan.medicineName}${plan.dosage ? ' · ' + plan.dosage : ''}`"
                :value="String(plan.id)"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="快捷提醒">
            <div class="quick-row">
              <button v-for="item in quickNotes" :key="item.label" type="button" class="quick-chip" @click="useQuick(item)">
                {{ item.label }}
              </button>
            </div>
          </el-form-item>

          <el-form-item label="自定义内容（可选）">
            <el-input
              v-model="message"
              type="textarea"
              :rows="3"
              maxlength="300"
              show-word-limit
              placeholder="不填时按所选药品自动生成，例如：该吃降压药了，吃完记得按大按钮。"
            />
          </el-form-item>

          <div class="preview">
            <span class="preview-label">老人端会听到</span>
            <p class="preview-text">{{ preview || '选择药品或写一句话后，这里显示朗读内容' }}</p>
          </div>

          <div class="compose-actions">
            <el-button type="primary" size="large" :loading="sending" @click="send">发送提醒</el-button>
            <span v-if="lastAck" class="ack-tip">刚刚已确认：{{ lastAck.ackAt }}</span>
          </div>
        </el-form>
      </el-card>

      <el-card shadow="never" class="history-card">
        <div class="panel-head">
          <div>
            <span class="panel-title">最近提醒</span>
            <span class="panel-sub">待确认 {{ pendingCount }} · 已确认 {{ ackedCount }}</span>
          </div>
        </div>

        <div v-if="!reminders.length" class="empty">
          还没有发过提醒。老人端打开用药确认页后，这里的状态会自动更新。
        </div>
        <ul v-else class="reminder-list">
          <li v-for="item in reminders" :key="item.id" class="reminder-row" :class="statusClass(item.status)">
            <div class="row-main">
              <p class="row-content">{{ item.content }}</p>
              <div class="row-meta">
                <span class="row-time">发送于 {{ item.createdAt }}</span>
                <span class="row-status">{{ statusText(item) }}</span>
              </div>
            </div>
            <span class="row-dot"></span>
          </li>
        </ul>
      </el-card>
    </div>

    <p class="foot-note">
      提醒只用于日常关怀与用药提示，不替代紧急呼救。老人出现胸痛、跌倒等情况请直接拨打 120。
    </p>
  </div>
</template>

<style scoped>
.reminder-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.reminder-grid {
  display: grid;
  grid-template-columns: minmax(0, 0.9fr) minmax(0, 1.1fr);
  gap: 14px;
  align-items: start;
}

.compose,
.history-card {
  border-radius: var(--app-radius-md, 14px);
}

.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 14px;
}

.panel-title {
  font-size: 14px;
  font-weight: 650;
  color: var(--app-text, #1f2f2b);
}

.panel-sub {
  margin-left: 8px;
  font-size: 11.5px;
  color: var(--app-text-sub, #7b8c87);
}

.live-badge {
  padding: 3px 9px;
  border-radius: 999px;
  background: rgba(15, 118, 110, 0.09);
  color: #0f766e;
  font-size: 11px;
  font-weight: 600;
}

.quick-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.quick-chip {
  padding: 6px 12px;
  border: 1px solid var(--app-border, #dbe7e3);
  border-radius: 999px;
  background: rgba(255, 253, 248, 0.9);
  color: var(--app-text-sub, #4d605b);
  font-size: 12px;
  cursor: pointer;
  transition: border-color 0.18s ease, color 0.18s ease, transform 0.18s ease;
}

.quick-chip:hover {
  border-color: var(--app-primary, #0f766e);
  color: var(--app-primary, #0f766e);
  transform: translateY(-1px);
}

.preview {
  padding: 12px 14px;
  border-radius: 12px;
  background: linear-gradient(135deg, rgba(61, 214, 191, 0.09), rgba(255, 253, 248, 0.95));
  border: 1px solid rgba(15, 118, 110, 0.14);
}

.preview-label {
  font-size: 11px;
  color: var(--app-text-sub, #7b8c87);
}

.preview-text {
  margin: 5px 0 0;
  font-size: 13.5px;
  line-height: 1.7;
  color: var(--app-text, #1f2f2b);
}

.compose-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 14px;
}

.ack-tip {
  font-size: 12px;
  color: #0f766e;
}

.empty {
  padding: 40px 10px;
  text-align: center;
  font-size: 12.5px;
  color: var(--app-text-sub, #7b8c87);
}

.reminder-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.reminder-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 11px 6px;
  border-bottom: 1px dashed var(--app-border, #eef3f1);
}

.reminder-row:last-child {
  border-bottom: none;
}

.row-main {
  flex: 1;
  min-width: 0;
}

.row-content {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--app-text, #1f2f2b);
}

.row-meta {
  display: flex;
  gap: 12px;
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--app-text-sub, #8a9a95);
}

.row-status {
  font-weight: 600;
}

.reminder-row.pending .row-status {
  color: #b45309;
}

.reminder-row.acked .row-status {
  color: #0f766e;
}

.reminder-row.expired .row-status {
  color: #7b8c87;
}

.row-dot {
  flex: none;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #d9822b;
  box-shadow: 0 0 0 4px rgba(217, 130, 43, 0.12);
}

.reminder-row.acked .row-dot {
  background: #0f766e;
  box-shadow: 0 0 0 4px rgba(15, 118, 110, 0.12);
}

.reminder-row.expired .row-dot {
  background: #b6c3bf;
  box-shadow: 0 0 0 4px rgba(182, 195, 191, 0.14);
}

.foot-note {
  margin: 0;
  font-size: 11.5px;
  color: var(--app-text-sub, #7b8c87);
  text-align: center;
}

@media (max-width: 1000px) {
  .reminder-grid {
    grid-template-columns: 1fr;
  }
}
</style>

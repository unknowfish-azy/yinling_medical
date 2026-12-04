<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useElderStore } from '../stores/elder'
import {
  createFollowUp,
  deleteFollowUp,
  getFollowUps,
  updateFollowUp
} from '../api/familyExt'
import { getPlanList } from '../api/plan'
import { setAgentObject, clearAgentObject } from '../utils/agentContext'

const { activeElderId, activeElder } = useElderStore()

const loading = ref(false)
const saving = ref(false)
const items = ref([])
const plans = ref([])
const dialogVisible = ref(false)
const editingId = ref(null)
const completeVisible = ref(false)
const completing = ref(null)
const postNote = ref('')

const form = reactive({
  visitDate: '',
  visitTime: '',
  hospital: '',
  department: '',
  doctor: '',
  purpose: '',
  checkItems: '',
  preparations: ''
})

const upcoming = computed(() => items.value.find((item) => item.status === 'planned') || null)
const planned = computed(() => items.value.filter((item) => item.status === 'planned'))
const finished = computed(() => items.value.filter((item) => item.status !== 'planned'))

const activePlanNames = computed(() =>
  plans.value.filter((item) => Number(item.status) === 1).map((item) => item.medicineName)
)

function planNameOf(line) {
  if (!line) return ''
  return String(line).split(' ')[0]
}

/** 复诊后用药对比：只比较药品名称，剂量变化在药名旁提示 */
function planDiff(item) {
  const before = (item.snapshotList || []).map(planNameOf).filter(Boolean)
  const after = activePlanNames.value
  const added = after.filter((name) => !before.includes(name))
  const removed = before.filter((name) => !after.includes(name))
  return { before, after, added, removed }
}

function countdownTone(item) {
  if (!item || item.status !== 'planned') return 'done'
  if (item.daysLeft < 0) return 'overdue'
  if (item.daysLeft <= 3) return 'soon'
  return 'normal'
}

function splitItems(value) {
  if (!value) return []
  return String(value).split(/[,，\n]/).map((text) => text.trim()).filter(Boolean)
}

// 快速切换老人时丢弃过期响应，避免上一位老人的复诊写进当前老人
let loadSeq = 0

async function load() {
  const elderId = activeElderId.value
  const seq = ++loadSeq
  if (!elderId) {
    items.value = []
    plans.value = []
    loading.value = false
    return
  }
  loading.value = true
  try {
    const [followUps, planList] = await Promise.all([
      getFollowUps(elderId),
      getPlanList().catch(() => [])
    ])
    if (seq !== loadSeq) return
    items.value = Array.isArray(followUps) ? followUps : []
    plans.value = Array.isArray(planList) ? planList : []
  } catch (error) {
    if (seq !== loadSeq) return
    items.value = []
    plans.value = []
    ElMessage.error(error?.friendlyMessage || '复诊日程加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function resetForm() {
  form.visitDate = ''
  form.visitTime = ''
  form.hospital = ''
  form.department = ''
  form.doctor = ''
  form.purpose = ''
  form.checkItems = ''
  form.preparations = ''
  editingId.value = null
}

function openCreate() {
  resetForm()
  clearAgentObject('followup')
  dialogVisible.value = true
}

function openEdit(item) {
  resetForm()
  editingId.value = item.id
  // 「这次复诊」指的就是正在编辑的这一条
  setAgentObject('followup', item.id, item.purpose || '')
  form.visitDate = item.visitDate || ''
  form.visitTime = item.visitTime || ''
  form.hospital = item.hospital || ''
  form.department = item.department || ''
  form.doctor = item.doctor || ''
  form.purpose = item.purpose || ''
  form.checkItems = item.checkItems || ''
  form.preparations = item.preparations || ''
  dialogVisible.value = true
}

async function save() {
  const elderId = activeElderId.value
  if (!elderId) {
    ElMessage.warning('请先绑定老人')
    return
  }
  if (!form.visitDate) {
    ElMessage.warning('请选择复诊日期')
    return
  }
  saving.value = true
  try {
    const payload = { elderId, ...form }
    if (editingId.value) {
      await updateFollowUp(editingId.value, form)
      ElMessage.success('已更新复诊安排')
    } else {
      await createFollowUp(payload)
      ElMessage.success('已加入复诊日程')
    }
    dialogVisible.value = false
    await load()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '保存失败')
  } finally {
    saving.value = false
  }
}

function openComplete(item) {
  completing.value = item
  postNote.value = item.postNote || ''
  completeVisible.value = true
}

async function confirmComplete() {
  if (!completing.value) return
  try {
    await updateFollowUp(completing.value.id, {
      status: 'done',
      postNote: postNote.value || null
    })
    ElMessage.success('已标记完成，用药快照会用于下次对比')
    completeVisible.value = false
    await load()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '操作失败')
  }
}

async function cancelItem(item) {
  try {
    await ElMessageBox.confirm('取消这次复诊安排？记录会保留在历史里。', '取消复诊', {
      type: 'warning',
      confirmButtonText: '取消复诊',
      cancelButtonText: '返回'
    })
  } catch {
    return
  }
  try {
    await updateFollowUp(item.id, { status: 'canceled' })
    ElMessage.success('已取消')
    await load()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '操作失败')
  }
}

/** 恢复已取消的复诊：回到待复诊，重新计入倒计时 */
async function restoreItem(item) {
  try {
    await updateFollowUp(item.id, { status: 'planned' })
    const now = new Date()
    const today = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
    if (item.visitDate && item.visitDate < today) {
      ElMessage.warning('已恢复，但原定日期已过，建议改期')
    } else {
      ElMessage.success('已恢复为待复诊')
    }
    await load()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '恢复失败')
  }
}

async function removeItem(item) {
  try {
    await ElMessageBox.confirm('删除后不可恢复，确定删除这条复诊记录？', '删除复诊', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await deleteFollowUp(item.id)
    ElMessage.success('已删除')
    await load()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '删除失败')
  }
}

watch(activeElderId, () => {
  // 切换老人时关闭编辑/完成弹窗，避免把上一位老人的复诊提交到新老人
  dialogVisible.value = false
  completeVisible.value = false
  completing.value = null
  editingId.value = null
  items.value = []
  plans.value = []
  load()
})
onMounted(load)
</script>

<template>
  <div v-loading="loading" class="followup-panel">
    <div v-if="!activeElderId" class="empty-state">
      还没有绑定老人，先到
      <el-link type="primary" underline="never" @click="$router.push('/elders')">老人绑定</el-link>
      完成绑定。
    </div>

    <template v-else>
      <div class="head-row">
        <div class="head-title">
          下次复诊
          <span class="head-sub">{{ activeElder?.name || '老人' }} · 共 {{ planned.length }} 项待办</span>
        </div>
        <el-button type="primary" @click="openCreate">新建复诊安排</el-button>
      </div>

      <div v-if="upcoming" class="upcoming-card" :class="countdownTone(upcoming)">
        <div class="countdown">
          <span class="countdown-num">{{ upcoming.daysLeft >= 0 ? upcoming.daysLeft : Math.abs(upcoming.daysLeft) }}</span>
          <span class="countdown-unit">{{ upcoming.daysLeft >= 0 ? '天后' : '天前' }}</span>
          <span class="countdown-text">{{ upcoming.countdownText }}</span>
        </div>
        <div class="upcoming-main">
          <div class="upcoming-title">
            {{ upcoming.visitDate }} {{ upcoming.visitTime || '' }}
            <span class="upcoming-place">
              {{ [upcoming.hospital, upcoming.department].filter(Boolean).join(' · ') || '未填写医院' }}
            </span>
          </div>
          <p v-if="upcoming.purpose" class="upcoming-purpose">复诊目的：{{ upcoming.purpose }}</p>
          <div v-if="splitItems(upcoming.checkItems).length" class="chip-line">
            <span class="chip-label">检查项</span>
            <span v-for="text in splitItems(upcoming.checkItems)" :key="text" class="chip">{{ text }}</span>
          </div>
          <div v-if="splitItems(upcoming.preparations).length" class="chip-line">
            <span class="chip-label">准备</span>
            <span v-for="text in splitItems(upcoming.preparations)" :key="text" class="chip prep">{{ text }}</span>
          </div>
        </div>
        <div class="upcoming-actions">
          <el-button size="small" type="primary" plain @click="openComplete(upcoming)">复诊完成</el-button>
          <el-button size="small" @click="openEdit(upcoming)">改期</el-button>
          <el-button size="small" text @click="cancelItem(upcoming)">取消</el-button>
        </div>
      </div>

      <div v-else class="empty-upcoming">
        还没有待复诊安排。新建后这里会显示倒计时、检查项和复诊前准备。
      </div>

      <div v-if="planned.length > 1" class="other-planned">
        <div class="section-title">其他待复诊</div>
        <div v-for="item in planned.slice(1)" :key="item.id" class="simple-row">
          <span class="simple-date">{{ item.visitDate }} {{ item.visitTime || '' }}</span>
          <span class="simple-main">{{ [item.hospital, item.department].filter(Boolean).join(' · ') || '未填写医院' }}</span>
          <span class="simple-count">{{ item.countdownText }}</span>
          <el-button size="small" text @click="openEdit(item)">改期</el-button>
        </div>
      </div>

      <div class="history">
        <div class="section-title">历史复诊与用药调整</div>
        <div v-if="!finished.length" class="empty">还没有已完成或已取消的复诊记录。</div>
        <div v-for="item in finished" :key="item.id" class="history-card" :class="item.status">
          <div class="history-head">
            <span class="history-date">{{ item.visitDate }} {{ item.visitTime || '' }}</span>
            <span class="history-place">{{ [item.hospital, item.department, item.doctor].filter(Boolean).join(' · ') || '未填写医院' }}</span>
            <span class="history-status">{{ item.statusText }}</span>
            <el-button
              v-if="item.status === 'canceled'"
              size="small"
              text
              @click="restoreItem(item)"
            >
              恢复
            </el-button>
            <el-button size="small" text @click="removeItem(item)">删除</el-button>
          </div>
          <p v-if="item.postNote" class="history-note">结论与调整：{{ item.postNote }}</p>

          <div v-if="item.snapshotList?.length" class="diff-block">
            <div class="diff-line">
              <span class="diff-label">去之前</span>
              <span class="diff-text">{{ item.snapshotList.join('；') }}</span>
            </div>
            <div class="diff-line">
              <span class="diff-label">现在</span>
              <span class="diff-text">{{ activePlanNames.length ? activePlanNames.join('；') : '当前没有启用中的用药计划' }}</span>
            </div>
            <div class="diff-summary">
              <span v-if="planDiff(item).added.length" class="diff-add">新增：{{ planDiff(item).added.join('、') }}</span>
              <span v-if="planDiff(item).removed.length" class="diff-remove">停用：{{ planDiff(item).removed.join('、') }}</span>
              <span v-if="!planDiff(item).added.length && !planDiff(item).removed.length" class="diff-same">用药清单未变化</span>
            </div>
          </div>
        </div>
      </div>
    </template>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '修改复诊安排' : '新建复诊安排'"
      width="560px"
      destroy-on-close
      @closed="clearAgentObject('followup')"
    >
      <el-form label-position="top" class="followup-form">
        <div class="form-grid">
          <el-form-item label="复诊日期" required>
            <el-date-picker
              v-model="form.visitDate"
              type="date"
              value-format="YYYY-MM-DD"
              format="YYYY-MM-DD"
              :clearable="false"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item label="时间（可选）">
            <el-time-picker
              v-model="form.visitTime"
              value-format="HH:mm"
              format="HH:mm"
              placeholder="如 09:30"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item label="医院">
            <el-input v-model="form.hospital" maxlength="120" placeholder="如 市第一人民医院" />
          </el-form-item>
          <el-form-item label="科室">
            <el-input v-model="form.department" maxlength="64" placeholder="如 心内科" />
          </el-form-item>
        </div>
        <el-form-item label="医生（可选）">
          <el-input v-model="form.doctor" maxlength="64" placeholder="如 王医生" />
        </el-form-item>
        <el-form-item label="复诊目的">
          <el-input v-model="form.purpose" maxlength="200" placeholder="如 调整降压药、复查血糖" />
        </el-form-item>
        <el-form-item label="需要做的检查（逗号分隔）">
          <el-input v-model="form.checkItems" maxlength="500" placeholder="如 血常规, 肝肾功能, 心电图" />
        </el-form-item>
        <el-form-item label="复诊前准备（逗号分隔）">
          <el-input v-model="form.preparations" maxlength="500" placeholder="如 空腹8小时, 带药盒, 带上次报告" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="completeVisible" title="标记复诊完成" width="520px">
      <p class="dialog-tip">
        建单时已记录当时的在服用药。填写本次结论后，历史记录里会自动对比「去之前」和「现在」的用药差异。
      </p>
      <el-form label-position="top">
        <el-form-item label="复诊结论与用药调整">
          <el-input
            v-model="postNote"
            type="textarea"
            :rows="4"
            maxlength="1000"
            show-word-limit
            placeholder="如：血压控制尚可，停用氨氯地平，改为缬沙坦 80mg 每日一次"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="completeVisible = false">取消</el-button>
        <el-button type="primary" @click="confirmComplete">确认完成</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.followup-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.head-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.head-title {
  font-size: 15px;
  font-weight: 650;
  color: var(--app-text, #1f2f2b);
}

.head-sub {
  margin-left: 8px;
  font-size: 11.5px;
  font-weight: 400;
  color: var(--app-text-sub, #7b8c87);
}

.upcoming-card {
  display: grid;
  grid-template-columns: 120px minmax(0, 1fr) auto;
  gap: 18px;
  align-items: center;
  padding: 18px 20px;
  border: 1px solid rgba(15, 118, 110, 0.18);
  border-radius: var(--app-radius-md, 14px);
  background: linear-gradient(135deg, rgba(61, 214, 191, 0.09), rgba(255, 253, 248, 0.98) 62%);
}

.upcoming-card.soon {
  border-color: rgba(217, 130, 43, 0.28);
  background: linear-gradient(135deg, rgba(217, 130, 43, 0.1), rgba(255, 253, 248, 0.98) 62%);
}

.upcoming-card.overdue {
  border-color: rgba(194, 65, 12, 0.3);
  background: linear-gradient(135deg, rgba(194, 65, 12, 0.1), rgba(255, 253, 248, 0.98) 62%);
}

.countdown {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  padding-right: 16px;
  border-right: 1px dashed rgba(15, 118, 110, 0.2);
}

.countdown-num {
  font-size: 36px;
  line-height: 1;
  font-weight: 750;
  color: var(--app-primary, #0f766e);
  font-variant-numeric: tabular-nums;
}

.countdown-unit {
  font-size: 12px;
  color: var(--app-text-sub, #5c6f6a);
}

.countdown-text {
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--app-text-sub, #7b8c87);
}

.upcoming-main {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.upcoming-title {
  font-size: 14.5px;
  font-weight: 650;
  color: var(--app-text, #1f2f2b);
}

.upcoming-place {
  margin-left: 8px;
  font-size: 12px;
  font-weight: 400;
  color: var(--app-text-sub, #5c6f6a);
}

.upcoming-purpose {
  margin: 0;
  font-size: 12.5px;
  color: var(--app-text-sub, #5c6f6a);
}

.chip-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.chip-label {
  font-size: 11.5px;
  color: var(--app-text-sub, #7b8c87);
}

.chip {
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(15, 118, 110, 0.09);
  color: #0f766e;
  font-size: 11.5px;
}

.chip.prep {
  background: rgba(217, 130, 43, 0.12);
  color: #a15c15;
}

.upcoming-actions {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.empty-upcoming,
.empty-state,
.empty {
  padding: 30px 10px;
  text-align: center;
  font-size: 12.5px;
  color: var(--app-text-sub, #7b8c87);
  border: 1px dashed var(--app-border, #dbe7e3);
  border-radius: var(--app-radius-md, 14px);
  background: rgba(255, 253, 248, 0.6);
}

.section-title {
  margin-bottom: 8px;
  font-size: 13px;
  font-weight: 650;
  color: var(--app-text, #1f2f2b);
}

.other-planned {
  padding: 14px 16px;
  border: 1px solid var(--app-border, #e3ebe8);
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-card, #fffdf8);
}

.simple-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 7px 0;
  border-bottom: 1px dashed var(--app-border, #eef3f1);
  font-size: 12.5px;
}

.simple-row:last-child {
  border-bottom: none;
}

.simple-date {
  font-variant-numeric: tabular-nums;
  color: var(--app-text, #1f2f2b);
}

.simple-main {
  flex: 1;
  color: var(--app-text-sub, #5c6f6a);
}

.simple-count {
  color: var(--app-primary, #0f766e);
  font-size: 12px;
}

.history {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.history-card {
  padding: 13px 16px;
  border: 1px solid var(--app-border, #e3ebe8);
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-card, #fffdf8);
}

.history-card.canceled {
  opacity: 0.75;
}

.history-head {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12.5px;
}

.history-date {
  font-weight: 650;
  color: var(--app-text, #1f2f2b);
  font-variant-numeric: tabular-nums;
}

.history-place {
  flex: 1;
  color: var(--app-text-sub, #5c6f6a);
}

.history-status {
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(15, 118, 110, 0.09);
  color: #0f766e;
  font-size: 11px;
}

.history-card.canceled .history-status {
  background: rgba(120, 130, 126, 0.12);
  color: #6b7a75;
}

.history-note {
  margin: 8px 0 0;
  font-size: 12.5px;
  color: var(--app-text-sub, #5c6f6a);
  line-height: 1.7;
}

.diff-block {
  margin-top: 10px;
  padding: 10px 12px;
  border-radius: 10px;
  background: rgba(15, 118, 110, 0.04);
}

.diff-line {
  display: flex;
  gap: 8px;
  font-size: 12px;
  line-height: 1.7;
}

.diff-label {
  flex: none;
  color: var(--app-text-sub, #7b8c87);
}

.diff-text {
  color: var(--app-text, #1f2f2b);
}

.diff-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 6px;
  font-size: 11.5px;
}

.diff-add { color: #b45309; }
.diff-remove { color: #b91c1c; }
.diff-same { color: #0f766e; }

.followup-form .form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 12px;
}

.dialog-tip {
  margin: 0 0 12px;
  padding: 10px 12px;
  border-radius: 10px;
  background: rgba(15, 118, 110, 0.06);
  color: var(--app-text-sub, #5c6f6a);
  font-size: 12px;
  line-height: 1.7;
}

@media (max-width: 900px) {
  .upcoming-card {
    grid-template-columns: 96px minmax(0, 1fr);
  }

  .upcoming-actions {
    grid-column: 1 / -1;
    flex-direction: row;
    justify-content: flex-end;
  }
}

@media (max-width: 720px) {
  .upcoming-card {
    grid-template-columns: 1fr;
    gap: 12px;
  }

  .countdown {
    flex-direction: row;
    align-items: baseline;
    gap: 6px;
    padding-right: 0;
    border-right: none;
  }

  .countdown-num {
    font-size: 28px;
  }

  .followup-form .form-grid {
    grid-template-columns: 1fr;
  }
}
</style>

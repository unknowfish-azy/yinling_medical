<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import CameraUpload from '../components/CameraUpload.vue'
import VoicePlanAssistant from '../components/VoicePlanAssistant.vue'
import { checkPlanConflict, createRefillWorkOrder, getConflictOverview, getDoseBoard, getPlanList, getStockAlerts, markDoseTask, materializeDoseTasks, savePlan } from '../api/plan'
import { getElderName } from '../utils/elder'
import { getElders } from '../utils/auth'
import { clearAgentObject, setAgentObject } from '../utils/agentContext'
import { recognizeMedicineBox } from '../utils/ocr'

const STATUS_TEXT = { 0: '已停用', 1: '进行中', 2: '已完成' }

const router = useRouter()
const route = useRoute()

const plans = ref([])
const loading = ref(false)
const elders = ref(getElders())
// 用药安全体检与补药提醒
const overview = ref([])
const stockAlerts = ref([])
const refillLoading = ref('')
const conflictTotal = computed(() =>
  overview.value.reduce((sum, group) => sum + group.conflicts.length, 0)
)
// 列表筛选：按老人姓名或药品名称模糊匹配
const keyword = ref('')
const filteredPlans = computed(() => {
  const text = keyword.value.trim().toLowerCase()
  if (!text) return plans.value
  return plans.value.filter(
    (row) =>
      String(row.medicineName || '').toLowerCase().includes(text) ||
      String(elderName(row.elderId) || '').toLowerCase().includes(text)
  )
})

const dialogVisible = ref(false)
const cameraVisible = ref(false)
const uploading = ref(false)
const submitting = ref(false)
const formRef = ref(null)

// 用药冲突检测结果
const conflicts = ref([])
const checking = ref(false)
let conflictTimer = null

const form = reactive({
  elderId: '',
  medicineName: '',
  dosage: '',
  remindTime: '',
  stockQuantity: null,
  unitsPerDose: 1
})

const rules = {
  elderId: [{ required: true, message: '请选择老人', trigger: 'change' }],
  medicineName: [{ required: true, message: '请输入药品名称', trigger: 'blur' }],
  remindTime: [{ required: true, message: '请选择提醒时间', trigger: 'change' }]
}

function statusText(status) {
  return STATUS_TEXT[status] ?? '未知'
}

/** 优先用登录时缓存的绑定老人姓名，兜底用本地映射 */
function elderName(id) {
  const matched = elders.value.find((elder) => elder.id === id)
  return matched ? matched.name : getElderName(id)
}

const elderNamePreview = computed(() => (form.elderId ? elderName(form.elderId) : ''))

function statusTag(status) {
  if (status === 0) return 'info'
  if (status === 2) return 'primary'
  return 'success'
}

// 计划详情抽屉
const planDetailVisible = ref(false)
const selectedPlan = ref(null)

const isLowStock = computed(() => {
  const stock = selectedPlan.value?.stockQuantity
  return stock != null && Number(stock) <= 10
})

function openPlanDetail(row) {
  selectedPlan.value = row
  // 打开哪条计划，智能体就认哪条：「这条改到 8 点」才有落点
  if (row?.id) {
    setAgentObject('plan', row.id, `${row.medicineName || '用药计划'}`)
  }
  planDetailVisible.value = true
}

function handlePlanDetailClosed() {
  selectedPlan.value = null
  clearAgentObject('plan')
}

/** 复制计划摘要，失败时提示手动复制 */
async function copyPlanSummary() {
  const row = selectedPlan.value
  if (!row) return
  const lines = [
    `老人：${elderName(row.elderId)}`,
    `药品：${row.medicineName || '-'}`,
    `单次剂量：${row.dosage || '-'}`,
    `提醒时间：${(row.remindTime || '--:--').slice(0, 5)}`,
    `剩余库存：${row.stockQuantity == null ? '未管理' : row.stockQuantity}`,
    `每次用量：${row.unitsPerDose || 1}`,
    `状态：${statusText(row.status)}`
  ]
  try {
    if (!navigator.clipboard?.writeText) throw new Error('clipboard unavailable')
    await navigator.clipboard.writeText(lines.join('\n'))
    ElMessage.success('计划摘要已复制')
  } catch {
    ElMessage.error('复制失败，请手动选择文本复制')
  }
}

function viewPlanRecords(row) {
  if (!row?.elderId) {
    ElMessage.warning('缺少老人信息')
    return
  }
  router.push({
    path: '/records',
    query: { elderId: row.elderId, name: elderName(row.elderId) }
  })
}

function viewDrugKnowledge(row) {
  if (!row?.medicineName) {
    ElMessage.warning('缺少药品名称')
    return
  }
  router.push({ path: '/kg/library', query: { keyword: row.medicineName } })
}

async function loadPlans() {
  loading.value = true
  try {
    const [list] = await Promise.all([getPlanList(), loadSafety()])
    plans.value = list
    // 默认看第一位有计划的老人，避免打开页面先看到空台账
    if (!doseElderId.value && list.length > 0) {
      doseElderId.value = String(list[0].elderId)
      await loadDoseBoard()
    }
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    loading.value = false
  }
}

/** 加载用药安全体检与低库存提醒，失败时不影响计划列表展示 */
async function loadSafety() {
  try {
    const [overviewData, alertsData] = await Promise.all([
      getConflictOverview(),
      getStockAlerts(5)
    ])
    overview.value = overviewData
    stockAlerts.value = alertsData
  } catch {
    overview.value = []
    stockAlerts.value = []
  }
}

/** 低库存药品一键转社区补药工单 */
async function handleRefill(item) {
  try {
    await ElMessageBox.confirm(
      `将为「${item.elderName}」的《${item.medicineName}》创建补药工单，`
        + `预计仅剩 ${item.daysLeft} 天用量。是否继续？`,
      '转补药工单',
      { type: 'warning', confirmButtonText: '确认转单', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  const key = `${item.elderId}-${item.medicineName}`
  refillLoading.value = key
  try {
    const data = await createRefillWorkOrder(item.elderId, item.medicineName)
    if (data.alreadyCreated) {
      ElMessage.warning(`24 小时内已有补药工单 ${data.orderNo}，无需重复创建`)
    } else {
      ElMessage.success(`补药工单 ${data.orderNo} 已派给 ${data.assigneeName || '待抢单'}`)
    }
  } catch (error) {
    ElMessage.error(error?.message || '创建补药工单失败')
  } finally {
    refillLoading.value = ''
  }
}

function openDialog() {
  if (!form.elderId && elders.value.length > 0) {
    form.elderId = elders.value[0].id
  }
  conflicts.value = []
  dialogVisible.value = true
}

function resetForm() {
  formRef.value?.resetFields()
  cameraVisible.value = false
  conflicts.value = []
}

/** 调用后端规则库检测「新药 + 已有用药计划」的相互作用 */
async function runConflictCheck() {
  const medicineName = form.medicineName.trim()
  if (!form.elderId || !medicineName) {
    conflicts.value = []
    return
  }
  checking.value = true
  try {
    conflicts.value = await checkPlanConflict(Number(form.elderId), medicineName)
  } catch (error) {
    conflicts.value = []
  } finally {
    checking.value = false
  }
}

// 药品名称或老人变化时做防抖检测，边输入边看到「A + B 慎用」
watch(
  () => [form.elderId, form.medicineName],
  () => {
    if (!dialogVisible.value) return
    if (conflictTimer) clearTimeout(conflictTimer)
    conflictTimer = setTimeout(runConflictCheck, 400)
  }
)

/** 摄像头识别成功后回填药品名称 */
function handleRecognized(text) {
  form.medicineName = text
}

/**
 * 语音数字人解析出的字段回填表单。
 * 只覆盖识别到的字段，用户先手填、再补一句「时间改成晚上八点」也能生效。
 */
function applyVoicePlan(draft) {
  if (!draft) return
  if (draft.elderName) {
    const matched = elders.value.find((elder) => elder.name === draft.elderName)
    if (matched) form.elderId = matched.id
    if (draft.elderGuessed) {
      ElMessage.info(`按「${draft.elderName}」这位老人填写，若不对请手动切换`)
    }
  }
  if (draft.medicineName) form.medicineName = draft.medicineName
  if (draft.dosage) form.dosage = draft.dosage
  if (draft.remindTime) form.remindTime = draft.remindTime
  if (draft.stockQuantity != null) form.stockQuantity = draft.stockQuantity
  if (draft.unitsPerDose != null) form.unitsPerDose = draft.unitsPerDose
  // 一条计划只对应一个提醒时间：多频次先填第一个，其余提示分开添加
  if ((draft.times || []).length > 1) {
    const times = draft.times.map((time) => time.slice(0, 5)).join('、')
    ElMessage.info(
      `识别到每天 ${draft.times.length} 次（${times}）。当前一次提交一条计划，已先填入 ${times.split('、')[0]}，其余请分别添加`
    )
  }
  if (draft.courseDays) {
    ElMessage.info(`识别到疗程 ${draft.courseDays} 天，计划字段暂不保存疗程，请按疗程自行停药`)
  }
}

/** 本地上传前的校验 */
function beforeLocalUpload(file) {
  if (!file.type.startsWith('image/')) {
    ElMessage.error('请选择图片文件')
    return false
  }
  if (file.size > 5 * 1024 * 1024) {
    ElMessage.error('图片大小不能超过 5MB')
    return false
  }
  return true
}

/** 本地上传药盒图片并识别 */
async function handleLocalUpload({ file }) {
  uploading.value = true
  try {
    const text = await recognizeMedicineBox(file)
    if (!text) {
      ElMessage.warning('未识别到药品名称，请手动输入')
      return
    }
    form.medicineName = text
    ElMessage.success('药盒识别成功')
  } catch (error) {
    ElMessage.error('药盒识别失败，请重试或手动输入')
  } finally {
    uploading.value = false
  }
}

async function submit() {
  if (!formRef.value) return
  try {
    await formRef.value.validate()
  } catch {
    return
  }

  // 提交前再做一次冲突复核，严重冲突需要家属二次确认
  await runConflictCheck()
  if (conflicts.value.some((item) => item.level === 'high')) {
    const pairs = conflicts.value
      .filter((item) => item.level === 'high')
      .map((item) => item.pair)
      .join('；')
    try {
      await ElMessageBox.confirm(
        `检测到严重用药冲突：${pairs}。确定仍要保存该计划吗？`,
        '存在用药冲突',
        {
          confirmButtonText: '仍然保存',
          cancelButtonText: '返回修改',
          type: 'warning'
        }
      )
    } catch (error) {
      return
    }
  }

  submitting.value = true
  try {
    const response = await savePlan({
      elderId: Number(form.elderId),
      medicineName: form.medicineName.trim(),
      dosage: form.dosage.trim() || null,
      remindTime: form.remindTime,
      stockQuantity: form.stockQuantity ?? null,
      unitsPerDose: form.unitsPerDose || 1,
      status: 1
    })
    if (response?.data?.code !== 0) {
      ElMessage.error(response?.data?.message || '保存失败，请稍后重试')
      return
    }
    const result = response?.data?.data || {}
    if (result.duplicate) {
      ElMessage.info(`「${result.medicineName || form.medicineName.trim()}」在该时间已有计划，未重复添加`)
    } else {
      ElMessage.success('用药计划已保存')
    }
    dialogVisible.value = false
    await loadPlans()
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    submitting.value = false
  }
}

// 应服剂次台账：回答「今天这几顿吃了吗」，分母不随计划变更被改写
const doseElderId = ref('')
const doseBoard = ref(null)
const doseLoading = ref(false)
const doseFailed = ref(false)
const doseMarking = ref(0)

function localDateKey(date) {
  const pad = (n) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

const todayDoses = computed(() => {
  const items = doseBoard.value?.items || []
  const today = items.find((item) => item.date === localDateKey(new Date()))
  return today?.tasks || []
})

const doseSummary = computed(() => {
  const board = doseBoard.value
  if (!board) return ''
  // 四项必须齐全：只报「已服 1、漏服 0」会让应服里剩下的剂次凭空消失，
  // 家属容易把「漏服 0」读成「都按时吃了」，实际是这段时间根本没有记录
  return `近 ${board.windowDays} 天应服 ${board.due} 剂：已服 ${board.taken}`
    + `、漏服 ${board.missed}、跳过 ${board.skipped || 0}、未确认 ${board.unconfirmed || 0}`
    + `；台账覆盖 ${board.ledgerDays} 天`
})

const doseHint = computed(() => {
  const board = doseBoard.value
  if (!board || !board.unconfirmed) return ''
  return `未确认 ${board.unconfirmed} 剂没有任何服药结果（多为台账未覆盖的历史日期），`
    + '不计入漏服；需要时可用「补记已服」逐条补上'
})

// 快速切换老人时丢弃过期响应，避免上一位老人的应服台账显示在新老人下
let doseSeq = 0

async function loadDoseBoard() {
  const elderId = doseElderId.value
  const seq = ++doseSeq
  if (!elderId) {
    doseBoard.value = null
    doseFailed.value = false
    doseLoading.value = false
    return
  }
  doseLoading.value = true
  doseBoard.value = null
  doseFailed.value = false
  try {
    const board = await getDoseBoard(Number(elderId), 7)
    if (seq !== doseSeq) return
    doseBoard.value = board
  } catch {
    if (seq !== doseSeq) return
    doseBoard.value = null
    // 失败与「今天没有应服」不是一回事，不能都提示去重排
    doseFailed.value = true
  } finally {
    if (seq === doseSeq) doseLoading.value = false
  }
}

async function handleMarkDose(task, status) {
  doseMarking.value = task.id
  try {
    await markDoseTask(task.id, status)
    ElMessage.success(status === 1 ? '已补记为已服' : '已标记为今天不吃')
    await loadDoseBoard()
  } catch (error) {
    ElMessage.error(error.message || '补记失败')
  } finally {
    doseMarking.value = 0
  }
}

async function handleMaterialize() {
  if (!doseElderId.value) {
    ElMessage.warning('请先选择老人')
    return
  }
  try {
    const data = await materializeDoseTasks(Number(doseElderId.value), 8)
    ElMessage.success(data.created > 0 ? `已生成 ${data.created} 条应服记录` : '未来 8 天已是最新')
    await loadDoseBoard()
  } catch (error) {
    ElMessage.error(error.message || '生成应服记录失败')
  }
}

watch(doseElderId, () => loadDoseBoard())

// 弹窗打开期间让全局语音唤醒让位：避免两个识别实例抢麦，
// 用户此时用弹窗内的「小铃 · 语音添加用药」说话即可
watch(dialogVisible, (value) => {
  window.dispatchEvent(new CustomEvent('yinling-voice-busy', { detail: { busy: Boolean(value) } }))
})

/** 语音指令「打开新增用药」带 action=create 进来：同页再次触发也要能开弹窗 */
function consumeCreateQuery() {
  if (route.query.action !== 'create') return
  openDialog()
  const { action, ...restQuery } = route.query
  router.replace({ path: route.path, query: restQuery })
}

onMounted(() => {
  loadPlans()
  consumeCreateQuery()
})

watch(() => route.query.action, consumeCreateQuery)

onBeforeUnmount(() => {
  if (conflictTimer) clearTimeout(conflictTimer)
  window.dispatchEvent(new CustomEvent('yinling-voice-busy', { detail: { busy: false } }))
})
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>用药计划管理</h2>
        <p class="sub">数据来自后端 /api/medication-plan/list，一条记录对应一位老人、一种药、一个提醒时间点。</p>
      </div>
      <div class="actions">
        <el-button :loading="loading" @click="loadPlans">刷新</el-button>
        <el-button type="primary" @click="openDialog">新增计划</el-button>
      </div>
    </div>

    <el-card v-if="overview.length" shadow="never" class="safety-card">
      <div class="safety-head">
        <span class="safety-title">用药安全体检</span>
        <span class="safety-sub">共发现 {{ conflictTotal }} 组冲突，建议咨询医生或药师</span>
      </div>
      <div v-for="group in overview" :key="group.elderId" class="safety-group">
        <span class="safety-elder">{{ elderName(group.elderId) }}</span>
        <span
          v-for="item in group.conflicts"
          :key="item.pair + item.category"
          class="safety-item"
          :class="item.level"
        >
          {{ item.pair }} · {{ item.category }}
        </span>
      </div>
    </el-card>

    <el-card shadow="never" class="dose-card">
      <div class="safety-head">
        <span class="safety-title">应服剂次台账</span>
        <span class="safety-sub">{{ doseSummary || '选择老人后查看每天该吃几顿、吃没吃' }}</span>
      </div>
      <div class="dose-toolbar">
        <el-select v-model="doseElderId" placeholder="选择老人" size="small" style="width: 160px">
          <el-option v-for="item in elders" :key="item.id" :label="item.name" :value="String(item.id)" />
        </el-select>
        <el-button size="small" :loading="doseLoading" @click="loadDoseBoard">刷新</el-button>
        <el-button size="small" @click="handleMaterialize">重排未来 8 天</el-button>
      </div>
      <div v-loading="doseLoading" class="dose-list">
        <div v-for="task in todayDoses" :key="task.id" class="dose-row">
          <span class="dose-time">{{ (task.time || '').slice(0, 5) }}</span>
          <span class="dose-name">{{ task.medicine }}<em v-if="task.dosage"> · {{ task.dosage }}</em></span>
          <span class="dose-status" :class="'dose-s' + task.status">{{ task.statusText }}</span>
          <el-button
            v-if="task.status === 0 || task.status === 2"
            size="small"
            text
            type="primary"
            :loading="doseMarking === task.id"
            @click="handleMarkDose(task, 1)"
          >补记已服</el-button>
          <el-button
            v-if="task.status === 0"
            size="small"
            text
            :loading="doseMarking === task.id"
            @click="handleMarkDose(task, 3)"
          >今天不吃</el-button>
        </div>
        <p v-if="doseFailed && !doseLoading" class="dose-empty">
          应服台账加载失败，请点击「刷新」重试。
        </p>
        <p v-else-if="!todayDoses.length && !doseLoading" class="dose-empty">
          今天还没有应服剂次：可能今天没有计划，或台账尚未物化，点「重排未来 8 天」即可生成。
        </p>
        <p v-if="doseHint" class="dose-hint">{{ doseHint }}</p>
      </div>
    </el-card>

    <el-card v-if="stockAlerts.length" shadow="never" class="stock-card">
      <div class="safety-head">
        <span class="safety-title">补药提醒</span>
        <span class="safety-sub">按每日用量预测，剩余可用不足 5 天</span>
      </div>
      <div
        v-for="item in stockAlerts"
        :key="item.elderId + '-' + item.medicineName"
        class="stock-row"
      >
        <div class="stock-info">
          <span class="stock-name">{{ item.elderName }} · {{ item.medicineName }}</span>
          <span class="stock-meta">
            剩余 {{ item.stockQuantity }}，每日 {{ item.dailyUse }}，预计 {{ item.daysLeft }} 天
          </span>
        </div>
        <el-button
          size="small"
          type="warning"
          plain
          :loading="refillLoading === item.elderId + '-' + item.medicineName"
          @click="handleRefill(item)"
        >
          转补药工单
        </el-button>
      </div>
    </el-card>

    <el-card shadow="never" class="table-card">
      <div class="filter-bar">
        <el-input
          v-model="keyword"
          placeholder="搜索老人姓名或药品名称"
          clearable
          class="filter-input"
        />
        <span class="filter-hint">共 {{ filteredPlans.length }} 条</span>
      </div>
      <el-table
        v-loading="loading"
        :data="filteredPlans"
        stripe
        style="width: 100%"
        empty-text="暂无用药计划"
        @row-click="openPlanDetail"
      >
        <el-table-column label="老人姓名" min-width="120">
          <template #default="{ row }">{{ elderName(row.elderId) }}</template>
        </el-table-column>
        <el-table-column prop="medicineName" label="药品名称" min-width="180" />
        <el-table-column label="单次剂量" min-width="110">
          <template #default="{ row }">{{ row.dosage || '-' }}</template>
        </el-table-column>
        <el-table-column label="提醒时间" min-width="110">
          <template #default="{ row }">
            {{ (row.remindTime || '--:--').slice(0, 5) }}
          </template>
        </el-table-column>
        <el-table-column label="剩余库存" min-width="110">
          <template #default="{ row }">
            {{ row.stockQuantity == null ? '未管理' : row.stockQuantity }}
          </template>
        </el-table-column>
        <el-table-column label="每次用量" min-width="100">
          <template #default="{ row }">{{ row.unitsPerDose || 1 }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="statusTag(row.status)" effect="light">{{ statusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-drawer
      v-model="planDetailVisible"
      title="用药计划详情"
      direction="rtl"
      size="440px"
      @closed="handlePlanDetailClosed"
    >
      <div v-if="selectedPlan" class="detail-body">
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="老人姓名">{{ elderName(selectedPlan.elderId) }}</el-descriptions-item>
          <el-descriptions-item label="药品名称">{{ selectedPlan.medicineName || '-' }}</el-descriptions-item>
          <el-descriptions-item label="单次剂量">{{ selectedPlan.dosage || '-' }}</el-descriptions-item>
          <el-descriptions-item label="提醒时间">
            {{ (selectedPlan.remindTime || '--:--').slice(0, 5) }}
          </el-descriptions-item>
          <el-descriptions-item label="剩余库存">
            {{ selectedPlan.stockQuantity == null ? '未管理' : selectedPlan.stockQuantity }}
          </el-descriptions-item>
          <el-descriptions-item label="每次用量">{{ selectedPlan.unitsPerDose || 1 }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="statusTag(selectedPlan.status)" effect="light">
              {{ statusText(selectedPlan.status) }}
            </el-tag>
          </el-descriptions-item>
        </el-descriptions>
        <div v-if="isLowStock" class="low-stock-tip">
          剩余库存仅 {{ selectedPlan.stockQuantity }}，建议尽快补药，避免断药影响服药依从。
        </div>
      </div>
      <template #footer>
        <div class="drawer-footer">
          <el-button @click="viewPlanRecords(selectedPlan)">查看该老人服药记录</el-button>
          <el-button @click="viewDrugKnowledge(selectedPlan)">查看药品知识</el-button>
          <el-button type="primary" @click="copyPlanSummary">复制计划摘要</el-button>
        </div>
      </template>
    </el-drawer>

    <el-dialog v-model="dialogVisible" title="新增用药计划" width="580px" @closed="resetForm">
      <!-- 用 v-if 跟随弹窗生命周期：关闭即卸载，语音识别不会在后台继续占用麦克风 -->
      <VoicePlanAssistant v-if="dialogVisible" :elders="elders" @apply="applyVoicePlan" />

      <el-form ref="formRef" :model="form" :rules="rules" label-width="90px">
        <el-form-item label="老人" prop="elderId">
          <el-select v-model="form.elderId" placeholder="请选择老人" style="width: 100%">
            <el-option
              v-for="elder in elders"
              :key="elder.id"
              :label="elder.name"
              :value="elder.id"
            />
          </el-select>
          <div v-if="elders.length === 0" class="elder-hint">
            还没有绑定老人，请先到「老人绑定」页面添加。
          </div>
          <div v-else-if="elderNamePreview" class="elder-hint">对应老人：{{ elderNamePreview }}</div>
        </el-form-item>
        <el-form-item label="药品名称" prop="medicineName">
          <div class="medicine-row">
            <el-input v-model="form.medicineName" placeholder="请输入药品名称，或拍照/上传识别" maxlength="128" clearable />
            <el-button type="primary" plain @click="cameraVisible = true">拍照识别</el-button>
            <el-upload
              class="local-upload"
              action="#"
              accept="image/*"
              :show-file-list="false"
              :http-request="handleLocalUpload"
              :before-upload="beforeLocalUpload"
              :disabled="uploading"
            >
              <el-button :loading="uploading" :disabled="uploading">
                {{ uploading ? '识别中...' : '本地上传' }}
              </el-button>
            </el-upload>
          </div>
        </el-form-item>

        <div v-if="checking" class="conflict-checking">正在检测用药冲突…</div>
        <div v-else-if="conflicts.length" class="conflict-box">
          <div class="conflict-title">
            <span>检测到 {{ conflicts.length }} 条用药冲突</span>
            <span class="conflict-source">内置规则库 v1 · 建议咨询医生或药师</span>
          </div>
          <div
            v-for="item in conflicts"
            :key="item.pair + item.category"
            class="conflict-item"
            :class="item.level"
          >
            <div class="conflict-head">
              <el-tag
                :type="item.level === 'high' ? 'danger' : 'warning'"
                effect="dark"
                size="small"
              >
                {{ item.levelText }}
              </el-tag>
              <span class="conflict-pair">{{ item.pair }}</span>
              <span class="conflict-category">{{ item.category }}</span>
            </div>
            <div class="conflict-effect">{{ item.effect }}</div>
            <div class="conflict-advice">建议：{{ item.advice }}</div>
          </div>
        </div>

        <el-form-item label="单次剂量" prop="dosage">
          <el-input v-model="form.dosage" placeholder="如 1片 / 5ml（可不填）" maxlength="64" clearable />
        </el-form-item>
        <el-form-item label="提醒时间" prop="remindTime">
          <el-time-picker
            v-model="form.remindTime"
            placeholder="选择每日提醒时间"
            value-format="HH:mm:ss"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="剩余库存">
          <el-input-number
            v-model="form.stockQuantity"
            :min="0"
            :max="9999"
            placeholder="不填则不启用补药提醒"
            style="width: 100%"
          />
          <div class="stock-hint">按片/粒计，用于预测可用天数，留空则不提醒</div>
        </el-form-item>
        <el-form-item label="每次用量">
          <el-input-number v-model="form.unitsPerDose" :min="1" :max="100" style="width: 100%" />
          <div class="stock-hint">同一药品每日多个提醒时段时，日用量会自动累加</div>
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">提交</el-button>
      </template>
    </el-dialog>

    <CameraUpload v-model="cameraVisible" @recognized="handleRecognized" />
  </div>
</template>

<style scoped>
.dose-card {
  margin-bottom: 16px;
}

.dose-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 10px 0 4px;
}

.dose-list {
  min-height: 32px;
}

.dose-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 0;
  border-top: 1px dashed #e5e7eb;
  font-size: 13px;
  color: #374151;
}

.dose-row:first-child {
  border-top: none;
}

.dose-time {
  width: 46px;
  color: #6b7280;
  font-variant-numeric: tabular-nums;
}

.dose-name {
  flex: 1;
}

.dose-name em {
  font-style: normal;
  color: #6b7280;
}

.dose-status {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 12px;
  background: #f3f4f6;
  color: #4b5563;
}

.dose-s1 {
  background: #dcfce7;
  color: #166534;
}

.dose-s2 {
  background: #fee2e2;
  color: #b91c1c;
}

.dose-s3,
.dose-s4 {
  background: #f3f4f6;
  color: #9ca3af;
}

.dose-empty {
  margin: 8px 0 0;
  font-size: 12px;
  color: #9ca3af;
}
.dose-hint {
  margin: 8px 0 0;
  padding: 6px 8px;
  border-radius: 6px;
  background: #fffbeb;
  border: 1px solid #fde68a;
  font-size: 12px;
  line-height: 1.6;
  color: #92400e;
}
.safety-card,
.stock-card {
  margin-bottom: 16px;
  border-radius: 12px;
}

.safety-card {
  border-color: #fecaca;
  background: #fff7f7;
}

.stock-card {
  border-color: #fed7aa;
  background: #fffaf2;
}

.safety-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 10px;
}

.safety-title {
  font-size: 15px;
  font-weight: 600;
  color: #1f2937;
}

.safety-sub {
  font-size: 12px;
  color: #6b7280;
}

.safety-group {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 8px;
}

.safety-elder {
  font-size: 13px;
  font-weight: 600;
  color: #374151;
}

.safety-item {
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
  background: #fef3c7;
  color: #92400e;
  border: 1px solid #fcd34d;
}

.safety-item.high {
  background: #fee2e2;
  color: #b91c1c;
  border-color: #fca5a5;
}

.stock-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 0;
  border-top: 1px dashed #f3d5b5;
}

.stock-row:first-of-type {
  border-top: none;
}

.stock-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.stock-name {
  font-size: 14px;
  font-weight: 600;
  color: #92400e;
}

.stock-meta {
  font-size: 12px;
  color: #78716c;
}

.stock-hint {
  margin-top: 4px;
  font-size: 12px;
  color: #9ca3af;
  line-height: 1.4;
}

.filter-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 14px;
}

.filter-input {
  width: 260px;
}

.filter-hint {
  font-size: 12px;
  color: var(--app-text-muted, #8a99a3);
}

.actions {
  display: flex;
  gap: 8px;
  flex-shrink: 0;
}

.elder-hint {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.4;
  color: #8a9199;
}

.medicine-row {
  display: flex;
  gap: 8px;
  width: 100%;
}

.medicine-row .el-input {
  flex: 1;
  min-width: 0;
}

.local-upload {
  flex-shrink: 0;
}

.conflict-checking {
  margin: -6px 0 14px 90px;
  font-size: 12px;
  color: #94a3b8;
}

.conflict-box {
  margin: -4px 0 16px 90px;
  padding: 12px 14px;
  border-radius: 10px;
  background: #fff8f0;
  border: 1px solid #fde3c2;
}

.conflict-title {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
  font-size: 13px;
  font-weight: 600;
  color: #b45309;
}

.conflict-source {
  font-size: 11px;
  font-weight: 400;
  color: #b3bcc6;
}

.conflict-item {
  padding: 10px 12px;
  border-radius: 8px;
  background: #ffffff;
  border-left: 3px solid #f59e0b;
}

.conflict-item + .conflict-item {
  margin-top: 8px;
}

.conflict-item.high {
  border-left-color: #dc2626;
  background: #fff5f5;
}

.conflict-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.conflict-pair {
  font-size: 13px;
  font-weight: 600;
  color: #1f2d3d;
}

.conflict-category {
  font-size: 12px;
  color: #b45309;
}

.conflict-effect {
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.6;
  color: #4a5560;
}

.conflict-advice {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: #0f766e;
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 安全体检 / 补药提醒：浅底 + 描边，替代整块红橙底 */
.safety-card {
  background: linear-gradient(0deg, rgba(217, 85, 99, 0.045), rgba(217, 85, 99, 0.045)), var(--app-surface, #fffdf8);
  border-color: rgba(217, 85, 99, 0.2);
}
.stock-card {
  background: linear-gradient(0deg, rgba(217, 154, 78, 0.06), rgba(217, 154, 78, 0.06)), var(--app-surface, #fffdf8);
  border-color: rgba(217, 154, 78, 0.24);
}
.safety-card,
.stock-card,
.dose-card { border-radius: var(--app-radius-lg, 22px); }

.safety-title {
  font-size: 15.5px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--app-text, #102724);
}
.safety-sub { font-size: 11.5px; color: var(--app-text-muted, #8a9a94); }
.safety-item {
  background: var(--app-accent-soft, #fbf2e4);
  border: 1px solid rgba(217, 154, 78, 0.28);
  color: #8a5a1e;
}
.safety-item.high {
  background: var(--app-danger-soft, #fbeef0);
  border-color: rgba(217, 85, 99, 0.24);
  color: var(--app-danger, #d95563);
}

/* 应服台账：虚线网格改为发丝分隔线 */
.dose-row {
  padding: 10px 0;
  border-top: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  color: var(--app-text, #102724);
}
.dose-time { color: var(--app-text-muted, #8a9a94); font-weight: 600; }
.dose-status { background: rgba(16, 39, 36, 0.06); color: var(--app-text-sub, #4d605b); }
.dose-s1 { background: var(--app-primary-soft, #e9f4f1); color: var(--app-primary, #0f766e); }
.dose-s2 { background: var(--app-danger-soft, #fbeef0); color: var(--app-danger, #d95563); }
.dose-hint {
  padding: 8px 10px;
  background: var(--app-accent-soft, #fbf2e4);
  border: 1px solid rgba(217, 154, 78, 0.26);
  border-radius: var(--app-radius-sm, 11px);
  color: #8a5a1e;
}

.stock-row { border-top: 1px solid var(--app-border, rgba(16, 39, 36, 0.09)); }
.stock-name { font-weight: 700; color: #8a5a1e; }
.stock-meta { color: var(--app-text-muted, #8a9a94); }

/* 筛选条与冲突面板 */
.filter-bar {
  padding: 12px 14px;
  background: rgba(255, 253, 248, 0.78);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
}
.conflict-box {
  background: var(--app-accent-soft, #fbf2e4);
  border: 1px solid rgba(217, 154, 78, 0.26);
  border-radius: var(--app-radius-md, 14px);
}
.conflict-title { color: #8a5a1e; font-weight: 700; letter-spacing: -0.01em; }
.conflict-item {
  background: var(--app-surface, #fffdf8);
  border-left: 3px solid var(--app-accent, #d99a4e);
  border-radius: var(--app-radius-sm, 11px);
}
.conflict-item.high {
  background: var(--app-danger-soft, #fbeef0);
  border-left-color: var(--app-danger, #d95563);
}
.conflict-advice { color: var(--app-primary, #0f766e); }

/* ===== 计划行点击详情抽屉 ===== */
.table-card :deep(.el-table__row) {
  cursor: pointer;
}

.low-stock-tip {
  margin-top: 14px;
  padding: 10px 12px;
  font-size: 12.5px;
  line-height: 1.7;
  color: #8a5a1e;
  background: var(--app-accent-soft, #fbf2e4);
  border: 1px solid rgba(217, 154, 78, 0.26);
  border-radius: var(--app-radius-sm, 11px);
}

.detail-body :deep(.el-descriptions__content) {
  word-break: break-word;
  line-height: 1.7;
}

.drawer-footer {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: flex-end;
}
</style>

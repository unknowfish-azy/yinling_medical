<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import CameraUpload from '../components/CameraUpload.vue'
import { checkPlanConflict, createRefillWorkOrder, getConflictOverview, getPlanList, getStockAlerts, savePlan } from '../api/plan'
import { getElderName } from '../utils/elder'
import { getElders } from '../utils/auth'
import { recognizeMedicineBox } from '../utils/ocr'

const STATUS_TEXT = { 0: '已停用', 1: '进行中', 2: '已完成' }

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

async function loadPlans() {
  loading.value = true
  try {
    const [list] = await Promise.all([getPlanList(), loadSafety()])
    plans.value = list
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
    ElMessage.success('用药计划已保存')
    dialogVisible.value = false
    await loadPlans()
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    submitting.value = false
  }
}

onMounted(loadPlans)

onBeforeUnmount(() => {
  if (conflictTimer) clearTimeout(conflictTimer)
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
      <el-table v-loading="loading" :data="filteredPlans" stripe style="width: 100%" empty-text="暂无用药计划">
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

    <el-dialog v-model="dialogVisible" title="新增用药计划" width="580px" @closed="resetForm">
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
</style>

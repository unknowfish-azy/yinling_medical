<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  confirmOcrRecognition,
  getOcrRecognition,
  getPendingOcrRecognitions,
  recognizeDrugBox
} from '../api/ocr'
import { getElders } from '../utils/auth'
import { getElderName } from '../utils/elder'

const DECIDED = ['CONFIRMED', 'CORRECTED', 'REJECTED']

const elders = ref(getElders())
const elderId = ref(elders.value.length ? String(elders.value[0].id) : '')
const pending = ref([])
const current = ref(null)
const drafts = ref({})
const rejects = ref({})
const uploading = ref(false)
const loading = ref(false)
const submitting = ref(false)

const fields = computed(() => current.value?.fields ?? [])
const editableFields = computed(() => fields.value.filter((field) => !isDecided(field)))
const canSubmit = computed(() => editableFields.value.length > 0)

function elderLabel(item) {
  return item.name || item.elderName || getElderName(item.id)
}

function isDecided(field) {
  return DECIDED.includes(field.status)
}

function statusText(status) {
  return (
    {
      AUTO_ACCEPTED: '高置信度待确认',
      PENDING: '需人工确认',
      CONFIRMED: '已确认',
      CORRECTED: '已修正',
      REJECTED: '已驳回'
    }[status] || status
  )
}

function statusTag(status) {
  return (
    {
      AUTO_ACCEPTED: 'warning',
      PENDING: 'danger',
      CONFIRMED: 'success',
      CORRECTED: 'success',
      REJECTED: 'info'
    }[status] || 'info'
  )
}

function recognitionText(status) {
  return (
    {
      AUTO_ACCEPTED: '高置信度，待提交确认',
      PENDING_REVIEW: '待人工确认',
      CONFIRMED: '已确认',
      EMPTY: '未识别到字段'
    }[status] || status
  )
}

function confidenceText(value) {
  if (value === null || value === undefined) return '-'
  return `${Math.round(Number(value) * 100)}%`
}

function applyView(view) {
  current.value = view
  const nextDrafts = {}
  const nextRejects = {}
  for (const field of view?.fields ?? []) {
    nextDrafts[field.fieldKey] = field.confirmedValue || field.normalizedValue || field.rawValue || ''
    nextRejects[field.fieldKey] = field.status === 'REJECTED'
  }
  drafts.value = nextDrafts
  rejects.value = nextRejects
}

async function loadPending() {
  if (!elderId.value) {
    pending.value = []
    return
  }
  try {
    pending.value = await getPendingOcrRecognitions(elderId.value)
  } catch (error) {
    pending.value = []
  }
}

async function switchElder() {
  current.value = null
  drafts.value = {}
  rejects.value = {}
  await loadPending()
}

async function openRecognition(recognitionId) {
  loading.value = true
  try {
    applyView(await getOcrRecognition(recognitionId))
  } catch (error) {
    current.value = null
  } finally {
    loading.value = false
  }
}

async function handleUpload(options) {
  if (!elderId.value) {
    ElMessage.warning('请先选择老人')
    return
  }
  uploading.value = true
  try {
    const view = await recognizeDrugBox(options.file, elderId.value)
    if (!view || !view.recognition) {
      ElMessage.error('识别失败，请重试或手工录入')
      return
    }
    applyView(view)
    ElMessage.success('识别完成，请核对字段后再确认')
    await loadPending()
  } catch (error) {
    // 请求拦截器已提示具体原因
  } finally {
    uploading.value = false
  }
}

function beforeUpload(file) {
  if (!file.type || !file.type.startsWith('image/')) {
    ElMessage.warning('请上传图片文件')
    return false
  }
  if (file.size > 10 * 1024 * 1024) {
    ElMessage.warning('图片不能超过 10MB')
    return false
  }
  return true
}

async function submitConfirm() {
  if (!current.value?.recognition?.recognitionId) return
  const decisions = editableFields.value.map((field) => ({
    fieldKey: field.fieldKey,
    correctedValue: drafts.value[field.fieldKey] || '',
    reject: Boolean(rejects.value[field.fieldKey]),
    remark: ''
  }))
  if (!decisions.length) {
    ElMessage.info('所有字段已确认，无需重复提交')
    return
  }
  submitting.value = true
  try {
    const updated = await confirmOcrRecognition(
      current.value.recognition.recognitionId,
      decisions
    )
    applyView(updated)
    ElMessage.success('字段确认已保存，可据此创建用药计划')
    await loadPending()
  } catch (error) {
    // 请求拦截器已提示具体原因
  } finally {
    submitting.value = false
  }
}

onMounted(loadPending)
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>药品识别确认</h2>
        <p class="sub">
          拍照只解决"读到了什么"，不解决"这是什么药"。低置信度字段会进入确认队列，
          人工核对后的结果才允许用于创建用药计划，识别本身不会自动启用任何计划。
        </p>
      </div>
      <div class="actions">
        <el-select v-model="elderId" placeholder="选择老人" style="width: 160px" @change="switchElder">
          <el-option
            v-for="item in elders"
            :key="item.id"
            :label="elderLabel(item)"
            :value="String(item.id)"
          />
        </el-select>
        <el-upload
          action="#"
          accept="image/*"
          :show-file-list="false"
          :http-request="handleUpload"
          :before-upload="beforeUpload"
          :disabled="uploading"
        >
          <el-button type="primary" :loading="uploading">
            {{ uploading ? '识别中…' : '拍照/上传药盒' }}
          </el-button>
        </el-upload>
        <el-button :loading="loading" @click="loadPending">刷新队列</el-button>
      </div>
    </div>

    <div class="layout">
      <el-card shadow="never" class="panel queue">
        <div class="panel-head">
          <span class="panel-title">待确认队列</span>
          <span class="panel-sub">{{ pending.length }} 条</span>
        </div>
        <div v-if="!pending.length" class="empty">暂无待确认的识别任务</div>
        <ul v-else class="queue-list">
          <li
            v-for="item in pending"
            :key="item.recognitionId"
            class="queue-item"
            :class="{ active: item.recognitionId === current?.recognition?.recognitionId }"
            @click="openRecognition(item.recognitionId)"
          >
            <span class="queue-id">{{ item.recognitionId }}</span>
            <span class="queue-meta">
              {{ item.documentType }} · {{ item.createdAt || '时间未知' }}
            </span>
          </li>
        </ul>
      </el-card>

      <el-card v-loading="loading" shadow="never" class="panel detail">
        <div v-if="!current" class="empty">
          上传药盒图片，或从左侧队列选择一条待确认任务。
        </div>
        <template v-else>
          <div class="panel-head">
            <span class="panel-title">{{ current.recognition.recognitionId }}</span>
            <el-tag size="small">{{ recognitionText(current.recognition.reviewStatus) }}</el-tag>
          </div>
          <div class="meta-row">
            <span>文档类型：{{ current.recognition.documentType }}</span>
            <span>类型置信度：{{ confidenceText(current.recognition.documentTypeConfidence) }}</span>
            <span>文字块：{{ current.recognition.blockCount }}</span>
          </div>
          <div v-if="current.recognition.warningText" class="warning">
            结构化告警：{{ current.recognition.warningText }}
          </div>

          <el-table :data="fields" size="small" class="field-table" empty-text="未识别到字段">
            <el-table-column prop="fieldLabel" label="字段" width="110" />
            <el-table-column label="OCR 值" min-width="150">
              <template #default="{ row }">
                <span class="raw-value">{{ row.rawValue || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="置信度" width="90">
              <template #default="{ row }">{{ confidenceText(row.confidence) }}</template>
            </el-table-column>
            <el-table-column label="状态" width="130">
              <template #default="{ row }">
                <el-tag size="small" :type="statusTag(row.status)">{{ statusText(row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="确认值" min-width="180">
              <template #default="{ row }">
                <el-input
                  v-model="drafts[row.fieldKey]"
                  size="small"
                  maxlength="128"
                  :disabled="isDecided(row)"
                  placeholder="与 OCR 值一致可直接提交"
                />
              </template>
            </el-table-column>
            <el-table-column label="操作" width="90" align="center">
              <template #default="{ row }">
                <el-checkbox
                  v-model="rejects[row.fieldKey]"
                  size="small"
                  :disabled="isDecided(row)"
                >
                  驳回
                </el-checkbox>
              </template>
            </el-table-column>
          </el-table>

          <div class="standard-row">
            <span class="label">药品标准化</span>
            <template
              v-for="row in fields.filter((item) => item.fieldKey === 'drug_name')"
              :key="row.fieldKey"
            >
              <el-tag
                size="small"
                :type="row.standardizationStatus === 'STANDARDIZED' ? 'success' : 'info'"
              >
                {{ row.standardizationStatus === 'STANDARDIZED' ? '已标准化' : '未标准化' }}
              </el-tag>
              <span v-if="row.standardizedName" class="standard-name">
                {{ row.standardizedName }}
                <em v-if="row.ingredient && row.ingredient !== row.standardizedName">
                  成分 {{ row.ingredient }}
                </em>
              </span>
              <span v-else class="standard-name muted">未命中药品主数据或内置词典，不自动猜测</span>
            </template>
          </div>

          <div class="submit-row">
            <el-button type="primary" :loading="submitting" :disabled="!canSubmit" @click="submitConfirm">
              提交确认
            </el-button>
          </div>
          <p class="hint">
            确认结果只用于建立药品档案；创建或启用用药计划仍需在「用药计划管理」中显式操作。
          </p>
        </template>
      </el-card>
    </div>
  </div>
</template>

<style scoped>
.page {
  padding: 20px 24px 32px;
}
.page-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
}
.page-header h2 {
  margin: 0 0 6px;
  font-size: 20px;
}
.sub {
  margin: 0;
  max-width: 760px;
  color: #6b7280;
  font-size: 13px;
  line-height: 1.6;
}
.actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
.layout {
  display: grid;
  grid-template-columns: 280px minmax(0, 1fr);
  gap: 16px;
}
.panel {
  min-height: 420px;
}
.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}
.panel-title {
  font-weight: 600;
}
.panel-sub {
  color: #9ca3af;
  font-size: 12px;
}
.empty {
  padding: 40px 12px;
  color: #9ca3af;
  font-size: 13px;
  text-align: center;
}
.queue-list {
  margin: 0;
  padding: 0;
  list-style: none;
}
.queue-item {
  padding: 10px 12px;
  border: 1px solid #eef0f4;
  border-radius: 8px;
  margin-bottom: 8px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.queue-item.active {
  border-color: #409eff;
  background: #f2f8ff;
}
.queue-id {
  font-size: 13px;
  font-weight: 600;
}
.queue-meta {
  color: #9ca3af;
  font-size: 12px;
}
.meta-row {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  color: #6b7280;
  font-size: 12px;
  margin-bottom: 8px;
}
.warning {
  margin-bottom: 10px;
  padding: 6px 10px;
  border-radius: 6px;
  background: #fff7e6;
  color: #ad6800;
  font-size: 12px;
}
.field-table {
  margin-bottom: 12px;
}
.raw-value {
  color: #4b5563;
  word-break: break-all;
}
.standard-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 8px;
  background: #f8fafc;
  font-size: 13px;
  margin-bottom: 12px;
}
.standard-row .label {
  font-weight: 600;
  color: #374151;
}
.standard-name {
  color: #111827;
}
.standard-name em {
  color: #6b7280;
  font-style: normal;
  margin-left: 6px;
}
.standard-name.muted {
  color: #9ca3af;
}
.submit-row {
  display: flex;
  align-items: center;
  gap: 12px;
}
.hint {
  margin: 10px 0 0;
  color: #9ca3af;
  font-size: 12px;
}
@media (max-width: 960px) {
  .layout {
    grid-template-columns: 1fr;
  }
}
</style>
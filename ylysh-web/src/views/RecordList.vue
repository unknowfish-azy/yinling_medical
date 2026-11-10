<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getRecordList, getRecordPhoto } from '../api/record'
import { formatTime } from '../utils/format'
import { getElderName } from '../utils/elder'

const route = useRoute()
const router = useRouter()

// voice_report.status 实际语义：
// 0-待确认，1-转写中，2-审核中，3-已确认服药，4-失败，5-需关注，6-疑似漏服，7-严重漏服
const STATUS_MAP = {
  0: { text: '等待老人确认', type: 'info' },
  1: { text: '语音转写中', type: 'info' },
  2: { text: '内容审核中', type: 'info' },
  3: { text: '已按时服药', type: 'success' },
  4: { text: '处理失败', type: 'warning' },
  5: { text: '需关注', type: 'danger' },
  6: { text: '疑似漏服（超时15分）', type: 'warning' },
  7: { text: '严重漏服（请立刻联系老人）', type: 'danger' }
}

const records = ref([])
const loading = ref(false)
// 服务端分页与筛选
const total = ref(0)
const page = ref(1)
const size = ref(10)
const statusFilter = ref('')
const keyword = ref('')
const stats = ref({ severe: 0, suspected: 0 })
// 大屏排行下钻：按单个老人筛选（仅允许查看已绑定老人）
const elderFilter = ref('')
const elderFilterName = ref('')

// 服药照片预览
const photoDialog = ref(false)
const photoLoading = ref(false)
const photoUrl = ref('')
const photoTitle = ref('服药现场照片')

const severeCount = computed(() => Number(stats.value.severe) || 0)
const suspectedCount = computed(() => Number(stats.value.suspected) || 0)

function statusMeta(row) {
  return STATUS_MAP[row.status] ?? { text: '未知状态', type: 'info' }
}

function isMissed(row) {
  return row.status === 6 || row.status === 7
}

/** 取证方式：双因子（照片+语音）/ 仅照片 / 仅语音 */
function evidenceMeta(row) {
  if (row.hasPhoto && row.evidenceType === 'both') {
    return { text: '双因子取证', type: 'success' }
  }
  if (row.hasPhoto) {
    return { text: '照片取证', type: 'primary' }
  }
  if (row.evidenceType === 'voice') {
    return { text: '语音取证', type: 'info' }
  }
  return null
}

/** 照片 OCR 核验结论：把证据链从"吃没吃"扩展到"吃对没有" */
function verifyMeta(row) {
  const map = {
    matched: { text: '已核对一致', type: 'success' },
    mismatch: { text: '疑似不一致', type: 'danger' },
    uncertain: { text: '需人工复核', type: 'warning' },
    unreadable: { text: '未能识别', type: 'info' },
    degraded: { text: '云端不可用', type: 'info' },
    unverified: { text: '未关联计划', type: 'info' }
  }
  return map[row.photoVerifyStatus] || null
}

/** 拉取照片 Blob（带家属 token），避免直接暴露图片地址 */
async function viewPhoto(row) {
  photoDialog.value = true
  photoLoading.value = true
  photoTitle.value = `服药现场照片 · ${row.elderName || getElderName(row.elderId)}`
  clearPhotoUrl()
  try {
    const blob = await getRecordPhoto(row.id)
    photoUrl.value = URL.createObjectURL(blob)
  } catch (error) {
    ElMessage.error('照片加载失败，可能已被清理')
    photoDialog.value = false
  } finally {
    photoLoading.value = false
  }
}

function clearPhotoUrl() {
  if (photoUrl.value) URL.revokeObjectURL(photoUrl.value)
  photoUrl.value = ''
}

async function loadRecords() {
  loading.value = true
  try {
    const result = await getRecordList({
      page: page.value,
      size: size.value,
      status: statusFilter.value,
      keyword: keyword.value.trim(),
      elderId: elderFilter.value || undefined
    })
    records.value = result.list
    total.value = result.total
    stats.value = result.stats
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  loadRecords()
}

function resetFilters() {
  statusFilter.value = ''
  keyword.value = ''
  page.value = 1
  clearElderFilter()
}

/** 清除大屏下钻带来的老人筛选，同时清掉地址栏参数 */
function clearElderFilter() {
  elderFilter.value = ''
  elderFilterName.value = ''
  if (route.query.elderId || route.query.status || route.query.name) {
    router.replace({ path: '/records' })
  }
  page.value = 1
  loadRecords()
}

function handlePageChange(value) {
  page.value = value
  loadRecords()
}

function handleSizeChange(value) {
  size.value = value
  page.value = 1
  loadRecords()
}

onMounted(() => {
  // 支持 /records?elderId=&status=7 大屏排行下钻
  if (route.query.elderId) {
    elderFilter.value = String(route.query.elderId)
    elderFilterName.value = route.query.name ? String(route.query.name) : ''
  }
  if (route.query.status !== undefined && route.query.status !== '') {
    const parsed = Number(route.query.status)
    if (!Number.isNaN(parsed)) statusFilter.value = parsed
  }
  loadRecords()
})
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>用药记录列表</h2>
        <p class="sub">
          数据来自后端 /api/record/list，仅包含当前账号绑定老人的记录，按语音生成时间倒序。
        </p>
      </div>
      <el-button :loading="loading" @click="loadRecords">刷新</el-button>
    </div>

    <el-alert
      v-if="severeCount"
      class="missed-alert"
      type="error"
      :closable="false"
      show-icon
      title="⚠️ 检测到严重漏服事件，请及时干预！"
      :description="`当前有 ${severeCount} 条严重漏服记录，建议立刻电话联系老人确认身体状况。`"
    />
    <el-alert
      v-else-if="suspectedCount"
      class="missed-alert"
      type="warning"
      :closable="false"
      show-icon
      title="检测到疑似漏服记录"
      :description="`当前有 ${suspectedCount} 条疑似漏服记录，请提醒老人尽快服药。`"
    />

    <div class="filter-bar">
      <el-select
        v-model="statusFilter"
        placeholder="全部状态"
        clearable
        class="filter-select"
        @change="search"
      >
        <el-option label="等待老人确认" :value="0" />
        <el-option label="已按时服药" :value="3" />
        <el-option label="需关注" :value="5" />
        <el-option label="疑似漏服" :value="6" />
        <el-option label="严重漏服" :value="7" />
      </el-select>
      <el-input
        v-model="keyword"
        placeholder="搜索识别内容，如「吃过药」"
        clearable
        class="filter-input"
        @keyup.enter="search"
        @clear="search"
      />
      <el-button type="primary" @click="search">查询</el-button>
      <el-button @click="resetFilters">重置</el-button>
    </div>

    <div v-if="elderFilter" class="drill-chip">
      <span>筛选老人：{{ elderFilterName || getElderName(Number(elderFilter)) }}</span>
      <el-button link type="primary" @click="clearElderFilter">清除筛选</el-button>
    </div>

    <el-card shadow="never" class="table-card">
      <el-skeleton v-if="loading && !records.length" :rows="6" animated class="table-skeleton" />

      <el-table
        v-else
        :data="records"
        stripe
        style="width: 100%"
        :row-class-name="({ row }) => (row.status === 7 ? 'severe-row' : row.status === 6 ? 'suspected-row' : '')"
      >
        <template #empty>
          <el-empty description="暂无用药记录" :image-size="90" />
        </template>
        <el-table-column label="老人姓名" min-width="120">
          <template #default="{ row }">{{ row.elderName || getElderName(row.elderId) }}</template>
        </el-table-column>
        <el-table-column label="联系电话" width="140">
          <template #default="{ row }">
            <a v-if="row.elderPhone" class="tel-link" :href="`tel:${row.elderPhone}`">
              {{ row.elderPhone }}
            </a>
            <span v-else class="no-evidence">-</span>
          </template>
        </el-table-column>
        <el-table-column label="药品名称" min-width="140">
          <template #default="{ row }">{{ row.medicineName || '-' }}</template>
        </el-table-column>
        <el-table-column label="语音生成时间" min-width="180">
          <template #default="{ row }">{{ formatTime(row.time) }}</template>
        </el-table-column>
        <el-table-column label="识别内容" min-width="240" show-overflow-tooltip>
          <template #default="{ row }">{{ row.asrText || '-' }}</template>
        </el-table-column>
        <el-table-column label="服药证据" width="170">
          <template #default="{ row }">
            <div v-if="evidenceMeta(row)" class="evidence-cell">
              <el-tag size="small" :type="evidenceMeta(row).type" effect="plain">
                {{ evidenceMeta(row).text }}
              </el-tag>
              <el-button
                v-if="row.hasPhoto"
                link
                type="primary"
                size="small"
                @click="viewPhoto(row)"
              >
                查看照片
              </el-button>
            </div>
            <span v-else class="no-evidence">-</span>
          </template>
        </el-table-column>
        <el-table-column label="药品核验" width="170">
          <template #default="{ row }">
            <el-tooltip
              v-if="verifyMeta(row)"
              :content="row.photoVerifyDetail || '已完成照片药品核验'"
              placement="top"
              :show-after="200"
            >
              <el-tag size="small" :type="verifyMeta(row).type" effect="plain">
                {{ verifyMeta(row).text }}
                <template v-if="row.photoVerifyConfidence"> · {{ row.photoVerifyConfidence }}%</template>
              </el-tag>
            </el-tooltip>
            <span v-else class="no-evidence">-</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" min-width="210">
          <template #default="{ row }">
            <el-tag :type="statusMeta(row).type" effect="light" :class="{ 'missed-tag': isMissed(row) }">
              {{ statusMeta(row).text }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <div class="pager">
      <el-pagination
        v-model:current-page="page"
        v-model:page-size="size"
        :page-sizes="[10, 20, 50]"
        :total="total"
        layout="total, sizes, prev, pager, next"
        background
        @current-change="handlePageChange"
        @size-change="handleSizeChange"
      />
    </div>

    <el-dialog
      v-model="photoDialog"
      :title="photoTitle"
      width="560px"
      @closed="clearPhotoUrl"
    >
      <div v-loading="photoLoading" class="photo-wrap">
        <img v-if="photoUrl" :src="photoUrl" class="photo-img" alt="服药现场照片" />
      </div>
      <template #footer>
        <el-button @click="photoDialog = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.filter-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.filter-select {
  width: 180px;
}

.filter-input {
  width: 260px;
}

.drill-chip {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
  padding: 6px 12px;
  font-size: 13px;
  color: #0f766e;
  background: rgba(13, 148, 136, 0.08);
  border: 1px solid rgba(13, 148, 136, 0.25);
  border-radius: 999px;
}

.table-skeleton {
  padding: 8px 4px 16px;
}

.tel-link {
  color: #0d9488;
  font-weight: 600;
  text-decoration: none;
}

.tel-link:hover {
  text-decoration: underline;
}

.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}

.evidence-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.no-evidence {
  color: #c0c4cc;
}

.photo-wrap {
  min-height: 220px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.photo-img {
  display: block;
  max-width: 100%;
  max-height: 60vh;
  border-radius: 10px;
}

.missed-alert {
  margin-bottom: 16px;
  border-radius: 10px;
}

.missed-tag {
  font-weight: 600;
}

:deep(.severe-row) {
  background: #fff1f0;
}

:deep(.suspected-row) {
  background: #fffaf0;
}
</style>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Camera } from '@element-plus/icons-vue'
import { getRecordList, getRecordPhoto } from '../api/record'
import { formatTime } from '../utils/format'
import { getElderName } from '../utils/elder'
import { useElderStore } from '../stores/elder'
import { setAgentObject, clearAgentObject } from '../utils/agentContext'
import { useIosRefresh } from '../composables/useIosRefresh'
import { vIosSwipe } from '../utils/motion'
import { VOICE_STATUS, VOICE_STATUS_META, VOICE_STATUS_SHORT, VOICE_STATUS_WEIGHT } from '../constants/status'

const route = useRoute()
const router = useRouter()
const { elders, activeElderId } = useElderStore()

const records = ref([])
const loading = ref(false)
const tableRef = ref(null)
// 服务端分页与筛选
const total = ref(0)
const page = ref(1)
const size = ref(10)
const statusFilter = ref('')
const keyword = ref('')
const statusSelectRef = ref(null)
const pagerRef = ref(null)
let statusSelectObserver = null
const stats = ref({ severe: 0, suspected: 0 })
// 大屏排行下钻：按单个老人筛选（仅允许查看已绑定老人）
const elderFilter = ref('')
const elderFilterName = ref('')

// 服药照片预览
const photoDialog = ref(false)
const photoLoading = ref(false)
const photoUrl = ref('')
const photoTitle = ref('服药现场照片')

// 记录详情抽屉
const detailVisible = ref(false)
const detailRow = ref(null)

function openDetail(row) {
  detailRow.value = row
  detailVisible.value = true
  // 让智能体知道「这条记录」指的是哪一条
  setAgentObject('record', row?.id, row?.medicineName || '')
}

function handleDetailClosed() {
  detailRow.value = null
  clearAgentObject('record')
}

/** 复制识别原文，非安全上下文或权限被拒时提示手动复制 */
async function copyConvertText(text, successText) {
  if (!text) {
    ElMessage.warning('没有可复制的内容')
    return
  }
  try {
    if (!navigator.clipboard?.writeText) throw new Error('clipboard unavailable')
    await navigator.clipboard.writeText(text)
    ElMessage.success(successText)
  } catch {
    ElMessage.error('复制失败，请手动选择文本复制')
  }
}

function copyRecordText() {
  copyConvertText(detailRow.value?.asrText, '识别原文已复制')
}

/** 抽屉内查看该老人全部记录：清掉状态与关键词后按 elderId 重新查询 */
function viewElderRecords(row) {
  if (!row?.elderId) {
    ElMessage.warning('缺少老人信息')
    return
  }
  statusFilter.value = ''
  keyword.value = ''
  elderFilter.value = String(row.elderId)
  elderFilterName.value = row.elderName || getElderName(row.elderId)
  page.value = 1
  clearRecords()
  detailVisible.value = false
  router.replace({
    path: '/records',
    query: { elderId: String(row.elderId), name: elderFilterName.value }
  })
  loadRecords()
}

/** CSV 单元格转义：逗号、引号、换行都需要用双引号包裹 */
function csvCell(value) {
  const text = value == null ? '' : String(value)
  return /[",\n\r]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text
}

/** 导出当前页记录为 CSV（带 BOM，Excel 可直接识别中文） */
function exportCsv() {
  if (!records.value.length) return
  const headers = [
    '老人姓名',
    '联系电话',
    '药品名称',
    '语音生成时间',
    '状态',
    '识别内容',
    '服药证据',
    '药品核验',
    '核验详情'
  ]
  const rows = records.value.map((row) => [
    row.elderName || getElderName(row.elderId),
    row.elderPhone || '',
    row.medicineName || '',
    formatTime(row.time),
    statusMeta(row).text,
    row.asrText || '',
    evidenceMeta(row)?.text || '',
    verifyMeta(row)?.text || '',
    row.photoVerifyDetail || ''
  ])
  const content = [headers, ...rows].map((line) => line.map(csvCell).join(',')).join('\r\n')
  const now = new Date()
  const pad = (n) => String(n).padStart(2, '0')
  const stamp = `${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}`
  const blob = new Blob([`\ufeff${content}`], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `用药记录_${stamp}.csv`
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
  ElMessage.success(`已导出本页 ${records.value.length} 条记录`)
}

const severeCount = computed(() => Number(stats.value.severe) || 0)
const suspectedCount = computed(() => Number(stats.value.suspected) || 0)

function statusMeta(row) {
  return VOICE_STATUS_META[row.status] ?? { text: '未知状态', type: 'info' }
}

function isMissed(row) {
  return row.status === VOICE_STATUS.SUSPECTED || row.status === VOICE_STATUS.SEVERE
}

function shortStatus(row) {
  return VOICE_STATUS_SHORT[row.status] ?? '未知状态'
}

/** 时间列拆成日期 / 时刻两行，窄列也能一眼读到关键信息 */
function dateText(value) {
  const text = formatTime(value)
  return text.length > 10 ? text.slice(0, 10) : text
}

function clockText(value) {
  const text = formatTime(value)
  return text.length > 10 ? text.slice(11) : ''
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

// 连续翻页/切老人时旧请求可能后到，用序号只接受最新一次结果
let loadSeq = 0

function clearRecords() {
  records.value = []
  total.value = 0
  stats.value = { severe: 0, suspected: 0 }
}

async function loadRecords() {
  const seq = ++loadSeq
  loading.value = true
  try {
    const result = await getRecordList({
      page: page.value,
      size: size.value,
      status: statusFilter.value,
      keyword: keyword.value.trim(),
      elderId: elderFilter.value || undefined
    })
    if (seq !== loadSeq) return
    records.value = result.list
    total.value = result.total
    stats.value = result.stats
    // 新的一页由服务端按时间倒序返回，清掉上一页残留的排序箭头
    tableRef.value?.clearSort()
  } catch {
    if (seq !== loadSeq) return
    // 失败时清空，避免上一位老人/上一页的记录继续显示在当前筛选下
    clearRecords()
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

/**
 * 表头排序只作用于当前页（后端列表接口固定按时间倒序分页），
 * 页面文案已注明，避免把「本页排序」误读成「全量排序」。
 */
const STATUS_WEIGHT = VOICE_STATUS_WEIGHT

function sortRecords({ prop, order }) {
  if (!order) return
  const factor = order === 'ascending' ? 1 : -1
  records.value = [...records.value].sort((a, b) => {
    if (prop === 'status') {
      const diff = (STATUS_WEIGHT[a.status] ?? 0) - (STATUS_WEIGHT[b.status] ?? 0)
      if (diff !== 0) return factor * diff
      return (b.time || '').localeCompare(a.time || '')
    }
    return factor * (a.time || '').localeCompare(b.time || '')
  })
}

/** 当前筛选条件写回地址栏，刷新或分享链接后能恢复同一视图 */
function buildQuery() {
  const query = {}
  if (elderFilter.value) {
    query.elderId = String(elderFilter.value)
    if (elderFilterName.value) query.name = elderFilterName.value
  }
  if (statusFilter.value !== '' && statusFilter.value != null) {
    query.status = String(statusFilter.value)
  }
  const trimmed = keyword.value.trim()
  if (trimmed) query.keyword = trimmed
  return query
}

function syncQuery() {
  router.replace({ path: '/records', query: buildQuery() })
}

function search() {
  page.value = 1
  syncQuery()
  loadRecords()
}

function resetFilters() {
  statusFilter.value = ''
  keyword.value = ''
  page.value = 1
  clearElderFilter()
}

/** 清除大屏下钻带来的老人筛选，同时把筛选条件同步回地址栏 */
function clearElderFilter() {
  elderFilter.value = ''
  elderFilterName.value = ''
  syncQuery()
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

/** 当前照护对象的名字，用于筛选条展示 */
function activeElderName() {
  return elders.value?.find((elder) => Number(elder.id) === Number(activeElderId.value))?.name || ''
}

/** 未从大屏下钻时，默认跟随顶栏的当前照护对象 */
function followActiveElder() {
  if (route.query.elderId || (elders.value?.length || 0) < 2) return
  elderFilter.value = String(activeElderId.value)
  elderFilterName.value = activeElderName()
}

onMounted(() => {
  // Element Plus 的 select 内部 input 不会自动继承 aria-label，这里补上无障碍名称
  nextTick(() => {
    const root = statusSelectRef.value?.$el
    if (!root) return
    const labelSelects = () => {
      root.querySelectorAll('input.el-select__input')
        .forEach((input) => input.setAttribute('aria-label', '按用药状态筛选'))
      pagerRef.value?.querySelectorAll('input.el-select__input')
        .forEach((input) => input.setAttribute('aria-label', '每页显示条数'))
    }
    labelSelects()
    statusSelectObserver = new MutationObserver(labelSelects)
    statusSelectObserver.observe(root, { childList: true, subtree: true })
    if (pagerRef.value) {
      statusSelectObserver.observe(pagerRef.value, { childList: true, subtree: true })
    }
  })
  // 支持 /records?elderId=&status=7 大屏排行下钻
  if (route.query.elderId) {
    elderFilter.value = String(route.query.elderId)
    elderFilterName.value = route.query.name ? String(route.query.name) : ''
  } else {
    followActiveElder()
  }
  if (route.query.status !== undefined && route.query.status !== '') {
    const parsed = Number(route.query.status)
    if (!Number.isNaN(parsed)) statusFilter.value = parsed
  }
  if (route.query.keyword) keyword.value = String(route.query.keyword)
  loadRecords()
})

onBeforeUnmount(() => {
  statusSelectObserver?.disconnect()
  statusSelectObserver = null
})

// 手机端下拉刷新：复用顶栏统一手势，不重复写触摸逻辑
useIosRefresh(() => {
  if (!loading.value) loadRecords()
})

// 顶栏切换老人后，记录列表跟着换人（下钻链接仍以地址参数为准）
watch(activeElderId, () => {
  if (route.query.elderId) return
  // 先清掉旧老人的记录，加载新老人期间不展示错人数据
  clearRecords()
  followActiveElder()
  page.value = 1
  loadRecords()
})
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>用药记录列表</h2>
        <p class="sub">
          实时同步当前账号绑定老人的服药记录，按记录生成时间倒序。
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
          ref="statusSelectRef"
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
        placeholder="搜索识别内容"
        aria-label="搜索识别内容"
        clearable
        class="filter-input"
        @keyup.enter="search"
        @clear="search"
      />
      <el-button type="primary" @click="search">查询</el-button>
      <el-button @click="resetFilters">重置</el-button>
      <el-button :disabled="!records.length" @click="exportCsv">导出本页 CSV</el-button>
    </div>

    <div v-if="elderFilter" class="drill-chip">
      <span>筛选老人：{{ elderFilterName || getElderName(Number(elderFilter)) }}</span>
      <el-button link type="primary" @click="clearElderFilter">清除筛选</el-button>
    </div>

    <el-card shadow="never" class="table-card">
      <el-skeleton v-if="loading && !records.length" :rows="6" animated class="table-skeleton" />

      <template v-else>
        <el-table
          ref="tableRef"
          :data="records"
          stripe
          style="width: 100%"
          class="record-table"
          :row-class-name="({ row }) => (row.status === VOICE_STATUS.SEVERE ? 'severe-row' : row.status === VOICE_STATUS.SUSPECTED ? 'suspected-row' : '')"
          @row-click="openDetail"
          @sort-change="sortRecords"
        >
          <template #empty>
            <el-empty description="暂无用药记录" :image-size="90" />
          </template>
          <el-table-column label="老人" width="122" fixed>
            <template #default="{ row }">
              <div class="elder-cell">
                <span class="elder-name">{{ row.elderName || getElderName(row.elderId) }}</span>
                <a v-if="row.elderPhone" class="tel-link" :href="`tel:${row.elderPhone}`" @click.stop>
                  {{ row.elderPhone }}
                </a>
                <span v-else class="no-evidence phone-empty">未留电话</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="药品名称" min-width="120">
            <template #default="{ row }">{{ row.medicineName || '-' }}</template>
          </el-table-column>
          <el-table-column prop="time" label="生成时间" width="112" sortable="custom">
            <template #default="{ row }">
              <div class="time-cell">
                <span class="time-date">{{ dateText(row.time) }}</span>
                <span class="time-clock">{{ clockText(row.time) }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="识别内容" min-width="140" show-overflow-tooltip>
            <template #default="{ row }">{{ row.asrText || '-' }}</template>
          </el-table-column>
          <el-table-column label="证据核验" width="132">
            <template #default="{ row }">
              <div v-if="evidenceMeta(row) || verifyMeta(row) || row.hasPhoto" class="proof-cell">
                <el-tag v-if="evidenceMeta(row)" size="small" :type="evidenceMeta(row).type" effect="plain">
                  {{ evidenceMeta(row).text }}
                </el-tag>
                <el-tooltip
                  v-if="verifyMeta(row)"
                  :content="`${row.photoVerifyDetail || '已完成照片药品核验'}${row.photoVerifyConfidence ? ` · 置信度 ${row.photoVerifyConfidence}%` : ''}`"
                  placement="top"
                  :show-after="200"
                >
                  <el-tag size="small" :type="verifyMeta(row).type" effect="plain">
                    {{ verifyMeta(row).text }}
                  </el-tag>
                </el-tooltip>
                <el-tooltip v-if="row.hasPhoto" content="查看服药照片" placement="top" :show-after="200">
                  <el-button
                    link
                    type="primary"
                    size="small"
                    @click.stop="viewPhoto(row)"
                  >
                    <el-icon><Camera /></el-icon>
                  </el-button>
                </el-tooltip>
              </div>
              <span v-else class="no-evidence">-</span>
            </template>
          </el-table-column>
          <el-table-column prop="status" label="状态" width="124" fixed="right" sortable="custom">
            <template #default="{ row }">
              <el-tooltip :content="statusMeta(row).text" placement="top" :show-after="200">
                <el-tag :type="statusMeta(row).type" effect="light" :class="{ 'missed-tag': isMissed(row) }">
                  {{ shortStatus(row) }}
                </el-tag>
              </el-tooltip>
            </template>
          </el-table-column>
        </el-table>
        <p v-if="records.length" class="table-hint">
          点表头可按本页记录排序（状态按严重程度）；翻页或重新筛选后恢复按时间倒序。
        </p>

        <!-- 手机端卡片列表：点开详情，左滑筛选该老人的全部记录 -->
        <ul v-if="records.length" class="record-cards">
          <li
            v-for="row in records"
            :key="row.id"
            class="record-card"
            :class="{ severe: row.status === VOICE_STATUS.SEVERE, suspected: row.status === VOICE_STATUS.SUSPECTED }"
            v-ios-swipe="() => viewElderRecords(row)"
            @click="openDetail(row)"
          >
            <div class="rc-head">
              <span class="rc-elder">{{ row.elderName || getElderName(row.elderId) }}</span>
              <el-tag size="small" :type="statusMeta(row).type" effect="light" :class="{ 'missed-tag': isMissed(row) }">
                {{ statusMeta(row).text }}
              </el-tag>
            </div>
            <div class="rc-med">{{ row.medicineName || '未关联药品' }}</div>
            <div class="rc-time">{{ formatTime(row.time) }}</div>
            <p class="rc-text">{{ row.asrText || '暂无识别内容' }}</p>
            <div v-if="evidenceMeta(row) || verifyMeta(row) || row.hasPhoto" class="rc-foot">
              <el-tag v-if="evidenceMeta(row)" size="small" :type="evidenceMeta(row).type" effect="plain">
                {{ evidenceMeta(row).text }}
              </el-tag>
              <el-tag v-if="verifyMeta(row)" size="small" :type="verifyMeta(row).type" effect="plain">
                核验 {{ verifyMeta(row).text }}
              </el-tag>
              <button v-if="row.hasPhoto" type="button" class="rc-photo" @click.stop="viewPhoto(row)">
                查看照片
              </button>
            </div>
          </li>
        </ul>
        <el-empty v-else class="record-empty-mobile" description="暂无用药记录" :image-size="90" />
      </template>
    </el-card>

    <div class="pager" ref="pagerRef">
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

    <el-drawer
      v-model="detailVisible"
      title="用药记录详情"
      direction="rtl"
      size="440px"
      @closed="handleDetailClosed"
    >
      <div v-if="detailRow" class="detail-body">
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="老人姓名">
            {{ detailRow.elderName || getElderName(detailRow.elderId) }}
          </el-descriptions-item>
          <el-descriptions-item label="联系电话">
            <a v-if="detailRow.elderPhone" class="tel-link" :href="`tel:${detailRow.elderPhone}`">
              {{ detailRow.elderPhone }}
            </a>
            <span v-else class="no-evidence">-</span>
          </el-descriptions-item>
          <el-descriptions-item label="药品名称">{{ detailRow.medicineName || '-' }}</el-descriptions-item>
          <el-descriptions-item label="语音生成时间">{{ formatTime(detailRow.time) }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag
              :type="statusMeta(detailRow).type"
              effect="light"
              :class="{ 'missed-tag': isMissed(detailRow) }"
            >
              {{ statusMeta(detailRow).text }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="识别原文">
            <div class="detail-text">{{ detailRow.asrText || '暂无识别原文' }}</div>
          </el-descriptions-item>
          <el-descriptions-item label="证据类型">
            <el-tag
              v-if="evidenceMeta(detailRow)"
              size="small"
              :type="evidenceMeta(detailRow).type"
              effect="plain"
            >
              {{ evidenceMeta(detailRow).text }}
            </el-tag>
            <span v-else class="no-evidence">-</span>
          </el-descriptions-item>
          <el-descriptions-item label="药品核验">
            <template v-if="verifyMeta(detailRow)">
              <el-tag size="small" :type="verifyMeta(detailRow).type" effect="plain">
                {{ verifyMeta(detailRow).text }}
                <template v-if="detailRow.photoVerifyConfidence"> · {{ detailRow.photoVerifyConfidence }}%</template>
              </el-tag>
              <div class="detail-sub">{{ detailRow.photoVerifyDetail || '已完成照片药品核验' }}</div>
            </template>
            <span v-else class="no-evidence">-</span>
          </el-descriptions-item>
        </el-descriptions>
      </div>
      <template #footer>
        <div class="drawer-footer">
          <el-button v-if="detailRow?.hasPhoto" @click="viewPhoto(detailRow)">查看照片</el-button>
          <el-button :disabled="!detailRow?.asrText" @click="copyRecordText">复制原文</el-button>
          <el-button type="primary" @click="viewElderRecords(detailRow)">查看该老人全部记录</el-button>
        </div>
      </template>
    </el-drawer>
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

/* 成功态标签原绿色文字在浅绿底上仅 2.07:1，加深到 6:1 以上 */
:deep(.el-tag--success) {
  color: #1f6b23;
  --el-tag-text-color: #1f6b23;
}

/* Element Plus 默认禁用按钮文字仅 2.29:1，改为白底 5.9:1 */
.filter-bar :deep(.el-button:disabled) {
  --el-button-disabled-text-color: #4b5563;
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

.elder-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.elder-cell .tel-link {
  font-size: 11px;
  line-height: 1.3;
  white-space: nowrap;
}

.elder-name {
  overflow: hidden;
  font-weight: 600;
  color: var(--app-text, #102724);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.phone-empty {
  font-size: 11px;
}

.time-cell {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
  font-variant-numeric: tabular-nums;
}

.time-date {
  font-size: 11.5px;
  color: var(--app-text-muted, #8a9a94);
}

.time-clock {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text, #102724);
}

.proof-cell {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px 4px;
}

/* 窄列里让标签与「照片」按钮更紧凑，尽量两行放完 */
.proof-cell :deep(.el-tag) {
  height: 20px;
  padding: 0 6px;
  font-size: 11px;
}

.proof-cell :deep(.el-button) {
  height: 20px;
  margin-left: 0;
  padding: 0;
  font-size: 11px;
}

.table-hint {
  margin: 8px 2px 0;
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--app-text-muted, #8a9a94);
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

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 只处理卡片容器、筛选条与分页；表格本身交给全局样式 */
.filter-bar {
  gap: 10px;
  padding: 12px 14px;
  background: rgba(255, 253, 248, 0.78);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04));
}

.drill-chip {
  padding: 7px 14px;
  font-weight: 600;
  background: var(--app-primary-soft, #e9f4f1);
  border: 1px solid rgba(15, 118, 110, 0.2);
  color: var(--app-primary, #0f766e);
}

.table-card {
  border-radius: var(--app-radius-lg, 22px);
}

.table-card :deep(.el-card__body) {
  padding: 12px 18px 6px;
}

.table-skeleton {
  padding: 12px 6px 20px;
}

.tel-link {
  color: var(--app-primary, #0f766e);
}

.no-evidence {
  color: var(--app-text-muted, #8a9a94);
}

.missed-alert {
  border-radius: var(--app-radius-md, 14px);
}

.missed-tag {
  letter-spacing: 0.01em;
}

.pager {
  justify-content: flex-end;
  margin-top: 18px;
  padding: 8px 14px;
  background: rgba(255, 253, 248, 0.72);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
}

.photo-wrap {
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
}

.photo-img {
  border-radius: var(--app-radius-sm, 11px);
}

/* ===== 行点击详情抽屉 ===== */
.table-card :deep(.el-table__row) {
  cursor: pointer;
}

.detail-text {
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.8;
  color: var(--app-text, #102724);
}

.detail-sub {
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--app-text-muted, #8a9a94);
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

/* ==========================================================================
   手机端卡片列表
   表格在 640px 以下收起，换成拇指可直接点开的卡片：
   轻点进详情，左滑按该老人筛选全部记录（与抽屉里的同名操作一致）。
   ========================================================================== */
.record-cards,
.record-empty-mobile {
  display: none;
}

@media (max-width: 640px) {
  .record-table,
  .table-hint {
    display: none;
  }

  /* 筛选条在窄屏改成两行铺满，避免固定宽度把输入框挤到卡片外 */
  .filter-bar {
    gap: 8px;
  }

  .filter-select,
  .filter-input {
    width: 100%;
  }

  .filter-bar :deep(.el-button) {
    flex: 1;
    margin-left: 0;
  }

  .record-cards {
    display: flex;
    flex-direction: column;
    gap: 10px;
    margin: 0;
    padding: 2px 0;
    list-style: none;
  }

  .record-card {
    position: relative;
    padding: 14px 16px;
    background: var(--app-surface, #fffdf8);
    border: 1px solid var(--app-border, rgba(60, 60, 67, 0.14));
    border-radius: 18px;
    box-shadow: 0 10px 26px -20px rgba(10, 47, 43, 0.35);
    cursor: pointer;
    -webkit-tap-highlight-color: transparent;
  }

  .record-card.severe {
    border-color: rgba(217, 85, 99, 0.42);
  }

  .record-card.suspected {
    border-color: rgba(217, 154, 78, 0.4);
  }

  .rc-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
  }

  .rc-elder {
    flex: 1;
    min-width: 0;
    overflow: hidden;
    font-size: 15px;
    font-weight: 650;
    color: var(--app-text, #102724);
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .rc-head :deep(.el-tag) {
    flex: none;
  }

  .rc-med {
    margin-top: 6px;
    font-size: 13.5px;
    font-weight: 600;
    color: var(--app-text, #102724);
  }

  .rc-time {
    margin-top: 2px;
    font-size: 11.5px;
    font-variant-numeric: tabular-nums;
    color: var(--app-text-muted, #8a9a94);
  }

  .rc-text {
    display: -webkit-box;
    margin: 8px 0 0;
    overflow: hidden;
    font-size: 12.5px;
    line-height: 1.6;
    color: var(--app-text-sub, rgba(60, 60, 67, 0.72));
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
  }

  .rc-foot {
    display: flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
    margin-top: 10px;
  }

  .rc-photo {
    margin-left: auto;
    padding: 4px 10px;
    font-size: 11.5px;
    font-weight: 600;
    color: var(--app-primary, #0f766e);
    background: var(--app-primary-soft, #e9f4f1);
    border: 0;
    border-radius: 999px;
  }

  .record-empty-mobile {
    display: block;
    padding: 22px 0;
  }
}
</style>

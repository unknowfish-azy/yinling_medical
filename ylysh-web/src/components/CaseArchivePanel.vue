<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  deleteCase,
  fetchCaseBlob,
  getCaseDetail,
  getCaseList,
  getCaseOverview,
  reviewCase,
  uploadCase,
  writeCareNote
} from '../api/caseDoc'
import { getMyElders } from '../api/family'
import { getCommunityElders } from '../api/community'
import { getAdminCommunities } from '../api/admin'
import { setAgentObject, clearAgentObject } from '../utils/agentContext'

const props = defineProps({
  /** family 家属端 / community 社区端 / admin 管理端 */
  mode: { type: String, default: 'family' },
  /** 家属端可固定到某位老人；不传则由页面选择 */
  elderId: { type: [Number, String], default: null },
  /** 管理端按社区筛选 */
  community: { type: String, default: '' },
  /** 管理端窄屏：表格改为卡片流，避免横向滚动 */
  narrow: { type: Boolean, default: false }
})

const DOC_TYPES = [
  { value: 'outpatient', label: '门诊病历' },
  { value: 'inpatient', label: '住院病历' },
  { value: 'discharge', label: '出院小结' },
  { value: 'lab', label: '检查化验' },
  { value: 'prescription', label: '处方单' },
  { value: 'other', label: '其他资料' }
]

const STATUS_OPTIONS = [
  { value: 0, label: '待核验' },
  { value: 1, label: '已核验' },
  { value: 2, label: '已退回' }
]

const ACCEPT = '.jpg,.jpeg,.png,.webp,.bmp,.pdf,.heic'
const MAX_BYTES = 20 * 1024 * 1024

const mode = computed(() => props.mode)
const records = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(10)
const loading = ref(false)
const overview = ref({})
const elders = ref([])
const communities = ref([])

const elderId = ref(props.elderId ?? null)
const status = ref('')
const docType = ref('')
const keyword = ref('')
const range = ref([])
const communityFilter = ref(props.community || '')

const uploadVisible = ref(false)
const uploading = ref(false)
const uploadForm = reactive({
  elderId: props.elderId ?? null,
  title: '',
  docType: 'outpatient',
  visitDate: '',
  hospital: '',
  department: '',
  summary: '',
  note: ''
})
const fileInput = ref(null)
const pickedFile = ref(null)

const detailVisible = ref(false)
const detail = ref(null)
const detailLoading = ref(false)
const previewUrl = ref('')
const previewKind = ref('')
const previewLoading = ref(false)
const careDraft = ref('')
const careSaving = ref(false)

const canReview = computed(() =>
  mode.value === 'admin' || (mode.value === 'community' && !!overview.value.medicalVisible))
/** 网格员能看清单，护理意见与原件留给社区医生；管理端只看不改业务意见 */
const canCareNote = computed(() => mode.value === 'community' && !!overview.value.medicalVisible)
const canUpload = computed(() => mode.value === 'family')
const canDelete = computed(() => mode.value === 'family' || mode.value === 'admin')
const showElderFilter = computed(() => elders.value.length > 1)
const statusCounts = computed(() => [
  { label: '全部档案', value: overview.value.total ?? 0, tone: 'plain' },
  { label: '待核验', value: overview.value.pending ?? 0, tone: 'warn' },
  { label: '已核验', value: overview.value.verified ?? 0, tone: 'ok' },
  { label: '已退回', value: overview.value.returned ?? 0, tone: 'bad' }
])

function queryParams() {
  const params = { page: page.value, size: size.value }
  const effectiveElder = elderId.value || (mode.value === 'family' ? props.elderId : null)
  if (effectiveElder) params.elderId = effectiveElder
  if (status.value !== '' && status.value !== null) params.status = status.value
  if (docType.value) params.docType = docType.value
  if (keyword.value && keyword.value.trim()) params.keyword = keyword.value.trim()
  if (Array.isArray(range.value) && range.value.length === 2) {
    params.from = range.value[0]
    params.to = range.value[1]
  }
  if (mode.value === 'admin' && communityFilter.value) params.community = communityFilter.value
  return params
}

async function load() {
  loading.value = true
  try {
    const data = await getCaseList(mode.value, queryParams())
    records.value = Array.isArray(data.records) ? data.records : []
    total.value = Number(data.total || 0)
  } catch {
    records.value = []
    total.value = 0
    // 网络与权限错误由请求拦截器统一提示，这里只保证列表不残留旧数据
  } finally {
    loading.value = false
  }
}

async function loadOverview() {
  if (mode.value === 'family') return
  try {
    const params = mode.value === 'admin' && communityFilter.value
      ? { community: communityFilter.value } : {}
    overview.value = await getCaseOverview(mode.value, params)
  } catch {
    overview.value = {}
  }
}

function reload() {
  page.value = 1
  load()
  loadOverview()
}

function changePage(next) {
  page.value = next
  load()
}

function changeSize(next) {
  size.value = next
  page.value = 1
  load()
}

async function loadElders() {
  try {
    if (mode.value === 'family') {
      // 家属默认看全部已绑定老人的档案，需要时可切到某一位
      elders.value = await getMyElders()
    } else if (mode.value === 'community') {
      elders.value = await getCommunityElders()
    } else {
      const list = await getAdminCommunities(30)
      communities.value = (Array.isArray(list) ? list : [])
        .map((item) => item.community || item.name)
        .filter(Boolean)
    }
  } catch {
    elders.value = []
    communities.value = []
  }
}

function openUpload() {
  if (mode.value === 'family' && !elders.value.length) {
    ElMessage.warning('还没有绑定老人，请先在「老人绑定」完成绑定')
    return
  }
  Object.assign(uploadForm, {
    elderId: elderId.value || elders.value[0]?.id || props.elderId || null,
    title: '',
    docType: 'outpatient',
    visitDate: '',
    hospital: '',
    department: '',
    summary: '',
    note: ''
  })
  pickedFile.value = null
  if (fileInput.value) fileInput.value.value = ''
  uploadVisible.value = true
}

function onFilePick(event) {
  const chosen = event.target.files?.[0]
  if (!chosen) {
    pickedFile.value = null
    return
  }
  const name = (chosen.name || '').toLowerCase()
  const extOk = ACCEPT.split(',').some((ext) => name.endsWith(ext))
  if (!extOk) {
    ElMessage.error('仅支持 JPG / PNG / WEBP / BMP / PDF / HEIC')
    event.target.value = ''
    return
  }
  if (chosen.size > MAX_BYTES) {
    ElMessage.error('单个文件不能超过 20MB')
    event.target.value = ''
    return
  }
  pickedFile.value = chosen
}

async function submitUpload() {
  if (!uploadForm.elderId) {
    ElMessage.warning('请选择老人')
    return
  }
  if (!pickedFile.value) {
    ElMessage.warning('请选择要上传的病例文件')
    return
  }
  const form = new FormData()
  form.append('elderId', uploadForm.elderId)
  form.append('file', pickedFile.value)
  Object.entries(uploadForm).forEach(([key, value]) => {
    if (key !== 'elderId' && value !== null && value !== undefined && String(value).trim() !== '') {
      form.append(key, String(value).trim())
    }
  })
  uploading.value = true
  try {
    const result = await uploadCase(form)
    if (result?.code !== 0) {
      ElMessage.error(result?.message || '上传失败')
      return
    }
    ElMessage.success('病例已上传，等待社区核验')
    uploadVisible.value = false
    reload()
  } catch {
    // 上传失败的提示由请求拦截器给出
  } finally {
    uploading.value = false
  }
}

async function openDetail(row) {
  detail.value = row
  detailVisible.value = true
  // 让智能体知道当前正在看哪份档案，「这份报告怎么看」才有落点
  setAgentObject('case', row?.id, row?.title || '')
  careDraft.value = row.careNote || ''
  releasePreview()
  detailLoading.value = true
  try {
    const data = await getCaseDetail(mode.value, row.id)
    if (data) {
      detail.value = data
      careDraft.value = data.careNote || ''
    }
  } catch {
    // 详情加载失败已由请求拦截器提示，抽屉保留列表行里的字段
  } finally {
    detailLoading.value = false
  }
}

function releasePreview() {
  if (previewUrl.value) {
    URL.revokeObjectURL(previewUrl.value)
  }
  previewUrl.value = ''
  previewKind.value = ''
}

async function loadPreview() {
  if (!detail.value?.id) return
  if (previewUrl.value) {
    window.open(previewUrl.value, '_blank')
    return
  }
  previewLoading.value = true
  try {
    const blob = await fetchCaseBlob(mode.value, detail.value.id)
    previewUrl.value = URL.createObjectURL(blob)
    if (detail.value.isImage) {
      previewKind.value = 'image'
    } else if (String(detail.value.mimeType || '').includes('pdf')) {
      previewKind.value = 'pdf'
    } else {
      previewKind.value = 'other'
      window.open(previewUrl.value, '_blank')
    }
  } catch {
    ElMessage.error('无法打开原件，请确认账号有查看权限')
  } finally {
    previewLoading.value = false
  }
}

async function passCase() {
  if (!detail.value) return
  try {
    const result = await reviewCase(mode.value, detail.value.id, 'verified', '')
    if (result?.code !== 0) {
      ElMessage.error(result?.message || '核验失败')
      return
    }
    ElMessage.success('已核验，家属可见')
    detail.value = result.data || detail.value
    load()
    loadOverview()
  } catch {
    // 请求失败由拦截器提示；业务失败已在 result.code 分支处理
  }
}

async function returnCase() {
  if (!detail.value) return
  let reason = ''
  try {
    const input = await ElMessageBox.prompt('请写明退回原因，家属据此补正', '退回病例', {
      confirmButtonText: '退回',
      cancelButtonText: '取消',
      inputPlaceholder: '如：照片模糊，诊断页缺失',
      inputValidator: (value) => (value && value.trim() ? true : '退回原因不能为空')
    })
    reason = input.value.trim()
  } catch {
    return
  }
  try {
    const result = await reviewCase(mode.value, detail.value.id, 'returned', reason)
    if (result?.code !== 0) {
      ElMessage.error(result?.message || '退回失败')
      return
    }
    ElMessage.success('已退回，家属会看到原因')
    detail.value = result.data || detail.value
    load()
    loadOverview()
  } catch {
    // 同上：HTTP 错误由拦截器提示
  }
}

async function saveCareNote() {
  if (!detail.value) return
  if (!careDraft.value.trim()) {
    ElMessage.warning('请填写护理参考意见')
    return
  }
  careSaving.value = true
  try {
    const result = await writeCareNote(detail.value.id, careDraft.value.trim())
    if (result?.code !== 0) {
      ElMessage.error(result?.message || '保存失败')
      return
    }
    ElMessage.success('护理参考意见已登记')
    detail.value = result.data || detail.value
    load()
  } catch {
    // HTTP 错误由拦截器提示
  } finally {
    careSaving.value = false
  }
}

async function removeCase(row) {
  const target = row || detail.value
  if (!target) return
  try {
    await ElMessageBox.confirm(
      mode.value === 'admin'
        ? `下架「${target.title}」？记录会保留，家属与社区不再看到这条档案。`
        : `删除「${target.title}」？删除后社区端也不再显示。`,
      mode.value === 'admin' ? '下架病例' : '删除病例',
      { confirmButtonText: '确认', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }
  try {
    const result = await deleteCase(mode.value, target.id)
    if (result?.code !== 0) {
      ElMessage.error(result?.message || '操作失败')
      return
    }
    ElMessage.success('已删除')
    detailVisible.value = false
    reload()
  } catch {
    // HTTP 错误由拦截器提示
  }
}

function statusTag(value) {
  if (value === 1) return 'success'
  if (value === 2) return 'danger'
  return 'warning'
}

function statusClass(value) {
  if (value === 1) return 'ok'
  if (value === 2) return 'bad'
  return 'warn'
}

function formatSize(bytes) {
  const value = Number(bytes || 0)
  if (!value) return '—'
  if (value < 1024) return `${value} B`
  if (value < 1024 * 1024) return `${(value / 1024).toFixed(1)} KB`
  return `${(value / 1024 / 1024).toFixed(1)} MB`
}

function shortTime(value) {
  return value ? String(value).slice(0, 16) : '—'
}

function fileIcon(item) {
  return item?.isImage ? '图片' : 'PDF'
}

watch(() => props.elderId, (next) => {
  elderId.value = next
  page.value = 1
  load()
})

watch(communityFilter, () => {
  page.value = 1
  load()
  loadOverview()
})

onMounted(async () => {
  await loadElders()
  await Promise.all([load(), loadOverview()])
})

onBeforeUnmount(releasePreview)

// 供宿主页面（社区工作台）在切回标签页时主动刷新
defineExpose({ reload })
</script>

<template>
  <div class="case-archive" :class="`mode-${mode}`">
    <div v-if="mode !== 'family'" class="case-stat-row">
      <div v-for="item in statusCounts" :key="item.label" class="case-stat" :class="item.tone">
        <span class="case-stat-value">{{ item.value }}</span>
        <span class="case-stat-label">{{ item.label }}</span>
      </div>
      <div v-if="mode === 'community' && !overview.medicalVisible" class="case-scope-tip">
        当前为网格员账号：可查看档案清单，原件与识别全文需社区医生或社区管理员账号。
      </div>
    </div>

    <div class="case-filters">
      <el-select
        v-if="showElderFilter"
        v-model="elderId"
        placeholder="全部老人"
        clearable
        filterable
        class="filter-elder"
        @change="reload"
      >
        <el-option v-for="elder in elders" :key="elder.id" :label="elder.name" :value="elder.id" />
      </el-select>
      <el-select v-if="mode === 'admin'" v-model="communityFilter" placeholder="全部社区" clearable filterable class="filter-elder">
        <el-option v-for="name in communities" :key="name" :label="name" :value="name" />
      </el-select>
      <el-select v-model="status" placeholder="全部状态" clearable class="filter-status" @change="reload">
        <el-option v-for="item in STATUS_OPTIONS" :key="item.value" :label="item.label" :value="item.value" />
      </el-select>
      <el-select v-model="docType" placeholder="全部类型" clearable class="filter-type" @change="reload">
        <el-option v-for="item in DOC_TYPES" :key="item.value" :label="item.label" :value="item.value" />
      </el-select>
      <el-date-picker
        v-model="range"
        type="daterange"
        value-format="YYYY-MM-DD"
        start-placeholder="就诊起"
        end-placeholder="就诊止"
        class="filter-date"
        @change="reload"
      />
      <el-input
        v-model="keyword"
        placeholder="标题 / 医院 / 科室"
        clearable
        class="filter-keyword"
        @keyup.enter="reload"
        @clear="reload"
      />
      <el-button @click="reload">查询</el-button>
      <el-button v-if="canUpload" type="primary" @click="openUpload">上传病例</el-button>
    </div>

    <!-- 家属端：卡片更适合手机与老人阅读 -->
    <div v-if="mode === 'family'" v-loading="loading" class="case-cards">
      <article v-for="item in records" :key="item.id" class="case-card" @click="openDetail(item)">
        <div class="case-card-top">
          <span class="type-chip">{{ item.docTypeLabel }}</span>
          <span class="status-chip" :class="statusClass(item.status)">{{ item.statusLabel }}</span>
        </div>
        <h3>{{ item.title }}</h3>
        <p class="case-meta">{{ item.visitDate || '未填就诊日期' }} · {{ item.hospital || '未填医院' }}</p>
        <p class="case-summary">{{ item.summary || item.note || '未填写诊断摘要' }}</p>
        <div v-if="item.reviewNote" class="case-alert bad">退回原因：{{ item.reviewNote }}</div>
        <div v-else-if="item.careNote" class="case-alert ok">社区护理参考：{{ item.careNote }}</div>
        <div class="case-card-foot">
          <span>{{ fileIcon(item) }} · {{ item.fileName }}</span>
          <span>{{ formatSize(item.fileSize) }}</span>
        </div>
      </article>
      <el-empty v-if="!loading && !records.length" description="还没有上传病例，上传后社区可据此提供更贴合的护理" />
    </div>

    <el-table
      v-else-if="!props.narrow"
      v-loading="loading"
      :data="records"
      size="small"
      class="case-table"
      empty-text="暂无病例档案"
      @row-click="openDetail"
    >
      <el-table-column label="老人 / 社区" min-width="130">
        <template #default="{ row }">
          <div class="cell-strong">{{ row.elderName || '未知老人' }}</div>
          <div class="cell-sub">{{ row.elderCommunity || '未分配社区' }}</div>
        </template>
      </el-table-column>
      <el-table-column label="病例" min-width="220">
        <template #default="{ row }">
          <div class="cell-strong clickable" @click="openDetail(row)">{{ row.title }}</div>
          <div class="cell-sub">{{ row.hospital || '未填医院' }} {{ row.department || '' }}</div>
        </template>
      </el-table-column>
      <el-table-column label="类型 / 就诊日期" width="132">
        <template #default="{ row }">
          <div class="cell-strong">{{ row.docTypeLabel }}</div>
          <div class="cell-sub">{{ row.visitDate || '未填日期' }}</div>
        </template>
      </el-table-column>
      <el-table-column label="上传" width="132">
        <template #default="{ row }">
          <div class="cell-strong">{{ row.uploadedName || '家属' }}</div>
          <div class="cell-sub">{{ shortTime(row.createdAt) }}</div>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="92">
        <template #default="{ row }">
          <el-tag :type="statusTag(row.status)" size="small" effect="light">{{ row.statusLabel }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="212" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click.stop="openDetail(row)">详情</el-button>
          <el-button v-if="canReview && row.status === 0" link type="success" @click.stop="openDetail(row)">
            核验
          </el-button>
          <el-button v-if="canDelete" link type="danger" @click.stop="removeCase(row)">
            {{ mode === 'admin' ? '下架' : '删除' }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <div v-else class="admin-mobile-cards" v-loading="loading">
      <article v-for="item in records" :key="item.id" class="admin-mobile-card">
        <div class="mc-head">
          <div class="mc-title">
            <b @click="openDetail(item)">{{ item.title }}</b>
            <em>{{ item.elderName || '未知老人' }} · {{ item.elderCommunity || '未分配社区' }}</em>
          </div>
          <el-tag :type="statusTag(item.status)" size="small" effect="light">{{ item.statusLabel }}</el-tag>
        </div>
        <div class="mc-meta">
          <span><em>类型</em>{{ item.docTypeLabel }}</span>
          <span><em>就诊</em>{{ item.visitDate || '—' }}</span>
          <span><em>医院</em>{{ item.hospital || '—' }}</span>
          <span><em>上传</em>{{ item.uploadedName || '家属' }} · {{ shortTime(item.createdAt) }}</span>
        </div>
        <div class="mc-actions">
          <el-button size="small" @click="openDetail(item)">详情</el-button>
          <el-button
            v-if="canReview && item.status === 0"
            size="small"
            type="success"
            plain
            @click="openDetail(item)"
          >
            核验
          </el-button>
          <el-button v-if="canDelete" size="small" type="danger" plain @click="removeCase(item)">
            {{ mode === 'admin' ? '下架' : '删除' }}
          </el-button>
        </div>
      </article>
      <div v-if="!records.length && !loading" class="admin-mobile-empty">暂无病例档案</div>
    </div>

    <div v-if="total > size" class="case-pager">
      <el-pagination
        layout="total, sizes, prev, pager, next"
        :total="total"
        :current-page="page"
        :page-size="size"
        :page-sizes="[10, 20, 50]"
        @current-change="changePage"
        @size-change="changeSize"
      />
    </div>

    <!-- 上传 -->
    <el-dialog v-model="uploadVisible" title="上传老人病例" width="560px" append-to-body>
      <el-form label-width="88px" label-position="right">
        <el-form-item label="老人" required>
          <el-select v-model="uploadForm.elderId" placeholder="选择老人" style="width: 100%">
            <el-option v-for="elder in elders" :key="elder.id" :label="elder.name" :value="elder.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="资料类型">
          <el-select v-model="uploadForm.docType" style="width: 100%">
            <el-option v-for="item in DOC_TYPES" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="就诊日期">
          <el-date-picker
            v-model="uploadForm.visitDate"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="病历上的日期"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="医院 / 科室">
          <div class="field-pair">
            <el-input v-model="uploadForm.hospital" placeholder="如 市第一人民医院" maxlength="120" />
            <el-input v-model="uploadForm.department" placeholder="如 心内科" maxlength="64" />
          </div>
        </el-form-item>
        <el-form-item label="标题">
          <el-input v-model="uploadForm.title" placeholder="不填则自动按日期+医院+类型生成" maxlength="120" />
        </el-form-item>
        <el-form-item label="诊断摘要">
          <el-input
            v-model="uploadForm.summary"
            type="textarea"
            :rows="2"
            maxlength="500"
            show-word-limit
            placeholder="照病历抄写主要诊断或结论，供社区参考"
          />
        </el-form-item>
        <el-form-item label="补充说明">
          <el-input
            v-model="uploadForm.note"
            type="textarea"
            :rows="2"
            maxlength="500"
            show-word-limit
            placeholder="如：出院带药清单在第二页"
          />
        </el-form-item>
        <el-form-item label="病例文件" required>
          <div class="file-picker" @click="fileInput?.click()">
            <input
              ref="fileInput"
              type="file"
              :accept="ACCEPT"
              class="file-input"
              @change="onFilePick"
            />
            <template v-if="pickedFile">
              <span class="file-name">{{ pickedFile.name }}</span>
              <span class="file-size">{{ formatSize(pickedFile.size) }}</span>
            </template>
            <template v-else>
              <span class="file-hint">点击选择照片或 PDF</span>
              <span class="file-size">支持 JPG / PNG / WEBP / PDF，单份不超过 20MB</span>
            </template>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="uploadVisible = false">取消</el-button>
        <el-button type="primary" :loading="uploading" @click="submitUpload">上传</el-button>
      </template>
    </el-dialog>

    <!-- 详情 -->
    <el-drawer v-model="detailVisible" size="min(560px, 92vw)" append-to-body @closed="clearAgentObject('case')">
      <template #header>
        <div class="drawer-head">
          <span class="drawer-title">{{ detail?.title || '病例详情' }}</span>
          <el-tag v-if="detail" :type="statusTag(detail.status)" size="small">{{ detail.statusLabel }}</el-tag>
        </div>
      </template>

      <div v-if="detail" v-loading="detailLoading" class="case-detail">
        <div class="detail-grid">
          <div class="detail-cell">
            <span class="detail-label">老人</span>
            <span>{{ detail.elderName || '—' }}</span>
          </div>
          <div class="detail-cell">
            <span class="detail-label">社区</span>
            <span>{{ detail.elderCommunity || '—' }}</span>
          </div>
          <div class="detail-cell">
            <span class="detail-label">类型</span>
            <span>{{ detail.docTypeLabel }}</span>
          </div>
          <div class="detail-cell">
            <span class="detail-label">就诊日期</span>
            <span>{{ detail.visitDate || '未填写' }}</span>
          </div>
          <div class="detail-cell">
            <span class="detail-label">医院</span>
            <span>{{ detail.hospital || '未填写' }}</span>
          </div>
          <div class="detail-cell">
            <span class="detail-label">科室</span>
            <span>{{ detail.department || '未填写' }}</span>
          </div>
          <div class="detail-cell">
            <span class="detail-label">上传</span>
            <span>{{ detail.uploadedName || '家属' }} · {{ shortTime(detail.createdAt) }}</span>
          </div>
          <div class="detail-cell">
            <span class="detail-label">文件</span>
            <span>{{ detail.fileName }}（{{ formatSize(detail.fileSize) }}）</span>
          </div>
        </div>

        <div v-if="detail.summary" class="detail-block">
          <div class="detail-label">家属填写的诊断摘要</div>
          <p>{{ detail.summary }}</p>
          <p class="detail-hint">以上为家属转写内容，未经过医护核实，不作为诊断依据。</p>
        </div>
        <div v-if="detail.note" class="detail-block">
          <div class="detail-label">补充说明</div>
          <p>{{ detail.note }}</p>
        </div>

        <div v-if="detail.reviewNote" class="detail-block alert-block" :class="detail.status === 2 ? 'danger' : 'info'">
          <div class="detail-label">{{ detail.status === 2 ? '退回原因' : '核验备注' }}</div>
          <p>{{ detail.reviewNote }}</p>
          <p class="detail-hint">{{ detail.reviewName || '社区人员' }} · {{ shortTime(detail.reviewAt) }}</p>
        </div>

        <div v-if="detail.careNote" class="detail-block alert-block ok">
          <div class="detail-label">社区护理参考意见</div>
          <p>{{ detail.careNote }}</p>
          <p class="detail-hint">{{ detail.careNoteName || '社区人员' }} · {{ shortTime(detail.careNoteAt) }} · 仅为护理参考，不替代医嘱</p>
        </div>

        <div class="detail-actions">
          <el-button :loading="previewLoading" @click="loadPreview">
            {{ previewUrl ? '查看原件' : '打开原件' }}
          </el-button>
        </div>

        <div v-if="previewKind === 'image'" class="case-preview">
          <img :src="previewUrl" alt="病例原件" />
        </div>
        <div v-else-if="previewKind === 'pdf'" class="case-preview pdf">
          <iframe :src="previewUrl" title="病例原件"></iframe>
        </div>

        <div v-if="detail.ocrText" class="detail-block">
          <div class="detail-label">识别出的文字</div>
          <pre class="ocr-text">{{ detail.ocrText }}</pre>
          <p class="detail-hint">机器识别结果可能有误，仅用于快速查找关键词，请以原件为准。</p>
        </div>
        <div v-else-if="detail.isImage && detail.ocrStatus === 2" class="detail-hint">
          文字识别暂不可用，不影响查看原件。
        </div>

        <div v-if="canReview && detail.status === 0" class="review-box">
          <div class="detail-label">核验这份病例</div>
          <p class="detail-hint">确认扫描件清晰、页数完整后通过；模糊或缺页请退回并写明原因。</p>
          <div class="review-actions">
            <el-button type="success" @click="passCase">核验通过</el-button>
            <el-button type="warning" plain @click="returnCase">退回重传</el-button>
          </div>
        </div>

        <div v-if="canCareNote" class="review-box">
          <div class="detail-label">登记护理参考意见</div>
          <el-input
            v-model="careDraft"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
            placeholder="如：出院医嘱低盐饮食，走访时确认家中盐摄入与服药情况"
          />
          <p class="detail-hint">意见会同步给家属，措辞请避免出现用药剂量调整等医嘱性表述。</p>
          <div class="review-actions">
            <el-button type="primary" :loading="careSaving" @click="saveCareNote">保存意见</el-button>
          </div>
        </div>

        <div v-if="canDelete" class="danger-zone">
          <el-button type="danger" plain @click="removeCase(detail)">
            {{ mode === 'admin' ? '下架这份病例' : '删除这份病例' }}
          </el-button>
        </div>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.case-archive {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

.case-stat-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.case-stat {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 96px;
  padding: 10px 14px;
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md);
  background: var(--app-surface);
}

.case-stat-value {
  font-size: 22px;
  font-weight: 700;
  line-height: 1.1;
  color: var(--app-text);
}

.case-stat-label {
  font-size: 12px;
  color: var(--app-text-muted);
}

.case-stat.warn .case-stat-value { color: #b45309; }
.case-stat.ok .case-stat-value { color: var(--app-primary); }
.case-stat.bad .case-stat-value { color: var(--app-danger); }

.case-scope-tip {
  flex: 1;
  min-width: 220px;
  padding: 8px 12px;
  border-radius: var(--app-radius-sm);
  background: #fffaf0;
  border: 1px solid #fbe3b9;
  color: #92400e;
  font-size: 12px;
  line-height: 1.6;
}

.case-filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.filter-elder { width: 148px; }
.filter-status { width: 118px; }
.filter-type { width: 124px; }
.filter-date { width: 232px; }
.filter-keyword { width: 220px; flex: 1; min-width: 160px; }

.case-cards {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
  gap: 12px;
  min-height: 120px;
}

.case-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 16px;
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  background: var(--app-surface);
  box-shadow: var(--app-shadow-sm);
  cursor: pointer;
  transition: transform var(--motion-base, 240ms) var(--ease-out, ease), box-shadow var(--motion-base, 240ms) ease;
}

.case-card:hover {
  transform: translateY(-3px);
  box-shadow: var(--app-shadow-md);
}

.case-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.type-chip {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--app-primary-soft);
  color: var(--app-primary-dark);
  font-size: 12px;
}

.status-chip {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 12px;
  border: 1px solid transparent;
}

.status-chip.warn { color: #b45309; background: #fff7e8; border-color: #fbe3b9; }
.status-chip.ok { color: #0f766e; background: #e9f8f4; border-color: #c3ece2; }
.status-chip.bad { color: #b91c1c; background: #fef1f1; border-color: #fbd5d5; }

.case-card h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 650;
  color: var(--app-text);
  line-height: 1.45;
}

.case-meta {
  margin: 0;
  font-size: 12px;
  color: var(--app-text-muted);
}

.case-summary {
  margin: 0;
  font-size: 13px;
  color: var(--app-text-sub);
  line-height: 1.6;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.case-alert {
  font-size: 12px;
  line-height: 1.55;
  padding: 6px 8px;
  border-radius: 8px;
}

.case-alert.bad { background: #fef2f2; color: #b91c1c; }
.case-alert.ok { background: #effaf7; color: #0f766e; }

.case-card-foot {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  margin-top: auto;
  padding-top: 8px;
  border-top: 1px dashed var(--app-border);
  font-size: 12px;
  color: var(--app-text-muted);
  overflow: hidden;
}

.case-card-foot span:first-child {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.case-table { width: 100%; }
.case-table :deep(.el-table__row) { cursor: pointer; }

.cell-strong {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
  line-height: 1.45;
}

.cell-strong.clickable { cursor: pointer; }
.cell-strong.clickable:hover { color: var(--app-primary); }

.cell-sub {
  font-size: 12px;
  color: var(--app-text-muted);
  line-height: 1.5;
}

.case-pager {
  display: flex;
  justify-content: flex-end;
}

.field-pair {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
  width: 100%;
}

.file-picker {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 4px;
  width: 100%;
  padding: 18px 16px;
  border: 1.5px dashed var(--app-border-strong);
  border-radius: var(--app-radius-md);
  background: #fbfdfe;
  cursor: pointer;
  text-align: center;
  transition: border-color var(--app-transition), background var(--app-transition);
}

.file-picker:hover {
  border-color: var(--app-primary);
  background: var(--app-primary-soft);
}

.file-input {
  display: none;
}

.file-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
  word-break: break-all;
}

.file-hint {
  font-size: 13px;
  color: var(--app-text-sub);
}

.file-size {
  font-size: 12px;
  color: var(--app-text-muted);
}

.drawer-head {
  display: flex;
  align-items: center;
  gap: 10px;
  padding-right: 16px;
}

.drawer-title {
  font-size: 16px;
  font-weight: 650;
  color: var(--app-text);
  line-height: 1.4;
}

.case-detail {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding-bottom: 24px;
}

.detail-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  padding: 12px;
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md);
  background: #fbfdfe;
}

.detail-cell {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 13px;
  color: var(--app-text);
  min-width: 0;
  word-break: break-all;
}

.detail-label {
  font-size: 11px;
  letter-spacing: 0.04em;
  text-transform: uppercase;
  color: var(--app-text-muted);
}

.detail-block {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.detail-block p {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--app-text-sub);
}

.detail-hint {
  font-size: 12px;
  color: var(--app-text-muted);
  line-height: 1.6;
}

.alert-block {
  padding: 10px 12px;
  border-radius: var(--app-radius-sm);
  border: 1px solid var(--app-border);
  background: #fbfdfe;
}

.alert-block.danger { background: #fef2f2; border-color: #fbd5d5; }
.alert-block.ok { background: #f0faf7; border-color: #c8ece3; }
.alert-block.info { background: #f5f8fb; }

.detail-actions {
  display: flex;
  gap: 8px;
}

.case-preview {
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md);
  overflow: hidden;
  background: #f7fafb;
}

.case-preview img {
  display: block;
  width: 100%;
  height: auto;
}

.case-preview.pdf iframe {
  width: 100%;
  height: 520px;
  border: 0;
}

.ocr-text {
  margin: 0;
  max-height: 240px;
  overflow: auto;
  padding: 10px 12px;
  border-radius: var(--app-radius-sm);
  background: #f6f9fa;
  font-size: 12px;
  line-height: 1.7;
  color: var(--app-text-sub);
  white-space: pre-wrap;
  word-break: break-word;
}

.review-box {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 14px;
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md);
  background: var(--app-surface);
}

.review-actions {
  display: flex;
  gap: 8px;
}

.danger-zone {
  padding-top: 8px;
  border-top: 1px dashed var(--app-border);
}

@media (max-width: 720px) {
  .case-filters > * { flex: 1 1 140px; width: auto; }
  .filter-keyword { flex-basis: 100%; }
  .detail-grid { grid-template-columns: 1fr; }
  .case-cards { grid-template-columns: 1fr; }
  .field-pair { grid-template-columns: 1fr; }
  .case-preview.pdf iframe { height: 380px; }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 阅读型页面：列表/卡片/抽屉里的正文行高与标题层级优先，标签一律浅底 */
.case-archive {
  gap: 16px;
}

.case-stat {
  padding: 12px 16px;
  background: var(--app-surface, #fffdf8);
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.04), 0 12px 26px -22px rgba(10, 47, 43, 0.32);
  transition: transform var(--app-transition, 0.24s ease),
    box-shadow var(--app-transition, 0.24s ease);
}

.case-stat:hover {
  transform: translateY(-2px);
  box-shadow: 0 2px 4px rgba(10, 47, 43, 0.04), 0 20px 40px -28px rgba(10, 47, 43, 0.4);
}

.case-stat-value {
  font-size: 26px;
  font-weight: 750;
  letter-spacing: -0.02em;
  font-variant-numeric: tabular-nums;
}

.case-stat-label {
  font-size: 11.5px;
  letter-spacing: 0.03em;
}

.case-stat.warn .case-stat-value {
  color: #b9781f;
}

.case-stat.ok .case-stat-value {
  color: var(--app-primary, #0f766e);
}

.case-stat.bad .case-stat-value {
  color: var(--app-danger, #d95563);
}

.case-scope-tip {
  background: var(--app-accent-soft, #fbf2e4);
  border-color: rgba(217, 154, 78, 0.28);
  color: #8a5a1e;
  line-height: 1.75;
}

.case-card {
  padding: 18px;
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.04), 0 16px 34px -28px rgba(10, 47, 43, 0.34);
}

.case-card:hover {
  box-shadow: 0 2px 4px rgba(10, 47, 43, 0.04), 0 26px 48px -32px rgba(10, 47, 43, 0.42);
}

.case-card h3 {
  font-size: 16px;
  font-weight: 720;
  line-height: 1.5;
  letter-spacing: -0.01em;
}

.case-meta {
  font-size: 11.5px;
  letter-spacing: 0.01em;
}

.case-summary {
  font-size: 13px;
  line-height: 1.75;
  color: var(--app-text-sub, #4d605b);
}

.type-chip {
  padding: 3px 10px;
  font-size: 11.5px;
  font-weight: 600;
}

.status-chip {
  padding: 3px 10px;
  font-size: 11.5px;
  font-weight: 600;
}

.status-chip.warn {
  background: rgba(217, 154, 78, 0.14);
  border-color: rgba(217, 154, 78, 0.26);
  color: #8a5a1e;
}

.status-chip.ok {
  background: rgba(61, 214, 191, 0.14);
  border-color: rgba(15, 118, 110, 0.22);
  color: #0b5751;
}

.status-chip.bad {
  background: rgba(217, 85, 99, 0.1);
  border-color: rgba(217, 85, 99, 0.22);
  color: #a83b47;
}

.case-alert {
  padding: 8px 10px;
  border-radius: var(--app-radius-sm, 11px);
  line-height: 1.7;
}

.case-alert.bad {
  background: rgba(217, 85, 99, 0.08);
  color: #a83b47;
}

.case-alert.ok {
  background: rgba(61, 214, 191, 0.1);
  color: #0b5751;
}

.case-card-foot {
  padding-top: 10px;
  font-size: 11px;
}

.cell-strong {
  font-weight: 650;
}

.cell-sub {
  font-size: 11.5px;
}

.detail-grid {
  padding: 14px;
  background: var(--app-surface-2, #faf7ef);
}

.detail-label {
  font-size: 10.5px;
  letter-spacing: 0.06em;
}

.detail-block p {
  line-height: 1.85;
}

.detail-hint {
  font-size: 11.5px;
  line-height: 1.7;
}

.alert-block.danger {
  background: rgba(217, 85, 99, 0.07);
  border-color: rgba(217, 85, 99, 0.2);
}

.alert-block.ok {
  background: rgba(61, 214, 191, 0.09);
  border-color: rgba(15, 118, 110, 0.18);
}

.alert-block.info {
  background: var(--app-surface-2, #faf7ef);
}

.case-preview {
  background: var(--app-surface-2, #faf7ef);
}

.ocr-text {
  background: var(--app-surface-2, #faf7ef);
  line-height: 1.8;
}

.review-box {
  background: var(--app-surface, #fffdf8);
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.04), 0 12px 26px -24px rgba(10, 47, 43, 0.3);
}

.file-picker {
  background: var(--app-surface-2, #faf7ef);
}

.drawer-title {
  font-size: 17px;
  font-weight: 720;
  letter-spacing: -0.01em;
}

@media (max-width: 720px) {
  .case-stat-value {
    font-size: 22px;
  }

  .case-card {
    padding: 16px;
  }

  .detail-grid {
    padding: 12px;
  }
}
</style>

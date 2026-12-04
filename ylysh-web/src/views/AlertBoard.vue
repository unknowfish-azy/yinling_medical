<script setup>
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getAlertList } from '../api/record'
import { formatTime } from '../utils/format'
import { getElderName } from '../utils/elder'
import { useIosRefresh } from '../composables/useIosRefresh'
import { vIosSwipe } from '../utils/motion'
import { VOICE_STATUS, VOICE_STATUS_META } from '../constants/status'

const alerts = ref([])
const total = ref(0)
const elderCount = ref(0)
const page = ref(1)
const size = ref(10)
const loading = ref(false)
const tableRef = ref(null)

const router = useRouter()

// 单条预警详情抽屉
const detailVisible = ref(false)
const selectedAlert = ref(null)
// 「涉及老人」聚合抽屉
const elderDrawerVisible = ref(false)

/** 当前页预警按老人聚合，用于「涉及老人」下钻 */
const elderGroups = computed(() => {
  const map = new Map()
  alerts.value.forEach((row) => {
    const key = row.elderId ?? 'unknown'
    if (!map.has(key)) {
      map.set(key, {
        elderId: row.elderId,
        name: row.elderName || getElderName(row.elderId) || '未知老人',
        count: 0
      })
    }
    map.get(key).count += 1
  })
  return Array.from(map.values()).sort((a, b) => b.count - a.count)
})

function openDetail(row) {
  selectedAlert.value = row
  detailVisible.value = true
}

function clearDetail() {
  selectedAlert.value = null
}

/**
 * 表格行也走键盘：给每行补 tabindex 与 role，
 * Tab 到行上按 Enter / 空格等同于点击打开详情；Esc 关闭由抽屉自身处理。
 */
async function decorateRows() {
  await nextTick()
  const rows = tableRef.value?.$el?.querySelectorAll('.el-table__body tbody tr.el-table__row') || []
  rows.forEach((tr, index) => {
    tr.tabIndex = 0
    tr.setAttribute('role', 'button')
    tr.dataset.index = String(index)
  })
}

function handleRowKeydown(event) {
  const tr = event.target?.closest?.('tr.el-table__row')
  if (!tr) return
  if (event.key !== 'Enter' && event.key !== ' ') return
  const row = alerts.value[Number(tr.dataset.index)]
  if (!row) return
  event.preventDefault()
  openDetail(row)
}

function openElderDrawer() {
  elderDrawerVisible.value = true
}

/** 复制识别内容全文；非安全上下文或权限被拒时给出提示 */
async function copyAsr() {
  const text = selectedAlert.value?.asrText
  if (!text) {
    ElMessage.warning('没有可复制的识别内容')
    return
  }
  try {
    if (!navigator.clipboard?.writeText) throw new Error('clipboard unavailable')
    await navigator.clipboard.writeText(text)
    ElMessage.success('识别内容已复制')
  } catch {
    ElMessage.error('复制失败，请手动选择文本复制')
  }
}

function viewElderRecords(row) {
  if (!row?.elderId) {
    ElMessage.warning('缺少老人信息')
    return
  }
  router.push({
    path: '/records',
    query: { elderId: row.elderId, name: row.elderName || getElderName(row.elderId) }
  })
}

function viewElderLocation(row) {
  if (!row?.elderId) {
    ElMessage.warning('缺少老人信息')
    return
  }
  router.push({ path: '/location', query: { elderId: row.elderId } })
}

function goElderRecords(group) {
  router.push({ path: '/records', query: { elderId: group.elderId, name: group.name } })
}

function isWorry(row) {
  return row.status === VOICE_STATUS.ALERT || row.statusDesc === '需关注'
}

function statusLabel(row) {
  return row.statusDesc || VOICE_STATUS_META[row.status]?.text || '未知'
}

function tagType(row) {
  return VOICE_STATUS_META[row.status]?.type || 'info'
}

// 连续翻页/改每页条数时旧请求可能后到，用序号只接受最新一次结果
let loadSeq = 0

async function loadAlerts() {
  const seq = ++loadSeq
  loading.value = true
  try {
    const result = await getAlertList({ page: page.value, size: size.value })
    if (seq !== loadSeq) return
    alerts.value = result.list
    total.value = result.total
    elderCount.value = result.elderCount
    // 数据被清理后当前页可能越界，回退到最后一页
    const maxPage = Math.max(1, Math.ceil(total.value / size.value))
    if (page.value > maxPage) {
      page.value = maxPage
    }
  } catch {
    if (seq !== loadSeq) return
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function handleRefresh() {
  if (page.value === 1) {
    loadAlerts()
  } else {
    page.value = 1
  }
}

watch([page, size], loadAlerts)
watch(alerts, decorateRows, { flush: 'post' })
onMounted(loadAlerts)

// 手机端下拉刷新：复用顶栏统一手势
useIosRefresh(() => {
  if (!loading.value) loadAlerts()
})
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>异常预警监控</h2>
        <p class="sub">数据来自后端 /api/record/alerts，按时间倒序分页展示，状态为「需关注」的记录会标红提示。</p>
      </div>
      <el-button :loading="loading" @click="handleRefresh">刷新</el-button>
    </div>

    <el-row :gutter="16" class="stats">
      <el-col :xs="24" :sm="12">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">预警总数</div>
          <div class="stat-value">{{ total }}</div>
          <p class="stat-foot">按发生时间倒序分页</p>
        </el-card>
      </el-col>
      <el-col :xs="24" :sm="12">
        <el-card
          shadow="never"
          class="stat-card clickable-card"
          role="button"
          tabindex="0"
          @click="openElderDrawer"
          @keydown.enter="openElderDrawer"
          @keydown.space.prevent="openElderDrawer"
        >
          <div class="stat-label">涉及老人<span class="stat-hint">点击查看</span></div>
          <div class="stat-value success">{{ elderCount }}</div>
          <p class="stat-foot">按当前账号绑定的老人汇总</p>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" class="table-card">
      <el-skeleton v-if="loading && !alerts.length" :rows="6" animated class="table-skeleton" />

      <template v-else>
      <el-table
        ref="tableRef"
        :data="alerts"
        stripe
        style="width: 100%"
        class="alert-table"
        empty-text="暂无预警记录"
        @row-click="openDetail"
        @keydown="handleRowKeydown"
      >
        <el-table-column label="老人姓名" min-width="120">
          <template #default="{ row }">{{ row.elderName || getElderName(row.elderId) }}</template>
        </el-table-column>
        <el-table-column label="发生时间" min-width="180">
          <template #default="{ row }">{{ formatTime(row.time) }}</template>
        </el-table-column>
        <el-table-column label="识别内容" min-width="280" show-overflow-tooltip>
          <template #default="{ row }">{{ row.asrText || '-' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag
              :type="tagType(row)"
              effect="light"
              :class="{ 'worry-tag': isWorry(row) }"
            >
              {{ statusLabel(row) }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>

      <!-- 手机端卡片列表：点开详情，左滑筛选该老人的全部记录 -->
      <div class="alert-mobile">
        <ul v-if="alerts.length" class="alert-cards">
          <li
            v-for="row in alerts"
            :key="row.id"
            class="alert-card"
            :class="{ worry: isWorry(row) }"
            v-ios-swipe="() => viewElderRecords(row)"
            @click="openDetail(row)"
          >
            <div class="ac-head">
              <span class="ac-elder">{{ row.elderName || getElderName(row.elderId) }}</span>
              <el-tag :type="tagType(row)" effect="light" :class="{ 'worry-tag': isWorry(row) }">
                {{ statusLabel(row) }}
              </el-tag>
            </div>
            <div class="ac-time">{{ formatTime(row.time) }}</div>
            <p class="ac-text">{{ row.asrText || '暂无识别内容' }}</p>
          </li>
        </ul>
        <el-empty v-else description="暂无预警记录" :image-size="90" />
      </div>
      </template>

      <div v-if="total > 0" class="pager">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :page-sizes="[10, 20, 50]"
          :total="total"
          layout="total, sizes, prev, pager, next"
          background
        />
      </div>
    </el-card>

    <el-drawer
      v-model="detailVisible"
      title="预警详情"
      direction="rtl"
      size="440px"
      @closed="clearDetail"
    >
      <div v-if="selectedAlert" class="detail-body">
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="老人姓名">
            {{ selectedAlert.elderName || getElderName(selectedAlert.elderId) }}
          </el-descriptions-item>
          <el-descriptions-item label="发生时间">
            {{ formatTime(selectedAlert.time) }}
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag
              :type="tagType(selectedAlert)"
              effect="light"
              :class="{ 'worry-tag': isWorry(selectedAlert) }"
            >
              {{ statusLabel(selectedAlert) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="识别内容">
            <div class="asr-text">{{ selectedAlert.asrText || '暂无识别内容' }}</div>
          </el-descriptions-item>
        </el-descriptions>
      </div>
      <template #footer>
        <div class="drawer-footer">
          <el-button :disabled="!selectedAlert?.asrText" @click="copyAsr">复制识别内容</el-button>
          <el-button type="primary" @click="viewElderRecords(selectedAlert)">查看用药记录</el-button>
          <el-button @click="viewElderLocation(selectedAlert)">查看老人定位</el-button>
        </div>
      </template>
    </el-drawer>

    <el-drawer
      v-model="elderDrawerVisible"
      title="本页涉及老人"
      direction="rtl"
      size="420px"
    >
      <div v-if="elderGroups.length" class="elder-list">
        <button
          v-for="group in elderGroups"
          :key="group.elderId ?? 'unknown'"
          type="button"
          class="elder-item"
          @click="goElderRecords(group)"
        >
          <span class="elder-item-name">{{ group.name }}</span>
          <span class="elder-item-count">{{ group.count }} 条</span>
          <span class="elder-item-arrow">查看记录 →</span>
        </button>
      </div>
      <el-empty v-else description="当前页暂无预警数据" :image-size="80" />
    </el-drawer>
  </div>
</template>

<style scoped>
.stats {
  margin-bottom: 16px;
}

.stat-card {
  border-radius: 12px;
}

.stat-label {
  font-size: 13px;
  color: #8a9199;
  margin-bottom: 8px;
}

.stat-value {
  font-size: 28px;
  font-weight: 700;
  color: #10302c;
  line-height: 1.2;
}

.stat-value.danger {
  color: #f56c6c;
}

.stat-value.success {
  color: #0d9488;
}

.worry-tag {
  font-weight: 600;
}

.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
.stat-card {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04), 0 10px 26px -20px rgba(10, 47, 43, 0.3));
}

.stat-label {
  font-size: 12px;
  letter-spacing: 0.01em;
  color: var(--app-text-muted, #8a9a94);
}

.stat-value {
  font-size: 32px;
  font-weight: 750;
  line-height: 1.1;
  letter-spacing: -0.03em;
  color: var(--app-text, #102724);
  font-variant-numeric: tabular-nums;
}

.stat-value.success {
  color: var(--app-primary, #0f766e);
}

.stat-value.danger {
  color: var(--app-danger, #d95563);
}

/* 「需关注」用浅底深字胶囊提示，不铺高饱和红块 */
.worry-tag {
  background: rgba(217, 85, 99, 0.08);
  border-color: rgba(217, 85, 99, 0.18);
  color: var(--app-danger, #d95563);
  font-weight: 600;
}

.table-card {
  background: var(--app-surface, #fffdf8);
}

.pager {
  margin-top: 18px;
}

/* ===== 预警下钻：统计卡与抽屉 ===== */
/* 桌面端两张统计卡不用铺满整行，保持紧凑的信息条比例 */
@media (min-width: 901px) {
  .stats {
    max-width: 680px;
  }
}

.stat-foot {
  margin: 6px 0 0;
  font-size: 11px;
  line-height: 1.4;
  color: var(--app-text-muted, #8a9a94);
}

.stat-hint {
  margin-left: 6px;
  font-size: 11px;
  font-weight: 400;
  color: var(--app-text-muted, #8a9a94);
}

.clickable-card {
  cursor: pointer;
  transition: border-color var(--app-transition, 0.24s ease), box-shadow var(--app-transition, 0.24s ease);
}

.clickable-card:hover {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  box-shadow: var(--app-shadow-md, 0 2px 4px rgba(10, 47, 43, 0.04));
}

.clickable-card:focus-visible {
  outline: 2px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  outline-offset: 3px;
}

.table-card :deep(.el-table__row) {
  cursor: pointer;
}

/* 键盘 Tab 到行时给出和鼠标悬停一致的可见反馈 */
.table-card :deep(.el-table__row:focus-visible) {
  outline: 2px solid var(--page-accent-border, rgba(15, 118, 110, 0.45));
  outline-offset: -2px;
}

.table-skeleton {
  padding: 12px 6px 20px;
}

.asr-text {
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.8;
  color: var(--app-text, #102724);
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

.elder-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.elder-item {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 12px 14px;
  font-family: inherit;
  font-size: 13.5px;
  text-align: left;
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
  cursor: pointer;
  transition: border-color var(--app-transition, 0.24s ease), background-color var(--app-transition, 0.24s ease);
}

.elder-item:hover,
.elder-item:focus-visible {
  background: var(--app-primary-soft, #e9f4f1);
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  outline: none;
}

.elder-item-name {
  flex: 1;
  font-weight: 600;
  color: var(--app-text, #102724);
}

.elder-item-count {
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--app-primary, #0f766e);
}

.elder-item-arrow {
  font-size: 12px;
  color: var(--app-text-muted, #8a9a94);
}

/* ==========================================================================
   手机端卡片列表
   640px 以下表格收起，换成卡片：轻点进详情，左滑按老人筛选全部记录。
   ========================================================================== */
.alert-mobile {
  display: none;
}

@media (max-width: 640px) {
  .alert-table {
    display: none;
  }

  .alert-mobile {
    display: block;
    min-height: 120px;
    padding: 2px 0 8px;
  }

  .alert-cards {
    display: flex;
    flex-direction: column;
    gap: 10px;
    margin: 0;
    padding: 0;
    list-style: none;
  }

  .alert-card {
    position: relative;
    padding: 14px 16px;
    background: var(--app-surface, #fffdf8);
    border: 1px solid var(--app-border, rgba(60, 60, 67, 0.14));
    border-radius: 18px;
    box-shadow: 0 10px 26px -20px rgba(10, 47, 43, 0.35);
    cursor: pointer;
    -webkit-tap-highlight-color: transparent;
  }

  .alert-card.worry {
    border-color: rgba(217, 85, 99, 0.42);
  }

  .ac-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
  }

  .ac-elder {
    flex: 1;
    min-width: 0;
    overflow: hidden;
    font-size: 15px;
    font-weight: 650;
    color: var(--app-text, #102724);
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .ac-head :deep(.el-tag) {
    flex: none;
  }

  .ac-time {
    margin-top: 4px;
    font-size: 11.5px;
    font-variant-numeric: tabular-nums;
    color: var(--app-text-muted, #8a9a94);
  }

  .ac-text {
    display: -webkit-box;
    margin: 8px 0 0;
    overflow: hidden;
    font-size: 12.5px;
    line-height: 1.6;
    color: var(--app-text-sub, rgba(60, 60, 67, 0.72));
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 3;
  }
}
</style>

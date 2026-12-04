<script setup>
import { computed, nextTick, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getMedicalReport } from '../api/report'
import { getMyElders } from '../api/family'

const router = useRouter()

const elders = ref([])
const elderId = ref(null)
const days = ref(30)
const report = ref(null)
const loading = ref(false)

const stats = computed(() => report.value?.stats || {})
const risk = computed(() => report.value?.risk || {})

// 异常事件筛选：按 statusText 关键词过滤
const FILTERS = [
  { key: 'all', label: '全部', keyword: '' },
  { key: 'severe', label: '严重漏服', keyword: '严重漏服' },
  { key: 'suspected', label: '疑似漏服', keyword: '疑似漏服' },
  { key: 'attention', label: '需关注', keyword: '需关注' }
]
const abnormalFilter = ref('all')

const filteredAbnormal = computed(() => {
  const list = report.value?.abnormal || []
  const keyword = FILTERS.find((item) => item.key === abnormalFilter.value)?.keyword
  if (!keyword) return list
  return list.filter((row) => String(row.statusText || '').includes(keyword))
})

// 锚点滚动
const planSection = ref(null)
const abnormalSection = ref(null)

// 异常事件 / 呼救记录详情抽屉
const abnormalDetailVisible = ref(false)
const selectedAbnormal = ref(null)
const sosDetailVisible = ref(false)
const selectedSos = ref(null)

const eldersFailed = ref(false)

async function loadElders() {
  try {
    const list = await getMyElders()
    eldersFailed.value = false
    elders.value = Array.isArray(list) ? list : []
    elderId.value = elders.value[0]?.id ?? null
    if (elderId.value) await loadReport()
  } catch {
    // 失败与「真的没绑定老人」要区分，否则会引导家属重复绑定
    eldersFailed.value = true
    elders.value = []
  }
}

// 切换老人/时间范围时丢弃过期响应，避免旧报告覆盖新选择
let loadSeq = 0
const loadFailed = ref(false)

async function loadReport() {
  const targetId = elderId.value
  const targetDays = days.value
  const seq = ++loadSeq
  if (!targetId) {
    report.value = null
    loading.value = false
    loadFailed.value = false
    return
  }
  loading.value = true
  loadFailed.value = false
  report.value = null
  try {
    const data = await getMedicalReport(targetId, targetDays)
    if (seq !== loadSeq) return
    report.value = data
  } catch (error) {
    if (seq !== loadSeq) return
    report.value = null
    loadFailed.value = true
    ElMessage.error(error?.message || '就诊报告生成失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function printReport() {
  window.print()
}

/** KPI 点击：异常类指标切换 chip 后滚动到异常事件，依从率/总数滚动到用药清单 */
async function handleKpi(kind) {
  if (kind === 'severe' || kind === 'suspected' || kind === 'attention') {
    abnormalFilter.value = kind
    await nextTick()
    abnormalSection.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
    return
  }
  planSection.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

function openAbnormalDetail(row) {
  selectedAbnormal.value = row
  abnormalDetailVisible.value = true
}

function clearAbnormalDetail() {
  selectedAbnormal.value = null
}

function openSosDetail(row) {
  selectedSos.value = row
  sosDetailVisible.value = true
}

function clearSosDetail() {
  selectedSos.value = null
}

/** 复制异常事件语音原文，失败时提示手动复制 */
async function copyAbnormalText() {
  const text = selectedAbnormal.value?.asrText
  if (!text) {
    ElMessage.warning('没有可复制的语音原文')
    return
  }
  try {
    if (!navigator.clipboard?.writeText) throw new Error('clipboard unavailable')
    await navigator.clipboard.writeText(text)
    ElMessage.success('语音原文已复制')
  } catch {
    ElMessage.error('复制失败，请手动选择文本复制')
  }
}

function goRecords() {
  if (!elderId.value) return
  router.push({
    path: '/records',
    query: { elderId: elderId.value, name: report.value?.elderName || '' }
  })
}

function riskType(level) {
  if (level === '高' || level === 'high') return 'danger'
  if (level === '低' || level === 'low') return 'success'
  return 'warning'
}

onMounted(loadElders)
</script>

<template>
  <div class="page report-page">
    <div class="page-header no-print">
      <div>
        <h2>就诊报告</h2>
        <p class="sub">把用药清单、依从率与异常事件整理成一页纸，就诊时直接给医生看或另存 PDF。</p>
      </div>
      <div class="header-actions">
        <el-select v-if="elders.length" v-model="elderId" style="width: 140px" @change="loadReport">
          <el-option v-for="elder in elders" :key="elder.id" :label="elder.name" :value="elder.id" />
        </el-select>
        <el-select v-model="days" style="width: 120px" @change="loadReport">
          <el-option label="近 30 天" :value="30" />
          <el-option label="近 60 天" :value="60" />
          <el-option label="近 90 天" :value="90" />
        </el-select>
        <el-button type="primary" :disabled="!report" @click="printReport">打印 / 另存 PDF</el-button>
      </div>
    </div>

    <el-empty
      v-if="!loading && !elders.length"
      :description="eldersFailed ? '老人列表加载失败，请稍后重试' : '还没有绑定老人'"
    >
      <el-button v-if="eldersFailed" type="primary" @click="loadElders">重新加载</el-button>
    </el-empty>

    <el-skeleton v-else-if="loading" :rows="10" animated class="report-skeleton" />

    <el-empty v-else-if="loadFailed" description="就诊报告生成失败，请稍后重试">
      <el-button type="primary" @click="loadReport">重新生成</el-button>
    </el-empty>

    <div v-else-if="report" class="report-sheet">
      <header class="sheet-head">
        <div>
          <h1>居家用药与健康摘要</h1>
          <p class="sheet-sub">银铃药守 · 可进化照护决策智能体（用药安全验证场景）</p>
        </div>
        <div class="sheet-meta">
          <div>生成时间：{{ report.generatedAt }}</div>
          <div>统计周期：{{ report.startDate }} 至 {{ report.endDate }}</div>
        </div>
      </header>

      <section class="patient-row">
        <div><span>姓名</span><b>{{ report.elderName }}</b></div>
        <div><span>年龄</span><b>{{ report.age || '-' }}</b></div>
        <div><span>联系电话</span><b>{{ report.phoneMasked || '-' }}</b></div>
        <div>
          <span>风险等级</span>
          <el-tag :type="riskType(risk.level)" size="small" effect="dark">{{ risk.level || '待评估' }}</el-tag>
        </div>
      </section>

      <section class="kpi-grid">
        <div
          class="kpi kpi--action"
          role="button"
          tabindex="0"
          @click="handleKpi('plans')"
          @keydown.enter="handleKpi('plans')"
          @keydown.space.prevent="handleKpi('plans')"
        >
          <span>用药依从率</span>
          <!-- 后端无证据时返回 null：报告上写具体数字会让家属以为「系统算过了」 -->
          <b>{{ stats.adherence == null ? '暂无' : stats.adherence + '%' }}</b>
        </div>
        <div
          class="kpi kpi--action"
          role="button"
          tabindex="0"
          @click="handleKpi('plans')"
          @keydown.enter="handleKpi('plans')"
          @keydown.space.prevent="handleKpi('plans')"
        >
          <span>记录总数</span>
          <b>{{ stats.total ?? 0 }}</b>
        </div>
        <div
          class="kpi kpi--action"
          role="button"
          tabindex="0"
          @click="handleKpi('severe')"
          @keydown.enter="handleKpi('severe')"
          @keydown.space.prevent="handleKpi('severe')"
        >
          <span>严重漏服</span>
          <b class="danger">{{ stats.severe ?? 0 }}</b>
        </div>
        <div
          class="kpi kpi--action"
          role="button"
          tabindex="0"
          @click="handleKpi('suspected')"
          @keydown.enter="handleKpi('suspected')"
          @keydown.space.prevent="handleKpi('suspected')"
        >
          <span>疑似漏服</span>
          <b class="warn">{{ stats.suspected ?? 0 }}</b>
        </div>
        <div
          class="kpi kpi--action"
          role="button"
          tabindex="0"
          @click="handleKpi('attention')"
          @keydown.enter="handleKpi('attention')"
          @keydown.space.prevent="handleKpi('attention')"
        >
          <span>需关注</span>
          <b class="warn">{{ stats.alerts ?? 0 }}</b>
        </div>
      </section>

      <section ref="planSection" class="sheet-section">
        <h2>当前用药清单</h2>
        <el-table :data="report.plans" size="small" border empty-text="暂无启用的用药计划">
          <el-table-column prop="medicineName" label="药品名称" min-width="140" />
          <el-table-column prop="dosage" label="单次剂量" width="110" />
          <el-table-column prop="remindTime" label="提醒时间" width="100" />
          <el-table-column prop="stockQuantity" label="剩余库存" width="100" />
          <el-table-column prop="remark" label="医嘱 / 注意事项" min-width="180" show-overflow-tooltip />
        </el-table>
      </section>

      <section ref="abnormalSection" class="sheet-section">
        <h2>近期异常用药事件</h2>
        <div class="chips no-print">
          <button
            v-for="item in FILTERS"
            :key="item.key"
            type="button"
            class="chip"
            :class="{ active: abnormalFilter === item.key }"
            @click="abnormalFilter = item.key"
          >
            {{ item.label }}
          </button>
          <span class="chip-count">共 {{ filteredAbnormal.length }} 条</span>
        </div>
        <el-table
          :data="filteredAbnormal"
          size="small"
          border
          empty-text="统计周期内无漏服或需关注事件"
          @row-click="openAbnormalDetail"
        >
          <el-table-column prop="time" label="时间" width="170" />
          <el-table-column prop="statusText" label="类型" width="120" />
          <el-table-column prop="asrText" label="语音记录" min-width="240" show-overflow-tooltip />
        </el-table>
      </section>

      <section class="sheet-section">
        <h2>紧急呼救记录</h2>
        <el-table
          :data="report.sosEvents"
          size="small"
          border
          empty-text="统计周期内无呼救记录"
          @row-click="openSosDetail"
        >
          <el-table-column prop="time" label="时间" width="170" />
          <el-table-column prop="type" label="类型" width="120" />
          <el-table-column label="处理状态" width="100">
            <template #default="{ row }">
              {{ row.status === 1 ? '已处理' : '未处理' }}
            </template>
          </el-table-column>
          <el-table-column prop="handleRemark" label="处理备注" min-width="220" show-overflow-tooltip />
        </el-table>
      </section>

      <section class="sheet-section risk-block">
        <h2>风险提示与建议</h2>
        <div class="risk-score">
          综合风险分 <b>{{ risk.score ?? '-' }}</b> / 100
        </div>
        <ul v-if="risk.factors?.length" class="risk-list">
          <li v-for="(item, index) in risk.factors" :key="index">{{ item }}</li>
        </ul>
        <ul v-if="risk.suggestions?.length" class="risk-list suggestions">
          <li v-for="(item, index) in risk.suggestions" :key="index">{{ item }}</li>
        </ul>
      </section>

      <footer class="sheet-foot">
        <p>{{ report.disclaimer }}</p>
      </footer>
    </div>

    <el-drawer
      v-model="abnormalDetailVisible"
      title="异常用药事件"
      direction="rtl"
      size="440px"
      class="no-print"
      @closed="clearAbnormalDetail"
    >
      <div v-if="selectedAbnormal" class="detail-body">
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="时间">{{ selectedAbnormal.time || '-' }}</el-descriptions-item>
          <el-descriptions-item label="类型">{{ selectedAbnormal.statusText || '-' }}</el-descriptions-item>
          <el-descriptions-item label="语音原文">
            <div class="detail-text">{{ selectedAbnormal.asrText || '暂无语音原文' }}</div>
          </el-descriptions-item>
        </el-descriptions>
      </div>
      <template #footer>
        <div class="drawer-footer">
          <el-button :disabled="!selectedAbnormal?.asrText" @click="copyAbnormalText">复制原文</el-button>
          <el-button type="primary" @click="goRecords">查看该老人记录</el-button>
        </div>
      </template>
    </el-drawer>

    <el-drawer
      v-model="sosDetailVisible"
      title="紧急呼救记录"
      direction="rtl"
      size="440px"
      class="no-print"
      @closed="clearSosDetail"
    >
      <div v-if="selectedSos" class="detail-body">
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="时间">{{ selectedSos.time || '-' }}</el-descriptions-item>
          <el-descriptions-item label="类型">{{ selectedSos.type || '-' }}</el-descriptions-item>
          <el-descriptions-item label="处理状态">
            <el-tag :type="selectedSos.status === 1 ? 'success' : 'warning'" effect="light" size="small">
              {{ selectedSos.status === 1 ? '已处理' : '未处理' }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="处理备注">
            <div class="detail-text">{{ selectedSos.handleRemark || '暂无处理备注' }}</div>
          </el-descriptions-item>
        </el-descriptions>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.header-actions {
  display: flex;
  gap: 10px;
  align-items: center;
}

.report-skeleton {
  padding: 20px;
}

.report-sheet {
  max-width: 900px;
  margin: 0 auto;
  padding: 34px 40px 28px;
  background: #ffffff;
  border-radius: var(--app-radius-lg);
  box-shadow: 0 10px 30px rgba(15, 23, 42, 0.06);
}

.sheet-head {
  display: flex;
  justify-content: space-between;
  gap: 20px;
  padding-bottom: 18px;
  border-bottom: 2px solid #0d9488;
}

.sheet-head h1 {
  margin: 0;
  font-size: 22px;
  color: #134e4a;
}

.sheet-sub {
  margin: 6px 0 0;
  font-size: 12px;
  color: #6b7a80;
}

.sheet-meta {
  font-size: 12px;
  line-height: 1.8;
  color: #6b7a80;
  text-align: right;
  white-space: nowrap;
}

.patient-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  padding: 16px 0;
  border-bottom: 1px dashed #e2e8ec;
}

.patient-row div {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.patient-row span {
  font-size: 11px;
  color: #8a9aa1;
}

.patient-row b {
  font-size: 14px;
  color: #1f2d3d;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 10px;
  margin: 16px 0 4px;
}

.kpi {
  padding: 12px;
  text-align: center;
  background: #f6faf9;
  border-radius: 10px;
}

.kpi span {
  display: block;
  font-size: 11px;
  color: #7b8b91;
}

.kpi b {
  display: block;
  margin-top: 5px;
  font-size: 20px;
  color: #0f766e;
}

.kpi b.danger {
  color: #dc2626;
}

.kpi b.warn {
  color: #d97706;
}

.sheet-section {
  margin-top: 22px;
}

.sheet-section h2 {
  margin: 0 0 10px;
  font-size: 14px;
  color: #0f766e;
}

.risk-block {
  padding: 14px 16px;
  background: #fbfdfc;
  border: 1px solid #e3efec;
  border-radius: 10px;
}

.risk-score {
  font-size: 13px;
  color: #445;
}

.risk-score b {
  font-size: 18px;
  color: #b45309;
}

.risk-list {
  margin: 8px 0 0;
  padding-left: 18px;
  font-size: 12.5px;
  line-height: 1.9;
  color: #4a5560;
}

.suggestions li {
  color: #0f766e;
}

.sheet-foot {
  margin-top: 24px;
  padding-top: 12px;
  border-top: 1px dashed #e2e8ec;
  font-size: 11px;
  color: #98a6ac;
}

@media (max-width: 900px) {
  .report-sheet {
    padding: 20px;
  }

  .patient-row,
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .sheet-head {
    flex-direction: column;
  }

  .sheet-meta {
    text-align: left;
  }
}

@media print {
  .no-print {
    display: none !important;
  }

  .report-sheet {
    box-shadow: none;
    max-width: none;
    padding: 0;
  }

  :global(.sidebar),
  :global(.topbar),
  :global(.sos-bar) {
    display: none !important;
  }

  :global(.main) {
    overflow: visible !important;
    padding: 0 !important;
  }

  :global(body) {
    background: #fff !important;
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 摘要纸面：暖白底、细描边、大圆角 */
.report-sheet {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border);
  box-shadow: var(--app-shadow-md);
}
.sheet-head { padding-bottom: 20px; border-bottom: 1px solid var(--page-accent-border, rgba(15, 118, 110, 0.28)); }
.sheet-head h1 { font-size: 24px; font-weight: 750; letter-spacing: -0.03em; color: var(--app-text, #102724); }
.sheet-sub,
.sheet-meta { font-size: 11.5px; color: var(--app-text-muted, #8a9a94); }
.patient-row { border-bottom: 1px dashed var(--app-border-strong); }
.patient-row span { font-size: 11px; color: var(--app-text-muted, #8a9a94); }
.patient-row b { font-size: 14px; color: var(--app-text, #102724); }

/* KPI：浅色内衬，数字等宽 */
.kpi {
  padding: 14px 12px;
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md, 14px);
}
.kpi span { font-size: 11px; color: var(--app-text-muted, #8a9a94); }
.kpi b {
  font-size: 26px;
  font-weight: 750;
  letter-spacing: -0.03em;
  font-variant-numeric: tabular-nums;
  color: var(--app-primary, #0f766e);
}
.kpi b.danger { color: var(--app-danger, #d95563); }
.kpi b.warn { color: #b45309; }

/* 分组标题：字重与分隔线统一 */
.sheet-section h2 {
  margin: 0 0 12px;
  padding-bottom: 8px;
  font-size: 14.5px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--app-text, #102724);
  border-bottom: 1px solid var(--app-border);
}

/* 风险块：琥珀浅底 + 深字 */
.risk-block { background: var(--app-accent-soft, #fbf2e4); border: 1px solid rgba(217, 154, 78, 0.2); border-radius: var(--app-radius-md, 14px); }
.risk-score { font-size: 12.5px; color: var(--app-text-sub, #4d605b); }
.risk-score b { font-size: 22px; font-weight: 750; font-variant-numeric: tabular-nums; color: #b45309; }
.risk-list { font-size: 12.5px; line-height: 1.9; color: var(--app-text-sub, #4d605b); }
.suggestions li { color: var(--app-primary, #0f766e); }
.sheet-foot { font-size: 11.5px; color: var(--app-text-muted, #8a9a94); border-top: 1px dashed var(--app-border-strong); }

@media print {
  .report-sheet { background: #fff; border: none; box-shadow: none; }

  .chips {
    display: none !important;
  }
}

/* ===== 下钻交互：KPI、筛选 chips、详情抽屉 ===== */
.kpi--action {
  cursor: pointer;
  transition: border-color var(--app-transition, 0.24s ease), box-shadow var(--app-transition, 0.24s ease);
}

.kpi--action:hover {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04));
}

.kpi--action:focus-visible {
  outline: 2px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  outline-offset: 2px;
}

.chips {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.chip {
  padding: 5px 14px;
  font-family: inherit;
  font-size: 12.5px;
  color: var(--app-text-sub, #4d605b);
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: 999px;
  cursor: pointer;
  transition: color var(--app-transition, 0.24s ease), background-color var(--app-transition, 0.24s ease),
    border-color var(--app-transition, 0.24s ease);
}

.chip:hover {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  color: var(--app-primary, #0f766e);
}

.chip.active {
  font-weight: 600;
  color: var(--app-primary, #0f766e);
  background: var(--app-primary-soft, #e9f4f1);
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
}

.chip-count {
  margin-left: auto;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  color: var(--app-text-muted, #8a9a94);
}

.sheet-section :deep(.el-table__row) {
  cursor: pointer;
}

.detail-text {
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
</style>

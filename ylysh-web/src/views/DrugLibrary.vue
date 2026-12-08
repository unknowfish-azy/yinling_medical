<template>
  <section class="lib-page">
    <header class="lib-head">
      <div>
        <h1>用药知识库</h1>
        <p>
          按药品主数据整理的知识卡：类别、给药时机、特殊人群提示、与谁同服有风险。
          掌握度按遗忘曲线折算到今天，未测评就是「未测评」，不是「不会」。
        </p>
      </div>
      <div class="head-actions">
        <el-button @click="goQuiz">去测评</el-button>
        <el-button :loading="loading" @click="reload">刷新</el-button>
      </div>
    </header>

    <div class="toolbar">
      <el-input
        v-model="keywordInput"
        class="search"
        placeholder="搜药名 / 别名 / 成分 / 类别，多个词用空格分开"
        :prefix-icon="Search"
        clearable
        @keyup.enter="applyFilter"
        @clear="applyFilter"
      />

      <el-radio-group v-model="filters.level" size="small" @change="applyFilter">
        <el-radio-button value="">全部</el-radio-button>
        <el-radio-button value="none">未测评</el-radio-button>
        <el-radio-button value="weak">薄弱</el-radio-button>
        <el-radio-button value="fair">待巩固</el-radio-button>
        <el-radio-button value="good">已掌握</el-radio-button>
      </el-radio-group>

      <el-select v-model="filters.sort" size="small" class="sort" @change="applyFilter">
        <el-option label="掌握度从高到低" value="mastery" />
        <el-option label="最该复习优先" value="weak" />
        <el-option label="相互作用最多" value="interactions" />
        <el-option label="按药名" value="name" />
      </el-select>

      <el-button v-if="hasFilter" text size="small" @click="resetFilters">清空筛选</el-button>
    </div>

    <div class="category-row">
      <button
        class="chip"
        :class="{ active: !filters.category }"
        @click="pickCategory('')"
      >
        全部类别
      </button>
      <button
        v-for="item in categories"
        :key="item.name"
        class="chip"
        :class="{ active: filters.category === item.name }"
        @click="pickCategory(item.name)"
      >
        {{ item.name }}<em>{{ item.count }}</em>
      </button>
    </div>

    <p class="summary">
      {{ summary }}<span v-if="filters.keyword"> · 关键词「{{ filters.keyword }}」</span>
    </p>

    <div v-loading="loading" class="card-grid">
      <article
        v-for="item in items"
        :key="item.name"
        class="drug-card"
        :class="[`lv-${item.level}`, { 'is-open': drawerVisible && detailName === item.name }]"
        role="button"
        tabindex="0"
        :aria-label="`查看 ${item.name} 的知识卡`"
        @click="openDetail(item.name)"
        @keydown.enter.prevent="openDetail(item.name)"
        @keydown.space.prevent="openDetail(item.name)"
      >
        <img
          class="drug-thumb"
          :src="drugImage(item.ingredient)"
          :alt="`${item.name} 药品图片`"
          loading="lazy"
        />

        <div class="card-top">
          <h2>{{ item.name }}</h2>
          <el-tag v-if="item.criticality === 'L1'" size="small" type="danger" effect="light">
            关键药
          </el-tag>
        </div>
        <p class="card-meta">
          <span>{{ item.category || '未分类' }}</span>
          <span v-if="item.mealAdvice">· {{ item.mealAdvice }}</span>
        </p>

        <div class="mastery">
          <div class="mastery-bar">
            <i :style="{ width: barWidth(item.mastery), background: levelColor(item.level) }"></i>
          </div>
          <span class="mastery-text" :style="{ color: levelColor(item.level) }">
            {{ item.rated ? percent(item.mastery) : '未测评' }}
          </span>
        </div>

        <div class="card-foot">
          <span>相互作用 {{ item.interactionCount }}</span>
          <span v-if="item.cautionCount">特殊人群 {{ item.cautionCount }}</span>
          <span v-if="item.attempts">答 {{ item.attempts }} 题</span>
        </div>
      </article>
    </div>

    <div v-if="!loading && !items.length" class="empty">
      <template v-if="listError">
        <p>{{ listError }}</p>
        <el-button size="small" @click="reload">重试</el-button>
      </template>
      <template v-else-if="hasFilter">
        <p>没有符合条件的药品。换个关键词，或把筛选条件放宽。</p>
        <el-button size="small" @click="resetFilters">清空筛选</el-button>
      </template>
      <template v-else>
        <p>药品主数据里还没有可展示的药品，先在管理端「药品主数据」里维护。</p>
      </template>
    </div>

    <div v-if="pageCount > 1" class="pager">
      <el-pagination
        layout="prev, pager, next"
        :total="total"
        :page-size="size"
        :current-page="page"
        @current-change="changePage"
      />
    </div>

    <el-drawer v-model="drawerVisible" :size="drawerSize" :with-header="false">
      <div v-if="detailLoading" class="drawer-loading">加载中…</div>

      <div v-else-if="detailError" class="drawer-state">
        <p>{{ detailError }}</p>
        <div class="drawer-actions">
          <el-button size="small" :loading="detailLoading" @click="reloadDetail">重试</el-button>
          <el-button size="small" text @click="drawerVisible = false">关闭</el-button>
        </div>
      </div>

      <div v-else-if="detail" class="drawer-body">
        <div class="drawer-head">
          <img
            class="drawer-thumb"
            :src="drugImage(detail.drug.ingredient)"
            :alt="`${detail.drug.name} 药品图片`"
            loading="lazy"
          />
          <div>
            <h2>{{ detail.drug.name }}</h2>
            <p class="drawer-sub">
              {{ detail.drug.category || '未分类' }}
              <span v-if="detail.drug.latinName">· {{ detail.drug.latinName }}</span>
              <span v-if="detail.drug.dosageForm">· {{ detail.drug.dosageForm }}</span>
              <span v-if="detail.drug.criticality === 'L1'">· 关键药</span>
            </p>
          </div>
          <el-button text @click="drawerVisible = false">关闭</el-button>
        </div>

        <div class="mastery-block">
          <div class="mastery-block-head">
            <span>我的掌握度</span>
            <strong :style="{ color: levelColor(detail.mastery.level) }">
              {{ detail.mastery.score == null ? '未测评' : percent(detail.mastery.score) }}
            </strong>
          </div>
          <div class="mastery-bar big">
            <i
              :style="{
                width: barWidth(detail.mastery.score),
                background: levelColor(detail.mastery.level)
              }"
            ></i>
          </div>
          <p class="mastery-note">
            <template v-if="detail.mastery.attempts">
              答过 {{ detail.mastery.attempts }} 题，对 {{ detail.mastery.correct }} 题{{
                detail.mastery.lastAnswerAt ? `，上次 ${detail.mastery.lastAnswerAt}` : ''
              }}
            </template>
            <template v-else>还没测过这味药，图谱里显示为灰色。</template>
          </p>
        </div>

        <dl class="facts">
          <div><dt>常用剂量</dt><dd>{{ detail.drug.standardDose || '未记录' }}</dd></div>
          <div>
            <dt>日上限</dt>
            <dd>
              {{ detail.drug.maxDailyDose ? `${detail.drug.maxDailyDose}${detail.drug.doseUnit || ''}` : '未记录' }}
            </dd>
          </div>
          <div><dt>给药时机</dt><dd>{{ detail.drug.mealAdvice || '未记录' }}</dd></div>
          <div><dt>成分</dt><dd>{{ detail.drug.ingredient || '未记录' }}</dd></div>
          <div><dt>别名</dt><dd>{{ detail.drug.aliases || '—' }}</dd></div>
          <div><dt>ATC</dt><dd>{{ detail.drug.atcCode || '—' }}</dd></div>
        </dl>

        <div v-if="detail.drug.usageInstructions" class="section">
          <h3>用药使用说明</h3>
          <p class="usage-text">{{ detail.drug.usageInstructions }}</p>
        </div>

        <div v-if="detail.drug.summary" class="section">
          <h3>概述</h3>
          <p>{{ detail.drug.summary }}</p>
        </div>

        <template v-if="detail.drug.tcm">
          <div v-if="detail.drug.properties" class="section">
            <h3>性味归经</h3>
            <p>{{ detail.drug.properties }}</p>
          </div>
          <div v-if="detail.drug.tcmCategory" class="section">
            <h3>功效分类</h3>
            <p>{{ detail.drug.tcmCategory }}</p>
          </div>
        </template>

        <div v-if="hasIndications" class="section">
          <h3>{{ detail.drug.tcm ? '适用场景' : '适应证' }}</h3>
          <ul class="knowledge-list">
            <li v-for="(item, index) in detail.drug.indications" :key="index">{{ item }}</li>
          </ul>
        </div>

        <div v-if="detail.drug.usage" class="section">
          <h3>用法用量要点</h3>
          <p>{{ detail.drug.usage }}</p>
        </div>

        <div v-if="hasRisks" class="section">
          <h3>风险与禁忌</h3>
          <ul class="knowledge-list risk">
            <li v-for="(item, index) in detail.drug.risks" :key="index">{{ item }}</li>
          </ul>
          <p v-if="detail.drug.evidenceLevel" class="hint">
            证据等级 {{ detail.drug.evidenceLevel }}<span v-if="detail.drug.reviewedBy"> · 复核：{{ detail.drug.reviewedBy }}</span>
          </p>
        </div>

        <div v-if="cautionNotes.length" class="section">
          <h3>特殊人群</h3>
          <div v-for="note in cautionNotes" :key="note.label" class="caution-item">
            <span class="caution-label">{{ note.label }}</span>
            <span class="caution-text">{{ note.text }}</span>
          </div>
        </div>

        <div class="section">
          <h3>相互作用 <em>{{ detail.interactions.length }}</em></h3>
          <ul v-if="detail.interactions.length" class="interaction-list">
            <li v-for="item in detail.interactions" :key="item.name + item.detail">
              <div class="interaction-head">
                <button
                  v-if="item.inCatalog"
                  class="interaction-name as-link"
                  :title="`查看 ${item.name} 的知识卡`"
                  @click="openDetail(item.name)"
                >
                  {{ item.name }}
                </button>
                <span v-else class="interaction-name">{{ item.name }}</span>
                <el-tag size="small" :type="severityType(item.severity)" effect="light">
                  {{ severityLabel(item.severity) }}
                </el-tag>
                <span class="type-tag">{{ typeLabel(item.type) }}</span>
              </div>
              <p>{{ item.detail }}</p>
            </li>
          </ul>
          <p v-else class="empty-tip">现有规则里没有查到与这味药冲突的搭配。</p>
        </div>

        <div v-if="detail.related.length" class="section">
          <h3>
            同类药 <em>{{ detail.related.length }}</em>
            <span v-if="detail.relatedTotal > detail.related.length" class="hint">
              共 {{ detail.relatedTotal }} 味，先列该复习的
            </span>
          </h3>
          <div class="related-row">
            <button
              v-for="item in detail.related"
              :key="item.name"
              class="related-chip"
              :class="`lv-${item.level}`"
              @click="openDetail(item.name)"
            >
              {{ item.name }}
            </button>
          </div>
        </div>

        <p v-if="detail.drug.source" class="source-note">数据来源：{{ detail.drug.source }}</p>

        <div class="drawer-actions">
          <el-button type="primary" plain @click="focusInGraph(detail.drug.name)">
            在图谱中定位
          </el-button>
          <el-button @click="goQuiz">去测评</el-button>
        </div>
      </div>
    </el-drawer>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Search } from '@element-plus/icons-vue'
import { getDrugDetail, getDrugLibrary } from '../api/kg'

const route = useRoute()
const router = useRouter()

const loading = ref(false)
const listError = ref('')
const detailLoading = ref(false)
const detailError = ref('')
const drawerVisible = ref(false)
const items = ref([])
const categories = ref([])
const total = ref(0)
const pageCount = ref(1)
const page = ref(1)
const size = ref(12)
const summary = ref('')
const detail = ref(null)
const detailName = ref('')
/** 素材清单里的知识字段：适应证/适用场景、风险禁忌，可能为空 */
const hasIndications = computed(
  () => Array.isArray(detail.value?.drug?.indications) && detail.value.drug.indications.length > 0,
)
const hasRisks = computed(
  () => Array.isArray(detail.value?.drug?.risks) && detail.value.drug.risks.length > 0,
)
/** 药品图片静态清单：按 ingredient 建立映射，缺失或异常统一回落占位图 */
const PLACEHOLDER_IMAGE = '/drug-assets/images/placeholder.svg'
const drugImageMap = ref(new Map())

function drugImage(ingredient) {
  const key = String(ingredient || '').trim()
  const entry = key ? drugImageMap.value.get(key) : null
  return entry?.status === 'ok' && entry.image ? entry.image : PLACEHOLDER_IMAGE
}

async function loadDrugImages() {
  if (typeof fetch !== 'function') return
  try {
    const res = await fetch('/drug-assets/manifest.json', { cache: 'no-cache' })
    if (!res.ok) return
    const data = await res.json()
    const list = Array.isArray(data) ? data : data?.items
    if (!Array.isArray(list)) return
    const next = new Map()
    for (const item of list) {
      if (!item?.ingredient) continue
      next.set(String(item.ingredient).trim(), item)
    }
    drugImageMap.value = next
  } catch {
    // 静态清单缺失不影响知识库主流程，卡片与抽屉统一显示占位图
  }
}
/** 输入框里的字；只有回车/防抖后才写进 filters.keyword，避免每敲一下就发请求 */
const keywordInput = ref('')
const filters = reactive({ keyword: '', category: '', level: '', sort: 'mastery' })

const LEVELS = ['none', 'weak', 'fair', 'good']
const LEVEL_COLORS = {
  none: '#94a3b8',
  weak: '#dc2626',
  fair: '#d97706',
  good: '#0d9488'
}

// 抽屉宽度要跟窗口走：computed 里直接读 innerWidth 只会在初始化时求值一次
const viewportWidth = ref(typeof window === 'undefined' ? 1280 : window.innerWidth)
const drawerSize = computed(() => (viewportWidth.value < 720 ? '100%' : '480px'))

const hasFilter = computed(() => Boolean(filters.keyword || filters.category || filters.level))

const cautionNotes = computed(() => {
  if (!detail.value?.drug) return []
  const drug = detail.value.drug
  return [
    { label: '肾功能', text: drug.renalNote },
    { label: '肝功能', text: drug.hepaticNote },
    { label: '老年人', text: drug.elderlyNote }
  ].filter((item) => item.text)
})

const KEYWORD_DEBOUNCE = 350
let keywordTimer = null

// 请求序号：快速切筛选/连续点药时，只认最后一次请求的结果
let listSeq = 0
let detailSeq = 0
// 当前 URL 对应的筛选快照，用来识别「这次 query 变化是自己写进去的」
let lastQueryKey = ''

function levelColor(level) {
  return LEVEL_COLORS[level] || LEVEL_COLORS.none
}

function barWidth(value) {
  if (value === null || value === undefined) return '0%'
  const num = Number(value)
  if (!Number.isFinite(num)) return '0%'
  return `${Math.max(3, Math.round(num * 100))}%`
}

function percent(value) {
  const num = Number(value)
  if (!Number.isFinite(num)) return '—'
  return `${Math.round(num * 100)}%`
}

function severityLabel(severity) {
  if (severity === 'high') return '严重'
  if (severity === 'medium') return '注意'
  return '轻微'
}

function severityType(severity) {
  if (severity === 'high') return 'danger'
  if (severity === 'medium') return 'warning'
  return 'info'
}

function typeLabel(type) {
  if (type === 'OTHER') return '目录外药物/食物'
  return '药品'
}

function requestParams() {
  return {
    keyword: filters.keyword || undefined,
    category: filters.category || undefined,
    level: filters.level || undefined,
    sort: filters.sort,
    page: page.value,
    size: size.value
  }
}

async function load() {
  const seq = ++listSeq
  loading.value = true
  listError.value = ''
  try {
    const data = await getDrugLibrary(requestParams())
    if (seq !== listSeq) return
    items.value = data.items || []
    categories.value = data.categories || []
    total.value = data.total || 0
    pageCount.value = data.pageCount || Math.max(1, Math.ceil((data.total || 0) / size.value))
    // 页码以服务端收敛后的为准：删掉筛选后原来的第 3 页可能已经不存在了
    if (data.page && data.page !== page.value) page.value = data.page
    summary.value = data.summary || ''
  } catch (error) {
    if (seq !== listSeq) return
    items.value = []
    total.value = 0
    pageCount.value = 1
    summary.value = ''
    listError.value = error?.friendlyMessage || error?.message || '药品知识库加载失败'
    if (error?.businessError) ElMessage.error(listError.value)
  } finally {
    if (seq === listSeq) loading.value = false
  }
}

function applyFilter() {
  if (keywordTimer) {
    clearTimeout(keywordTimer)
    keywordTimer = null
  }
  filters.keyword = keywordInput.value.trim()
  page.value = 1
  syncQuery()
  load()
}

function pickCategory(name) {
  filters.category = name
  applyFilter()
}

function changePage(next) {
  page.value = next
  syncQuery()
  load()
}

function resetFilters() {
  keywordInput.value = ''
  filters.keyword = ''
  filters.category = ''
  filters.level = ''
  filters.sort = 'mastery'
  page.value = 1
  syncQuery()
  load()
}

function reload() {
  load()
}

async function openDetail(name) {
  const wanted = String(name || '').trim()
  if (!wanted) return
  const seq = ++detailSeq
  detailName.value = wanted
  drawerVisible.value = true
  detailLoading.value = true
  detailError.value = ''
  detail.value = null
  try {
    const data = await getDrugDetail(wanted)
    if (seq !== detailSeq) return
    // 业务失败时后端返回空 data，这里当失败处理，别让抽屉渲染成一片空白
    if (!data?.drug) {
      detailError.value = '没有拿到这味药的知识卡内容，可能已被从药品主数据里移除。'
      return
    }
    detail.value = data
  } catch (error) {
    if (seq !== detailSeq) return
    detailError.value = error?.friendlyMessage || error?.message || '药品知识卡加载失败'
    if (error?.businessError) ElMessage.error(detailError.value)
  } finally {
    if (seq === detailSeq) detailLoading.value = false
  }
}

function reloadDetail() {
  openDetail(detailName.value)
}

function focusInGraph(name) {
  drawerVisible.value = false
  router.push({ path: '/kg', query: { focus: `drug:${name}` } })
}

function goQuiz() {
  router.push('/kg/quiz')
}

/** 筛选条件写进 URL：刷新、收藏、从图谱跳回来都能还原到同一屏 */
function querySnapshot(query = {}) {
  return JSON.stringify({
    keyword: query.keyword ? String(query.keyword) : '',
    category: query.category ? String(query.category) : '',
    level: LEVELS.includes(String(query.level)) ? String(query.level) : '',
    sort: query.sort ? String(query.sort) : 'mastery',
    page: query.page ? String(query.page) : '1'
  })
}

function currentQuery() {
  const query = {}
  if (filters.keyword) query.keyword = filters.keyword
  if (filters.category) query.category = filters.category
  if (filters.level) query.level = filters.level
  if (filters.sort && filters.sort !== 'mastery') query.sort = filters.sort
  if (page.value > 1) query.page = String(page.value)
  return query
}

function syncQuery() {
  if (typeof router?.replace !== 'function') return
  const next = currentQuery()
  const nextKey = querySnapshot(next)
  if (nextKey === lastQueryKey) return
  lastQueryKey = nextKey
  Promise.resolve(router.replace({ path: route?.path || '/kg/drugs', query: next })).catch(() => {})
}

/** 从 URL 还原筛选；返回是否真的发生了变化，没变就不重复请求 */
function hydrateFromQuery(query = {}) {
  const keyword = query.keyword ? String(query.keyword) : ''
  const category = query.category ? String(query.category) : ''
  const level = LEVELS.includes(String(query.level)) ? String(query.level) : ''
  const sort = query.sort ? String(query.sort) : 'mastery'
  const pageNo = Math.max(1, Number.parseInt(query.page, 10) || 1)
  const changed = keyword !== filters.keyword || category !== filters.category
    || level !== filters.level || sort !== filters.sort || pageNo !== page.value
  filters.keyword = keyword
  keywordInput.value = keyword
  filters.category = category
  filters.level = level
  filters.sort = sort
  page.value = pageNo
  lastQueryKey = querySnapshot({ keyword, category, level, sort, page: String(pageNo) })
  return changed
}

watch(keywordInput, (value) => {
  if (value.trim() === filters.keyword) return
  if (keywordTimer) clearTimeout(keywordTimer)
  keywordTimer = setTimeout(applyFilter, KEYWORD_DEBOUNCE)
})

watch(
  () => route?.query,
  (query) => {
    if (!query || querySnapshot(query) === lastQueryKey) return
    const changed = hydrateFromQuery(query)
    if (changed) load()
    const drug = query.drug
    if (drug && String(drug) !== detailName.value) openDetail(String(drug))
  }
)

function onResize() {
  viewportWidth.value = window.innerWidth
}

onMounted(() => {
  hydrateFromQuery(route?.query || {})
  loadDrugImages()
  load()
  const drug = route?.query?.drug
  if (drug) openDetail(String(drug))
  window.addEventListener('resize', onResize)
})

onBeforeUnmount(() => {
  if (keywordTimer) clearTimeout(keywordTimer)
  window.removeEventListener('resize', onResize)
})
</script>

<style scoped>
.lib-page {
  padding: 20px 24px 40px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.lib-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.lib-head h1 {
  margin: 0 0 6px;
  font-size: 22px;
  color: #0f172a;
}

.lib-head p {
  margin: 0;
  max-width: 760px;
  font-size: 13px;
  line-height: 1.7;
  color: #64748b;
}

.head-actions {
  display: flex;
  gap: 8px;
  flex: none;
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.search {
  width: 360px;
}

.sort {
  width: 170px;
}

.category-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.chip {
  border: 1px solid #e2e8f0;
  background: #ffffff;
  color: #475569;
  border-radius: 999px;
  padding: 5px 12px;
  font-size: 12.5px;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  transition: all 0.15s;
}

.chip em {
  font-style: normal;
  color: #94a3b8;
  font-size: 11px;
}

.chip:hover {
  border-color: #99f6e4;
  color: #0d9488;
}

.chip.active {
  background: #0d9488;
  border-color: #0d9488;
  color: #ffffff;
}

.chip.active em {
  color: rgba(255, 255, 255, 0.75);
}

.summary {
  margin: 0;
  font-size: 12.5px;
  color: #94a3b8;
}

.card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
  gap: 12px;
  min-height: 120px;
}

.drug-card {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-left: 3px solid #e2e8f0;
  border-radius: 14px;
  padding: 14px 16px;
  cursor: pointer;
  transition: box-shadow 0.18s, transform 0.18s, border-color 0.18s;
}

.drug-card:hover,
.drug-card:focus-visible {
  box-shadow: 0 8px 22px rgba(15, 23, 42, 0.07);
  transform: translateY(-1px);
  outline: none;
}

.drug-card:focus-visible {
  border-color: #5eead4;
  box-shadow: 0 0 0 3px rgba(13, 148, 136, 0.16);
}

.drug-card.is-open {
  border-color: #99f6e4;
  background: #f6fefc;
}

.drug-card.lv-weak {
  border-left-color: #dc2626;
}

.drug-card.lv-fair {
  border-left-color: #d97706;
}

.drug-card.lv-good {
  border-left-color: #0d9488;
}

.drug-thumb {
  width: 100%;
  height: 120px;
  object-fit: cover;
  border-radius: 14px;
  background: #f1f5f9;
  display: block;
  margin-bottom: 12px;
}

.card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.card-top h2 {
  margin: 0;
  font-size: 15px;
  color: #0f172a;
}

.card-meta {
  margin: 4px 0 10px;
  font-size: 12px;
  color: #94a3b8;
  display: flex;
  gap: 4px;
}

.mastery {
  display: flex;
  align-items: center;
  gap: 8px;
}

.mastery-bar {
  flex: 1;
  height: 6px;
  border-radius: 999px;
  background: #f1f5f9;
  overflow: hidden;
}

.mastery-bar.big {
  height: 8px;
}

.mastery-bar i {
  display: block;
  height: 100%;
  border-radius: 999px;
  transition: width 0.3s;
}

.mastery-text {
  font-size: 12px;
  flex: none;
}

.card-foot {
  margin-top: 10px;
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 11.5px;
  color: #94a3b8;
}

.empty {
  margin: 20px 0;
  text-align: center;
  font-size: 13px;
  color: #94a3b8;
}

.empty p {
  margin: 0 0 10px;
}

.pager {
  display: flex;
  justify-content: flex-end;
}

.drawer-body {
  padding: 20px 22px 32px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.drawer-loading {
  padding: 40px;
  text-align: center;
  color: #94a3b8;
  font-size: 13px;
}

.drawer-state {
  padding: 32px 22px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  font-size: 13px;
  color: #64748b;
}

.drawer-state p {
  margin: 0;
  line-height: 1.7;
}

.drawer-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.drawer-thumb {
  width: 64px;
  height: 64px;
  flex: none;
  border-radius: 12px;
  object-fit: cover;
  background: #f8fafc;
  border: 1px solid #eef2f6;
}

.drawer-head h2 {
  margin: 0 0 4px;
  font-size: 20px;
  color: #0f172a;
}

.drawer-sub {
  margin: 0;
  font-size: 12.5px;
  color: #64748b;
}

.mastery-block {
  background: #f8fafc;
  border-radius: 12px;
  padding: 12px 14px;
}

.mastery-block-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  color: #64748b;
  margin-bottom: 8px;
}

.mastery-block-head strong {
  font-size: 18px;
}

.mastery-note {
  margin: 8px 0 0;
  font-size: 12px;
  color: #94a3b8;
}

.facts {
  margin: 0;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 16px;
}

.facts div {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.facts dt {
  font-size: 11.5px;
  color: #94a3b8;
}

.facts dd {
  margin: 0;
  font-size: 13px;
  color: #0f172a;
  word-break: break-all;
}

.section h3 {
  margin: 0 0 8px;
  font-size: 13.5px;
  color: #0f172a;
}

.section h3 em {
  font-style: normal;
  font-size: 12px;
  color: #94a3b8;
  margin-left: 4px;
}

.section h3 .hint {
  font-size: 11.5px;
  color: #b45309;
  background: #fffbeb;
  border-radius: 6px;
  padding: 1px 6px;
  margin-left: 6px;
}

.caution-item {
  display: flex;
  gap: 8px;
  font-size: 12.5px;
  padding: 7px 0;
  border-bottom: 1px dashed #eef2f6;
}

.caution-label {
  flex: none;
  color: #b45309;
  background: #fffbeb;
  border-radius: 6px;
  padding: 1px 6px;
  height: 20px;
  line-height: 18px;
  font-size: 11.5px;
}

.caution-text {
  color: #334155;
  line-height: 1.6;
}

.usage-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: #334155;
  white-space: pre-line;
}

.knowledge-list {
  margin: 0;
  padding-left: 18px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 13px;
  line-height: 1.7;
  color: #334155;
}

.knowledge-list.risk li::marker {
  color: #ef4444;
}

.interaction-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.interaction-list li {
  border: 1px solid #f1f5f9;
  border-radius: 10px;
  padding: 10px 12px;
}

.interaction-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}

.interaction-name {
  font-size: 13px;
  color: #0f172a;
}

.interaction-name.as-link {
  border: none;
  background: none;
  padding: 0;
  font-family: inherit;
  color: #0d9488;
  cursor: pointer;
  border-bottom: 1px dashed rgba(13, 148, 136, 0.45);
}

.interaction-name.as-link:hover {
  color: #0f766e;
}

.type-tag {
  font-size: 11px;
  color: #94a3b8;
}

.interaction-list p {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: #475569;
}

.related-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.related-chip {
  border: 1px solid #e2e8f0;
  background: #ffffff;
  border-radius: 999px;
  padding: 4px 12px;
  font-size: 12px;
  color: #334155;
  cursor: pointer;
}

.related-chip.lv-weak {
  border-color: #fecaca;
  color: #b91c1c;
}

.related-chip.lv-fair {
  border-color: #fde68a;
  color: #b45309;
}

.related-chip.lv-good {
  border-color: #99f6e4;
  color: #0f766e;
}

.source-note {
  margin: 0;
  font-size: 11.5px;
  color: #b6c2d1;
}

.drawer-actions {
  display: flex;
  gap: 10px;
  padding-top: 6px;
}

.empty-tip {
  margin: 0;
  font-size: 12.5px;
  color: #94a3b8;
}

@media (max-width: 900px) {
  .lib-head {
    flex-direction: column;
  }

  .search {
    width: 100%;
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 阅读型页面：先立标题层级，再收卡片间距，标签与目录一律走浅底 */
.lib-head h1 {
  font-size: 26px;
  font-weight: 750;
  letter-spacing: -0.02em;
  color: var(--app-ink, #082521);
  margin-bottom: 8px;
}

.lib-head p {
  font-size: 13px;
  line-height: 1.85;
  color: var(--app-text-sub, #4d605b);
}

.category-row {
  gap: 9px;
}

.chip {
  padding: 6px 14px;
  border-color: var(--app-border, rgba(16, 39, 36, 0.09));
  background: var(--app-surface, #fffdf8);
  color: var(--app-text-sub, #4d605b);
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.03);
  transition: color var(--app-transition, 0.24s ease),
    border-color var(--app-transition, 0.24s ease),
    background var(--app-transition, 0.24s ease),
    transform var(--app-transition, 0.24s ease);
}

.chip em {
  color: var(--app-text-muted, #8a9a94);
  font-variant-numeric: tabular-nums;
}

.chip:hover {
  border-color: rgba(15, 118, 110, 0.28);
  background: var(--app-primary-soft, #e9f4f1);
  color: var(--app-primary, #0f766e);
  transform: translateY(-1px);
}

.chip.active {
  background: var(--app-primary, #0f766e);
  border-color: var(--app-primary, #0f766e);
  box-shadow: 0 8px 18px -12px rgba(15, 118, 110, 0.85);
}

.summary {
  font-size: 11.5px;
  letter-spacing: 0.02em;
  color: var(--app-text-muted, #8a9a94);
}

.card-grid {
  gap: 14px;
}

.drug-card {
  padding: 18px 20px;
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-left: 3px solid var(--app-border-strong, rgba(16, 39, 36, 0.16));
  border-radius: var(--app-radius-lg, 22px);
  background: var(--app-surface, #fffdf8);
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.04), 0 16px 32px -26px rgba(10, 47, 43, 0.34);
  transition: transform var(--app-transition, 0.24s ease),
    box-shadow var(--app-transition, 0.24s ease),
    border-color var(--app-transition, 0.24s ease),
    background var(--app-transition, 0.24s ease);
}

.drug-card:hover,
.drug-card:focus-visible {
  transform: translateY(-3px);
  box-shadow: 0 2px 4px rgba(10, 47, 43, 0.04), 0 26px 50px -32px rgba(10, 47, 43, 0.42);
  outline: none;
}

.drug-card:focus-visible {
  box-shadow: 0 0 0 3px rgba(15, 118, 110, 0.14),
    0 26px 50px -32px rgba(10, 47, 43, 0.42);
}

.drug-card.is-open {
  border-color: rgba(15, 118, 110, 0.28);
  background: var(--app-primary-soft, #e9f4f1);
}

.drug-card.lv-weak {
  border-left-color: var(--app-danger, #d95563);
}

.drug-card.lv-fair {
  border-left-color: var(--app-accent, #d99a4e);
}

.drug-card.lv-good {
  border-left-color: var(--app-primary, #0f766e);
}

.card-top h2 {
  font-size: 16px;
  font-weight: 720;
  line-height: 1.4;
  letter-spacing: -0.01em;
  color: var(--app-text, #102724);
}

.drug-thumb {
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-surface-2, #faf7ef);
}

.card-meta {
  margin: 6px 0 12px;
  font-size: 11.5px;
  color: var(--app-text-muted, #8a9a94);
}

.mastery-bar {
  background: var(--app-surface-2, #faf7ef);
  box-shadow: inset 0 0 0 1px rgba(16, 39, 36, 0.06);
}

.mastery-text {
  font-size: 11.5px;
  font-weight: 650;
  font-variant-numeric: tabular-nums;
}

.card-foot {
  margin-top: 12px;
  padding-top: 10px;
  gap: 12px;
  border-top: 1px dashed var(--app-border, rgba(16, 39, 36, 0.09));
  font-size: 11px;
  letter-spacing: 0.02em;
}

.drawer-body {
  gap: 18px;
}

.drawer-head h2 {
  font-size: 21px;
  font-weight: 750;
  letter-spacing: -0.02em;
  color: var(--app-ink, #082521);
}

.drawer-sub {
  font-size: 12px;
  line-height: 1.6;
  color: var(--app-text-muted, #8a9a94);
}

.drawer-thumb {
  background: var(--app-surface-2, #faf7ef);
  border-color: var(--app-border, rgba(16, 39, 36, 0.09));
}

.mastery-block {
  padding: 14px 16px;
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-surface-2, #faf7ef);
}

.mastery-block-head strong {
  font-size: 20px;
  font-weight: 750;
  font-variant-numeric: tabular-nums;
}

.mastery-note {
  font-size: 11.5px;
  line-height: 1.7;
}

.facts {
  gap: 12px 18px;
}

.facts dt {
  font-size: 11px;
  letter-spacing: 0.04em;
}

.facts dd {
  font-size: 13px;
  line-height: 1.75;
  color: var(--app-text, #102724);
}

.section h3 {
  font-size: 15px;
  font-weight: 720;
  letter-spacing: -0.01em;
  color: var(--app-ink, #082521);
}

.section h3 .hint {
  background: var(--app-accent-soft, #fbf2e4);
  color: #8a5a1e;
}

.caution-item {
  padding: 9px 0;
  border-bottom: 1px dashed var(--app-border, rgba(16, 39, 36, 0.09));
}

.caution-label {
  background: var(--app-accent-soft, #fbf2e4);
  color: #8a5a1e;
  border-radius: 7px;
  font-weight: 600;
}

.caution-text {
  line-height: 1.8;
  color: var(--app-text-sub, #4d605b);
}

.interaction-list li {
  padding: 12px 14px;
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-surface-2, #faf7ef);
}

.interaction-name {
  font-weight: 650;
}

.interaction-list p {
  font-size: 12.5px;
  line-height: 1.85;
  color: var(--app-text-sub, #4d605b);
}

.related-chip {
  padding: 5px 13px;
  border-color: var(--app-border, rgba(16, 39, 36, 0.09));
  background: var(--app-surface, #fffdf8);
}

.source-note {
  color: var(--app-text-muted, #8a9a94);
  letter-spacing: 0.02em;
}

@media (max-width: 640px) {
  .lib-head h1 {
    font-size: 22px;
  }

  .drug-card {
    padding: 16px;
  }
}
</style>

<template>
  <section class="kg-page">
    <header class="kg-head">
      <div>
        <h1>用药知识图谱</h1>
        <p>
          节点颜色是你在这味药上的掌握度，连线是「属于哪类 / 什么时候吃 / 哪类人慎用 / 和谁同服有风险」。
          图谱与题目都由药品主数据现算，药品改了图就跟着改。
        </p>
      </div>
      <div class="head-actions">
        <el-button type="primary" plain @click="goQuiz">去测评</el-button>
        <el-button :loading="loading" @click="reloadAll">刷新</el-button>
      </div>
    </header>

    <el-alert
      v-if="loadError"
      class="kg-error"
      type="warning"
      :title="loadError"
      description="图谱与画像是从药品主数据和测评记录现算的，取不到数据时这里不会显示任何统计数字。"
      :closable="false"
      show-icon
    />

    <div class="kg-stats">
      <div class="stat ring-stat">
        <div class="ring" :style="{ background: ringBackground }">
          <div class="ring-inner">
            <strong>{{ percent(stats.avgMastery) }}</strong>
            <span>平均掌握</span>
          </div>
        </div>
        <div class="ring-side">
          <span class="stat-label">已掌握药品</span>
          <strong class="side-value">{{ masteredCount }}<em>/ {{ drugTotal }}</em></strong>
          <span class="stat-hint">按 ≥70% 计</span>
        </div>
      </div>
      <div class="stat">
        <span class="stat-label">图谱规模</span>
        <strong>{{ stats.drugCount ?? 0 }}</strong>
        <em>共 {{ stats.nodeCount ?? 0 }} 个节点 / {{ stats.edgeCount ?? 0 }} 条关系</em>
      </div>
      <div class="stat">
        <span class="stat-label">已测评药品</span>
        <strong>{{ stats.ratedDrugCount ?? 0 }}</strong>
        <em>覆盖率 {{ percent(coverage.rate) }}</em>
      </div>
      <div class="stat">
        <span class="stat-label">近 30 天正确率</span>
        <strong>{{ summary.hasData ? percent(summary.accuracy) : '—' }}</strong>
        <em>{{ summary.hasData ? `已答 ${summary.answerCount} 题` : '还没有测评记录' }}</em>
      </div>
    </div>

    <div class="kg-main">
      <div class="kg-card graph-card">
        <div class="card-head">
          <h2>知识图谱</h2>
          <div class="graph-tools">
            <div class="search-box">
              <el-input
                v-model="searchText"
                size="small"
                placeholder="搜药名 / 类别 / 时机"
                :prefix-icon="Search"
                clearable
                @focus="searchOpen = true"
                @blur="closeSearchSoon"
                @keyup.enter="pickFirstMatch"
              />
              <div v-if="searchOpen && searchText.trim()" class="search-dropdown">
                <button
                  v-for="item in searchMatches"
                  :key="item.key"
                  class="search-item"
                  @click="pickNode(item.key)"
                >
                  <span class="search-label">{{ item.label }}</span>
                  <span class="search-type">{{ typeLabel(item.type) }}</span>
                  <span class="search-level" :style="{ color: levelColor(item.level) }">
                    {{ item.mastery == null ? '未测评' : item.rated ? percent(item.mastery) : `推断 ${percent(item.mastery)}` }}
                  </span>
                </button>
                <p v-if="!searchMatches.length" class="search-empty">图中没有匹配的节点</p>
              </div>
            </div>
            <div class="graph-view" role="group" aria-label="图谱视图控制">
              <button
                type="button"
                class="view-btn"
                title="放大图谱"
                aria-label="放大图谱"
                @click="zoomGraph(1.2)"
              >
                ＋
              </button>
              <button
                type="button"
                class="view-btn"
                title="缩小图谱"
                aria-label="缩小图谱"
                @click="zoomGraph(1 / 1.2)"
              >
                －
              </button>
              <button
                type="button"
                class="view-btn is-text"
                title="复位缩放与筛选"
                aria-label="复位图谱"
                @click="resetGraphView"
              >
                复位
              </button>
            </div>
            <div class="legend">
              <span v-for="item in legend" :key="item.level" class="legend-item">
                <i :style="{ background: levelColor(item.level) }"></i>{{ item.label }}
              </span>
            </div>
          </div>
        </div>
        <div class="type-filter">
          <span class="type-filter-label">只看节点</span>
          <button
            v-for="item in typeFilters"
            :key="item.type"
            type="button"
            class="type-chip"
            :class="{ active: activeTypeFilter === item.type }"
            :aria-pressed="activeTypeFilter === item.type"
            @click="toggleTypeFilter(item.type)"
          >
            {{ item.label }}
          </button>
          <span class="type-filter-tip">双击药品节点可查看知识卡</span>
        </div>
        <div class="graph-wrap">
          <div ref="graphRef" class="graph-canvas"></div>

          <transition name="panel">
            <div v-if="selectedNode" class="node-panel">
              <div class="node-panel-head">
                <span class="node-type">{{ typeLabel(selectedNode.type) }}</span>
                <button class="node-close" @click="clearSelection">✕</button>
              </div>
              <h3>{{ selectedNode.label }}</h3>
              <p class="node-detail">{{ selectedNode.detail || '暂无补充说明' }}</p>

              <div v-if="selectedNode.type === 'DRUG'" class="node-mastery">
                <div class="node-mastery-head">
                  <span>我的掌握度</span>
                  <b :style="{ color: levelColor(selectedNode.level) }">
                    {{
                      selectedNode.mastery == null
                        ? '未测评'
                        : selectedNode.rated
                          ? percent(selectedNode.mastery)
                          : `推断 ${percent(selectedNode.mastery)}`
                    }}
                  </b>
                </div>
                <div class="bar">
                  <i
                    :style="{
                      width: barWidth(selectedNode.mastery),
                      background: levelColor(selectedNode.level)
                    }"
                  ></i>
                </div>
                <p v-if="selectedNode.mastery != null && !selectedNode.rated" class="infer-note">
                  这味药还没直接测过，颜色来自相邻节点的平均掌握度。
                </p>
              </div>

              <div v-for="group in relationGroups" :key="group.title" class="node-group">
                <h4>{{ group.title }} <em>{{ group.items.length }}</em></h4>
                <div class="node-tags">
                  <button
                    v-for="item in group.items"
                    :key="item.key"
                    class="node-tag"
                    :class="{ danger: group.danger }"
                    @click="selectNode(item.key)"
                  >
                    {{ item.label }}
                  </button>
                </div>
              </div>

              <el-button
                v-if="selectedNode.type === 'DRUG'"
                class="node-action"
                size="small"
                plain
                @click="openLibrary(selectedNode.label)"
              >
                查看这味药的知识卡
              </el-button>
            </div>
          </transition>
        </div>
        <p v-if="!graphNodes.length" class="empty-tip">暂无图谱数据：请确认药品主数据表 drug 已初始化。</p>
      </div>

      <div class="kg-card side-card">
        <div class="card-head">
          <h2>掌握度画像</h2>
          <span class="side-hint">近 30 天</span>
        </div>
        <p class="summary">{{ summary.text || '加载中…' }}</p>
        <div ref="radarRef" class="radar-canvas"></div>

        <div class="dimension-row">
          <button
            v-for="item in radar"
            :key="item.dimension"
            class="dimension-chip"
            :class="{ active: selectedDimension === item.dimension }"
            @click="toggleDimension(item.dimension)"
          >
            <span>{{ item.label }}</span>
            <em>{{ item.accuracy == null ? '未答' : percent(item.accuracy) }}</em>
          </button>
        </div>
        <div v-if="activeDimension" class="dimension-detail">
          <p>{{ dimensionAdvice(activeDimension) }}</p>
        </div>

        <h3 class="trend-title">近 14 天答题趋势</h3>
        <div ref="trendRef" class="trend-canvas"></div>

        <div class="weak">
          <h3>优先复习</h3>
          <ul v-if="weak.length">
            <li v-for="item in weak" :key="item.nodeKey" @click="selectNode(item.nodeKey)">
              <span class="weak-name">{{ item.label }}</span>
              <el-tag size="small" :type="tagType(item.level)" effect="light">
                {{ percent(item.mastery) }}
              </el-tag>
              <em>答 {{ item.attempts }} 次 / 对 {{ item.correct }} 次</em>
              <span class="weak-go">定位</span>
            </li>
          </ul>
          <p v-else class="empty-tip">还没有测评记录，做完一轮题这里会列出最该复习的药。</p>
        </div>
      </div>
    </div>

    <div class="kg-card quiz-entry">
      <div>
        <h2>用药知识测评</h2>
        <p>
          每轮 8 道题，覆盖药理类别、给药时机、特殊人群、药物相互作用四个维度。
          答完立刻出解析，并把这味药的掌握度按遗忘曲线更新。
        </p>
      </div>
      <div class="quiz-entry-actions">
        <span v-if="coverage.ratedDrugCount !== undefined" class="quiz-entry-meta">
          已测评 {{ coverage.ratedDrugCount }} / {{ coverage.drugCount ?? 0 }} 味药
        </span>
        <el-button type="primary" @click="goQuiz">开始测评</el-button>
        <el-button @click="goLibrary">浏览知识库</el-button>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Search } from '@element-plus/icons-vue'
import echarts from '../utils/echarts'
import { getKnowledgeGraph, getKnowledgePortrait } from '../api/kg'

const route = useRoute()
const router = useRouter()

const loading = ref(false)
const graphNodes = ref([])
const graphEdges = ref([])
const stats = ref({})
const legend = ref([])
const portrait = ref({})
// 取数失败要在页面上说出来：以前失败会静默渲染成一屏 0
const loadError = ref('')
const searchText = ref('')
const searchOpen = ref(false)
const selectedKey = ref('')
const selectedDimension = ref('')
const activeTypeFilter = ref('')
const zoomLevel = ref(1)

const graphRef = ref(null)
const radarRef = ref(null)
const trendRef = ref(null)
let graphChart = null
let radarChart = null
let trendChart = null

const LEVEL_COLORS = {
  none: '#94a3b8',
  weak: '#dc2626',
  fair: '#d97706',
  good: '#0d9488'
}

const TYPE_LABELS = {
  DRUG: '药品',
  CATEGORY: '药理类别',
  TIMING: '给药时机',
  CAUTION: '特殊人群',
  OTHER: '目录外药物/食物'
}

const RELATION_TITLES = {
  BELONGS_TO: '所属类别',
  TAKE_AT: '给药时机',
  CAUTION: '慎用提示',
  INTERACTS: '相互作用'
}

const TYPE_ORDER = ['DRUG', 'CATEGORY', 'TIMING', 'CAUTION', 'OTHER']

const summary = computed(() => portrait.value.summary || {})
const coverage = computed(() => portrait.value.coverage || {})
const weak = computed(() => portrait.value.weak || [])
const radar = computed(() => portrait.value.radar || [])
const typeFilters = computed(() =>
  TYPE_ORDER
    .filter((type) => graphNodes.value.some((node) => node.type === type))
    .map((type) => ({ type, label: TYPE_LABELS[type] }))
)

const drugNodes = computed(() => graphNodes.value.filter((node) => node.type === 'DRUG'))
const ratedDrugNodes = computed(() => drugNodes.value.filter((node) => node.rated))
const drugTotal = computed(() => drugNodes.value.length)
const masteredCount = computed(
  () => ratedDrugNodes.value.filter((node) => node.level === 'good').length
)
const averageMastery = computed(() => {
  const scored = ratedDrugNodes.value.filter(
    (node) => node.mastery !== null && node.mastery !== undefined
  )
  if (!scored.length) return null
  return scored.reduce((sum, node) => sum + Number(node.mastery), 0) / scored.length
})
const ringBackground = computed(() => {
  const value = averageMastery.value == null ? 0 : Math.round(averageMastery.value * 100)
  return `conic-gradient(#0d9488 ${value}%, #f1f5f9 ${value}% 100%)`
})

const selectedNode = computed(
  () => graphNodes.value.find((node) => node.key === selectedKey.value) || null
)
const activeDimension = computed(
  () => radar.value.find((item) => item.dimension === selectedDimension.value) || null
)
const searchMatches = computed(() => {
  const keyword = searchText.value.trim().toLowerCase()
  if (!keyword) return []
  return graphNodes.value
    .filter((node) => {
      const haystack = `${node.label} ${node.detail || ''}`.toLowerCase()
      return haystack.includes(keyword)
    })
    .sort((a, b) => {
      const aExact = a.label.toLowerCase().startsWith(keyword) ? 0 : 1
      const bExact = b.label.toLowerCase().startsWith(keyword) ? 0 : 1
      return aExact - bExact
    })
    .slice(0, 8)
})

const relationGroups = computed(() => {
  if (!selectedNode.value) return []
  const groups = new Map()
  for (const edge of graphEdges.value) {
    let otherKey = null
    if (edge.source === selectedKey.value) otherKey = edge.target
    else if (edge.target === selectedKey.value) otherKey = edge.source
    if (!otherKey) continue
    const other = graphNodes.value.find((node) => node.key === otherKey)
    if (!other) continue
    const title = RELATION_TITLES[edge.relation] || edge.relation
    if (!groups.has(title)) {
      groups.set(title, { title, danger: edge.relation === 'INTERACTS', items: [] })
    }
    const group = groups.get(title)
    if (!group.items.some((item) => item.key === otherKey)) {
      group.items.push({ key: otherKey, label: other.label })
    }
  }
  return [...groups.values()]
})

function levelColor(level) {
  return LEVEL_COLORS[level] || LEVEL_COLORS.none
}

function typeLabel(type) {
  return TYPE_LABELS[type] || type
}

function tagType(level) {
  if (level === 'weak') return 'danger'
  if (level === 'fair') return 'warning'
  return 'success'
}

function percent(value) {
  if (value === null || value === undefined) return '—'
  return `${Math.round(Number(value) * 100)}%`
}

function barWidth(value) {
  if (value === null || value === undefined) return '0%'
  return `${Math.max(3, Math.round(Number(value) * 100))}%`
}

function dimensionAdvice(item) {
  if (!item) return ''
  if (!item.attempts) {
    return `「${item.label}」这一类还没有答过题，做一轮测评后会显示正确率。`
  }
  const accuracy = item.accuracy == null ? 0 : item.accuracy
  const tone = accuracy < 0.6
    ? '这一类错得较多，建议先把相关知识卡看一遍再测。'
    : accuracy < 0.85
      ? '基本能答对，个别药还要留意。'
      : '这一类掌握得比较稳。'
  return `「${item.label}」答了 ${item.attempts} 题、对 ${item.correct} 题，正确率 ${percent(accuracy)}。${tone}`
}

async function loadGraph() {
  try {
    const data = await getKnowledgeGraph(40)
    graphNodes.value = data.nodes || []
    graphEdges.value = data.edges || []
    stats.value = data.stats || {}
    legend.value = data.legend || []
    if (
      activeTypeFilter.value &&
      !graphNodes.value.some((node) => node.type === activeTypeFilter.value)
    ) {
      activeTypeFilter.value = ''
    }
    loadError.value = ''
  } catch (error) {
    loadError.value = error?.friendlyMessage || error?.message || '知识图谱加载失败'
    graphNodes.value = []
    graphEdges.value = []
    stats.value = {}
    return
  }
  await nextTick()
  renderGraph()
}

async function loadPortrait() {
  try {
    portrait.value = await getKnowledgePortrait()
  } catch (error) {
    loadError.value = loadError.value || error?.friendlyMessage || error?.message || '掌握度画像加载失败'
    portrait.value = {}
    return
  }
  await nextTick()
  renderRadar()
  renderTrend()
}

function selectNode(key) {
  if (!key) return
  const target = graphNodes.value.find((node) => node.key === key)
  // 被类型筛选隐藏的节点没法高亮，先放开筛选再定位
  if (target && activeTypeFilter.value && target.type !== activeTypeFilter.value) {
    activeTypeFilter.value = ''
    applyTypeFilter()
  }
  selectedKey.value = key
  searchOpen.value = false
  if (!graphChart) return
  graphChart.dispatchAction({ type: 'downplay', seriesIndex: 0 })
  graphChart.dispatchAction({ type: 'highlight', seriesIndex: 0, name: key })
  graphChart.dispatchAction({ type: 'showTip', seriesIndex: 0, name: key })
}

function applyTypeFilter() {
  if (!graphChart) return
  const names = TYPE_ORDER.map((type) => TYPE_LABELS[type])
  if (!activeTypeFilter.value) {
    graphChart.dispatchAction({ type: 'legendAllSelect' })
    return
  }
  const targetName = TYPE_LABELS[activeTypeFilter.value]
  names.forEach((name) => {
    graphChart.dispatchAction({
      type: name === targetName ? 'legendSelect' : 'legendUnSelect',
      name
    })
  })
}

function toggleTypeFilter(type) {
  activeTypeFilter.value = activeTypeFilter.value === type ? '' : type
  applyTypeFilter()
}

function zoomGraph(factor) {
  if (!graphChart || !graphNodes.value.length) return
  zoomLevel.value = Math.min(3, Math.max(0.4, Math.round(zoomLevel.value * factor * 100) / 100))
  graphChart.setOption({ series: [{ id: 'kg-graph', zoom: zoomLevel.value }] })
}

function resetGraphView() {
  zoomLevel.value = 1
  activeTypeFilter.value = ''
  renderGraph()
}

function clearSelection() {
  selectedKey.value = ''
  graphChart?.dispatchAction({ type: 'downplay', seriesIndex: 0 })
}

function pickNode(key) {
  const node = graphNodes.value.find((item) => item.key === key)
  selectNode(key)
  searchText.value = node ? node.label : ''
}

function pickFirstMatch() {
  if (searchMatches.value.length) {
    pickNode(searchMatches.value[0].key)
  }
}

function closeSearchSoon() {
  window.setTimeout(() => {
    searchOpen.value = false
  }, 160)
}

function toggleDimension(dimension) {
  selectedDimension.value = selectedDimension.value === dimension ? '' : dimension
  renderRadar()
}

function renderGraph() {
  if (!graphRef.value) return
  if (!graphChart) {
    graphChart = echarts.init(graphRef.value)
    graphChart.on('click', (params) => {
      if (params.dataType === 'node') {
        selectNode(params.name)
      }
    })
    graphChart.on('dblclick', (params) => {
      if (params.dataType === 'node') {
        openNodeLibrary(params.name)
      }
    })
  }
  const categories = TYPE_ORDER.map((type) => ({ name: TYPE_LABELS[type] }))
  const data = graphNodes.value.map((node) => ({
    name: node.key,
    value: node.label,
    category: Math.max(0, TYPE_ORDER.indexOf(node.type)),
    symbolSize: node.type === 'DRUG'
      ? (node.key === selectedKey.value ? 26 : 10 + Math.min(18, node.weight * 2))
      : 8 + Math.min(10, node.weight),
    itemStyle: {
      color: node.type === 'DRUG' ? levelColor(node.level) : '#94a3b8',
      borderColor: node.key === selectedKey.value ? '#0d9488' : '#ffffff',
      borderWidth: node.key === selectedKey.value ? 3 : 1.5
    }
  }))
  const links = graphEdges.value.map((edge) => ({
    source: edge.source,
    target: edge.target,
    value: edge.detail || edge.relation,
    lineStyle: {
      color: edge.relation === 'INTERACTS'
        ? (edge.weight >= 3 ? 'rgba(220,38,38,0.55)' : 'rgba(245,158,11,0.5)')
        : 'rgba(148,163,184,0.35)',
      width: edge.relation === 'INTERACTS' ? 1.6 : 1,
      curveness: 0.08
    }
  }))

  // notMerge：刷新时整份替换，避免旧节点残留在图上
  graphChart.setOption({
    backgroundColor: 'transparent',
    tooltip: {
      formatter: (params) => {
        if (params.dataType === 'edge') {
          return params.data.value || ''
        }
        const node = graphNodes.value.find((item) => item.key === params.name)
        if (!node) return params.name
        const mastery = node.mastery === null || node.mastery === undefined
          ? '未测评'
          : `掌握度 ${Math.round(node.mastery * 100)}%`
        return `<b>${node.label}</b><br/>${node.detail || ''}<br/>${mastery}`
      }
    },
    legend: [{ data: categories.map((item) => item.name), bottom: 0, itemWidth: 10, itemHeight: 10 }],
    series: [
      {
        id: 'kg-graph',
        type: 'graph',
        layout: 'force',
        roam: true,
        draggable: true,
        zoom: zoomLevel.value,
        categories,
        data,
        links,
        label: {
          show: true,
          position: 'right',
          fontSize: 11,
          color: '#0f172a',
          formatter: (params) => params.data.value
        },
        edgeSymbol: ['none', 'none'],
        force: { repulsion: 220, edgeLength: [50, 130], gravity: 0.08 },
        emphasis: { focus: 'adjacency', lineStyle: { width: 2.4 } }
      }
    ]
  }, true)
  graphChart.resize()
  applyTypeFilter()
}

function renderRadar() {
  if (!radarRef.value) return
  if (!radarChart) {
    radarChart = echarts.init(radarRef.value)
  }
  const rows = radar.value
  radarChart.setOption({
    backgroundColor: 'transparent',
    tooltip: {},
    radar: {
      radius: '62%',
      indicator: rows.map((item) => ({
        name: item.label,
        max: 100
      })),
      splitLine: { lineStyle: { color: '#e2e8f0' } },
      splitArea: { areaStyle: { color: ['#ffffff', '#f8fafc'] } },
      axisName: {
        formatter: (name) => {
          const hit = rows.find((item) => item.label === name)
          return hit && hit.dimension === selectedDimension.value ? `{active|${name}}` : name
        },
        rich: { active: { color: '#0d9488', fontWeight: 'bold', fontSize: 12 } },
        color: '#475569',
        fontSize: 11
      }
    },
    series: [
      {
        type: 'radar',
        data: [
          {
            value: rows.map((item) => (item.accuracy == null ? 0 : Math.round(item.accuracy * 100))),
            name: '正确率',
            areaStyle: { color: 'rgba(13,148,136,0.18)' },
            lineStyle: { color: '#0d9488' },
            itemStyle: { color: '#0d9488' }
          }
        ]
      }
    ]
  }, true)
  radarChart.resize()
}

function renderTrend() {
  if (!trendRef.value) return
  if (!trendChart) {
    trendChart = echarts.init(trendRef.value)
  }
  const growth = portrait.value.growth || []
  trendChart.setOption({
    backgroundColor: 'transparent',
    grid: { left: 6, right: 8, top: 14, bottom: 4, containLabel: true },
    tooltip: {
      trigger: 'axis',
      formatter: (params) => {
        const point = params[0]
        const row = growth[point.dataIndex] || {}
        const accuracy = row.attempts ? Math.round((row.correct / row.attempts) * 100) : null
        return `${row.date}<br/>答 ${row.attempts || 0} 题${accuracy === null ? '' : ` · 正确率 ${accuracy}%`}`
      }
    },
    xAxis: {
      type: 'category',
      data: growth.map((item) => item.date),
      axisLine: { lineStyle: { color: '#e2e8f0' } },
      axisTick: { show: false },
      axisLabel: { color: '#94a3b8', fontSize: 10, interval: 2 }
    },
    yAxis: {
      type: 'value',
      minInterval: 1,
      axisLabel: { color: '#94a3b8', fontSize: 10 },
      splitLine: { lineStyle: { color: '#f1f5f9' } }
    },
    series: [
      {
        type: 'bar',
        barWidth: 8,
        itemStyle: { color: 'rgba(13,148,136,0.35)', borderRadius: [3, 3, 0, 0] },
        data: growth.map((item) => item.attempts)
      },
      {
        type: 'line',
        smooth: true,
        symbolSize: 4,
        lineStyle: { color: '#0d9488', width: 1.8 },
        itemStyle: { color: '#0d9488' },
        data: growth.map((item) => (item.attempts
          ? Math.round((item.correct / item.attempts) * 100)
          : null))
      }
    ]
  }, true)
  trendChart.resize()
}

async function reloadAll() {
  loading.value = true
  try {
    await Promise.all([loadGraph(), loadPortrait()])
  } finally {
    loading.value = false
  }
}

function goQuiz() {
  router.push('/kg/quiz')
}

function goLibrary() {
  router.push('/kg/library')
}

function openLibrary(name) {
  router.push({ path: '/kg/library', query: { drug: name } })
}

// 双击节点：药品节点直接用自己，其他类型节点找它连着的第一个药品
function libraryDrugOf(key) {
  const node = graphNodes.value.find((item) => item.key === key)
  if (!node) return ''
  if (node.type === 'DRUG') return node.label
  for (const edge of graphEdges.value) {
    if (edge.source !== key && edge.target !== key) continue
    const otherKey = edge.source === key ? edge.target : edge.source
    const other = graphNodes.value.find((item) => item.key === otherKey)
    if (other?.type === 'DRUG') return other.label
  }
  return ''
}

function openNodeLibrary(key) {
  const name = libraryDrugOf(key)
  if (!name) return
  router.push({ path: '/kg/library', query: { keyword: name } })
}

function handleResize() {
  graphChart?.resize()
  radarChart?.resize()
  trendChart?.resize()
}

onMounted(async () => {
  loading.value = true
  try {
    await Promise.all([loadGraph(), loadPortrait()])
  } finally {
    loading.value = false
  }
  const focus = route.query.focus
  if (focus) {
    selectNode(String(focus))
  }
  window.addEventListener('resize', handleResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  graphChart?.dispose()
  radarChart?.dispose()
  trendChart?.dispose()
  graphChart = null
  radarChart = null
  trendChart = null
})
</script>

<style scoped>
.kg-page {
  padding: 20px 24px 40px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.kg-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.kg-head h1 {
  margin: 0 0 6px;
  font-size: 22px;
  color: #0f172a;
}

.kg-head p {
  margin: 0;
  max-width: 720px;
  font-size: 13px;
  line-height: 1.7;
  color: #64748b;
}

.head-actions {
  display: flex;
  gap: 8px;
  flex: none;
}

.kg-stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.stat {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 14px;
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.ring-stat {
  flex-direction: row;
  align-items: center;
  gap: 14px;
}

.ring {
  width: 62px;
  height: 62px;
  border-radius: 50%;
  flex: none;
  display: flex;
  align-items: center;
  justify-content: center;
}

.ring-inner {
  width: 48px;
  height: 48px;
  border-radius: 50%;
  background: #ffffff;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 0;
}

.ring-inner strong {
  font-size: 13px;
  color: #0f172a;
}

.ring-inner span {
  font-size: 9.5px;
  color: #94a3b8;
}

.ring-side {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.side-value {
  font-size: 20px;
  color: #0f172a;
}

.side-value em {
  font-style: normal;
  font-size: 12px;
  color: #94a3b8;
}

.stat-hint {
  font-size: 11px;
  color: #94a3b8;
}

.stat-label {
  font-size: 12px;
  color: #64748b;
}

.stat strong {
  font-size: 24px;
  color: #0f172a;
}

.stat em {
  font-style: normal;
  font-size: 12px;
  color: #94a3b8;
}

.kg-main {
  display: grid;
  grid-template-columns: minmax(0, 1.7fr) minmax(320px, 1fr);
  gap: 16px;
}

.kg-card {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 16px;
  padding: 16px 18px;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}

.card-head h2 {
  margin: 0;
  font-size: 15px;
  color: #0f172a;
}

.side-hint {
  font-size: 11.5px;
  color: #94a3b8;
}

.graph-tools {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.search-box {
  position: relative;
  width: 200px;
}

.search-dropdown {
  position: absolute;
  z-index: 20;
  top: 34px;
  left: 0;
  right: 0;
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  box-shadow: 0 12px 28px rgba(15, 23, 42, 0.12);
  padding: 6px;
  max-height: 260px;
  overflow: auto;
}

.search-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  border: none;
  background: transparent;
  border-radius: 8px;
  padding: 7px 8px;
  cursor: pointer;
  text-align: left;
}

.search-item:hover {
  background: #f0fdfa;
}

.search-label {
  font-size: 12.5px;
  color: #0f172a;
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.search-type {
  font-size: 11px;
  color: #94a3b8;
  flex: none;
}

.search-level {
  font-size: 11.5px;
  flex: none;
}

.search-empty {
  margin: 8px;
  font-size: 12px;
  color: #94a3b8;
}

.legend {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 12px;
  color: #64748b;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.legend-item i {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  display: inline-block;
}

.graph-wrap {
  position: relative;
}

.graph-canvas {
  width: 100%;
  height: 520px;
}

.node-panel {
  position: absolute;
  top: 10px;
  right: 0;
  width: 264px;
  max-height: 500px;
  overflow: auto;
  background: rgba(255, 255, 255, 0.97);
  border: 1px solid #e2e8f0;
  border-radius: 14px;
  box-shadow: 0 14px 34px rgba(15, 23, 42, 0.12);
  padding: 14px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.node-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.node-type {
  font-size: 11px;
  color: #0d9488;
  background: #f0fdfa;
  border-radius: 6px;
  padding: 2px 7px;
}

.node-close {
  border: none;
  background: transparent;
  color: #94a3b8;
  cursor: pointer;
  font-size: 12px;
}

.node-panel h3 {
  margin: 0;
  font-size: 16px;
  color: #0f172a;
}

.node-detail {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: #64748b;
}

.infer-note {
  margin: 6px 0 0;
  font-size: 11px;
  line-height: 1.5;
  color: #94a3b8;
}

.node-mastery-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: #64748b;
  margin-bottom: 6px;
}

.bar {
  height: 6px;
  border-radius: 999px;
  background: #f1f5f9;
  overflow: hidden;
}

.bar i {
  display: block;
  height: 100%;
  border-radius: 999px;
}

.node-group h4 {
  margin: 0 0 6px;
  font-size: 12px;
  color: #334155;
}

.node-group h4 em {
  font-style: normal;
  color: #94a3b8;
  font-size: 11px;
  margin-left: 3px;
}

.node-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.node-tag {
  border: 1px solid #e2e8f0;
  background: #ffffff;
  border-radius: 999px;
  padding: 3px 9px;
  font-size: 11.5px;
  color: #475569;
  cursor: pointer;
}

.node-tag:hover {
  border-color: #99f6e4;
  color: #0d9488;
}

.node-tag.danger {
  border-color: #fecaca;
  color: #b91c1c;
  background: #fff5f5;
}

.node-action {
  width: 100%;
}

.panel-enter-active,
.panel-leave-active {
  transition: opacity 0.18s, transform 0.18s;
}

.panel-enter-from,
.panel-leave-to {
  opacity: 0;
  transform: translateX(10px);
}

.radar-canvas {
  width: 100%;
  height: 220px;
}

.summary {
  margin: 0 0 6px;
  font-size: 13px;
  line-height: 1.7;
  color: #334155;
  background: #f8fafc;
  border-radius: 10px;
  padding: 10px 12px;
}

.dimension-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  margin-top: 4px;
}

.dimension-chip {
  border: 1px solid #eef2f6;
  background: #ffffff;
  border-radius: 10px;
  padding: 7px 9px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  cursor: pointer;
  font-size: 12px;
  color: #334155;
}

.dimension-chip em {
  font-style: normal;
  color: #94a3b8;
  font-size: 11.5px;
}

.dimension-chip.active {
  border-color: #0d9488;
  background: #f0fdfa;
  color: #0f766e;
}

.dimension-chip.active em {
  color: #0d9488;
}

.dimension-detail {
  margin-top: 8px;
  background: #f8fafc;
  border-radius: 8px;
  padding: 8px 10px;
}

.dimension-detail p {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: #475569;
}

.trend-title {
  margin: 14px 0 4px;
  font-size: 12.5px;
  color: #0f172a;
}

.trend-canvas {
  width: 100%;
  height: 120px;
}

.weak h3 {
  margin: 14px 0 8px;
  font-size: 13px;
  color: #0f172a;
}

.weak ul {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.weak li {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  padding: 5px 6px;
  border-radius: 8px;
  cursor: pointer;
}

.weak li:hover {
  background: #f8fafc;
}

.weak-name {
  min-width: 92px;
  color: #0f172a;
}

.weak em {
  font-style: normal;
  font-size: 12px;
  color: #94a3b8;
}

.weak-go {
  margin-left: auto;
  font-size: 11.5px;
  color: #0d9488;
}

.quiz-entry {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  flex-wrap: wrap;
}

.quiz-entry h2 {
  margin: 0 0 4px;
  font-size: 15px;
  color: #0f172a;
}

.quiz-entry p {
  margin: 0;
  max-width: 640px;
  font-size: 12.5px;
  line-height: 1.7;
  color: #64748b;
}

.quiz-entry-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.quiz-entry-meta {
  font-size: 12px;
  color: #94a3b8;
}

.empty-tip {
  margin: 8px 0 0;
  font-size: 13px;
  color: #94a3b8;
}

@media (max-width: 1180px) {
  .kg-main {
    grid-template-columns: minmax(0, 1fr);
  }

  .kg-stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .node-panel {
    width: 240px;
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
.kg-head h1 {
  font-size: 25px;
  font-weight: 750;
  letter-spacing: -0.03em;
  color: var(--app-text, #102724);
}
.kg-head p { color: var(--app-text-sub, #4d605b); }

/* KPI：暖白面 + 大数字，替代纯白方块 */
.stat {
  padding: 16px 18px;
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04));
}
.stat-label { font-size: 11.5px; color: var(--app-text-muted, #8a9a94); }
.stat strong {
  font-size: 28px;
  font-weight: 750;
  line-height: 1.05;
  letter-spacing: -0.03em;
  color: var(--app-text, #102724);
  font-variant-numeric: tabular-nums;
}
.stat em,
.side-value em,
.stat-hint { font-size: 11.5px; color: var(--app-text-muted, #8a9a94); }
.side-value { font-size: 24px; font-weight: 750; letter-spacing: -0.03em; color: var(--app-text, #102724); }
.ring-inner { background: var(--app-surface, #fffdf8); }
.ring-inner strong { font-size: 15px; font-weight: 750; color: var(--app-text, #102724); }

.kg-card {
  padding: 18px 20px;
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04));
}
.card-head {
  padding-bottom: 12px;
  margin-bottom: 14px;
  border-bottom: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
}
.card-head h2,
.quiz-entry h2 { font-size: 16px; font-weight: 700; letter-spacing: -0.02em; color: var(--app-text, #102724); }
.side-hint,
.quiz-entry-meta { font-size: 11.5px; color: var(--app-text-muted, #8a9a94); }

.summary {
  padding: 12px 14px;
  font-size: 12.5px;
  color: var(--app-text-sub, #4d605b);
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
}
.dimension-chip {
  padding: 8px 11px;
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
  color: var(--app-text-sub, #4d605b);
}
.dimension-chip.active {
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  color: var(--app-primary, #0f766e);
}
.dimension-chip.active em { color: var(--app-primary, #0f766e); }

.node-panel {
  background: rgba(255, 253, 248, 0.97);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-md, 0 2px 4px rgba(10, 47, 43, 0.04));
}
.node-type { border-radius: 999px; color: var(--app-primary, #0f766e); background: var(--page-accent-soft, rgba(15, 118, 110, 0.1)); }
.node-panel h3 { font-weight: 700; letter-spacing: -0.015em; }
.node-tag {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border-strong, rgba(16, 39, 36, 0.16));
  color: var(--app-text-sub, #4d605b);
}
.node-tag:hover { border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28)); color: var(--app-primary, #0f766e); }
.node-tag.danger {
  background: var(--app-danger-soft, #fbeef0);
  border-color: rgba(217, 85, 99, 0.26);
  color: var(--app-danger, #d95563);
}

/* 图谱视图控制 + 节点类型筛选：小尺寸控件，不改变卡片高度 */
.graph-view {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex: none;
}
.view-btn {
  min-width: 26px;
  height: 26px;
  padding: 0 6px;
  border: 1px solid var(--app-border-strong, rgba(16, 39, 36, 0.16));
  border-radius: var(--app-radius-sm, 11px);
  background: var(--app-surface, #fffdf8);
  color: var(--app-text-sub, #4d605b);
  font-size: 13px;
  line-height: 1;
  cursor: pointer;
  transition: border-color 0.15s, color 0.15s, background 0.15s;
}
.view-btn.is-text { font-size: 11.5px; }
.view-btn:hover {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  color: var(--app-primary, #0f766e);
}
.view-btn:focus-visible {
  outline: 2px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  outline-offset: 1px;
}
.type-filter {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  min-height: 24px;
  margin-bottom: 8px;
}
.type-filter-label {
  font-size: 11px;
  color: var(--app-text-muted, #8a9a94);
  margin-right: 2px;
}
.type-chip {
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  background: var(--app-surface, #fffdf8);
  border-radius: 999px;
  padding: 3px 10px;
  font-size: 11.5px;
  color: var(--app-text-sub, #4d605b);
  cursor: pointer;
  transition: border-color 0.15s, color 0.15s, background 0.15s;
}
.type-chip:hover {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  color: var(--app-primary, #0f766e);
}
.type-chip.active {
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  color: var(--app-primary, #0f766e);
  font-weight: 600;
}
.type-chip:focus-visible {
  outline: 2px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  outline-offset: 1px;
}
.type-filter-tip {
  margin-left: auto;
  font-size: 10.5px;
  color: var(--app-text-muted, #8a9a94);
}

</style>

<script setup>
/**
 * 智能体答复里附的「在服用药关系图」。
 *
 * 数据来自后端 MedicationGraphComposer（与安全视图页同一份在服清单与冲突结论），
 * 这里只负责画：中心是老人，周围是在服药，红线是规则库判定的相互作用。
 * 交互照着知识图谱那套做：点节点看详情、按关系筛选、可全屏放大。
 */
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import echarts from '../utils/echarts'

const props = defineProps({
  graph: {
    type: Object,
    default: null
  }
})

const chartRef = ref(null)
const fullChartRef = ref(null)
const fullscreen = ref(false)
const activeFilter = ref('all')
const selected = ref(null)

let chart = null
let fullChart = null
let observer = null

const stats = computed(() => props.graph?.stats || {})

const nodes = computed(() => props.graph?.nodes || [])
const links = computed(() => props.graph?.links || [])

/** 筛选只影响边：看「只看冲突」时把在服边淡出，节点仍保留，否则图会散架 */
const visibleLinks = computed(() => {
  if (activeFilter.value === 'interact') {
    return links.value.filter((link) => link.relation === 'INTERACTS')
  }
  return links.value
})

const drugNodes = computed(() => nodes.value.filter((node) => node.type === 'DRUG'))

const filters = computed(() => [
  { key: 'all', label: '全部关系', count: links.value.length },
  {
    key: 'interact',
    label: '只看冲突',
    count: links.value.filter((link) => link.relation === 'INTERACTS').length
  }
])

const selectedRelations = computed(() => {
  if (!selected.value) return []
  return links.value
    .filter((link) => link.source === selected.value.key || link.target === selected.value.key)
    .map((link) => {
      const other = link.source === selected.value.key ? link.target : link.source
      const node = nodes.value.find((item) => item.key === other)
      return {
        key: link.source + '>' + link.target + '>' + link.relation,
        label: node?.label || other,
        text: link.relation === 'INTERACTS' ? `${link.label || '相互作用'}（${link.level === 'high' ? '严重' : '需谨慎'}）` : '在服',
        level: link.level
      }
    })
})

function levelColor(level) {
  if (level === 'critical') return '#dc2626'
  if (level === 'high') return '#ef4444'
  if (level === 'watch') return '#f59e0b'
  return '#0d9488'
}

function nodeItem(node) {
  const isElder = node.type === 'ELDER'
  const color = levelColor(node.level)
  return {
    id: node.key,
    name: node.label,
    symbolSize: isElder ? 58 : Math.max(26, Number(node.weight) || 30) + 12,
    itemStyle: {
      color: isElder ? '#0d9488' : '#ffffff',
      borderColor: color,
      borderWidth: isElder ? 0 : node.hasConflict ? 3 : 2,
      shadowBlur: isElder ? 16 : 0,
      shadowColor: 'rgba(13, 148, 136, 0.32)'
    },
    label: {
      show: true,
      position: isElder ? 'inside' : 'bottom',
      fontSize: isElder ? 12 : 11,
      fontWeight: isElder ? 600 : 400,
      color: isElder ? '#ffffff' : '#334155',
      formatter: isElder ? node.label : (node.label || '').replace(/(片|胶囊|缓释片|肠溶片)$/, '')
    },
    detail: node.detail,
    level: node.level,
    nodeType: node.type
  }
}

function linkItem(link) {
  const isInteract = link.relation === 'INTERACTS'
  const dimmed = activeFilter.value === 'interact' && !isInteract
  return {
    source: link.source,
    target: link.target,
    lineStyle: {
      color: isInteract ? (link.level === 'high' ? '#ef4444' : '#f59e0b') : '#cbd5e1',
      width: isInteract ? 2.6 : 1.2,
      opacity: dimmed ? 0.12 : 1,
      curveness: isInteract ? 0.14 : 0.06,
      type: isInteract ? 'solid' : 'dashed'
    },
    label: isInteract
      ? {
          show: true,
          formatter: link.level === 'high' ? '严重' : '注意',
          fontSize: 10,
          color: link.level === 'high' ? '#dc2626' : '#b45309',
          backgroundColor: 'rgba(255,255,255,0.9)',
          padding: [2, 4],
          borderRadius: 3
        }
      : { show: false },
    relation: link.relation,
    level: link.level
  }
}

function buildOption() {
  return {
    animationDuration: 620,
    tooltip: {
      confine: true,
      borderWidth: 0,
      backgroundColor: 'rgba(15, 23, 42, 0.9)',
      textStyle: { color: '#f8fafc', fontSize: 12 },
      formatter: (params) => {
        if (params.dataType === 'edge') {
          const edge = params.data
          const text = edge.relation === 'INTERACTS'
            ? `${params.data.source} ↔ ${params.data.target}`.replace('drug:', '').replace('drug:', '')
            : '在服'
          return edge.relation === 'INTERACTS'
            ? `${text}<br/>${edge.label?.formatter || ''}`
            : text
        }
        const node = params.data
        return `<b>${node.name}</b><br/>${node.detail || ''}`
      }
    },
    series: [
      {
        type: 'graph',
        layout: 'force',
        roam: true,
        draggable: true,
        cursor: 'pointer',
        force: { repulsion: 210, edgeLength: [60, 110], gravity: 0.12 },
        emphasis: { focus: 'adjacency', lineStyle: { width: 3 } },
        data: nodes.value.map(nodeItem),
        links: visibleLinks.value.map(linkItem),
        edgeSymbol: ['none', 'none'],
        labelLayout: { hideOverlap: false }
      }
    ]
  }
}

function render(target, instance) {
  if (!instance) return
  instance.setOption(buildOption(), true)
}

function initChart() {
  if (!chartRef.value) return
  if (!chart) {
    chart = echarts.init(chartRef.value)
    chart.on('click', (params) => {
      if (params.dataType === 'node') {
        selectNode(params.data.id)
      }
    })
  }
  render(chartRef.value, chart)
}

function selectNode(key) {
  const node = nodes.value.find((item) => item.key === key)
  selected.value = selected.value?.key === key ? null : node || null
}

function setFilter(key) {
  activeFilter.value = key
  render(chartRef.value, chart)
}

async function openFullscreen() {
  fullscreen.value = true
  await nextTick()
  if (!fullChart) {
    fullChart = echarts.init(fullChartRef.value)
  }
  render(fullChartRef.value, fullChart)
}

function closeFullscreen() {
  fullscreen.value = false
  fullChart?.dispose()
  fullChart = null
}

watch(
  () => props.graph,
  async () => {
    selected.value = null
    activeFilter.value = 'all'
    await nextTick()
    initChart()
  },
  { immediate: true }
)

onBeforeUnmount(() => {
  observer?.disconnect()
  chart?.dispose()
  chart = null
  fullChart?.dispose()
  fullChart = null
})

// 卡片宽度会随窗口与侧栏折叠变化，容器尺寸变了就重算，否则图会挤在左边
watch(chartRef, (el) => {
  if (!el || typeof ResizeObserver === 'undefined') return
  observer?.disconnect()
  observer = new ResizeObserver(() => chart?.resize())
  observer.observe(el)
})
</script>

<template>
  <div v-if="graph" class="agent-graph">
    <div class="agent-graph-head">
      <div class="agent-graph-title">
        <span class="dot"></span>
        在服用药关系
        <span class="muted">共 {{ stats.drugCount || drugNodes.length }} 种</span>
      </div>
      <div class="agent-graph-actions">
        <button
          v-for="item in filters"
          :key="item.key"
          type="button"
          class="graph-chip"
          :class="{ active: activeFilter === item.key }"
          @click="setFilter(item.key)"
        >
          {{ item.label }}<em v-if="item.count">{{ item.count }}</em>
        </button>
        <button type="button" class="graph-full" title="放大查看" @click="openFullscreen">
          放大
        </button>
      </div>
    </div>

    <div class="agent-graph-stats">
      <span class="stat"><b>{{ stats.drugCount || 0 }}</b> 在服药</span>
      <span class="stat critical"><b>{{ stats.criticalCount || 0 }}</b> 关键药</span>
      <span class="stat" :class="{ danger: (stats.highCount || 0) > 0 }">
        <b>{{ stats.conflictCount || 0 }}</b> 组相互作用
      </span>
      <span v-if="(stats.highCount || 0) > 0" class="stat danger">
        <b>{{ stats.highCount }}</b> 组严重
      </span>
    </div>

    <div ref="chartRef" class="agent-graph-canvas"></div>

    <div v-if="selected" class="agent-graph-detail">
      <div class="detail-head">
        <span class="detail-name">{{ selected.label }}</span>
        <button type="button" class="detail-close" @click="selected = null">×</button>
      </div>
      <div class="detail-desc">{{ selected.detail }}</div>
      <div v-if="selectedRelations.length" class="detail-relations">
        <span
          v-for="relation in selectedRelations"
          :key="relation.key"
          class="relation-tag"
          :class="relation.level"
        >
          {{ relation.text }} · {{ relation.label }}
        </span>
      </div>
    </div>
    <p v-else class="agent-graph-tip">点节点看这味药的详情与关联；红线是规则库判定的相互作用</p>

    <p class="agent-graph-note">
      提示：图只反映规则库收录的组合，未标红线不代表可以随意同服；具体以医嘱为准。
    </p>

    <el-dialog
      v-model="fullscreen"
      title="在服用药关系"
      width="860px"
      append-to-body
      @closed="closeFullscreen"
    >
      <div ref="fullChartRef" class="agent-graph-full"></div>
      <template #footer>
        <span class="full-foot">
          共 {{ stats.drugCount || 0 }} 种在服药 · {{ stats.conflictCount || 0 }} 组相互作用
        </span>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.agent-graph {
  margin-top: 12px;
  padding: 12px 14px 10px;
  border: 1px solid #e2eceb;
  border-radius: 12px;
  background: linear-gradient(180deg, #fbfefd, #f6fbfa);
}

.agent-graph-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.agent-graph-title {
  display: flex;
  align-items: center;
  gap: 7px;
  font-size: 13px;
  font-weight: 600;
  color: #0f766e;
}

.agent-graph-title .dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #0d9488;
  box-shadow: 0 0 0 3px rgba(13, 148, 136, 0.14);
}

.agent-graph-title .muted {
  font-weight: 400;
  font-size: 12px;
  color: #94a3b8;
}

.agent-graph-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.graph-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 9px;
  font-size: 11.5px;
  color: #64748b;
  background: #fff;
  border: 1px solid #e2e8f0;
  border-radius: 999px;
  cursor: pointer;
  transition: color var(--motion-fast, 140ms) ease, border-color var(--motion-fast, 140ms) ease,
    background-color var(--motion-fast, 140ms) ease;
}

.graph-chip em {
  font-style: normal;
  font-size: 10px;
  padding: 0 4px;
  border-radius: 6px;
  background: #f1f5f9;
  color: #94a3b8;
}

.graph-chip:hover {
  color: #0d9488;
  border-color: #bfe7e1;
}

.graph-chip.active {
  color: #0f766e;
  background: #ecfdf9;
  border-color: #99e6dc;
  font-weight: 600;
}

.graph-chip.active em {
  background: #ccfbf1;
  color: #0f766e;
}

.graph-full {
  padding: 3px 9px;
  font-size: 11.5px;
  color: #0d9488;
  background: transparent;
  border: 1px dashed #99e6dc;
  border-radius: 999px;
  cursor: pointer;
}

.graph-full:hover {
  background: #ecfdf9;
}

.agent-graph-stats {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 8px;
  font-size: 12px;
  color: #64748b;
}

.agent-graph-stats b {
  font-size: 14px;
  color: #0f766e;
  margin-right: 2px;
}

.agent-graph-stats .critical b {
  color: #dc2626;
}

.agent-graph-stats .danger b,
.agent-graph-stats .danger {
  color: #dc2626;
}

.agent-graph-canvas {
  width: 100%;
  height: 248px;
  margin-top: 4px;
}

.agent-graph-tip {
  margin: 2px 0 0;
  font-size: 11.5px;
  color: #94a3b8;
}

.agent-graph-note {
  margin: 8px 0 0;
  font-size: 11px;
  line-height: 1.6;
  color: #94a3b8;
}

.agent-graph-detail {
  margin-top: 6px;
  padding: 8px 10px;
  border-radius: 10px;
  background: #fff;
  border: 1px solid #e2eceb;
}

.detail-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.detail-name {
  font-size: 13px;
  font-weight: 600;
  color: #0f172a;
}

.detail-close {
  border: none;
  background: transparent;
  font-size: 16px;
  line-height: 1;
  color: #94a3b8;
  cursor: pointer;
}

.detail-desc {
  margin-top: 2px;
  font-size: 12px;
  color: #64748b;
}

.detail-relations {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 6px;
}

.relation-tag {
  padding: 2px 8px;
  font-size: 11px;
  border-radius: 999px;
  background: #f1f5f9;
  color: #475569;
}

.relation-tag.high {
  background: #fef2f2;
  color: #b91c1c;
}

.relation-tag.watch {
  background: #fffbeb;
  color: #b45309;
}

.agent-graph-full {
  width: 100%;
  height: 520px;
}

.full-foot {
  font-size: 12px;
  color: #94a3b8;
}
</style>

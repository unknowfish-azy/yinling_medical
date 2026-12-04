<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'

/**
 * 管理端运营趋势图。
 *
 * ECharts 走动态 import：管理端主 chunk 不背 echarts 的体积，
 * 只有真正渲染趋势图时才加载（构建后是独立异步 chunk）。
 */
const props = defineProps({
  /** [{ date, created, finished, audits }] */
  data: { type: Array, default: () => [] },
  height: { type: Number, default: 240 }
})

// 点击柱子把当天数据抛给页面，由页面决定展示明细还是跳转
const emit = defineEmits(['select'])

const chartEl = ref(null)
const hasData = computed(() => Array.isArray(props.data) && props.data.length > 0)
const wrapStyle = computed(() => ({ height: `${props.height}px` }))

let chart = null
let resizeObserver = null
let loadingPromise = null
let disposed = false

function shortDate(value) {
  const match = String(value || '').match(/(\d{4})-(\d{2})-(\d{2})/)
  return match ? `${match[2]}-${match[3]}` : String(value || '')
}

function barSeries(name, key, color) {
  return {
    name,
    type: 'bar',
    data: (props.data || []).map((row) => Number(row[key]) || 0),
    barMaxWidth: 14,
    barGap: '18%',
    cursor: 'pointer',
    itemStyle: { color, borderRadius: [4, 4, 0, 0] },
    emphasis: { focus: 'series' }
  }
}

function buildOption() {
  const rows = props.data || []
  return {
    animationDuration: 420,
    grid: { top: 14, left: 6, right: 8, bottom: 2, containLabel: true },
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow', shadowStyle: { color: 'rgba(37, 99, 235, 0.07)' } },
      backgroundColor: 'rgba(255, 255, 255, 0.97)',
      borderColor: 'rgba(148, 183, 209, 0.45)',
      borderWidth: 1,
      padding: [10, 12],
      textStyle: { color: '#163243', fontSize: 12 },
      extraCssText: 'border-radius: 12px; box-shadow: 0 16px 36px -22px rgba(15, 58, 92, 0.65);'
    },
    xAxis: {
      type: 'category',
      data: rows.map((row) => row.date),
      axisTick: { show: false },
      axisLine: { lineStyle: { color: 'rgba(148, 183, 209, 0.45)' } },
      axisLabel: {
        color: '#8ea6b6',
        fontSize: 11,
        formatter: shortDate,
        interval: rows.length > 14 ? 'auto' : 0,
        hideOverlap: true
      }
    },
    yAxis: {
      type: 'value',
      minInterval: 1,
      axisLabel: { color: '#8ea6b6', fontSize: 11 },
      splitLine: { lineStyle: { color: 'rgba(148, 183, 209, 0.22)', type: 'dashed' } }
    },
    series: [
      barSeries('新建', 'created', {
        type: 'linear',
        x: 0,
        y: 0,
        x2: 0,
        y2: 1,
        colorStops: [
          { offset: 0, color: '#60a5fa' },
          { offset: 1, color: '#2563eb' }
        ]
      }),
      barSeries('完成', 'finished', '#93c5fd'),
      barSeries('审计', 'audits', '#c4b5fd')
    ]
  }
}

async function ensureChart() {
  if (chart || disposed || !chartEl.value) return
  if (!loadingPromise) {
    loadingPromise = import('../utils/echarts')
      .then((mod) => mod.default)
      .catch(() => null)
  }
  const echarts = await loadingPromise
  if (!echarts || disposed || !chartEl.value) return
  chart = echarts.init(chartEl.value)
  chart.on('click', (params) => {
    const point = props.data?.[params?.dataIndex]
    if (point) emit('select', point)
  })
  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => chart && chart.resize())
    resizeObserver.observe(chartEl.value)
  }
}

async function render() {
  if (!hasData.value || disposed) return
  await ensureChart()
  if (!chart || disposed) return
  chart.setOption(buildOption(), true)
}

onMounted(() => {
  if (hasData.value) nextTick(render)
})

// 首屏接口返回后再渲染；分析页切换 7/30 天时同样走这里
watch(() => props.data, () => nextTick(render), { deep: true })

onBeforeUnmount(() => {
  disposed = true
  if (resizeObserver) {
    resizeObserver.disconnect()
    resizeObserver = null
  }
  if (chart) {
    chart.dispose()
    chart = null
  }
})
</script>

<template>
  <div class="admin-trend" :style="wrapStyle">
    <div ref="chartEl" v-show="hasData" class="admin-trend-canvas"></div>
    <div v-if="!hasData" class="admin-trend-empty">暂无趋势数据</div>
  </div>
</template>

<style scoped>
.admin-trend {
  position: relative;
  width: 100%;
}

.admin-trend-canvas {
  width: 100%;
  height: 100%;
}

.admin-trend-empty {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 12.5px;
  color: #8ea6b6;
}
</style>

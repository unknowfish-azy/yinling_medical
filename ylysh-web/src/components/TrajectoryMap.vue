<template>
  <div class="trajectory-map">
    <div ref="mapEl" v-show="!fallback" class="map-canvas"></div>
    <div ref="chartEl" v-show="fallback" class="map-canvas"></div>

    <div v-if="!hasData" class="map-empty">
      <div class="map-empty-icon">⌖</div>
      <p>{{ emptyText }}</p>
    </div>

    <div class="map-badge" :class="{ 'is-fallback': fallback }">
      {{ fallback ? '内置轨迹图 · 未配置高德 Key' : '高德地图 · GCJ-02' }}
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import echarts from '../utils/echarts'
import { AMAP_ENABLED, AMAP_KEY, AMAP_SECURITY_CODE } from '../config'

const props = defineProps({
  /** 轨迹点：[{ lng, lat, time, fullTime, address }] */
  points: { type: Array, default: () => [] },
  /** 家庭坐标：{ lng, lat, address, name } */
  home: { type: Object, default: () => ({}) },
  /** 停留点：[{ lng, lat, address, startTime, endTime, minutes }] */
  stops: { type: Array, default: () => [] },
  /** 电子围栏：[{ centerLng, centerLat, radius, name }] */
  geofences: { type: Array, default: () => [] },
  /** 多老人分布打点：[{ lng, lat, elderName, outsideFence, online }] */
  markers: { type: Array, default: () => [] },
  /** 回放游标，-1 表示不显示 */
  highlightIndex: { type: Number, default: -1 },
  mode: { type: String, default: 'track' }
})

const emit = defineEmits(['ready'])

const mapEl = ref(null)
const chartEl = ref(null)
const fallback = ref(!AMAP_ENABLED)
const chart = shallowRef(null)
const amap = shallowRef(null)
const amapOverlays = shallowRef([])
const amapCursor = shallowRef(null)
let amapPromise = null
let resizeObserver = null

const emptyText = computed(() =>
  props.mode === 'overview' ? '暂无老人定位数据，可在设备模拟器中生成演示轨迹' : '当天暂无定位记录'
)

const hasData = computed(() => {
  if (props.mode === 'overview') return props.markers.length > 0
  return props.points.length > 0
})

function isValid(lng, lat) {
  return Number.isFinite(Number(lng)) && Number.isFinite(Number(lat))
}

function pickCoords() {
  const coords = []
  const push = (lng, lat) => {
    if (isValid(lng, lat)) coords.push([Number(lng), Number(lat)])
  }
  push(props.home?.lng, props.home?.lat)
  props.points.forEach((point) => push(point.lng, point.lat))
  props.stops.forEach((stop) => push(stop.lng, stop.lat))
  props.markers.forEach((marker) => push(marker.lng, marker.lat))
  props.geofences.forEach((fence) => push(fence.centerLng, fence.centerLat))
  return coords
}

// ---------------------------------------------------------------------
// 高德地图
// ---------------------------------------------------------------------
function loadAmapScript() {
  if (window.AMap) return Promise.resolve(window.AMap)
  if (amapPromise) return amapPromise
  amapPromise = new Promise((resolve, reject) => {
    if (AMAP_SECURITY_CODE) {
      window._AMapSecurityConfig = { securityJsCode: AMAP_SECURITY_CODE }
    }
    const script = document.createElement('script')
    script.src = `https://webapi.amap.com/maps?v=2.0&key=${encodeURIComponent(AMAP_KEY)}`
    script.async = true
    script.onload = () => (window.AMap ? resolve(window.AMap) : reject(new Error('高德地图加载失败')))
    script.onerror = () => reject(new Error('高德地图脚本加载失败'))
    document.head.appendChild(script)
    setTimeout(() => reject(new Error('高德地图加载超时')), 8000)
  })
  return amapPromise
}

async function initAmap() {
  try {
    await loadAmapScript()
    if (!mapEl.value) return
    amap.value = new window.AMap.Map(mapEl.value, {
      zoom: 15,
      viewMode: '2D',
      resizeEnable: true
    })
    renderAmap()
    emit('ready', 'amap')
  } catch (error) {
    console.warn('[定位] 高德地图不可用，降级为内置轨迹图：', error.message)
    fallback.value = true
    await nextTick()
    initChart()
  }
}

function clearAmapOverlays() {
  if (amap.value && amapOverlays.value.length) {
    amap.value.remove(amapOverlays.value)
  }
  amapOverlays.value = []
  if (amapCursor.value) {
    amap.value?.remove(amapCursor.value)
    amapCursor.value = null
  }
}

function renderAmap() {
  const AMap = window.AMap
  if (!amap.value || !AMap) return
  clearAmapOverlays()
  const overlays = []

  // 电子围栏
  props.geofences.forEach((fence) => {
    if (!isValid(fence.centerLng, fence.centerLat)) return
    overlays.push(new AMap.Circle({
      center: [Number(fence.centerLng), Number(fence.centerLat)],
      radius: Number(fence.radius) || 800,
      strokeColor: '#0d9488',
      strokeWeight: 1.5,
      strokeOpacity: 0.7,
      fillColor: '#0d9488',
      fillOpacity: 0.06
    }))
  })

  if (props.points.length > 1) {
    overlays.push(new AMap.Polyline({
      path: props.points.map((point) => [Number(point.lng), Number(point.lat)]),
      strokeColor: '#0d9488',
      strokeWeight: 6,
      strokeOpacity: 0.85,
      lineJoin: 'round',
      showDir: true
    }))
  }

  if (isValid(props.home?.lng, props.home?.lat)) {
    overlays.push(new AMap.Marker({
      position: [Number(props.home.lng), Number(props.home.lat)],
      content: '<div class="amap-pin amap-pin-home">家</div>',
      offset: new AMap.Pixel(-16, -16),
      zIndex: 120
    }))
  }

  props.stops.forEach((stop) => {
    if (!isValid(stop.lng, stop.lat)) return
    overlays.push(new AMap.Marker({
      position: [Number(stop.lng), Number(stop.lat)],
      content: `<div class="amap-pin amap-pin-stop">${stop.minutes}分</div>`,
      offset: new AMap.Pixel(-22, -14),
      zIndex: 110
    }))
  })

  props.markers.forEach((marker) => {
    if (!isValid(marker.lng, marker.lat)) return
    overlays.push(new AMap.Marker({
      position: [Number(marker.lng), Number(marker.lat)],
      content: `<div class="amap-pin ${marker.outsideFence ? 'amap-pin-alert' : 'amap-pin-elder'}">${marker.elderName || '老人'}</div>`,
      offset: new AMap.Pixel(-24, -16),
      zIndex: 130
    }))
  })

  if (overlays.length) {
    amap.value.add(overlays)
  }
  amapOverlays.value = overlays

  const coords = pickCoords()
  if (coords.length) {
    amap.value.setFitView(overlays.length ? overlays : null, false, [60, 60, 60, 60])
  }
  updateAmapCursor()
}

function updateAmapCursor() {
  if (!amap.value || !window.AMap) return
  if (amapCursor.value) {
    amap.value.remove(amapCursor.value)
    amapCursor.value = null
  }
  const index = props.highlightIndex
  if (index < 0 || !props.points[index]) return
  const point = props.points[index]
  amapCursor.value = new window.AMap.Marker({
    position: [Number(point.lng), Number(point.lat)],
    content: '<div class="amap-pin amap-pin-cursor"></div>',
    offset: new window.AMap.Pixel(-10, -10),
    zIndex: 200
  })
  amap.value.add(amapCursor.value)
}

// ---------------------------------------------------------------------
// ECharts 兜底
// ---------------------------------------------------------------------
function initChart() {
  if (!chartEl.value) return
  if (!chart.value) {
    chart.value = echarts.init(chartEl.value)
  }
  renderChart()
}

function bounds() {
  const coords = pickCoords()
  if (!coords.length) return { minLng: 0, maxLng: 1, minLat: 0, maxLat: 1 }
  const lngs = coords.map((item) => item[0])
  const lats = coords.map((item) => item[1])
  let minLng = Math.min(...lngs)
  let maxLng = Math.max(...lngs)
  let minLat = Math.min(...lats)
  let maxLat = Math.max(...lats)
  const lngPad = Math.max((maxLng - minLng) * 0.18, 0.0008)
  const latPad = Math.max((maxLat - minLat) * 0.18, 0.0008)
  minLng -= lngPad
  maxLng += lngPad
  minLat -= latPad
  maxLat += latPad
  return { minLng, maxLng, minLat, maxLat }
}

function cursorData() {
  const point = props.points[props.highlightIndex]
  if (!point) return []
  return [{
    value: [Number(point.lng), Number(point.lat)],
    time: point.fullTime || point.time,
    address: point.address || ''
  }]
}

function renderChart() {
  if (!chart.value) return
  const { minLng, maxLng, minLat, maxLat } = bounds()
  const lineData = props.points.map((point) => ({
    value: [Number(point.lng), Number(point.lat)],
    time: point.fullTime || point.time,
    address: point.address || ''
  }))
  const homeData = isValid(props.home?.lng, props.home?.lat)
    ? [{ value: [Number(props.home.lng), Number(props.home.lat)], name: '家' }]
    : []
  const stopData = props.stops.map((stop) => ({
    value: [Number(stop.lng), Number(stop.lat)],
    name: `${stop.startTime}-${stop.endTime}`,
    address: stop.address || ''
  }))
  const markerData = props.markers.map((marker) => ({
    value: [Number(marker.lng), Number(marker.lat)],
    name: marker.elderName || '老人',
    outside: !!marker.outsideFence
  }))

  chart.value.setOption({
    animationDuration: 450,
    grid: { left: 8, right: 12, top: 12, bottom: 12 },
    tooltip: {
      trigger: 'item',
      backgroundColor: 'rgba(16, 48, 44, 0.9)',
      borderWidth: 0,
      textStyle: { color: '#fff', fontSize: 12 },
      formatter: (params) => {
        const data = params.data || {}
        if (params.seriesName === '轨迹点') {
          return `<div>${data.time || ''}</div><div style="opacity:.8">${data.address || '定位点'}</div>`
        }
        if (params.seriesName === '停留点') {
          return `<div>停留 ${data.name || ''}</div><div style="opacity:.8">${data.address || ''}</div>`
        }
        return `<div>${data.name || params.seriesName}</div>`
      }
    },
    xAxis: {
      type: 'value',
      min: minLng,
      max: maxLng,
      axisLabel: { show: false },
      axisLine: { show: false },
      axisTick: { show: false },
      splitLine: { lineStyle: { color: '#eef3f6', type: 'dashed' } }
    },
    yAxis: {
      type: 'value',
      min: minLat,
      max: maxLat,
      axisLabel: { show: false },
      axisLine: { show: false },
      axisTick: { show: false },
      splitLine: { lineStyle: { color: '#eef3f6', type: 'dashed' } }
    },
    series: [
      {
        id: 'track',
        name: '轨迹点',
        type: 'line',
        data: lineData,
        symbol: 'circle',
        symbolSize: 6,
        smooth: true,
        lineStyle: { width: 4, color: '#0d9488', shadowBlur: 10, shadowColor: 'rgba(13,148,136,.25)' },
        itemStyle: { color: '#0d9488', borderColor: '#fff', borderWidth: 1.5 },
        areaStyle: {
          color: {
            type: 'linear',
            x: 0, y: 0, x2: 0, y2: 1,
            colorStops: [
              { offset: 0, color: 'rgba(13,148,136,.18)' },
              { offset: 1, color: 'rgba(13,148,136,0)' }
            ]
          }
        },
        z: 3
      },
      {
        id: 'home',
        name: '家庭位置',
        type: 'scatter',
        data: homeData,
        symbolSize: 16,
        itemStyle: { color: '#10b981', borderColor: '#fff', borderWidth: 2 },
        label: { show: true, formatter: '{b}', position: 'top', color: '#0a776e', fontWeight: 600, fontSize: 11 },
        z: 6
      },
      {
        id: 'stops',
        name: '停留点',
        type: 'scatter',
        data: stopData,
        symbolSize: 13,
        itemStyle: { color: '#f59e0b', borderColor: '#fff', borderWidth: 2 },
        label: {
          show: stopData.length <= 8,
          formatter: (params) => params.data.address || '',
          position: 'right',
          color: '#8a5a00',
          fontSize: 10
        },
        z: 5
      },
      {
        id: 'markers',
        name: '老人位置',
        type: 'scatter',
        data: markerData,
        symbolSize: 15,
        itemStyle: {
          color: (params) => (params.data.outside ? '#ef4444' : '#0d9488'),
          borderColor: '#fff',
          borderWidth: 2
        },
        label: {
          show: true,
          formatter: '{b}',
          position: 'top',
          color: '#10302c',
          fontSize: 11,
          fontWeight: 600
        },
        z: 6
      },
      {
        id: 'cursor',
        name: '当前位置',
        type: 'scatter',
        data: cursorData(),
        symbolSize: 18,
        itemStyle: { color: '#2563eb', borderColor: '#fff', borderWidth: 3 },
        z: 10
      }
    ]
  }, true)
}

function updateChartCursor() {
  if (!chart.value) return
  chart.value.setOption({
    series: [{ id: 'cursor', data: cursorData() }]
  })
}

// ---------------------------------------------------------------------
// 生命周期
// ---------------------------------------------------------------------
function renderAll() {
  if (fallback.value) {
    if (chart.value) renderChart()
  } else {
    renderAmap()
  }
}

watch(
  () => [props.points, props.home, props.stops, props.geofences, props.markers],
  () => {
    nextTick(renderAll)
  },
  { deep: true }
)

watch(
  () => props.highlightIndex,
  () => {
    if (fallback.value) updateChartCursor()
    else updateAmapCursor()
  }
)

onMounted(() => {
  if (AMAP_ENABLED) {
    initAmap()
  } else {
    initChart()
  }
  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => {
      chart.value?.resize()
    })
    if (chartEl.value) resizeObserver.observe(chartEl.value)
  }
  window.addEventListener('resize', handleResize)
})

function handleResize() {
  chart.value?.resize()
}

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  resizeObserver?.disconnect()
  chart.value?.dispose()
  chart.value = null
  clearAmapOverlays()
  amap.value?.destroy()
  amap.value = null
})
</script>

<style scoped>
.trajectory-map {
  position: relative;
  width: 100%;
  height: 100%;
  min-height: 320px;
  overflow: hidden;
  border-radius: var(--app-radius-md);
  background:
    linear-gradient(135deg, rgba(13, 148, 136, 0.05), rgba(245, 158, 11, 0.04)),
    #f8fbfc;
}

.map-canvas {
  width: 100%;
  height: 100%;
}

.map-empty {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  color: var(--app-text-muted);
  font-size: 13px;
  background: rgba(248, 251, 252, 0.82);
}

.map-empty-icon {
  font-size: 34px;
  color: rgba(13, 148, 136, 0.35);
}

.map-empty p {
  margin: 0;
}

.map-badge {
  position: absolute;
  left: 12px;
  bottom: 12px;
  padding: 4px 10px;
  border-radius: 999px;
  font-size: 11px;
  color: #0a776e;
  background: rgba(255, 255, 255, 0.92);
  box-shadow: var(--app-shadow-sm);
}

.map-badge.is-fallback {
  color: #8a5a00;
  background: rgba(255, 251, 235, 0.95);
}

:deep(.amap-pin) {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 32px;
  height: 32px;
  padding: 0 8px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  color: #fff;
  background: #0d9488;
  border: 2px solid #fff;
  box-shadow: 0 6px 16px rgba(16, 48, 44, 0.25);
  white-space: nowrap;
}

:deep(.amap-pin-home) {
  background: #10b981;
}

:deep(.amap-pin-stop) {
  background: #f59e0b;
}

:deep(.amap-pin-alert) {
  background: #ef4444;
}

:deep(.amap-pin-elder) {
  background: #0d9488;
}

:deep(.amap-pin-cursor) {
  width: 18px;
  min-width: 18px;
  height: 18px;
  padding: 0;
  background: #2563eb;
  box-shadow: 0 0 0 6px rgba(37, 99, 235, 0.18);
}
</style>

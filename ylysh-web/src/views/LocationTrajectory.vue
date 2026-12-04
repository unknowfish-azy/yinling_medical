<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>老人定位与一天轨迹</h2>
        <p class="page-sub">查看老人实时位置、当天移动轨迹与停留点，走出电子围栏将自动通知家属并生成社区工单</p>
      </div>
      <div class="header-actions">
        <el-select
          v-model="elderId"
          placeholder="选择老人"
          style="width: 150px"
          :disabled="!elders.length"
          @change="loadTrack"
        >
          <el-option v-for="elder in elders" :key="elder.id" :label="elder.name" :value="elder.id" />
        </el-select>
        <el-date-picker
          v-model="date"
          type="date"
          value-format="YYYY-MM-DD"
          :clearable="false"
          :disabled-date="disableFuture"
          style="width: 150px"
          @change="loadTrack"
        />
        <el-button :loading="loading" @click="loadTrack">刷新</el-button>
        <el-button type="primary" plain :loading="seeding" @click="generateDemoTrail">生成演示轨迹</el-button>
      </div>
    </div>

    <el-empty v-if="!elders.length" description="当前账号还没有绑定老人，请先到「老人绑定」页添加" />

    <template v-else>
      <el-alert
        v-if="loadFailed"
        type="warning"
        show-icon
        :closable="false"
        class="fence-alert"
        title="定位数据加载失败"
        description="当前页面的轨迹与统计暂时不可用，请点击右上角「刷新」重试。"
      />
      <el-alert
        v-else-if="track?.geofenceAlert"
        type="error"
        show-icon
        :closable="false"
        class="fence-alert"
        title="老人当前已离开电子围栏范围"
        :description="`最远离家约 ${track.maxDistanceMeters} 米，已自动通知家属并生成社区工单，请立即联系老人确认安全。`"
      />

      <div class="stat-grid">
        <article class="stat-card">
          <span class="stat-label">当天总里程</span>
          <strong class="stat-value">{{ track?.distanceKm ?? 0 }}<small>km</small></strong>
          <span class="stat-foot">共 {{ track?.pointCount ?? 0 }} 个定位点</span>
        </article>
        <article class="stat-card">
          <span class="stat-label">外出时长</span>
          <strong class="stat-value">{{ outHours }}<small>h</small></strong>
          <span class="stat-foot">离家超过 200 米的时间</span>
        </article>
        <article class="stat-card">
          <span class="stat-label">离家最远</span>
          <strong class="stat-value">{{ track?.maxDistanceMeters ?? 0 }}<small>m</small></strong>
          <span class="stat-foot">围栏半径 {{ fenceRadius }} 米</span>
        </article>
        <article class="stat-card" :class="{ 'is-alert': !online }">
          <span class="stat-label">最后上报</span>
          <strong class="stat-value stat-time">{{ lastReportText }}</strong>
          <span class="stat-foot">
            <el-tag :type="online ? 'success' : 'info'" size="small" effect="plain">
              {{ online ? '设备在线' : '超过 15 分钟未上报' }}
            </el-tag>
          </span>
        </article>
      </div>

      <div class="location-grid">
        <section class="panel map-panel">
          <header class="panel-head">
            <div>
              <h3>一天轨迹</h3>
              <span class="panel-sub">{{ formatDateLabel(date) }} · {{ track?.elderName || '' }}</span>
            </div>
            <el-tag v-if="currentPoint" effect="plain" size="small">
              {{ currentPoint.fullTime }} · {{ currentPoint.address || '定位中' }}
            </el-tag>
          </header>

          <div class="map-wrap">
            <TrajectoryMap
              :points="points"
              :home="home"
              :stops="stops"
              :geofences="geofences"
              :highlight-index="playIndex"
              mode="track"
            />
          </div>

          <div class="playback">
            <el-button circle :type="playing ? 'warning' : 'primary'" @click="togglePlay">
              <el-icon><VideoPause v-if="playing" /><VideoPlay v-else /></el-icon>
            </el-button>
            <el-slider
              v-model="playIndex"
              :min="0"
              :max="Math.max(points.length - 1, 0)"
              :disabled="!points.length"
              :show-tooltip="false"
              class="playback-slider"
              @input="pause"
            />
            <span class="playback-time">{{ currentPoint?.time || '--:--' }}</span>
          </div>
        </section>

        <aside class="side-col">
          <section class="panel">
            <header class="panel-head">
              <h3>当前位置</h3>
              <el-tag :type="online ? 'success' : 'warning'" size="small" effect="plain">
                {{ online ? '在线' : '离线' }}
              </el-tag>
            </header>
            <div v-if="latestPoint" class="current-box">
              <p class="current-address">{{ latestPoint.address || '暂无地址描述' }}</p>
              <div class="meta-row"><span>坐标</span><b>{{ latestPoint.lng }}, {{ latestPoint.lat }}</b></div>
              <div class="meta-row"><span>距家</span><b>{{ latestPoint.distanceFromHome }} 米</b></div>
              <div class="meta-row"><span>定位精度</span><b>{{ latestPoint.accuracy ? latestPoint.accuracy + ' 米' : '未知' }}</b></div>
              <div class="meta-row"><span>设备电量</span><b>{{ latestPoint.battery != null ? latestPoint.battery + '%' : '未知' }}</b></div>
            </div>
            <el-empty v-else description="暂无定位数据" :image-size="70" />
          </section>

          <section class="panel">
            <header class="panel-head">
              <h3>停留点</h3>
              <span class="panel-sub">{{ stops.length }} 处</span>
            </header>
            <div v-if="stops.length" class="stop-list">
              <div v-for="(stop, index) in stops" :key="index" class="stop-item">
                <span class="stop-index">{{ index + 1 }}</span>
                <div class="stop-body">
                  <p class="stop-address">{{ stop.address || '未命名停留点' }}</p>
                  <span class="stop-time">{{ stop.startTime }} - {{ stop.endTime }} · 停留 {{ stop.minutes }} 分钟</span>
                </div>
              </div>
            </div>
            <el-empty v-else description="当天没有超过 10 分钟的停留" :image-size="70" />
          </section>

          <section class="panel">
            <header class="panel-head">
              <h3>电子围栏</h3>
              <el-button link type="primary" size="small" @click="openFenceDialog()">新增围栏</el-button>
            </header>
            <div v-if="geofences.length" class="fence-list">
              <div v-for="fence in geofences" :key="fence.id" class="fence-item">
                <div class="fence-info">
                  <p class="fence-name">
                    {{ fence.name }}
                    <el-tag :type="fence.enabled ? 'success' : 'info'" size="small" effect="plain">
                      {{ fence.enabled ? '启用' : '停用' }}
                    </el-tag>
                  </p>
                  <span class="fence-meta">半径 {{ fence.radius }} 米 · 中心 {{ fence.centerLng }}, {{ fence.centerLat }}</span>
                </div>
                <div class="fence-actions">
                  <el-button link type="primary" size="small" @click="openFenceDialog(fence)">编辑</el-button>
                  <el-button link type="danger" size="small" @click="removeFence(fence)">删除</el-button>
                </div>
              </div>
            </div>
            <el-empty v-else description="尚未设置电子围栏" :image-size="70" />
          </section>

          <section class="panel">
            <header class="panel-head">
              <h3>最近有轨迹的日期</h3>
            </header>
            <div v-if="recentDays.length" class="day-chips">
              <button
                v-for="item in recentDays"
                :key="item.date"
                type="button"
                class="day-chip"
                :class="{ active: item.date === date }"
                @click="date = item.date; loadTrack()"
              >
                {{ item.date.slice(5) }}
                <span>{{ item.pointCount }} 点</span>
              </button>
            </div>
            <el-empty v-else description="最近 14 天没有定位记录" :image-size="70" />
          </section>
        </aside>
      </div>
    </template>

    <el-dialog v-model="fenceDialog" :title="fenceForm.id ? '编辑电子围栏' : '新增电子围栏'" width="440px">
      <el-form label-width="88px">
        <el-form-item label="围栏名称">
          <el-input v-model="fenceForm.name" maxlength="24" placeholder="如：日常活动范围" />
        </el-form-item>
        <el-form-item label="中心坐标">
          <div class="coord-inputs">
            <el-input-number v-model="fenceForm.centerLng" :precision="6" :step="0.001" :controls="false" />
            <el-input-number v-model="fenceForm.centerLat" :precision="6" :step="0.001" :controls="false" />
          </div>
        </el-form-item>
        <el-form-item label="围栏半径">
          <el-slider v-model="fenceForm.radius" :min="100" :max="3000" :step="50" show-input />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="fenceForm.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="fenceDialog = false">取消</el-button>
        <el-button type="primary" :loading="savingFence" @click="submitFence">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { VideoPause, VideoPlay } from '@element-plus/icons-vue'
import TrajectoryMap from '../components/TrajectoryMap.vue'
import { getElders } from '../utils/auth'
import {
  deleteGeofence,
  getGeofences,
  getLatestLocation,
  getLocationDays,
  getLocationTrack,
  saveGeofence,
  simulateLocationTrail
} from '../api/location'

const route = useRoute()
const elders = ref(getElders())

function todayStr() {
  const now = new Date()
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
}

/** 支持 /location?elderId=xx 下钻：只接受当前账号已绑定的老人 */
function initialElderId() {
  const queryId = Number(route.query.elderId)
  if (queryId && elders.value.some((elder) => Number(elder.id) === queryId)) return queryId
  return elders.value[0]?.id || null
}

const elderId = ref(initialElderId())
const date = ref(todayStr())
const loading = ref(false)
const seeding = ref(false)
const track = ref(null)
const latest = ref(null)
const recentDays = ref([])
const playIndex = ref(0)
const playing = ref(false)
let playTimer = null

const points = computed(() => track.value?.points || [])
const home = computed(() => track.value?.home || {})
const stops = computed(() => track.value?.stops || [])
const geofences = computed(() => track.value?.geofences || [])
const fenceRadius = computed(() => geofences.value[0]?.radius || 800)
const online = computed(() => date.value === todayStr() && (latest.value?.online ?? false))
const latestPoint = computed(() => (points.value.length ? points.value[points.value.length - 1] : null))
const currentPoint = computed(() => points.value[playIndex.value] || latestPoint.value)
const lastReportText = computed(() => {
  const time = track.value?.lastReportTime
  return time ? time.slice(11, 16) : '--:--'
})
const outHours = computed(() => {
  const minutes = track.value?.outMinutes || 0
  return minutes >= 60 ? (minutes / 60).toFixed(1) : (minutes / 60).toFixed(2)
})

function disableFuture(day) {
  return day.getTime() > Date.now()
}

function formatDateLabel(value) {
  if (!value) return ''
  const [year, month, day] = value.split('-')
  return `${year} 年 ${Number(month)} 月 ${Number(day)} 日`
}

// 快速切换老人/日期时丢弃过期响应，避免旧轨迹覆盖新选择
let loadSeq = 0
const loadFailed = ref(false)

async function loadTrack() {
  const targetElderId = elderId.value
  const targetDate = date.value
  const seq = ++loadSeq
  if (!targetElderId) {
    loading.value = false
    return
  }
  pause()
  loading.value = true
  loadFailed.value = false
  // 先清空，加载期间不展示上一位老人/上一天的轨迹
  track.value = null
  latest.value = null
  recentDays.value = []
  playIndex.value = 0
  try {
    const [trackData, latestData, days] = await Promise.all([
      getLocationTrack(targetElderId, targetDate),
      getLatestLocation(targetElderId),
      getLocationDays(targetElderId, 14)
    ])
    if (seq !== loadSeq) return
    track.value = trackData
    latest.value = latestData
    recentDays.value = days
    playIndex.value = Math.max((trackData?.points?.length || 1) - 1, 0)
  } catch (error) {
    if (seq !== loadSeq) return
    loadFailed.value = true
    ElMessage.error(error?.response?.data?.message || '定位数据加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function togglePlay() {
  if (playing.value) {
    pause()
    return
  }
  if (points.value.length < 2) return
  if (playIndex.value >= points.value.length - 1) playIndex.value = 0
  playing.value = true
  playTimer = window.setInterval(() => {
    if (playIndex.value >= points.value.length - 1) {
      pause()
      return
    }
    playIndex.value += 1
  }, 260)
}

function pause() {
  playing.value = false
  if (playTimer) {
    window.clearInterval(playTimer)
    playTimer = null
  }
}

async function generateDemoTrail() {
  if (!elderId.value) return
  seeding.value = true
  try {
    const result = await simulateLocationTrail(date.value, elderId.value)
    if (result.code !== 0) {
      ElMessage.error(result.message || '生成失败')
      return
    }
    ElMessage.success(`已生成 ${result.data.createdPoints} 个定位点`)
    await loadTrack()
  } catch (error) {
    ElMessage.error(error?.response?.data?.message || '生成演示轨迹失败')
  } finally {
    seeding.value = false
  }
}

// ---------------------------------------------------------------------
// 电子围栏
// ---------------------------------------------------------------------
const fenceDialog = ref(false)
const savingFence = ref(false)
const fenceForm = reactive({
  id: null,
  name: '日常活动范围',
  centerLng: 116.4815,
  centerLat: 39.9905,
  radius: 800,
  enabled: true
})

function openFenceDialog(fence) {
  if (fence) {
    Object.assign(fenceForm, {
      id: fence.id,
      name: fence.name,
      centerLng: Number(fence.centerLng),
      centerLat: Number(fence.centerLat),
      radius: fence.radius,
      enabled: !!fence.enabled
    })
  } else {
    Object.assign(fenceForm, {
      id: null,
      name: '日常活动范围',
      centerLng: Number(home.value.lng) || 116.4815,
      centerLat: Number(home.value.lat) || 39.9905,
      radius: 800,
      enabled: true
    })
  }
  fenceDialog.value = true
}

async function submitFence() {
  savingFence.value = true
  try {
    const response = await saveGeofence(elderId.value, { ...fenceForm })
    if (response.code !== 0) {
      ElMessage.error(response.message || '保存失败')
      return
    }
    ElMessage.success('围栏已保存')
    fenceDialog.value = false
    await loadTrack()
  } catch (error) {
    ElMessage.error(error?.response?.data?.message || '保存围栏失败')
  } finally {
    savingFence.value = false
  }
}

async function removeFence(fence) {
  try {
    await ElMessageBox.confirm(`确认删除围栏「${fence.name}」？删除后越界将不再告警。`, '删除确认', {
      type: 'warning'
    })
  } catch {
    return
  }
  const response = await deleteGeofence(elderId.value, fence.id)
  if (response.code !== 0) {
    ElMessage.error(response.message || '删除失败')
    return
  }
  ElMessage.success('围栏已删除')
  await loadTrack()
}

onMounted(loadTrack)
onBeforeUnmount(pause)
</script>

<style scoped>
.page-sub {
  margin: 0;
  font-size: 13px;
  color: var(--app-text-muted);
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.fence-alert {
  margin-bottom: 16px;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin-bottom: 16px;
}

.stat-card {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 18px 20px;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
  transition: transform var(--app-transition), box-shadow var(--app-transition);
}

.stat-card:hover {
  transform: translateY(-2px);
  box-shadow: var(--app-shadow-md);
}

.stat-card.is-alert {
  border-color: #fecaca;
  background: linear-gradient(180deg, #fff7f7, #ffffff);
}

.stat-label {
  font-size: 12.5px;
  color: var(--app-text-muted);
}

.stat-value {
  font-size: 26px;
  font-weight: 700;
  color: var(--app-text);
  letter-spacing: 0.3px;
}

.stat-value small {
  margin-left: 3px;
  font-size: 13px;
  font-weight: 500;
  color: var(--app-text-muted);
}

.stat-time {
  font-size: 24px;
  font-variant-numeric: tabular-nums;
}

.stat-foot {
  font-size: 11.5px;
  color: var(--app-text-muted);
}

.location-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: 16px;
  align-items: start;
}

.panel {
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
  padding: 16px 18px;
}

.map-panel {
  padding: 16px;
}

.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.panel-head h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 650;
  color: var(--app-text);
}

.panel-sub {
  display: block;
  margin-top: 3px;
  font-size: 12px;
  color: var(--app-text-muted);
}

.map-wrap {
  height: 480px;
  border-radius: var(--app-radius-md);
  overflow: hidden;
}

.playback {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-top: 14px;
  padding: 8px 12px;
  background: #f8fbfc;
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md);
}

.playback-slider {
  flex: 1;
}

.playback-time {
  min-width: 52px;
  text-align: right;
  font-size: 13px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--app-primary-dark);
}

.side-col {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.current-box {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.current-address {
  margin: 0 0 4px;
  font-size: 13.5px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--app-text);
}

.meta-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  color: var(--app-text-muted);
}

.meta-row b {
  font-weight: 600;
  color: var(--app-text-sub);
}

.stop-list,
.fence-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 240px;
  overflow-y: auto;
}

.stop-item {
  display: flex;
  gap: 10px;
  padding: 10px;
  background: #fafcfc;
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-sm);
}

.stop-index {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  font-size: 11px;
  font-weight: 700;
  color: #ffffff;
  background: var(--app-accent);
}

.stop-body {
  min-width: 0;
}

.stop-address {
  margin: 0 0 3px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text);
}

.stop-time {
  font-size: 11.5px;
  color: var(--app-text-muted);
}

.fence-item {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  padding: 10px;
  background: #fafcfc;
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-sm);
}

.fence-info {
  min-width: 0;
}

.fence-name {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 4px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text);
}

.fence-meta {
  font-size: 11px;
  color: var(--app-text-muted);
}

.fence-actions {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 2px;
}

.day-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.day-chip {
  display: inline-flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  padding: 7px 12px;
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text-sub);
  background: #f8fbfc;
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-sm);
  cursor: pointer;
  transition: all var(--app-transition);
}

.day-chip span {
  font-size: 10.5px;
  font-weight: 400;
  color: var(--app-text-muted);
}

.day-chip:hover {
  border-color: #a7e5dd;
}

.day-chip.active {
  color: var(--app-primary-dark);
  background: var(--app-primary-soft);
  border-color: #a7e5dd;
}

.coord-inputs {
  display: flex;
  gap: 10px;
  width: 100%;
}

.coord-inputs :deep(.el-input-number) {
  flex: 1;
}

@media (max-width: 1180px) {
  .location-grid {
    grid-template-columns: 1fr;
  }

  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 720px) {
  .stat-grid {
    grid-template-columns: 1fr;
  }

  .map-wrap {
    height: 360px;
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 地图与轨迹容器尺寸不动，只优化卡片外壳、时间线与地址信息条 */
.page-sub {
  font-size: 12.5px;
  line-height: 1.75;
}

.stat-card {
  padding: 18px 20px 17px;
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.04), 0 16px 34px -26px rgba(10, 47, 43, 0.34);
}

.stat-card.is-alert {
  border-color: rgba(217, 85, 99, 0.26);
  background: linear-gradient(180deg, rgba(217, 85, 99, 0.07), rgba(255, 253, 248, 0.98) 64%);
}

.stat-label {
  font-size: 11.5px;
  letter-spacing: 0.04em;
}

.stat-value {
  font-size: 30px;
  font-weight: 750;
  letter-spacing: -0.01em;
  font-variant-numeric: tabular-nums;
  color: var(--app-ink, #082521);
}

.stat-value small {
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 0.04em;
}

.stat-time {
  font-size: 26px;
}

.stat-foot {
  font-size: 11px;
}

.panel {
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.04), 0 14px 30px -26px rgba(10, 47, 43, 0.3);
}

.panel-head {
  margin-bottom: 14px;
}

.panel-head h3 {
  font-size: 15.5px;
  font-weight: 720;
  letter-spacing: -0.01em;
  color: var(--app-ink, #082521);
}

.map-wrap {
  background: var(--app-surface-2, #faf7ef);
  box-shadow: inset 0 0 0 1px var(--app-border, rgba(16, 39, 36, 0.09));
}

.playback {
  padding: 9px 14px;
  background: var(--app-surface-2, #faf7ef);
}

.playback-time {
  font-size: 13px;
  font-weight: 700;
  color: var(--app-primary, #0f766e);
}

.current-address {
  font-size: 14px;
  font-weight: 700;
  line-height: 1.6;
  letter-spacing: -0.01em;
}

.meta-row {
  padding: 6px 0;
  border-bottom: 1px dashed var(--app-border, rgba(16, 39, 36, 0.09));
}

.meta-row:last-child {
  padding-bottom: 0;
  border-bottom: 0;
}

.meta-row b {
  font-variant-numeric: tabular-nums;
}

.stop-item,
.fence-item {
  padding: 11px 12px;
  background: var(--app-surface-2, #faf7ef);
}

.stop-index {
  font-variant-numeric: tabular-nums;
  box-shadow: 0 0 0 3px rgba(217, 154, 78, 0.16);
}

.stop-address,
.fence-name {
  font-weight: 650;
}

.day-chip {
  padding: 8px 13px;
  background: var(--app-surface-2, #faf7ef);
  transition: transform var(--app-transition, 0.24s ease),
    border-color var(--app-transition, 0.24s ease),
    background var(--app-transition, 0.24s ease),
    color var(--app-transition, 0.24s ease);
}

.day-chip:hover {
  transform: translateY(-1px);
}

.day-chip.active {
  border-color: rgba(15, 118, 110, 0.28);
  color: var(--app-primary, #0f766e);
}

@media (max-width: 720px) {
  .stat-value {
    font-size: 26px;
  }

  .stat-time {
    font-size: 23px;
  }
}
</style>

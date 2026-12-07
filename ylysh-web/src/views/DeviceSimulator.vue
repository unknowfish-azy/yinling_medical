<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getIotDevices, getIotEvents, reportIotEvent } from '../api/iot'
import { simulateLocationAway, simulateLocationTrail } from '../api/location'

defineProps({
  embedded: { type: Boolean, default: false }
})

const devices = ref([])
const events = ref([])
const loading = ref(false)
const reporting = ref('')
const lastResult = ref(null)
const customBpm = ref(132)
const seedingTrail = ref(false)
const awayLoading = ref(false)

const eventLabels = {
  box_open: '药盒开盒',
  heart_rate: '心率上报',
  temp: '体温上报',
  fall: '跌倒检测',
  sos: '一键呼救',
  location: '定位上报',
  offline: '设备离线'
}

const onlineCount = computed(() => devices.value.filter((device) => device.status === 1).length)

async function load() {
  loading.value = true
  try {
    const [deviceList, eventList] = await Promise.all([getIotDevices(), getIotEvents({ limit: 20 })])
    devices.value = deviceList
    events.value = eventList
  } catch {
    // 拦截器已提示
  } finally {
    loading.value = false
  }
}

async function simulate(device, eventType, valueInt, valueText) {
  if (!device) return
  reporting.value = `${device.deviceSn}-${eventType}`
  try {
    const body = await reportIotEvent({
      deviceSn: device.deviceSn,
      eventType,
      valueInt,
      valueText,
      // H-R1：模拟器上报统一携带来源标记，后端据此只落流水、不触发真实告警/工单/推送
      sourceType: 'demo'
    })
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '上报失败')
      return
    }
    const data = body.data || {}
    if (data.duplicate) {
      lastResult.value = { ...data, eventType }
      ElMessage.warning(data.message || '重复上报已忽略')
      return
    }
    lastResult.value = { ...data, eventType }
    if (data.demo) {
      ElMessage.success(data.message || '演示上报成功：仅记录流水，未触发真实告警/工单/推送')
    } else {
      ElMessage.success('设备上报成功，联动规则已执行')
    }
    await load()
  } catch {
    // 拦截器已提示
  } finally {
    reporting.value = ''
  }
}

function boxDevice(device) {
  return device.deviceType === 'box'
}

function sendCustomBpm(device) {
  const bpm = Number(customBpm.value)
  if (!bpm || bpm < 30 || bpm > 220) {
    ElMessage.warning('请输入 30 ~ 220 之间的心率值')
    return
  }
  simulate(device, 'heart_rate', bpm, `手动模拟心率 ${bpm} bpm`)
}

/** 生成一天生活轨迹，用于定位轨迹页演示 */
async function generateTrail() {
  seedingTrail.value = true
  try {
    const body = await simulateLocationTrail()
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '生成失败')
      return
    }
    ElMessage.success(
      `已生成 ${body.data.createdPoints} 个演示定位点（source=demo）：仅作链路演示，不计入统计与实时位置口径`
    )
    await load()
  } catch {
    // 拦截器已提示
  } finally {
    seedingTrail.value = false
  }
}

/** 模拟老人走出电子围栏，验证走失预警闭环 */
async function simulateAwayFence() {
  awayLoading.value = true
  try {
    const body = await simulateLocationAway()
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '模拟失败')
      return
    }
    ElMessage.success(
      '演示越界点已记录并标记 source=demo：不会触发真实家属告警、通知与社区工单'
    )
    await load()
  } catch {
    // 拦截器已提示
  } finally {
    awayLoading.value = false
  }
}

function levelType(level) {
  if (level === 'danger') return 'danger'
  if (level === 'warning') return 'warning'
  return 'success'
}

function levelLabel(level) {
  if (level === 'danger') return '危险'
  if (level === 'warning') return '注意'
  return '正常'
}

onMounted(load)
</script>

<template>
  <div class="simulator page" v-loading="loading">
    <div class="page-header">
      <div>
        <h2>IoT 设备模拟器</h2>
        <p class="sub">
          模拟真实智能药盒与手环上报，统一携带 <b>sourceType=demo</b> 来源标记：仅记录事件流水用于演示，不触发真实告警、社区工单与家属推送，也不计入统计指标。心率/跌倒/SOS 的真实联动请在已授权的真实设备上验证。
        </p>
      </div>
      <div class="head-actions">
        <el-tag type="success" effect="plain">在线设备 {{ onlineCount }}/{{ devices.length }}</el-tag>
        <el-button size="small" plain @click="load">刷新</el-button>
      </div>
    </div>

    <div class="device-grid">
      <div v-for="device in devices" :key="device.deviceSn" class="device-card">
        <div class="device-head">
          <div>
            <div class="device-name">
              {{ device.deviceName }}
              <el-tag size="small" effect="plain">{{ boxDevice(device) ? '智能药盒' : '智能手环' }}</el-tag>
            </div>
            <div class="device-meta">
              {{ device.deviceSn }} · {{ device.model }} · 固件 {{ device.firmware }}
            </div>
          </div>
          <div class="device-status">
            <span class="dot" :class="{ online: device.status === 1 }"></span>
            {{ device.status === 1 ? '在线' : '离线' }}
          </div>
        </div>

        <div class="device-body">
          <div class="metric">
            <span>电量</span>
            <b>{{ device.battery }}%</b>
          </div>
          <div class="metric">
            <span>归属老人</span>
            <b>{{ device.elderName || '未绑定' }}</b>
          </div>
          <div class="metric">
            <span>最近上报</span>
            <b class="muted">{{ device.lastSeen || '暂无' }}</b>
          </div>
        </div>

        <div v-if="boxDevice(device)" class="actions">
          <el-button
            type="primary"
            :loading="reporting === `${device.deviceSn}-box_open`"
            @click="simulate(device, 'box_open', null, '模拟开盒：老人取药')"
          >
            模拟开盒取药
          </el-button>
          <el-button
            plain
            :loading="reporting === `${device.deviceSn}-offline`"
            @click="simulate(device, 'offline', null, '模拟设备离线')"
          >
            模拟离线
          </el-button>
        </div>

        <div v-else class="actions band-actions">
          <el-button
            plain
            :loading="reporting === `${device.deviceSn}-heart_rate`"
            @click="simulate(device, 'heart_rate', 72, '模拟正常心率 72 bpm')"
          >
            正常心率 72
          </el-button>
          <el-button
            type="warning"
            :loading="reporting === `${device.deviceSn}-heart_rate`"
            @click="simulate(device, 'heart_rate', 118, '模拟心率偏高 118 bpm')"
          >
            心率偏高 118
          </el-button>
          <el-button
            type="danger"
            :loading="reporting === `${device.deviceSn}-heart_rate`"
            @click="simulate(device, 'heart_rate', 132, '模拟心率异常 132 bpm')"
          >
            心率异常 132
          </el-button>
          <el-button
            type="danger"
            plain
            :loading="reporting === `${device.deviceSn}-fall`"
            @click="simulate(device, 'fall', null, '模拟检测到跌倒')"
          >
            跌倒
          </el-button>
          <el-button
            type="danger"
            :loading="reporting === `${device.deviceSn}-sos`"
            @click="simulate(device, 'sos', null, '模拟一键呼救')"
          >
            一键 SOS
          </el-button>
          <div class="custom-bpm">
            <el-input-number v-model="customBpm" :min="30" :max="220" size="small" controls-position="right" />
            <el-button size="small" :loading="reporting === `${device.deviceSn}-heart_rate`" @click="sendCustomBpm(device)">
              自定义心率上报
            </el-button>
          </div>
          <div v-if="!embedded" class="custom-bpm">
            <el-button size="small" type="primary" plain :loading="seedingTrail" @click="generateTrail">
              生成一天轨迹
            </el-button>
            <el-button size="small" type="danger" plain :loading="awayLoading" @click="simulateAwayFence">
              模拟走出围栏
            </el-button>
          </div>
        </div>
      </div>
    </div>

    <div class="bottom-grid">
      <div class="panel">
        <div class="panel-title">最近一次联动结果</div>
        <template v-if="lastResult">
          <div class="result-row">
            <span>事件</span>
            <b>{{ eventLabels[lastResult.eventType] || lastResult.eventType }}</b>
          </div>
          <div class="result-row">
            <span>设备</span>
            <b>{{ lastResult.deviceSn }}</b>
          </div>
          <div class="result-row">
            <span>级别</span>
            <el-tag :type="levelType(lastResult.level)" size="small">{{ levelLabel(lastResult.level) }}</el-tag>
          </div>
          <div v-if="lastResult.autoConfirmed" class="result-row">
            <span>自动核销</span>
            <b class="ok">{{ lastResult.autoConfirmed }} 条待确认用药记录</b>
          </div>
          <div v-if="lastResult.emergencyId" class="result-row">
            <span>紧急呼救</span>
            <b class="danger">已生成呼救事件 #{{ lastResult.emergencyId }}，家属端实时告警</b>
          </div>
          <div v-if="lastResult.workOrderId" class="result-row">
            <span>社区工单</span>
            <b class="danger">已自动派单 #{{ lastResult.workOrderId }}，SLA 15 分钟</b>
          </div>
          <div v-if="!lastResult.autoConfirmed && !lastResult.emergencyId" class="result-row">
            <span>联动</span>
            <b class="muted">仅记录事件流水，未触发告警</b>
          </div>
        </template>
        <div v-else class="empty">点击设备按钮模拟一次上报，这里会显示联动结果</div>

        <div class="protocol">
          <div class="protocol-title">设备上报协议（真实设备同款）</div>
          <pre>POST /api/iot/report
{
  "deviceSn": "BAND-WXL-001",
  "eventType": "heart_rate",
  "valueInt": 132,
  "valueText": "心率异常",
  "sourceType": "demo"   // real | demo | simulated；演示来源不触发真实联动与统计
}</pre>
        </div>
      </div>

      <div class="panel">
        <div class="panel-head">
          <div class="panel-title">设备事件流水</div>
          <span class="muted">最近 20 条</span>
        </div>
        <div class="timeline">
          <div v-for="event in events" :key="event.id" class="timeline-item">
            <el-tag :type="levelType(event.level)" size="small" effect="plain" class="timeline-tag">
              {{ eventLabels[event.eventType] || event.eventType }}
            </el-tag>
            <div class="timeline-main">
              <div class="timeline-text">{{ event.valueText }}</div>
              <div class="timeline-meta">{{ event.deviceSn }} · {{ event.createTime }}</div>
            </div>
          </div>
          <div v-if="!events.length" class="empty">暂无设备事件</div>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.simulator {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.device-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(360px, 1fr));
  gap: 16px;
}

.device-card {
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
  padding: 16px;
  transition: box-shadow var(--app-transition), transform var(--app-transition),
    border-color var(--app-transition);
}

.device-card:hover {
  transform: translateY(-2px);
  border-color: var(--app-border-strong);
  box-shadow: var(--app-shadow-md);
}

.device-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.device-name {
  font-size: 15px;
  font-weight: 600;
  color: var(--app-text);
  display: flex;
  gap: 8px;
  align-items: center;
}

.device-meta {
  margin-top: 4px;
  font-size: 12px;
  color: var(--app-text-muted);
}

.device-status {
  font-size: 12px;
  color: var(--app-text-muted);
  display: flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}

.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #cbd5e1;
}

.dot.online {
  background: #10b981;
  box-shadow: 0 0 0 3px rgba(16, 185, 129, 0.15);
}

.device-body {
  display: flex;
  gap: 22px;
  margin: 14px 0;
}

.metric {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 12px;
  color: var(--app-text-muted);
}

.metric b {
  font-size: 13px;
  color: var(--app-text);
}

.metric b.muted {
  font-size: 12px;
  color: var(--app-text-muted);
  font-weight: 400;
}

.actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  border-top: 1px dashed var(--app-border);
  padding-top: 12px;
}

.band-actions {
  gap: 6px;
}

.custom-bpm {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 4px;
}

.bottom-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 16px;
}

.panel {
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
  padding: 16px 18px;
}

.panel-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text);
  margin-bottom: 10px;
}

.panel-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.result-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 7px 0;
  border-bottom: 1px dashed var(--app-border);
  font-size: 13px;
}

.result-row span {
  width: 74px;
  color: var(--app-text-muted);
  flex-shrink: 0;
}

.result-row b {
  color: var(--app-text);
  font-weight: 500;
}

.result-row b.ok {
  color: var(--app-primary);
}

.result-row b.danger {
  color: #dc2626;
}

.result-row b.muted {
  color: var(--app-text-muted);
  font-weight: 400;
}

.empty {
  padding: 26px 0;
  text-align: center;
  font-size: 13px;
  color: var(--app-text-muted);
}

.muted {
  font-size: 12px;
  color: var(--app-text-muted);
}

.protocol {
  margin-top: 14px;
  padding: 12px;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: 10px;
}

.protocol-title {
  font-size: 12px;
  color: var(--app-text-muted);
  margin-bottom: 6px;
}

.protocol pre {
  margin: 0;
  font-size: 11px;
  color: var(--app-text-sub);
  line-height: 1.6;
  white-space: pre-wrap;
}

.timeline {
  max-height: 300px;
  overflow-y: auto;
}

.timeline-item {
  display: flex;
  gap: 10px;
  padding: 8px 0;
  border-bottom: 1px dashed var(--app-border);
  align-items: flex-start;
}

.timeline-tag {
  flex-shrink: 0;
  margin-top: 2px;
}

.timeline-text {
  font-size: 13px;
  color: #334155;
}

.timeline-meta {
  margin-top: 3px;
  font-size: 11px;
  color: var(--app-text-muted);
}

@media (max-width: 1100px) {
  .bottom-grid {
    grid-template-columns: 1fr;
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 设备卡保留终端感（等宽数字、协议块），但底色与状态改为浅底胶囊 */
.device-card {
  padding: 18px;
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.04), 0 18px 40px -30px rgba(10, 47, 43, 0.36);
}

.device-card:hover {
  transform: translateY(-3px);
}

.device-name {
  font-size: 16px;
  font-weight: 720;
  letter-spacing: -0.01em;
  color: var(--app-ink, #082521);
}

.device-meta {
  font-size: 11px;
  letter-spacing: 0.03em;
  color: var(--app-text-muted, #8a9a94);
  font-variant-numeric: tabular-nums;
}

.device-status {
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--app-surface-2, #faf7ef);
  box-shadow: inset 0 0 0 1px var(--app-border, rgba(16, 39, 36, 0.09));
  font-size: 11.5px;
  color: var(--app-text-sub, #4d605b);
}

.dot {
  background: #c3cbc7;
}

.dot.online {
  background: var(--app-mint, #3dd6bf);
  box-shadow: 0 0 0 3px rgba(61, 214, 191, 0.2);
}

.device-body {
  gap: 26px;
  margin: 0 0 12px;
  padding: 12px 0 0;
  border-top: 1px dashed var(--app-border, rgba(16, 39, 36, 0.09));
}

.metric {
  font-size: 11px;
  letter-spacing: 0.04em;
  color: var(--app-text-muted, #8a9a94);
}

.metric b {
  font-size: 13.5px;
  font-weight: 700;
  color: var(--app-ink, #082521);
  font-variant-numeric: tabular-nums;
}

.metric b.muted {
  font-size: 11.5px;
  font-weight: 400;
  color: var(--app-text-muted, #8a9a94);
}

.actions {
  padding-top: 14px;
  border-top: 1px dashed var(--app-border, rgba(16, 39, 36, 0.09));
}

.panel {
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.04), 0 14px 30px -26px rgba(10, 47, 43, 0.3);
}

.panel-title {
  font-size: 15px;
  font-weight: 720;
  letter-spacing: -0.01em;
  color: var(--app-ink, #082521);
}

.result-row {
  padding: 8px 0;
  border-bottom: 1px dashed var(--app-border, rgba(16, 39, 36, 0.09));
}

.result-row span {
  font-size: 11.5px;
  letter-spacing: 0.03em;
  color: var(--app-text-muted, #8a9a94);
}

.result-row b {
  color: var(--app-text, #102724);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.result-row b.ok {
  color: var(--app-primary, #0f766e);
}

.result-row b.danger {
  color: var(--app-danger, #d95563);
}

.protocol {
  padding: 12px 14px;
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
  background: var(--app-surface-2, #faf7ef);
}

.protocol-title {
  font-size: 11px;
  letter-spacing: 0.05em;
  color: var(--app-text-muted, #8a9a94);
}

.protocol pre {
  font-family: 'JetBrains Mono', 'Consolas', monospace;
  font-size: 11px;
  line-height: 1.75;
  color: var(--app-text-sub, #4d605b);
}

.timeline-item {
  padding: 9px 0;
  border-bottom: 1px dashed var(--app-border, rgba(16, 39, 36, 0.09));
}

.timeline-text {
  font-size: 12.5px;
  line-height: 1.65;
  color: var(--app-text-sub, #4d605b);
}

.timeline-meta {
  font-size: 10.5px;
  letter-spacing: 0.02em;
  color: var(--app-text-muted, #8a9a94);
  font-variant-numeric: tabular-nums;
}

.empty {
  font-size: 12.5px;
  color: var(--app-text-muted, #8a9a94);
}

.muted {
  font-size: 11.5px;
  color: var(--app-text-muted, #8a9a94);
}

@media (max-width: 640px) {
  .device-grid {
    gap: 12px;
  }

  .device-body {
    gap: 18px;
  }
}
</style>

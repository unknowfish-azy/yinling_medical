<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getIotDevices, getIotEvents, reportIotEvent } from '../api/iot'
import { simulateLocationAway, simulateLocationTrail } from '../api/location'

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
      valueText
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
    ElMessage.success('设备上报成功，联动规则已执行')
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
    ElMessage.success(`已生成 ${body.data.createdPoints} 个定位点，可到「老人定位轨迹」页查看`)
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
      body.data.alertTriggered
        ? '已触发围栏越界：家属已收到告警，社区已生成高风险工单'
        : '定位已上报（未触发告警，请确认围栏已启用）'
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
          模拟真实智能药盒与手环上报：开盒自动核销待确认用药；心率异常、跌倒、SOS 会实时推送家属并自动生成社区工单；手环定位可生成一天轨迹，走出电子围栏触发走失预警。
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
          <div class="custom-bpm">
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
  "valueText": "心率异常"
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
  color: #1e293b;
  display: flex;
  gap: 8px;
  align-items: center;
}

.device-meta {
  margin-top: 4px;
  font-size: 12px;
  color: #8a9199;
}

.device-status {
  font-size: 12px;
  color: #64748b;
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
  color: #8a9199;
}

.metric b {
  font-size: 13px;
  color: #1e293b;
}

.metric b.muted {
  font-size: 12px;
  color: #8a9199;
  font-weight: 400;
}

.actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  border-top: 1px dashed #eef2f7;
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
  color: #1e293b;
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
  border-bottom: 1px dashed #f1f5f9;
  font-size: 13px;
}

.result-row span {
  width: 74px;
  color: #8a9199;
  flex-shrink: 0;
}

.result-row b {
  color: #1e293b;
  font-weight: 500;
}

.result-row b.ok {
  color: #0d9488;
}

.result-row b.danger {
  color: #dc2626;
}

.result-row b.muted {
  color: #8a9199;
  font-weight: 400;
}

.empty {
  padding: 26px 0;
  text-align: center;
  font-size: 13px;
  color: #9aa5b1;
}

.muted {
  font-size: 12px;
  color: #8a9199;
}

.protocol {
  margin-top: 14px;
  padding: 12px;
  background: #f8fafc;
  border-radius: 8px;
}

.protocol-title {
  font-size: 12px;
  color: #64748b;
  margin-bottom: 6px;
}

.protocol pre {
  margin: 0;
  font-size: 11px;
  color: #475569;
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
  border-bottom: 1px dashed #f1f5f9;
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
  color: #9aa5b1;
}

@media (max-width: 1100px) {
  .bottom-grid {
    grid-template-columns: 1fr;
  }
}
</style>

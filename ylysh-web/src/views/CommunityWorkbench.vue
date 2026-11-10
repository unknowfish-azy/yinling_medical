<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import echarts from '../utils/echarts'
import {
  acceptCommunityOrder,
  createCommunityOrder,
  finishCommunityOrder,
  getCommunityDashboard,
  getCommunityDevices,
  getCommunityElders,
  getCommunityLocations,
  getCommunityOrders
} from '../api/community'
import { clearCommunityAuth, getCommunityUser } from '../utils/auth'
import TrajectoryMap from '../components/TrajectoryMap.vue'

const router = useRouter()
const user = getCommunityUser()

const dashboard = ref({})
const orders = ref([])
const devices = ref([])
const elders = ref([])
const locations = ref([])
const loading = ref(false)
const activeStatus = ref('')
const onlyMine = ref(false)
const nowTs = ref(Date.now())

const detailVisible = ref(false)
const currentOrder = ref(null)
const finishVisible = ref(false)
const finishForm = reactive({ remark: '' })
const finishingId = ref(null)
const createVisible = ref(false)
const createForm = reactive({ elderId: null, title: '', content: '', riskLevel: 'medium' })
const creating = ref(false)

const trendRef = ref(null)
let trendChart = null
let refreshTimer = null
let tickTimer = null

const kpis = computed(() => {
  const d = dashboard.value || {}
  return [
    { label: '待接单', value: d.pending ?? 0, suffix: '单', color: '#2563eb' },
    { label: '处理中', value: d.processing ?? 0, suffix: '单', color: '#0d9488' },
    { label: '今日新增', value: d.todayNew ?? 0, suffix: '单', color: '#7c3aed' },
    { label: 'SLA 超时', value: d.overdue ?? 0, suffix: '单', color: '#dc2626' },
    { label: '平均响应', value: d.avgAcceptMinutes ?? 0, suffix: '分钟', color: '#ea580c' },
    { label: '设备在线率', value: d.deviceOnlineRate ?? 100, suffix: '%', color: '#0891b2' }
  ]
})

const locationMarkers = computed(() =>
  locations.value
    .filter((item) => item.hasLocation)
    .map((item) => ({
      lng: item.lng,
      lat: item.lat,
      elderName: item.elderName,
      outsideFence: item.outsideFence,
      online: item.online
    }))
)

const outsideCount = computed(() => locations.value.filter((item) => item.outsideFence).length)

const statusTabs = computed(() => [
  { label: `全部 ${dashboard.value?.total ?? 0}`, value: '' },
  { label: `待接单 ${dashboard.value?.pending ?? 0}`, value: 0 },
  { label: `处理中 ${dashboard.value?.processing ?? 0}`, value: 1 },
  { label: `已完成 ${dashboard.value?.done ?? 0}`, value: 2 },
  { label: `已超时 ${dashboard.value?.overdue ?? 0}`, value: 3 }
])

async function loadAll(silent = false) {
  if (!silent) loading.value = true
  try {
    const [dash, list, dev, loc] = await Promise.all([
      getCommunityDashboard(),
      getCommunityOrders({ status: activeStatus.value, mine: onlyMine.value }),
      getCommunityDevices(),
      getCommunityLocations()
    ])
    dashboard.value = dash || {}
    orders.value = list
    devices.value = dev
    locations.value = loc
    await nextTick()
    renderTrend()
  } catch {
    // 错误提示由 request 拦截器统一处理
  } finally {
    loading.value = false
  }
}

function renderTrend() {
  if (!trendRef.value) return
  if (!trendChart) trendChart = echarts.init(trendRef.value)
  const trend = dashboard.value?.trend || []
  trendChart.setOption({
    grid: { left: 34, right: 12, top: 30, bottom: 24 },
    tooltip: { trigger: 'axis' },
    legend: { data: ['新建工单', '完成工单'], top: 0, textStyle: { fontSize: 11 } },
    xAxis: { type: 'category', data: trend.map((item) => item.date), axisLine: { lineStyle: { color: '#cbd5e1' } } },
    yAxis: { type: 'value', minInterval: 1, splitLine: { lineStyle: { color: '#f1f5f9' } } },
    series: [
      {
        name: '新建工单',
        type: 'bar',
        data: trend.map((item) => item.created),
        barWidth: 12,
        itemStyle: { borderRadius: [4, 4, 0, 0], color: '#60a5fa' }
      },
      {
        name: '完成工单',
        type: 'line',
        smooth: true,
        data: trend.map((item) => item.finished),
        symbolSize: 6,
        itemStyle: { color: '#0d9488' },
        areaStyle: { color: 'rgba(13,148,136,0.08)' }
      }
    ]
  })
}

function parseTime(text) {
  return text ? new Date(String(text).replace(' ', 'T')).getTime() : 0
}

function slaText(row) {
  if (row.status === 2) return '已完成'
  const deadline = parseTime(row.deadline)
  if (!deadline) return '—'
  const diff = deadline - nowTs.value
  if (diff <= 0) return '已超时'
  const minutes = Math.floor(diff / 60000)
  const seconds = Math.floor((diff % 60000) / 1000)
  return `${minutes}分${String(seconds).padStart(2, '0')}秒`
}

function slaClass(row) {
  if (row.status === 2) return 'sla-done'
  const deadline = parseTime(row.deadline)
  if (deadline && deadline - nowTs.value <= 0) return 'sla-danger'
  if (deadline && deadline - nowTs.value <= 5 * 60000) return 'sla-warn'
  return 'sla-normal'
}

function statusType(row) {
  if (row.status === 2) return 'success'
  if (row.status === 3) return 'danger'
  if (row.status === 1) return 'warning'
  return 'info'
}

function riskType(level) {
  if (level === 'high') return 'danger'
  if (level === 'low') return 'success'
  return 'warning'
}

function openDetail(row) {
  currentOrder.value = row
  detailVisible.value = true
}

async function accept(row) {
  try {
    const body = await acceptCommunityOrder(row.id)
    if (body?.code === 0) {
      ElMessage.success('已接单，请在 SLA 时限内完成处置')
      await loadAll(true)
    } else {
      ElMessage.warning(body?.message || '接单失败')
    }
  } catch {
    // 拦截器已提示
  }
}

function openFinish(row) {
  finishingId.value = row.id
  finishForm.remark = ''
  finishVisible.value = true
}

async function submitFinish() {
  try {
    const body = await finishCommunityOrder(finishingId.value, finishForm.remark)
    if (body?.code === 0) {
      ElMessage.success('工单已完成，干预闭环已记录')
      finishVisible.value = false
      await loadAll(true)
    } else {
      ElMessage.warning(body?.message || '完成失败')
    }
  } catch {
    // 拦截器已提示
  }
}

async function openCreate() {
  createForm.elderId = null
  createForm.title = ''
  createForm.content = ''
  createForm.riskLevel = 'medium'
  createVisible.value = true
  if (!elders.value.length) {
    try {
      elders.value = await getCommunityElders()
    } catch {
      // 拦截器已提示
    }
  }
}

async function submitCreate() {
  if (!createForm.elderId) {
    ElMessage.warning('请选择需要关怀的老人')
    return
  }
  if (!createForm.title.trim()) {
    ElMessage.warning('请填写工单标题')
    return
  }
  creating.value = true
  try {
    const body = await createCommunityOrder({
      elderId: createForm.elderId,
      title: createForm.title.trim(),
      content: createForm.content.trim(),
      riskLevel: createForm.riskLevel
    })
    if (body?.code === 0) {
      ElMessage.success(`工单已创建并自动派单：${body.data?.orderNo || ''}`)
      createVisible.value = false
      await loadAll(true)
    } else {
      ElMessage.warning(body?.message || '创建失败')
    }
  } catch {
    // 拦截器已提示
  } finally {
    creating.value = false
  }
}

function logout() {
  clearCommunityAuth()
  router.replace('/community/login')
}

onMounted(() => {
  loadAll()
  refreshTimer = window.setInterval(() => loadAll(true), 10000)
  tickTimer = window.setInterval(() => {
    nowTs.value = Date.now()
  }, 1000)
})

onBeforeUnmount(() => {
  if (refreshTimer) window.clearInterval(refreshTimer)
  if (tickTimer) window.clearInterval(tickTimer)
  if (trendChart) trendChart.dispose()
})
</script>

<template>
  <div class="workbench">
    <header class="topbar">
      <div class="brand">
        <div class="logo">社</div>
        <div>
          <div class="brand-title">社区协同工作台</div>
          <div class="brand-sub">
            {{ user?.community || '朝阳社区' }} · {{ user?.roleLabel || '网格员' }} {{ user?.realName || '' }}
          </div>
        </div>
      </div>
      <div class="topbar-actions">
        <el-tag type="success" effect="plain" size="small">实时刷新 · 10 秒</el-tag>
        <el-button size="small" plain @click="openCreate">＋ 手工建单</el-button>
        <el-button size="small" plain @click="router.push('/dashboard')">家属端</el-button>
        <el-button size="small" text type="danger" @click="logout">退出</el-button>
      </div>
    </header>

    <main class="content" v-loading="loading">
      <section class="kpi-grid">
        <div v-for="item in kpis" :key="item.label" class="kpi-card">
          <div class="kpi-label">{{ item.label }}</div>
          <div class="kpi-value" :style="{ color: item.color }">
            {{ item.value }}<span class="kpi-suffix">{{ item.suffix }}</span>
          </div>
        </div>
      </section>

      <section class="panel-row">
        <div class="panel orders-panel">
          <div class="panel-head">
            <div>
              <div class="panel-title">社区工单</div>
              <div class="panel-sub">SOS、心率异常自动生成工单；漏服关怀可手工建单</div>
            </div>
            <div class="filters">
              <el-checkbox v-model="onlyMine" label="只看我的" border size="small" @change="loadAll()" />
            </div>
          </div>

          <el-radio-group v-model="activeStatus" size="small" class="status-tabs" @change="loadAll()">
            <el-radio-button v-for="tab in statusTabs" :key="String(tab.value)" :value="tab.value">
              {{ tab.label }}
            </el-radio-button>
          </el-radio-group>

          <el-table :data="orders" size="small" class="order-table" empty-text="暂无工单，演示可先在「设备模拟器」触发异常">
            <el-table-column label="工单 / 老人" min-width="150">
              <template #default="{ row }">
                <div class="order-no">{{ row.orderNo }}</div>
                <div class="order-elder">{{ row.elderName }}<span v-if="row.elderPhone"> · {{ row.elderPhone }}</span></div>
              </template>
            </el-table-column>
            <el-table-column label="来源 / 等级" width="120">
              <template #default="{ row }">
                <div>{{ row.sourceLabel }}</div>
                <el-tag :type="riskType(row.riskLevel)" size="small" effect="plain">{{ row.riskLabel }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="title" label="工单标题" min-width="150" show-overflow-tooltip />
            <el-table-column label="处理人" width="100">
              <template #default="{ row }">
                <div>{{ row.assigneeName || '待抢单' }}</div>
                <div class="muted">{{ row.assigneeRole === 'doctor' ? '社区医生' : row.assigneeRole === 'grid' ? '网格员' : '' }}</div>
              </template>
            </el-table-column>
            <el-table-column label="SLA 剩余" width="110">
              <template #default="{ row }">
                <span class="sla" :class="slaClass(row)">{{ slaText(row) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag :type="statusType(row)" size="small">{{ row.statusLabel }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="150" fixed="right">
              <template #default="{ row }">
                <el-button v-if="row.canAccept && row.status !== 1" link type="primary" size="small" @click="accept(row)">
                  接单
                </el-button>
                <el-button
                  v-if="row.canFinish && (row.status === 1 || row.status === 3)"
                  link
                  type="success"
                  size="small"
                  @click="openFinish(row)"
                >
                  完成
                </el-button>
                <el-button link size="small" @click="openDetail(row)">详情</el-button>
              </template>
            </el-table-column>
          </el-table>
        </div>

        <div class="side">
          <div class="panel">
            <div class="panel-title">近 7 天工单趋势</div>
            <div ref="trendRef" class="trend-chart"></div>
          </div>

          <div class="panel">
            <div class="panel-head">
              <div class="panel-title">老人实时位置</div>
              <el-tag :type="outsideCount ? 'danger' : 'success'" size="small" effect="plain">
                {{ outsideCount ? `${outsideCount} 人走出围栏` : '全部在围栏内' }}
              </el-tag>
            </div>
            <div class="loc-map">
              <TrajectoryMap :markers="locationMarkers" mode="overview" />
            </div>
            <div class="loc-list">
              <div v-for="item in locations" :key="item.elderId" class="loc-item">
                <span class="loc-name">{{ item.elderName }}</span>
                <span class="loc-meta">
                  {{ item.hasLocation ? `${item.distanceFromHome} 米 · ${item.lastReportTime}` : '暂无定位' }}
                </span>
                <el-tag v-if="item.outsideFence" type="danger" size="small" effect="plain">围栏外</el-tag>
                <el-tag v-else-if="item.hasLocation" :type="item.online ? 'success' : 'info'" size="small" effect="plain">
                  {{ item.online ? '在线' : '离线' }}
                </el-tag>
              </div>
              <div v-if="!locations.length" class="loc-empty">暂无老人定位数据</div>
            </div>
          </div>

          <div class="panel">
            <div class="panel-head">
              <div class="panel-title">IoT 设备</div>
              <span class="panel-sub">在线 {{ dashboard.onlineDevices ?? 0 }}/{{ dashboard.devices ?? 0 }}</span>
            </div>
            <div class="device-list">
              <div v-for="device in devices" :key="device.deviceSn" class="device-item">
                <span class="dot" :class="{ online: device.status === 1 }"></span>
                <div class="device-main">
                  <div class="device-name">{{ device.deviceName }}</div>
                  <div class="device-meta">
                    {{ device.deviceSn }} · 电量 {{ device.battery }}%
                    <template v-if="device.lastEvent"> · {{ device.lastEvent.valueText }}</template>
                  </div>
                </div>
              </div>
              <div v-if="!devices.length" class="muted">暂无设备</div>
            </div>
          </div>
        </div>
      </section>
    </main>

    <el-dialog v-model="detailVisible" title="工单详情" width="480px">
      <template v-if="currentOrder">
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="工单号">{{ currentOrder.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="老人">
            {{ currentOrder.elderName }} {{ currentOrder.elderPhone || '' }}
          </el-descriptions-item>
          <el-descriptions-item label="来源">{{ currentOrder.sourceLabel }}</el-descriptions-item>
          <el-descriptions-item label="风险等级">{{ currentOrder.riskLabel }}</el-descriptions-item>
          <el-descriptions-item label="标题">{{ currentOrder.title }}</el-descriptions-item>
          <el-descriptions-item label="详情">{{ currentOrder.content || '—' }}</el-descriptions-item>
          <el-descriptions-item label="处理人">
            {{ currentOrder.assigneeName || '待抢单' }}
            {{ currentOrder.assigneeRole === 'doctor' ? '（社区医生）' : currentOrder.assigneeRole === 'grid' ? '（网格员）' : '' }}
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ currentOrder.createTime }}</el-descriptions-item>
          <el-descriptions-item label="SLA 截止">{{ currentOrder.deadline }}</el-descriptions-item>
          <el-descriptions-item label="接单时间">{{ currentOrder.acceptTime || '—' }}</el-descriptions-item>
          <el-descriptions-item label="完成时间">{{ currentOrder.finishTime || '—' }}</el-descriptions-item>
          <el-descriptions-item label="处理结果">{{ currentOrder.finishRemark || '—' }}</el-descriptions-item>
        </el-descriptions>
      </template>
    </el-dialog>

    <el-dialog v-model="finishVisible" title="完成工单" width="420px">
      <el-form label-position="top">
        <el-form-item label="处置结果（会写入工单闭环记录）">
          <el-input
            v-model="finishForm.remark"
            type="textarea"
            :rows="3"
            maxlength="200"
            show-word-limit
            placeholder="如：已电话联系老人，确认已补服，家属已知晓"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="finishVisible = false">取消</el-button>
        <el-button type="success" @click="submitFinish">确认完成</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="createVisible" title="手工创建关怀工单" width="480px">
      <el-form label-position="top">
        <el-form-item label="关怀对象">
          <el-select v-model="createForm.elderId" placeholder="选择老人" style="width: 100%">
            <el-option
              v-for="elder in elders"
              :key="elder.id"
              :label="`${elder.name}（${elder.age || '—'}岁）`"
              :value="elder.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="工单标题">
          <el-input v-model="createForm.title" placeholder="如：连续两天漏服，需上门查看" />
        </el-form-item>
        <el-form-item label="风险等级">
          <el-radio-group v-model="createForm.riskLevel">
            <el-radio value="high">高风险（15 分钟）</el-radio>
            <el-radio value="medium">中风险（60 分钟）</el-radio>
            <el-radio value="low">低风险（4 小时）</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="详细说明">
          <el-input v-model="createForm.content" type="textarea" :rows="3" placeholder="记录发现的问题与建议处置方式" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="submitCreate">创建并派单</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.workbench {
  min-height: 100vh;
  background: #f5f8fb;
}

.topbar {
  height: 64px;
  padding: 0 24px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: #ffffff;
  border-bottom: 1px solid #e6edf3;
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
}

.logo {
  width: 38px;
  height: 38px;
  border-radius: 11px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 18px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #2563eb, #0ea5e9);
}

.brand-title {
  font-size: 16px;
  font-weight: 600;
  color: #0f172a;
}

.brand-sub {
  font-size: 12px;
  color: #8a9199;
}

.topbar-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.content {
  padding: 18px 24px 28px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 12px;
}

.kpi-card {
  background: #ffffff;
  border-radius: 12px;
  padding: 14px 16px;
  border: 1px solid #eef2f7;
}

.kpi-label {
  font-size: 12px;
  color: #8a9199;
}

.kpi-value {
  margin-top: 6px;
  font-size: 26px;
  font-weight: 700;
  line-height: 1.1;
}

.kpi-suffix {
  margin-left: 4px;
  font-size: 12px;
  font-weight: 400;
  color: #8a9199;
}

.panel-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: 16px;
  align-items: start;
}

.panel {
  background: #ffffff;
  border-radius: 12px;
  border: 1px solid #eef2f7;
  padding: 16px;
  margin-bottom: 16px;
}

.orders-panel {
  margin-bottom: 0;
}

.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.panel-title {
  font-size: 14px;
  font-weight: 600;
  color: #1e293b;
}

.panel-sub {
  margin-top: 3px;
  font-size: 12px;
  color: #8a9199;
}

.status-tabs {
  margin: 12px 0 10px;
}

.order-table {
  width: 100%;
}

.order-no {
  font-size: 12px;
  color: #2563eb;
  font-weight: 600;
}

.order-elder {
  font-size: 12px;
  color: #64748b;
}

.muted {
  font-size: 12px;
  color: #9aa5b1;
}

.sla {
  font-size: 12px;
  font-weight: 600;
}

.sla-normal {
  color: #0d9488;
}

.sla-warn {
  color: #ea580c;
}

.sla-danger {
  color: #dc2626;
}

.sla-done {
  color: #94a3b8;
}

.trend-chart {
  height: 170px;
  margin-top: 8px;
}

.loc-map {
  height: 190px;
  margin-top: 10px;
  overflow: hidden;
  border-radius: 12px;
}

.loc-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 10px;
  max-height: 190px;
  overflow-y: auto;
}

.loc-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  font-size: 12px;
  background: #f8fbfc;
  border: 1px solid #eef3f6;
  border-radius: 10px;
}

.loc-name {
  flex: none;
  font-weight: 600;
  color: #10302c;
}

.loc-meta {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: #8a9199;
}

.loc-empty {
  padding: 14px 0;
  font-size: 12px;
  color: #9aa7ad;
  text-align: center;
}

.device-list {
  margin-top: 10px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 240px;
  overflow-y: auto;
}

.device-item {
  display: flex;
  gap: 8px;
  align-items: flex-start;
}

.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #cbd5e1;
  margin-top: 5px;
  flex-shrink: 0;
}

.dot.online {
  background: #10b981;
  box-shadow: 0 0 0 3px rgba(16, 185, 129, 0.15);
}

.device-main {
  min-width: 0;
}

.device-name {
  font-size: 13px;
  color: #1e293b;
}

.device-meta {
  font-size: 11px;
  color: #8a9199;
  line-height: 1.5;
}

@media (max-width: 1280px) {
  .kpi-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
  .panel-row {
    grid-template-columns: 1fr;
  }
}
</style>

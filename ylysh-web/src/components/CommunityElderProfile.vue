<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import echarts from '../utils/echarts'
import { getCommunityElderProfile, getCommunityElderTrack } from '../api/community'

const props = defineProps({
  visible: { type: Boolean, default: false },
  elderId: { type: [Number, String], default: null }
})
const emit = defineEmits(['update:visible', 'create-order', 'create-visit'])

const loading = ref(false)
const profile = ref({})
const track = ref({})
const trackLoading = ref(false)
const radarRef = ref(null)
const trendRef = ref(null)
let radarChart = null
let trendChart = null

const elder = computed(() => profile.value.elder || {})
const risk = computed(() => profile.value.risk || {})
const stats = computed(() => risk.value.stats || {})
const forecast = computed(() => risk.value.forecast || {})
const location = computed(() => profile.value.location || {})
const plans = computed(() => profile.value.plans || [])
const devices = computed(() => profile.value.devices || [])
const orders = computed(() => profile.value.recentOrders || [])
const explain = computed(() => risk.value.explain || [])
const contacts = computed(() => profile.value.contacts || [])
const careTimeline = computed(() => profile.value.careTimeline || [])
const resultTrend = computed(() => profile.value.resultTrend || [])

async function load() {
  if (!props.elderId) return
  loading.value = true
  try {
    profile.value = await getCommunityElderProfile(props.elderId)
    await nextTick()
    // 抽屉内容在打开动画后才会挂载，延后一帧再初始化图表
    window.setTimeout(() => {
      renderRadar()
      renderTrend()
    }, 80)
  } catch {
    // 错误提示由 request 拦截器统一处理
  } finally {
    loading.value = false
  }
}

function renderRadar() {
  const radar = risk.value.radar || []
  if (!radar.length || !radarRef.value) return
  if (!radarChart) radarChart = echarts.init(radarRef.value)
  radarChart.setOption({
    tooltip: {},
    radar: {
      radius: '64%',
      indicator: radar.map((item) => ({ name: item.name, max: 100 })),
      splitLine: { lineStyle: { color: '#e2e8f0' } },
      splitArea: { areaStyle: { color: ['#f8fafc', '#ffffff'] } },
      axisName: { color: '#64748b', fontSize: 11 }
    },
    series: [
      {
        type: 'radar',
        data: [
          {
            value: radar.map((item) => item.value),
            name: '健康维度',
            areaStyle: { color: 'rgba(37,99,235,0.16)' },
            lineStyle: { color: '#2563eb' },
            itemStyle: { color: '#2563eb' }
          }
        ]
      }
    ]
  }, true)
}

function renderTrend() {
  const trend = risk.value.trend || []
  if (!trendRef.value) return
  if (!trendChart) trendChart = echarts.init(trendRef.value)
  trendChart.setOption({
    grid: { left: 34, right: 12, top: 22, bottom: 24 },
    tooltip: { trigger: 'axis' },
    xAxis: {
      type: 'category',
      data: trend.map((item) => item.date),
      axisLine: { lineStyle: { color: '#cbd5e1' } },
      axisLabel: { fontSize: 10 }
    },
    yAxis: {
      type: 'value',
      min: 0,
      max: 100,
      splitLine: { lineStyle: { color: '#f1f5f9' } }
    },
    series: [
      {
        name: '依从率',
        type: 'line',
        smooth: true,
        data: trend.map((item) => item.rate ?? 0),
        symbolSize: 5,
        itemStyle: { color: '#0d9488' },
        areaStyle: { color: 'rgba(13,148,136,0.10)' }
      }
    ]
  }, true)
}

function close() {
  emit('update:visible', false)
}

function createOrder() {
  emit('create-order', {
    elderId: elder.value.id,
    elderName: elder.value.name,
    suggestion: (risk.value.suggestions || [])[0] || ''
  })
}

/** 一键拨号：交给系统电话应用处理 */
function callElder() {
  if (!elder.value.phone) return
  window.location.href = `tel:${elder.value.phone}`
}

/** 地图导航：优先按实时坐标打点，无定位时退回按家庭住址搜索 */
function navigate() {
  const address = elder.value.homeAddress
  if (location.value.hasLocation && location.value.lng && location.value.lat) {
    window.open(
      `https://uri.amap.com/marker?position=${location.value.lng},${location.value.lat}` +
        `&name=${encodeURIComponent(elder.value.name || '老人位置')}&coordinate=gaode&callnative=1`,
      '_blank'
    )
    return
  }
  if (address) {
    window.open(`https://uri.amap.com/search?keyword=${encodeURIComponent(address)}&callnative=1`, '_blank')
  }
}

/** 预约上门：生成上门关怀工单，由网格员跟进 */
function createVisit() {
  emit('create-visit', {
    elderId: elder.value.id,
    elderName: elder.value.name,
    suggestion: `社区上门查看 ${elder.value.name || '老人'} 的身体状况、用药与居家安全，地址：${
      elder.value.homeAddress || '以档案为准'
    }。`,
    riskLevel: (risk.value.score ?? 0) >= 60 ? 'high' : 'medium'
  })
}

async function loadTrack() {
  if (!props.elderId) return
  trackLoading.value = true
  try {
    track.value = await getCommunityElderTrack(props.elderId)
  } catch {
    // 错误提示由 request 拦截器统一处理
  } finally {
    trackLoading.value = false
  }
}

function deviceState(device) {
  return device.status === 1 ? '在线' : '离线'
}

watch(
  () => [props.visible, props.elderId],
  ([visible, elderId]) => {
    if (visible && elderId) {
      track.value = {}
      load()
    }
  },
  { immediate: true }
)

watch(
  () => props.visible,
  (visible) => {
    if (visible) return
    if (radarChart) {
      radarChart.dispose()
      radarChart = null
    }
    if (trendChart) {
      trendChart.dispose()
      trendChart = null
    }
  }
)

onBeforeUnmount(() => {
  if (radarChart) radarChart.dispose()
  if (trendChart) trendChart.dispose()
})
</script>

<template>
  <!-- P0-4：760px 固定宽度在窄视口会把右侧图表/预测列裁掉，改为响应式宽度 -->
  <el-drawer
    :model-value="visible"
    size="min(760px, 94vw)"
    :with-header="false"
    class="elder-profile-drawer"
    destroy-on-close
    @update:model-value="emit('update:visible', $event)"
  >
    <div v-loading="loading" class="profile">
      <header class="profile-head">
        <div class="who">
          <div class="avatar">{{ (elder.name || '老').slice(0, 1) }}</div>
          <div>
            <div class="name">
              {{ elder.name || '老人档案' }}
              <span class="age">{{ elder.age ? `${elder.age} 岁` : '' }}</span>
            </div>
            <div class="meta">
              {{ elder.community || '—' }}<span v-if="elder.phone"> · {{ elder.phone }}</span>
            </div>
            <div class="meta">{{ elder.homeAddress || '暂无家庭住址' }}</div>
          </div>
        </div>
        <div class="head-actions">
          <div class="score-box" :style="{ borderColor: risk.levelColor || '#e2e8f0' }">
            <div class="score" :style="{ color: risk.levelColor || '#0f172a' }">{{ risk.score ?? '—' }}</div>
            <div class="score-label">{{ risk.level || '风险分' }}</div>
          </div>
          <el-button size="small" plain :disabled="!elder.phone" @click="callElder">一键拨号</el-button>
          <el-button size="small" plain :disabled="!elder.homeAddress && !location.hasLocation" @click="navigate">
            导航上门
          </el-button>
          <el-button size="small" plain :loading="trackLoading" @click="loadTrack">今日轨迹</el-button>
          <el-button size="small" type="success" plain @click="createVisit">预约上门</el-button>
          <el-button size="small" type="primary" plain @click="createOrder">基于风险建单</el-button>
          <el-button size="small" text @click="close">关闭</el-button>
        </div>
      </header>

      <section class="stat-row">
        <div class="stat">
          <span class="stat-label">依从率</span>
          <span class="stat-value">{{ stats.adherence == null ? '—' : stats.adherence + '%' }}</span>
        </div>
        <div class="stat">
          <span class="stat-label">近 14 天漏服</span>
          <span class="stat-value" :class="{ danger: (stats.suspected || 0) + (stats.severe || 0) > 0 }">
            {{ (stats.suspected || 0) + (stats.severe || 0) }} 次
          </span>
        </div>
        <div class="stat">
          <span class="stat-label">待确认提醒</span>
          <span class="stat-value">{{ stats.pending ?? 0 }} 条</span>
        </div>
        <div class="stat">
          <span class="stat-label">情绪异常</span>
          <span class="stat-value">{{ stats.alert ?? 0 }} 次</span>
        </div>
      </section>

      <section class="card-grid">
        <div class="card">
          <div class="card-title">五维健康画像</div>
          <div ref="radarRef" class="radar"></div>
        </div>
        <div class="card">
          <div class="card-title">风险依据与干预建议</div>
          <div class="factor-list">
            <el-tag v-for="factor in risk.factors || []" :key="factor" size="small" type="danger" effect="plain">
              {{ factor }}
            </el-tag>
            <span v-if="!(risk.factors || []).length" class="muted">近 14 天无明显异常</span>
          </div>
          <ul class="suggestions">
            <li v-for="(item, index) in risk.suggestions || []" :key="index">{{ item }}</li>
          </ul>
        </div>
      </section>

      <section class="card">
        <div class="card-head">
          <span class="card-title">近 14 天服药趋势</span>
          <span class="muted">{{ risk.baseline?.text || '' }}</span>
        </div>
        <div ref="trendRef" class="trend"></div>
      </section>

      <section class="card">
        <div class="card-head">
          <span class="card-title">未来 24 小时漏服预测</span>
          <span class="muted">预计漏服 {{ forecast.expectedMissed ?? 0 }} 次</span>
        </div>
        <div class="forecast-line">
          重点时段：<b>{{ forecast.peakAt || '—' }}</b>
          <span v-if="forecast.peakMedicine"> · {{ forecast.peakMedicine }}</span>
          <span v-if="forecast.peakProbability"> · 概率 {{ forecast.peakProbability }}%</span>
        </div>
        <el-table v-if="(forecast.doses || []).length" :data="forecast.doses" size="small" class="mini-table">
          <el-table-column prop="remindAt" label="时间" width="120" />
          <el-table-column prop="medicineName" label="药品" min-width="120" />
          <el-table-column prop="dosage" label="剂量" width="90" />
          <el-table-column label="漏服概率" width="110">
            <template #default="{ row }">
              <el-tag size="small" :type="row.probability >= 50 ? 'danger' : row.probability >= 30 ? 'warning' : 'success'">
                {{ row.probability }}%
              </el-tag>
            </template>
          </el-table-column>
        </el-table>
        <div v-else class="muted">近 24 小时没有待执行的用药计划</div>
      </section>

      <section class="card">
        <div class="card-title">当前用药计划</div>
        <el-table v-if="plans.length" :data="plans" size="small" class="mini-table">
          <el-table-column prop="remindTime" label="提醒" width="80" />
          <el-table-column prop="medicineName" label="药品" min-width="120" />
          <el-table-column prop="dosage" label="剂量" width="90" />
          <el-table-column label="库存" width="100">
            <template #default="{ row }">
              {{ row.stockQuantity == null ? '—' : `${row.stockQuantity} 份` }}
            </template>
          </el-table-column>
          <el-table-column prop="remark" label="备注" min-width="120" show-overflow-tooltip />
        </el-table>
        <div v-else-if="profile.plansRestricted" class="muted">用药明细仅社区医生可见，如需调整请联系本社区医生。</div>
        <div v-else class="muted">暂无启用的用药计划</div>
      </section>

      <section class="card-grid">
        <div class="card">
          <div class="card-title">实时位置</div>
          <div v-if="location.hasLocation" class="loc-box">
            <div class="loc-line">
              <el-tag size="small" :type="location.online ? 'success' : 'info'">
                {{ location.online ? '在线' : '离线' }}
              </el-tag>
              <span class="muted">距家 {{ location.distanceFromHome }} 米</span>
            </div>
            <div class="loc-address">{{ location.address || '暂无地址描述' }}</div>
            <div class="muted">上报时间：{{ location.lastReportTime }}</div>
          </div>
          <div v-else class="muted">暂无定位数据</div>
        </div>
        <div class="card">
          <div class="card-title">绑定设备</div>
          <div v-if="devices.length" class="device-list">
            <div v-for="device in devices" :key="device.deviceSn" class="device-item">
              <span class="dot" :class="{ online: device.status === 1 }"></span>
              <div class="device-main">
                <div class="device-name">{{ device.deviceName }}</div>
                <div class="muted">
                  {{ device.deviceSn }} · {{ deviceState(device) }} · 电量 {{ device.battery }}%
                </div>
              </div>
            </div>
          </div>
          <div v-else class="muted">暂无绑定设备</div>
        </div>
      </section>

      <section v-if="track.date" class="card track-card" v-loading="trackLoading">
        <div class="card-head">
          <span class="card-title">今日轨迹摘要</span>
          <span class="muted">{{ track.date }} · {{ track.pointCount || 0 }} 个定位点</span>
        </div>
        <div class="track-stats">
          <div class="track-stat">
            <span class="muted">总里程</span>
            <b>{{ track.distanceKm ?? 0 }} 公里</b>
          </div>
          <div class="track-stat">
            <span class="muted">外出时长</span>
            <b>{{ track.outMinutes ?? 0 }} 分钟</b>
          </div>
          <div class="track-stat">
            <span class="muted">最远离家</span>
            <b>{{ track.maxDistanceMeters ?? 0 }} 米</b>
          </div>
          <div class="track-stat">
            <span class="muted">停留点</span>
            <b>{{ (track.stops || []).length }} 处</b>
          </div>
        </div>
        <div v-if="(track.stops || []).length" class="track-stops">
          <el-tag v-for="(stop, index) in track.stops" :key="index" size="small" effect="plain" type="info">
            {{ stop.startTime }}-{{ stop.endTime }} {{ stop.address || '停留点' }}（{{ stop.minutes }} 分钟）
          </el-tag>
        </div>
        <div v-else class="muted">今天暂无停留点记录</div>
      </section>

      <section class="card">
        <div class="card-title">最近社区工单</div>
        <el-table v-if="orders.length" :data="orders" size="small" class="mini-table">
          <el-table-column prop="orderNo" label="工单号" width="150" />
          <el-table-column prop="title" label="标题" min-width="160" show-overflow-tooltip />
          <el-table-column prop="statusLabel" label="状态" width="90" />
          <el-table-column prop="createTime" label="创建时间" width="160" />
        </el-table>
        <div v-else class="muted">暂无工单记录</div>
      </section>

      <section class="card-grid">
        <div class="card">
          <div class="card-title">家属联系人</div>
          <div v-if="contacts.length" class="contact-list">
            <div v-for="(item, index) in contacts" :key="index" class="contact-row">
              <span class="contact-name">{{ item.nickname || '家属' }}</span>
              <el-tag size="small" effect="plain" type="info">{{ item.relation || '家属' }}</el-tag>
              <span class="muted">{{ item.phone || '未登记手机号' }}</span>
              <el-tag v-if="item.onDuty" size="small" type="success" effect="plain">当前值班</el-tag>
            </div>
          </div>
          <div v-else class="muted">暂无已绑定的家属联系人</div>
        </div>
        <div class="card">
          <div class="card-title">服药结果分布 · 近 14 天</div>
          <div class="result-trend">
            <div v-for="(day, index) in resultTrend" :key="index" class="result-day">
              <div class="result-bars">
                <span class="result-bar confirmed" :style="{ height: Math.min(28, day.confirmed * 7) + 'px' }" :title="`已确认 ${day.confirmed}`"></span>
                <span class="result-bar missed" :style="{ height: Math.min(28, day.missed * 10) + 'px' }" :title="`漏服 ${day.missed}`"></span>
                <span class="result-bar pending" :style="{ height: Math.min(28, day.pending * 5) + 'px' }" :title="`待确认 ${day.pending}`"></span>
              </div>
              <span class="result-date">{{ day.date }}</span>
            </div>
          </div>
          <div class="result-legend">
            <span><i class="result-dot confirmed"></i>已确认</span>
            <span><i class="result-dot missed"></i>漏服</span>
            <span><i class="result-dot pending"></i>待确认</span>
          </div>
          <div class="muted result-note">只统计有明确结果的记录；待确认不代表漏服。</div>
        </div>
      </section>

      <section class="card">
        <div class="card-title">关怀时间线 · 最近活动</div>
        <el-timeline v-if="careTimeline.length" class="care-timeline">
          <el-timeline-item
            v-for="(item, index) in careTimeline"
            :key="index"
            :timestamp="item.time"
            :color="item.type === 'record' ? '#0d9488' : '#2563eb'"
            placement="top"
          >
            <div class="care-line-title">{{ item.title }}</div>
            <div class="muted">{{ item.detail }}<span v-if="item.actor"> · {{ item.actor }}</span></div>
          </el-timeline-item>
        </el-timeline>
        <div v-else class="muted">近 14 天没有社区处置或关键服药记录</div>
      </section>

      <section class="card">
        <div class="card-title">可解释评分明细</div>
        <el-table :data="explain" size="small" class="mini-table">
          <el-table-column prop="name" label="维度" width="90" />
          <el-table-column label="权重" width="70">
            <template #default="{ row }">{{ row.weightPercent }}%</template>
          </el-table-column>
          <el-table-column label="健康分" width="80">
            <template #default="{ row }">{{ row.health }}</template>
          </el-table-column>
          <el-table-column label="扣分贡献" width="90">
            <template #default="{ row }">{{ row.contribution }}</template>
          </el-table-column>
          <el-table-column prop="evidence" label="数据依据" min-width="180" show-overflow-tooltip />
        </el-table>
        <div class="formula">{{ risk.formulaText }}</div>
        <div class="muted">{{ risk.modelNote }}</div>
      </section>
    </div>
  </el-drawer>
</template>

<style scoped>
/* P0-4：档案抽屉必须是不透明底，否则头部会透出底层的搜索框与建单按钮 */
:deep(.el-drawer) {
  background: #ffffff;
}

.profile {
  padding: 4px 4px 24px;
  color: var(--app-text);
  overflow-x: hidden;
}

.profile-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--app-border);
}

.who {
  display: flex;
  gap: 12px;
  align-items: center;
}

.avatar {
  width: 48px;
  height: 48px;
  border-radius: 15px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 20px;
  font-weight: 700;
  color: #05332d;
  background: linear-gradient(145deg, #b8ffee 0%, #6ee7d4 48%, #3dd6bf 100%);
  box-shadow: 0 8px 18px -10px rgba(61, 214, 191, 0.6);
}

.name {
  font-size: 17px;
  font-weight: 750;
  letter-spacing: -0.02em;
}

.age {
  margin-left: 8px;
  font-size: 12px;
  font-weight: 400;
  color: var(--app-text-muted);
}

.meta {
  margin-top: 3px;
  font-size: 12px;
  color: var(--app-text-muted);
}

.head-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
}

.score-box {
  min-width: 64px;
  padding: 4px 10px;
  border: 1px solid var(--app-border);
  background: var(--app-surface-2);
  border-radius: 11px;
  text-align: center;
}

.score {
  font-size: 24px;
  font-weight: 750;
  line-height: 1.1;
}

.score-label {
  font-size: 11px;
  color: var(--app-text-muted);
}

.stat-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin: 14px 0;
}

.stat {
  padding: 11px 13px;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: 12px;
}

.stat-label {
  display: block;
  font-size: 12px;
  color: var(--app-text-muted);
}

.stat-value {
  display: block;
  margin-top: 4px;
  font-size: 18px;
  font-weight: 750;
}

.stat-value.danger {
  color: #dc2626;
}

.card-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.card {
  padding: 15px;
  margin-bottom: 12px;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: 16px;
}

.card-title {
  font-size: 13.5px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--app-text);
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.radar {
  height: 190px;
}

.trend {
  height: 170px;
  margin-top: 6px;
}

.factor-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.suggestions {
  margin: 10px 0 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.75;
  color: var(--app-text-sub);
}

.forecast-line {
  margin: 10px 0 6px;
  font-size: 12px;
  color: var(--app-text-sub);
}

.mini-table {
  width: 100%;
  margin-top: 8px;
}

.loc-box {
  margin-top: 10px;
  font-size: 12px;
}

.loc-line {
  display: flex;
  align-items: center;
  gap: 8px;
}

.loc-address {
  margin: 8px 0 4px;
  font-size: 13px;
  color: var(--app-text);
}

.device-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-top: 10px;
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

.device-name {
  font-size: 13px;
  color: var(--app-text);
}

.formula {
  margin-top: 8px;
  padding: 8px 10px;
  font-size: 12px;
  color: var(--app-text-sub);
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: 9px;
}

.track-stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-top: 10px;
}

.track-stat {
  padding: 9px 11px;
  background: var(--app-surface-2);
  border: 1px solid var(--app-border);
  border-radius: 11px;
  font-size: 13px;
}

.track-stat b {
  display: block;
  margin-top: 4px;
  font-size: 16px;
  color: var(--app-text);
}

.track-stops {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.muted {
  font-size: 12px;
  color: var(--app-text-muted);
}

.contact-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-top: 10px;
}
.contact-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 12px;
}
.contact-name {
  font-weight: 600;
  color: #1e293b;
}
.result-trend {
  display: flex;
  align-items: flex-end;
  gap: 3px;
  height: 64px;
  margin-top: 12px;
}
.result-day {
  flex: 1 1 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 3px;
  min-width: 0;
}
.result-bars {
  display: flex;
  align-items: flex-end;
  gap: 1px;
  height: 30px;
}
.result-bar {
  width: 4px;
  min-height: 2px;
  border-radius: 2px 2px 0 0;
}
.result-bar.confirmed { background: #10b981; }
.result-bar.missed { background: #ef4444; }
.result-bar.pending { background: #cbd5e1; }
.result-date {
  font-size: 9px;
  color: #9aa5b1;
  white-space: nowrap;
}
.result-legend {
  display: flex;
  gap: 14px;
  margin-top: 10px;
  font-size: 11px;
  color: #64748b;
}
.result-legend span {
  display: flex;
  align-items: center;
  gap: 4px;
}
.result-dot {
  width: 8px;
  height: 8px;
  border-radius: 2px;
}
.result-dot.confirmed { background: #10b981; }
.result-dot.missed { background: #ef4444; }
.result-dot.pending { background: #cbd5e1; }
.result-note {
  margin-top: 8px;
}
.care-timeline {
  margin-top: 14px;
  padding-left: 2px;
}
.care-line-title {
  font-size: 13px;
  font-weight: 500;
  color: #1e293b;
}
</style>

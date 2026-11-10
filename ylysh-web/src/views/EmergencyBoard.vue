<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, ElNotification } from 'element-plus'
import { getEmergencyList, handleEmergency, ackEmergency } from '../api/emergency'
import { useEventStream } from '../composables/useEventStream'
import { useSosAlarm } from '../composables/useSosAlarm'
import { formatTime } from '../utils/format'

const STATUS_TEXT = {
  0: '未处理',
  1: '已处理'
}

/** 兜底轮询间隔：正常靠 SSE 实时推送，60 秒只做一次补漏刷新 */
const POLL_INTERVAL = 60000

const allEvents = ref([])
const loading = ref(false)
const statusFilter = ref('')
const soundOn = ref(true)

// 呼救升级链详情抽屉
const detailVisible = ref(false)
const detailRow = ref(null)

let timer = null
// SSE 事件合并刷新：短时间多次推送只触发一次加载
let sseTimer = null
// 呼救警报音与全局提醒共用同一套实现
const { playBeep } = useSosAlarm(() => !soundOn.value)
// 已见过的事件 id，用于识别"新呼救"并触发警报
const knownIds = new Set()
// 记录上一次的通知级别，用于识别"3 分钟未处理自动升级"
const knownLevels = new Map()

useEventStream(() => {
  if (sseTimer) return
  sseTimer = window.setTimeout(() => {
    sseTimer = null
    loadEvents(true)
  }, 400)
})

const events = computed(() => {
  if (statusFilter.value === '') return allEvents.value
  return allEvents.value.filter((item) => item.status === Number(statusFilter.value))
})

// 客户端分页：呼救事件量不大，筛选后本地分页即可
const page = ref(1)
const size = ref(10)
const pagedEvents = computed(() => {
  const start = (page.value - 1) * size.value
  return events.value.slice(start, start + size.value)
})

function handleFilterChange() {
  page.value = 1
}

watch(events, () => {
  const maxPage = Math.max(1, Math.ceil(events.value.length / size.value))
  if (page.value > maxPage) page.value = maxPage
})

const pendingCount = computed(() => allEvents.value.filter((item) => item.status === 0).length)
const handledCount = computed(() => allEvents.value.filter((item) => item.status === 1).length)

function statusTagType(row) {
  return row.status === 1 ? 'success' : 'danger'
}

function statusLabel(row) {
  return STATUS_TEXT[row.status] ?? '未知'
}

/** 通知级别：1-已通知家属，2-已升级第二联系人 */
function levelLabel(row) {
  return row.notifyLevel >= 2 ? 'L2 已升级' : 'L1 家属通知'
}

function levelTagType(row) {
  return row.notifyLevel >= 2 ? 'danger' : 'warning'
}

function ackLabel(row) {
  if (row.status === 1) return '已处理'
  return row.ackTime ? '已读' : '未读'
}

/** 升级链时间轴节点 */
const timeline = computed(() => {
  const row = detailRow.value
  if (!row) return []
  const handled = row.status === 1
  return [
    {
      time: row.createTime,
      title: '老人发起紧急呼救',
      desc: row.eventType || 'SOS 一键呼救',
      color: '#f56c6c'
    },
    {
      time: row.createTime,
      title: '已通知第一联系人（家属）',
      desc: '看板红色告警 + 声音提示',
      color: '#409eff'
    },
    {
      time: row.ackTime,
      title: row.ackTime ? `${row.ackBy || '家属'}已读` : '家属尚未读取',
      desc: row.ackTime ? '家属已接单，需在 3 分钟内处理' : '等待家属响应',
      color: row.ackTime ? '#0d9488' : '#c0c4cc'
    },
    {
      time: row.escalateTime,
      title: row.escalateTime
        ? '已升级通知第二联系人'
        : handled
          ? '未触发升级'
          : '3 分钟未处理将自动升级',
      desc: row.secondContact ? `第二联系人：${row.secondContact}` : '未配置第二联系人',
      color: row.escalateTime ? '#f56c6c' : '#c0c4cc'
    },
    {
      time: row.handleTime,
      title: handled ? `${row.handleBy || '家属'}已处理` : '等待处理',
      desc: handled
        ? row.handleRemark
          ? `处理备注：${row.handleRemark}`
          : '家属已确认处理完成'
        : '请尽快联系老人并标记处理',
      color: handled ? '#0d9488' : '#e6a23c'
    }
  ]
})

/** 检测新增的未处理呼救：页面提示 + 声音警报 */
function detectNewPending(list) {
  const fresh = list.filter((item) => item.status === 0 && !knownIds.has(item.id))
  list.forEach((item) => knownIds.add(item.id))
  if (!fresh.length) return

  const names = fresh.map((item) => item.elderlyName || '老人').join('、')
  ElNotification({
    title: '收到紧急呼救',
    message: `${names} 发起了 SOS 呼救，请尽快联系并处理`,
    type: 'error',
    duration: 10000,
    position: 'top-right'
  })
  playBeep()
}

/** 检测自动升级到第二联系人的事件：弹窗提醒 + 再次鸣响警报 */
function detectEscalation(list) {
  const escalated = list.filter(
    (item) => knownLevels.get(item.id) < 2 && item.notifyLevel >= 2 && item.status === 0
  )
  list.forEach((item) => knownLevels.set(item.id, item.notifyLevel ?? 1))
  if (!escalated.length) return

  const names = escalated.map((item) => item.elderlyName || '老人').join('、')
  ElNotification({
    title: '呼救已升级',
    message: `${names} 的呼救 3 分钟未处理，系统已升级通知第二联系人`,
    type: 'warning',
    duration: 10000,
    position: 'top-right'
  })
  playBeep()
}

async function loadEvents(silent = false) {
  if (silent && document.hidden) return
  if (!silent) loading.value = true
  try {
    const list = await getEmergencyList(undefined, { silent })
    allEvents.value = list
    detectNewPending(list)
    detectEscalation(list)
    if (detailRow.value) {
      const fresh = list.find((item) => item.id === detailRow.value.id)
      if (fresh) detailRow.value = fresh
    }
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    if (!silent) loading.value = false
  }
}

/** 家属点击「我已知晓」：写入已读时间，避免 3 分钟无响应升级 */
async function ackEvent(row) {
  try {
    const body = await ackEmergency(row.id)
    if (body.code === 0) {
      ElMessage.success('已记录读取时间，请在 3 分钟内处理')
      loadEvents()
      return
    }
    ElMessage.warning(body.message || '操作失败，请稍后重试')
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  }
}

function openDetail(row) {
  detailRow.value = row
  detailVisible.value = true
}

async function markHandled(row) {
  let remark = ''
  try {
    const result = await ElMessageBox.prompt(
      `请填写与${row.elderlyName || '老人'}的联系情况，记录会写入干预闭环`,
      '标记已处理',
      {
        confirmButtonText: '确认处理',
        cancelButtonText: '取消',
        inputPlaceholder: '如：已电话联系，老人已服药，状态平稳',
        inputValue: '',
        inputValidator: () => true
      }
    )
    remark = result.value || ''
  } catch (error) {
    return
  }
  try {
    const body = await handleEmergency(row.id, remark)
    if (body.code === 0) {
      ElMessage.success('已标记为已处理')
      detailVisible.value = false
      loadEvents()
      return
    }
    ElMessage.warning(body.message || '处理失败，请稍后重试')
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  }
}

/** 打开声音时顺带完成音频解锁（浏览器要求先有用户手势） */
function onSoundToggle(value) {
  if (value) {
    playBeep()
  }
}

/** 页面切到后台时跳过轮询，回到前台立即补一次 */
function handleVisibility() {
  if (!document.hidden) loadEvents(true)
}

onMounted(() => {
  loadEvents()
  timer = window.setInterval(() => loadEvents(true), POLL_INTERVAL)
  document.addEventListener('visibilitychange', handleVisibility)
})

onBeforeUnmount(() => {
  if (timer) window.clearInterval(timer)
  if (sseTimer) window.clearTimeout(sseTimer)
  document.removeEventListener('visibilitychange', handleVisibility)
})
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>紧急呼救监控</h2>
        <p class="sub">
          数据实时推送，老人端点击 SOS 后立即告警；仅展示当前账号绑定老人的事件。
        </p>
      </div>
      <div class="header-actions">
        <el-switch
          v-model="soundOn"
          active-text="警报声"
          :disabled="false"
          @change="onSoundToggle"
        />
        <el-button :loading="loading" @click="loadEvents()">刷新</el-button>
      </div>
    </div>

    <el-alert
      v-if="pendingCount"
      class="sos-banner"
      type="error"
      :closable="false"
      show-icon
      title="收到紧急呼救"
      :description="`当前有 ${pendingCount} 条未处理呼救，请立即联系老人并标记处理。`"
    />

    <el-row :gutter="16" class="stats">
      <el-col :xs="24" :sm="8">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">待处理呼救</div>
          <div class="stat-value danger">{{ pendingCount }}</div>
        </el-card>
      </el-col>
      <el-col :xs="24" :sm="8">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">已处理</div>
          <div class="stat-value success">{{ handledCount }}</div>
        </el-card>
      </el-col>
      <el-col :xs="24" :sm="8">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">事件总数</div>
          <div class="stat-value">{{ allEvents.length }}</div>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" class="table-card">
      <div class="filter-bar">
        <el-radio-group v-model="statusFilter" @change="handleFilterChange">
          <el-radio-button label="">全部</el-radio-button>
          <el-radio-button label="0">未处理</el-radio-button>
          <el-radio-button label="1">已处理</el-radio-button>
        </el-radio-group>
      </div>

      <el-skeleton v-if="loading && !allEvents.length" :rows="5" animated class="table-skeleton" />

      <el-table
        v-else
        :data="pagedEvents"
        stripe
        style="width: 100%"
        :row-class-name="({ row }) => (row.status === 0 ? 'pending-row' : '')"
      >
        <template #empty>
          <el-empty description="暂无呼救事件，一切正常" :image-size="90" />
        </template>
        <el-table-column label="老人姓名" min-width="120">
          <template #default="{ row }">{{ row.elderlyName || '未填写' }}</template>
        </el-table-column>
        <el-table-column label="联系电话" width="140">
          <template #default="{ row }">
            <a v-if="row.phone" class="tel-link" :href="`tel:${row.phone}`">{{ row.phone }}</a>
            <span v-else class="done-text">-</span>
          </template>
        </el-table-column>
        <el-table-column label="事件类型" width="110">
          <template #default="{ row }">{{ row.eventType || 'SOS' }}</template>
        </el-table-column>
        <el-table-column label="触发时间" min-width="170">
          <template #default="{ row }">{{ formatTime(row.createTime) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="statusTagType(row)" effect="light">{{ statusLabel(row) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="通知级别" width="130">
          <template #default="{ row }">
            <el-tag :type="levelTagType(row)" effect="plain" size="small">
              {{ levelLabel(row) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="家属响应" width="100">
          <template #default="{ row }">
            <span :class="row.ackTime || row.status === 1 ? 'ack-done' : 'ack-waiting'">
              {{ ackLabel(row) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="处理时间" min-width="170">
          <template #default="{ row }">{{ row.handleTime ? formatTime(row.handleTime) : '-' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="250" fixed="right">
          <template #default="{ row }">
            <template v-if="row.status === 0">
              <el-button
                v-if="!row.ackTime"
                type="warning"
                size="small"
                @click="ackEvent(row)"
              >
                我已知晓
              </el-button>
              <el-button type="danger" size="small" @click="markHandled(row)">
                标记已处理
              </el-button>
            </template>
            <span v-else class="done-text">已完成</span>
            <el-button link type="primary" size="small" @click="openDetail(row)">链路</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="pager">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :page-sizes="[10, 20, 50]"
          :total="events.length"
          layout="total, sizes, prev, pager, next"
          background
        />
      </div>
    </el-card>

    <el-drawer v-model="detailVisible" title="呼救升级链路" size="440px">
      <div v-if="detailRow" class="detail-head">
        <div>
          <div class="detail-name">{{ detailRow.elderlyName || '老人' }}</div>
          <div class="detail-sub">
            {{ detailRow.eventType || 'SOS' }} · {{ formatTime(detailRow.createTime) }}
          </div>
        </div>
        <el-tag :type="detailRow.status === 0 ? 'danger' : 'success'" effect="dark">
          {{ detailRow.status === 0 ? '待处理' : '已处理' }}
        </el-tag>
      </div>

      <el-timeline class="detail-timeline">
        <el-timeline-item
          v-for="(node, index) in timeline"
          :key="index"
          :timestamp="node.time ? formatTime(node.time) : '—'"
          :color="node.color"
        >
          <div class="node-title">{{ node.title }}</div>
          <div class="node-desc">{{ node.desc }}</div>
        </el-timeline-item>
      </el-timeline>

      <div v-if="detailRow" class="detail-actions">
        <el-button
          v-if="detailRow.status === 0 && !detailRow.ackTime"
          type="warning"
          @click="ackEvent(detailRow)"
        >
          我已知晓
        </el-button>
        <el-button
          v-if="detailRow.status === 0"
          type="danger"
          @click="markHandled(detailRow)"
        >
          标记已处理
        </el-button>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.header-actions {
  display: flex;
  align-items: center;
  gap: 14px;
}

.sos-banner {
  margin-bottom: 16px;
  border-radius: 10px;
}

.stats {
  margin-bottom: 16px;
}

.stat-card {
  border-radius: 12px;
}

.stat-label {
  font-size: 13px;
  color: #8a9199;
  margin-bottom: 8px;
}

.stat-value {
  font-size: 28px;
  font-weight: 700;
  color: #10302c;
  line-height: 1.2;
}

.stat-value.danger {
  color: #f56c6c;
}

.stat-value.success {
  color: #0d9488;
}

.filter-bar {
  margin-bottom: 14px;
}

.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}

.done-text {
  font-size: 13px;
  color: #8a9199;
}

.table-skeleton {
  padding: 8px 4px 16px;
}

.tel-link {
  color: #0d9488;
  font-weight: 600;
  text-decoration: none;
}

.tel-link:hover {
  text-decoration: underline;
}

.ack-done {
  font-size: 13px;
  color: #0d9488;
  font-weight: 600;
}

.ack-waiting {
  font-size: 13px;
  color: #f56c6c;
  font-weight: 600;
}

.detail-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 14px;
  margin-bottom: 18px;
  border-bottom: 1px solid #eef2f6;
}

.detail-name {
  font-size: 18px;
  font-weight: 700;
  color: #10302c;
}

.detail-sub {
  margin-top: 4px;
  font-size: 12px;
  color: #8a9199;
}

.detail-timeline {
  padding-left: 4px;
}

.node-title {
  font-size: 14px;
  font-weight: 600;
  color: #1f2d3d;
}

.node-desc {
  margin-top: 3px;
  font-size: 12px;
  color: #8a9199;
}

.detail-actions {
  display: flex;
  gap: 10px;
  padding-top: 8px;
}

:deep(.pending-row) {
  background: #fff5f5;
}
</style>

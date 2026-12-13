<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ackEmergency, getEmergencyList } from '../api/emergency'
import { useEventStream } from '../composables/useEventStream'
import { useSosAlarm } from '../composables/useSosAlarm'
import { useSosState } from '../composables/useSosState'
import { getToken } from '../utils/auth'
import { formatTime } from '../utils/format'

/** 兜底轮询间隔：正常靠 SSE 实时推送，60 秒轮询只用于补漏 */
const POLL_INTERVAL = 60000

const route = useRoute()
const router = useRouter()

const { muted, startAlarm, stopAlarm } = useSosAlarm()
const { setSosDialogOpen, setSosBarVisible } = useSosState()

// 呼救/用药状态变化时立即刷新，替代原来的 5 秒高频轮询
useEventStream(() => poll())

const pending = ref([])
const newEvents = ref([])
const dialogVisible = ref(false)
const now = ref(Date.now())

// 已见过的呼救事件，用于识别「新呼救」；已处理的会从已知集合中移除
const knownIds = new Set()
// 记录通知级别，用于识别「3 分钟未处理自动升级」
const knownLevels = new Map()

// 「稍后处理」过的呼救：本次会话内不再重复强弹（刷新或关闭浏览器后重置）
const DISMISS_KEY = 'ylysh-sos-dismissed'
const dismissedIds = new Set()
try {
  const stored = JSON.parse(sessionStorage.getItem(DISMISS_KEY) || '[]')
  if (Array.isArray(stored)) stored.forEach((id) => dismissedIds.add(id))
} catch {
  // 隐私模式读不到就按「没有暂缓」处理
}

function persistDismissed() {
  try {
    sessionStorage.setItem(DISMISS_KEY, JSON.stringify([...dismissedIds]))
  } catch {
    // 写不进去只影响本次会话内的去重
  }
}

let pollTimer = null
let tickTimer = null

const isEmergencyPage = computed(() => route.path === '/emergency')
const showBar = computed(() => pending.value.length > 0 && !isEmergencyPage.value)
const pendingNames = computed(() =>
  [...new Set(pending.value.map((item) => item.elderlyName || '老人'))].join('、')
)
const unreadCount = computed(() => pending.value.filter((item) => !item.ackTime).length)

/** 已等待时长：让家属直观看到呼救已经持续多久 */
function elapsedText(createTime) {
  if (!createTime) return ''
  const start = new Date(String(createTime).replace(/-/g, '/').replace('T', ' ')).getTime()
  if (Number.isNaN(start)) return ''
  const minutes = Math.max(0, Math.floor((now.value - start) / 60000))
  if (minutes < 1) return '刚刚发起'
  if (minutes < 60) return `已等待 ${minutes} 分钟`
  return `已等待 ${Math.floor(minutes / 60)} 小时 ${minutes % 60} 分钟`
}

// SSE、定时轮询与手动操作会并发触发，旧响应后到可能把已处理呼救又弹出来
let pollSeq = 0

async function poll() {
  if (!getToken() || document.hidden) return
  const seq = ++pollSeq
  try {
    const list = await getEmergencyList(0, { silent: true })
    if (seq !== pollSeq) return

    const fresh = list.filter((item) => !knownIds.has(item.id) && !dismissedIds.has(item.id))
    const escalated = list.filter(
      (item) =>
        (knownLevels.get(item.id) ?? 1) < 2 && (item.notifyLevel ?? 1) >= 2 && !item.ackTime
    )

    list.forEach((item) => {
      knownIds.add(item.id)
      knownLevels.set(item.id, item.notifyLevel ?? 1)
    })
    // 事件已处理/已不存在时移出已知集合，下次再出现仍能触发提醒
    const pendingIds = new Set(list.map((item) => item.id))
    Array.from(knownIds).forEach((id) => {
      if (!pendingIds.has(id)) {
        knownIds.delete(id)
        dismissedIds.delete(id)
        persistDismissed()
      }
    })

    pending.value = list
    now.value = Date.now()

    if (!list.length) {
      stopAlarm()
      dialogVisible.value = false
      newEvents.value = []
      return
    }
    // 呼救看板页面自身已有告警条与声音，避免重复打扰
    if (isEmergencyPage.value) return

    if (fresh.length || escalated.length) {
      newEvents.value = fresh.length ? fresh : escalated
      dialogVisible.value = true
      startAlarm()
      const first = newEvents.value[0]
      notifyDesktop(
        escalated.length && !fresh.length ? '呼救已升级' : '收到紧急呼救',
        `${first?.elderlyName || '老人'} 发起 SOS，请立即联系确认安全`
      )
    }
  } catch (error) {
    // 后端未启动时静默失败，不影响其他页面使用
  }
}

/** 家属点击「我已知晓」：记录已读时间，停止警报但保留红条 */
async function ackEvent(event) {
  try {
    const body = await ackEmergency(event.id)
    if (body.code === 0) {
      ElMessage.success('已记录读取时间，请在 3 分钟内处理')
      // 已读的呼救不再阻塞后续强提醒，升级时仍会再次弹出
      dismissedIds.delete(event.id)
      persistDismissed()
      await poll()
      return
    }
    ElMessage.warning(body.message || '操作失败，请稍后重试')
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  }
}

function goEmergency() {
  dialogVisible.value = false
  stopAlarm()
  router.push('/emergency')
}

/** 桌面系统通知：PWA 安装或标签页在后台时也能看到告警 */
function notifyDesktop(title, body) {
  if (!('Notification' in window) || Notification.permission !== 'granted') {
    return
  }
  try {
    const notice = new Notification(title, {
      body,
      icon: '/assets/icons/icon-192.png',
      tag: 'yinling-sos'
    })
    notice.onclick = () => {
      window.focus()
      goEmergency()
    }
  } catch {
    // 部分浏览器在非安全上下文下禁用系统通知，静默降级为页面内告警
  }
}

/** 由用户手势触发订阅桌面通知权限 */
async function enableDesktopNotify() {
  if (!('Notification' in window)) {
    ElMessage.warning('当前浏览器不支持桌面通知')
    return
  }
  const permission = await Notification.requestPermission()
  if (permission === 'granted') {
    ElMessage.success('已开启桌面通知，页面在后台时也会提醒')
  } else {
    ElMessage.info('未授权桌面通知，仍会保留页面内红色告警与声音')
  }
}

/** 稍后处理：先关闭弹窗与声音，顶部红条继续保留，避免遗漏 */
function markDismissed() {
  newEvents.value.forEach((event) => dismissedIds.add(event.id))
  persistDismissed()
}

function dismiss() {
  markDismissed()
  dialogVisible.value = false
  stopAlarm()
}

// 右上角 X 关闭同样视为「稍后处理」，本次会话内不再重复强弹
watch(dialogVisible, (visible) => {
  setSosDialogOpen(visible)
  if (!visible) {
    markDismissed()
    stopAlarm()
  }
})

// 顶部告警条出现时同步给悬浮数字人，避免其压住告警条按钮
watch(showBar, (visible) => setSosBarVisible(visible), { immediate: true })

watch(muted, (value) => {
  if (value) {
    stopAlarm()
  } else if (dialogVisible.value) {
    startAlarm()
  }
})

/** 页面切到后台时暂停轮询与响铃，回到前台立即补一次 */
function handleVisibility() {
  if (document.hidden) {
    stopAlarm()
    return
  }
  poll()
  if (dialogVisible.value && !muted.value) startAlarm()
}

onMounted(() => {
  poll()
  pollTimer = window.setInterval(poll, POLL_INTERVAL)
  tickTimer = window.setInterval(() => {
    now.value = Date.now()
  }, 30000)
  document.addEventListener('visibilitychange', handleVisibility)
})

onBeforeUnmount(() => {
  if (pollTimer) window.clearInterval(pollTimer)
  if (tickTimer) window.clearInterval(tickTimer)
  document.removeEventListener('visibilitychange', handleVisibility)
  stopAlarm()
  setSosDialogOpen(false)
  setSosBarVisible(false)
})
</script>

<template>
  <!-- 顶部红色告警条：任何家属端页面都能看到 -->
  <transition name="sos-slide">
    <div v-if="showBar" class="sos-bar">
      <span class="sos-pulse"></span>
      <div class="sos-bar-text">
        <strong>紧急呼救</strong>
        <span class="sos-bar-desc">
          {{ pendingNames }} 发起 SOS，{{ elapsedText(pending[0]?.createTime) }}
          <template v-if="pending.length > 1">（共 {{ pending.length }} 条待处理）</template>
        </span>
      </div>
      <div class="sos-bar-actions">
        <button class="sos-btn ghost" type="button" @click="dialogVisible = true">查看详情</button>
        <button class="sos-btn solid" type="button" @click="goEmergency">立即处理</button>
        <button class="sos-btn icon" type="button" :title="muted ? '开启声音' : '静音'" @click="muted = !muted">
          {{ muted ? '静音中' : '响铃中' }}
        </button>
      </div>
    </div>
  </transition>

  <!-- 强提醒弹窗：新呼救/自动升级时自动弹出，并循环播放警报音 -->
  <el-dialog
    v-model="dialogVisible"
    width="560px"
    class="sos-dialog"
    :z-index="3200"
    :close-on-click-modal="false"
    append-to-body
    @closed="stopAlarm"
  >
    <template #header>
      <div class="sos-dialog-head">
        <span class="sos-dialog-icon">!</span>
        <div>
          <div class="sos-dialog-title">收到紧急呼救</div>
          <div class="sos-dialog-sub">请立即联系老人并前往呼救看板处理</div>
        </div>
      </div>
    </template>

    <div class="sos-dialog-body">
      <div v-for="event in newEvents" :key="event.id" class="sos-event">
        <div class="sos-event-main">
          <div class="sos-event-name">
            {{ event.elderlyName || '老人' }}
            <el-tag v-if="(event.notifyLevel ?? 1) >= 2" type="danger" effect="dark" size="small">
              已升级第二联系人
            </el-tag>
          </div>
          <div class="sos-event-meta">
            {{ event.eventType || 'SOS' }} · {{ formatTime(event.createTime) }} ·
            {{ elapsedText(event.createTime) }}
          </div>
        </div>
        <button
          v-if="!event.ackTime"
          class="sos-btn outline"
          type="button"
          @click="ackEvent(event)"
        >
          我已知晓
        </button>
        <a v-if="event.phone" class="sos-btn outline call" :href="`tel:${event.phone}`">拨打老人电话</a>
        <span v-else-if="event.ackTime" class="sos-acked">已读</span>
      </div>

      <div class="sos-dialog-tip">
        当前共有 <strong>{{ pending.length }}</strong> 条未处理呼救
        <template v-if="unreadCount">，其中 {{ unreadCount }} 条尚未读取</template>
        。3 分钟内未处理将自动升级通知下一位紧急联系人。
      </div>
      <div class="sos-desktop-tip">
        <button type="button" class="sos-btn ghost" @click="enableDesktopNotify">
          开启桌面通知（页面在后台也能收到）
        </button>
      </div>
    </div>

    <template #footer>
      <div class="sos-dialog-footer">
        <el-switch :model-value="!muted" active-text="警报声" @change="(v) => (muted = !v)" />
        <div class="sos-dialog-buttons">
          <el-button @click="dismiss">稍后处理</el-button>
          <el-button type="danger" @click="goEmergency">立即前往呼救看板</el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.sos-bar {
  /* 高于数字人（1900）与业务浮层，但必须低于 Element Plus 弹窗（2000+），
     否则会盖住确认框底部按钮；position 不能省，否则 z-index 不生效 */
  position: relative;
  z-index: 1980;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 20px;
  color: #ffffff;
  background: linear-gradient(90deg, #b91c1c, #dc2626 55%, #ef4444);
  box-shadow: 0 2px 10px rgba(185, 28, 28, 0.35);
}

.sos-pulse {
  position: relative;
  flex-shrink: 0;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: #ffffff;
  box-shadow: 0 0 0 0 rgba(255, 255, 255, 0.8);
  animation: sos-pulse 1.4s infinite;
}

@keyframes sos-pulse {
  0% {
    box-shadow: 0 0 0 0 rgba(255, 255, 255, 0.75);
  }
  70% {
    box-shadow: 0 0 0 12px rgba(255, 255, 255, 0);
  }
  100% {
    box-shadow: 0 0 0 0 rgba(255, 255, 255, 0);
  }
}

.sos-bar-text {
  display: flex;
  align-items: baseline;
  gap: 10px;
  min-width: 0;
  flex: 1;
}

.sos-bar-text strong {
  font-size: 15px;
  letter-spacing: 1px;
  white-space: nowrap;
}

.sos-bar-desc {
  font-size: 13px;
  opacity: 0.95;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sos-bar-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.sos-btn {
  border: none;
  border-radius: 8px;
  padding: 6px 14px;
  font-size: 13px;
  cursor: pointer;
  transition: all 0.2s ease;
  font-family: inherit;
}

.sos-btn.solid {
  background: #ffffff;
  color: #b91c1c;
  font-weight: 600;
}

.sos-btn.solid:hover {
  background: #fee2e2;
}

.sos-btn.ghost {
  background: rgba(255, 255, 255, 0.18);
  color: #ffffff;
}

.sos-btn.ghost:hover {
  background: rgba(255, 255, 255, 0.3);
}

.sos-btn.icon {
  background: transparent;
  color: #ffffff;
  border: 1px solid rgba(255, 255, 255, 0.5);
}

.sos-btn.icon:hover {
  background: rgba(255, 255, 255, 0.18);
}

.sos-dialog-head {
  display: flex;
  align-items: center;
  gap: 14px;
}

.sos-dialog-icon {
  width: 46px;
  height: 46px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 26px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #ef4444, #b91c1c);
  box-shadow: 0 0 0 6px rgba(239, 68, 68, 0.12);
  animation: sos-breathe 1.6s ease-in-out infinite;
}

@keyframes sos-breathe {
  0%,
  100% {
    box-shadow: 0 0 0 6px rgba(239, 68, 68, 0.12);
  }
  50% {
    box-shadow: 0 0 0 12px rgba(239, 68, 68, 0.04);
  }
}

.sos-dialog-title {
  font-size: 18px;
  font-weight: 700;
  color: #b91c1c;
}

.sos-dialog-sub {
  margin-top: 3px;
  font-size: 12px;
  color: #8a9199;
}

.sos-dialog-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.sos-event {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  border-radius: 10px;
  background: #fff5f5;
  border: 1px solid #fecaca;
}

.sos-event-main {
  min-width: 0;
}

.sos-event-name {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 15px;
  font-weight: 600;
  color: #7f1d1d;
}

.sos-event-meta {
  margin-top: 4px;
  font-size: 12px;
  color: #b45309;
}

.sos-btn.outline {
  flex-shrink: 0;
  background: #ffffff;
  color: #dc2626;
  border: 1px solid #fca5a5;
  font-weight: 600;
}

.sos-btn.outline:hover {
  background: #fee2e2;
}

.sos-btn.call {
  text-decoration: none;
  display: inline-flex;
  align-items: center;
  white-space: nowrap;
}

.sos-desktop-tip {
  text-align: center;
}

.sos-desktop-tip .sos-btn.ghost {
  color: #b91c1c;
  background: #fff5f5;
  border: 1px dashed #fca5a5;
}

.sos-acked {
  flex-shrink: 0;
  font-size: 12px;
  color: #0d9488;
  font-weight: 600;
}

.sos-dialog-tip {
  font-size: 12px;
  line-height: 1.7;
  color: #8a9199;
}

.sos-dialog-tip strong {
  color: #dc2626;
}

.sos-dialog-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.sos-dialog-buttons {
  display: flex;
  gap: 8px;
}

.sos-slide-enter-active,
.sos-slide-leave-active {
  transition: all 0.25s ease;
}

.sos-slide-enter-from,
.sos-slide-leave-to {
  opacity: 0;
  transform: translateY(-12px);
}

/* 窄屏：告警条换成两行，按钮独占一行，保证「立即处理」始终完整可点 */
@media (max-width: 640px) {
  .sos-bar {
    padding: 8px 12px;
    gap: 8px;
    flex-wrap: wrap;
  }

  .sos-bar-text {
    flex: 1 1 100%;
    flex-direction: column;
    align-items: flex-start;
    gap: 2px;
  }

  .sos-bar-desc {
    white-space: normal;
    line-height: 1.45;
  }

  .sos-bar-actions {
    width: 100%;
    justify-content: flex-end;
    flex-wrap: wrap;
  }

  .sos-btn {
    padding: 8px 12px;
  }
}
</style>

<style>
/* append-to-body 后弹窗不在组件作用域内：用全局规则兜住层级与窄屏尺寸 */
.sos-dialog {
  width: min(560px, calc(100vw - 32px)) !important;
}

@media (max-width: 480px) {
  .sos-dialog .el-dialog__header,
  .sos-dialog .el-dialog__body,
  .sos-dialog .el-dialog__footer {
    padding-left: 14px;
    padding-right: 14px;
  }

  .sos-dialog .sos-event {
    flex-wrap: wrap;
  }

  .sos-dialog .sos-dialog-footer {
    flex-direction: column;
    align-items: stretch;
    gap: 10px;
  }

  .sos-dialog .sos-dialog-buttons {
    justify-content: flex-end;
    flex-wrap: wrap;
  }
}
</style>

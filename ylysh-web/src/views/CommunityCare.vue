<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  confirmCommunityOrder,
  getFamilyCareMessages,
  getFamilyCommunityOrderTimeline,
  getFamilyCommunityOrders,
  getFamilyVisitEvidence,
  getFamilyVisitPhoto,
  readFamilyCareMessages,
  sendFamilyCareMessage
} from '../api/family'
import { WORK_ORDER_CONFIRM_STATUS, WORK_ORDER_STATUS } from '../constants/status'

const loading = ref(false)
const orders = ref([])
const timelineVisible = ref(false)
const timeline = ref([])
const timelineLoading = ref(false)
const currentOrder = ref(null)

const confirmVisible = ref(false)
const confirming = ref(false)
const confirmForm = reactive({
  orderId: null,
  confirmStatus: WORK_ORDER_CONFIRM_STATUS.CONFIRMED,
  remark: ''
})

// 与社区沟通：围绕某位老人，可跨工单看整个过程
const talkVisible = ref(false)
const talkOrder = ref(null)
const talkTab = ref('messages')
const talkMessages = ref([])
const talkText = ref('')
const talkSending = ref(false)
const talkLoading = ref(false)
const visitList = ref([])
const visitLoading = ref(false)
const visitPhotoUrls = ref({})

// 家属常用回复：本地短语，点一下填入输入框，仍需手动点发送
const QUICK_REPLIES = [
  '收到，谢谢',
  '今天老人状态还好',
  '麻烦上门时联系我',
  '老人今天按时吃药了'
]

const pendingConfirm = computed(() =>
  orders.value.filter((item) =>
    item.status === WORK_ORDER_STATUS.DONE &&
    item.confirmStatus === WORK_ORDER_CONFIRM_STATUS.PENDING
  ).length
)
const processing = computed(() => orders.value.filter((item) =>
  item.status === WORK_ORDER_STATUS.PROCESSING || item.status === WORK_ORDER_STATUS.OVERDUE
).length)
const finished = computed(() =>
  orders.value.filter((item) => item.status === WORK_ORDER_STATUS.DONE).length
)

async function load(silent = false) {
  if (!silent) loading.value = true
  try {
    orders.value = await getFamilyCommunityOrders(50)
  } catch (error) {
    ElMessage.error(error.friendlyMessage || '社区关怀记录加载失败')
  } finally {
    loading.value = false
  }
}

async function openTimeline(row) {
  currentOrder.value = row
  timelineVisible.value = true
  timelineLoading.value = true
  timeline.value = []
  try {
    timeline.value = await getFamilyCommunityOrderTimeline(row.id)
  } catch (error) {
    ElMessage.error(error.friendlyMessage || '处置进度加载失败')
  } finally {
    timelineLoading.value = false
  }
}

function openConfirm(row, confirmStatus) {
  confirmForm.orderId = row.id
  confirmForm.confirmStatus = confirmStatus
  confirmForm.remark = ''
  confirmVisible.value = true
}

async function submitConfirm() {
  if (confirmForm.confirmStatus === WORK_ORDER_CONFIRM_STATUS.DISPUTED && !confirmForm.remark.trim()) {
    ElMessage.warning('请填写异议说明，便于社区跟进')
    return
  }
  confirming.value = true
  try {
    await confirmCommunityOrder(confirmForm.orderId, confirmForm.confirmStatus, confirmForm.remark.trim())
    ElMessage.success(
      confirmForm.confirmStatus === WORK_ORDER_CONFIRM_STATUS.CONFIRMED
        ? '已确认收到社区处置'
        : '异议已提交，社区将跟进'
    )
    confirmVisible.value = false
    await load(true)
  } catch (error) {
    ElMessage.error(error.friendlyMessage || '提交失败')
  } finally {
    confirming.value = false
  }
}

function statusType(row) {
  if (row.status === WORK_ORDER_STATUS.DONE) return 'success'
  if (row.status === WORK_ORDER_STATUS.OVERDUE) return 'danger'
  if (row.status === WORK_ORDER_STATUS.PROCESSING) return 'warning'
  return 'info'
}

function confirmLabel(row) {
  if (row.confirmStatus === WORK_ORDER_CONFIRM_STATUS.CONFIRMED) return '家属已确认'
  if (row.confirmStatus === WORK_ORDER_CONFIRM_STATUS.DISPUTED) return '家属有异议'
  return '待确认'
}

/* ---------- 与社区沟通 / 上门留痕 ---------- */

function openTalk(row) {
  talkOrder.value = row
  talkTab.value = 'messages'
  talkText.value = ''
  talkMessages.value = []
  visitList.value = []
  releaseVisitUrls()
  talkVisible.value = true
  loadTalk()
  loadVisit()
}

async function loadTalk() {
  const elderId = talkOrder.value?.elderId
  if (!elderId) return
  talkLoading.value = true
  try {
    const data = await getFamilyCareMessages(elderId)
    talkMessages.value = data.messages || []
    // 家属打开即已读，否则未读角标永远清不掉
    await readFamilyCareMessages(elderId)
    await nextTick()
    const box = document.querySelector('.talk-thread')
    if (box) box.scrollTop = box.scrollHeight
  } catch (error) {
    ElMessage.error(error.friendlyMessage || '沟通记录加载失败')
  } finally {
    talkLoading.value = false
  }
}

/** 快捷短语只做填入，不自动发送，避免误发 */
function applyQuickReply(text) {
  const current = talkText.value.trim()
  talkText.value = current ? `${current}\n${text}` : text
}

async function sendTalk() {
  const content = talkText.value.trim()
  const elderId = talkOrder.value?.elderId
  if (!content || !elderId) {
    ElMessage.warning('请输入要告诉社区的内容')
    return
  }
  talkSending.value = true
  try {
    await sendFamilyCareMessage(elderId, content, talkOrder.value?.id || null)
    talkText.value = ''
    await loadTalk()
  } catch (error) {
    ElMessage.error(error.friendlyMessage || '发送失败')
  } finally {
    talkSending.value = false
  }
}

async function loadVisit() {
  const elderId = talkOrder.value?.elderId
  if (!elderId) return
  visitLoading.value = true
  try {
    visitList.value = await getFamilyVisitEvidence(elderId, 20)
    for (const item of visitList.value) {
      if (!item.hasPhoto || visitPhotoUrls.value[item.id]) continue
      try {
        const blob = await getFamilyVisitPhoto(item.id)
        visitPhotoUrls.value[item.id] = URL.createObjectURL(blob)
      } catch {
        // 单张失败不影响其它记录展示
      }
    }
  } catch (error) {
    ElMessage.error(error.friendlyMessage || '上门记录加载失败')
  } finally {
    visitLoading.value = false
  }
}

function releaseVisitUrls() {
  Object.values(visitPhotoUrls.value).forEach((url) => URL.revokeObjectURL(url))
  visitPhotoUrls.value = {}
}

function onTalkClosed() {
  releaseVisitUrls()
  talkOrder.value = null
}

onBeforeUnmount(releaseVisitUrls)

onMounted(() => load())</script>

<template>
  <div class="care-page" v-loading="loading">
    <header class="page-head">
      <div>
        <h2>社区关怀</h2>
        <p class="sub">查看社区为家人建立的关怀工单、处置进度，并对已完成的处置进行回访确认</p>
      </div>
      <el-button size="small" plain @click="load()">刷新</el-button>
    </header>

    <section class="stat-row">
      <div class="stat-card">
        <span class="stat-label">处理中</span>
        <span class="stat-value">{{ processing }}</span>
      </div>
      <div class="stat-card">
        <span class="stat-label">已完成</span>
        <span class="stat-value success">{{ finished }}</span>
      </div>
      <div class="stat-card">
        <span class="stat-label">待我确认</span>
        <span class="stat-value warning">{{ pendingConfirm }}</span>
      </div>
    </section>

    <div v-if="!orders.length && !loading" class="empty">
      暂无社区关怀记录。社区发现异常或安排上门后，会在这里同步处置进度。
    </div>

    <section class="order-list">
      <article v-for="row in orders" :key="row.id" class="order-card">
        <div class="order-head">
          <div>
            <div class="order-title">{{ row.title }}</div>
            <div class="order-meta">
              {{ row.elderName }} · {{ row.sourceLabel }} · {{ row.orderNo }}
            </div>
          </div>
          <div class="order-tags">
            <el-tag :type="statusType(row)" size="small">{{ row.statusLabel }}</el-tag>
            <el-tag v-if="row.visitRequired" type="danger" size="small" effect="plain">需上门</el-tag>
            <el-tag
              v-if="row.status === WORK_ORDER_STATUS.DONE"
              :type="row.confirmStatus === WORK_ORDER_CONFIRM_STATUS.CONFIRMED ? 'success' : row.confirmStatus === WORK_ORDER_CONFIRM_STATUS.DISPUTED ? 'danger' : 'warning'"
              size="small"
              effect="plain"
            >
              {{ confirmLabel(row) }}
            </el-tag>
          </div>
        </div>

        <div class="order-body">
          <div class="field">
            <span class="label">处理人</span>
            <span>{{ row.assigneeName || '待分配' }}</span>
          </div>
          <div class="field">
            <span class="label">建立时间</span>
            <span>{{ row.createTime }}</span>
          </div>
          <div class="field">
            <span class="label">处置结果</span>
            <span>{{ row.finishRemark || '处理中' }}</span>
          </div>
          <div v-if="row.escalateReason" class="field">
            <span class="label">升级说明</span>
            <span>{{ row.escalateReason }}</span>
          </div>
          <div v-if="row.confirmRemark" class="field">
            <span class="label">我的反馈</span>
            <span>{{ row.confirmRemark }}</span>
          </div>
        </div>

        <div class="order-actions">
          <el-button link type="primary" size="small" @click="openTimeline(row)">查看处置进度</el-button>
          <el-button link size="small" @click="openTalk(row)">联系社区</el-button>
          <template v-if="row.status === WORK_ORDER_STATUS.DONE && row.confirmStatus === WORK_ORDER_CONFIRM_STATUS.PENDING">
            <el-button link type="success" size="small" @click="openConfirm(row, WORK_ORDER_CONFIRM_STATUS.CONFIRMED)">确认已收到</el-button>
            <el-button link type="danger" size="small" @click="openConfirm(row, WORK_ORDER_CONFIRM_STATUS.DISPUTED)">提出异议</el-button>
          </template>
        </div>
      </article>
    </section>

    <el-drawer v-model="timelineVisible" title="社区处置进度" size="420px">
      <div v-if="currentOrder" class="drawer-head">
        <div class="order-title">{{ currentOrder.title }}</div>
        <div class="order-meta">{{ currentOrder.elderName }} · {{ currentOrder.orderNo }}</div>
      </div>
      <el-timeline v-loading="timelineLoading" class="timeline">
        <el-timeline-item
          v-for="event in timeline"
          :key="event.id"
          :timestamp="event.createdAt"
          :color="event.action === 'escalated' ? '#dc2626' : event.action === 'finished' ? '#16a34a' : '#2563eb'"
        >
          <div class="timeline-title">{{ event.actionLabel || event.action }}</div>
          <div class="timeline-sub">
            {{ event.operatorName || '系统' }}
            <span v-if="event.remark"> · {{ event.remark }}</span>
          </div>
        </el-timeline-item>
        <el-timeline-item v-if="!timeline.length && !timelineLoading">暂无流转记录</el-timeline-item>
      </el-timeline>
    </el-drawer>

    <el-drawer v-model="talkVisible" title="与社区沟通" size="460px" @closed="onTalkClosed">
      <div v-if="talkOrder" class="drawer-head">
        <div class="order-title">{{ talkOrder.elderName }}</div>
        <div class="order-meta">{{ talkOrder.orderNo }} · {{ talkOrder.title }}</div>
      </div>

      <el-tabs v-model="talkTab" class="talk-tabs">
        <el-tab-pane label="留言" name="messages">
          <div v-loading="talkLoading" class="talk-thread">
            <div v-if="!talkMessages.length" class="muted talk-empty">
              还没有留言。想问什么直接发消息，社区人员会在工作台看到。
            </div>
            <div
              v-for="item in talkMessages"
              :key="item.id"
              class="talk-bubble"
              :class="item.senderRole === 'family' ? 'from-family' : 'from-community'"
            >
              <div class="talk-bubble-head">
                <span class="talk-sender">{{ item.senderName || (item.senderRole === 'family' ? '我' : '社区') }}</span>
                <span class="talk-time">{{ item.createdAt }}</span>
              </div>
              <div class="talk-bubble-body">{{ item.content }}</div>
            </div>
          </div>

          <div class="talk-compose">
            <div class="quick-replies">
              <span class="quick-replies-label">常用回复</span>
              <button
                v-for="reply in QUICK_REPLIES"
                :key="reply"
                type="button"
                class="quick-reply"
                @click="applyQuickReply(reply)"
              >
                {{ reply }}
              </button>
            </div>
            <el-input
              v-model="talkText"
              type="textarea"
              :rows="2"
              maxlength="1000"
              show-word-limit
              placeholder="例如：老人说这两天头晕，麻烦社区帮忙上门看看。"
              @keydown.enter.exact.prevent="sendTalk"
            />
            <div class="talk-compose-actions">
              <span class="muted">社区回复后会在这里出现，同时会有站内提醒</span>
              <el-button type="primary" size="small" :loading="talkSending" @click="sendTalk">
                发送
              </el-button>
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane name="visits">
          <template #label>
            上门留痕
            <span v-if="visitList.length" class="talk-count">{{ visitList.length }}</span>
          </template>
          <div v-loading="visitLoading" class="visit-list">
            <div v-if="!visitList.length" class="muted talk-empty">
              社区上门处置后会在这里留下照片和说明。
            </div>
            <div v-for="item in visitList" :key="item.id" class="visit-item">
              <el-image
                v-if="item.hasPhoto && visitPhotoUrls[item.id]"
                :src="visitPhotoUrls[item.id]"
                :preview-src-list="[visitPhotoUrls[item.id]]"
                fit="cover"
                class="visit-photo"
                preview-teleported
              />
              <div v-else class="visit-note-icon">说明</div>
              <div class="visit-body">
                <div class="visit-meta">
                  <span>{{ item.staffName || '社区人员' }}</span>
                  <span class="talk-time">{{ item.createdAt }}</span>
                </div>
                <div v-if="item.note" class="visit-text">{{ item.note }}</div>
                <div v-if="item.address" class="muted visit-addr">位置：{{ item.address }}</div>
              </div>
            </div>
          </div>
        </el-tab-pane>
      </el-tabs>
    </el-drawer>

    <el-dialog
      v-model="confirmVisible"
      :title="confirmForm.confirmStatus === WORK_ORDER_CONFIRM_STATUS.CONFIRMED ? '确认已收到社区处置' : '提交异议'"
      width="420px"
    >
      <el-form label-position="top">
        <el-form-item :label="confirmForm.confirmStatus === WORK_ORDER_CONFIRM_STATUS.CONFIRMED ? '补充说明（选填）' : '异议说明（必填）'">
          <el-input
            v-model="confirmForm.remark"
            type="textarea"
            :rows="3"
            maxlength="200"
            show-word-limit
            :placeholder="
              confirmForm.confirmStatus === WORK_ORDER_CONFIRM_STATUS.CONFIRMED
                ? '如：已接到社区电话，情况已确认'
                : '如：社区未上门，希望再次联系老人'
            "
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="confirmVisible = false">取消</el-button>
        <el-button
          :type="confirmForm.confirmStatus === WORK_ORDER_CONFIRM_STATUS.CONFIRMED ? 'success' : 'danger'"
          :loading="confirming"
          @click="submitConfirm"
        >
          提交
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.care-page {
  padding: 4px 0 24px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.page-head h2 {
  margin: 0;
  font-size: 20px;
  color: #0f172a;
}

.sub {
  margin: 6px 0 0;
  font-size: 12px;
  color: #8a9199;
}

.stat-row {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.stat-card {
  padding: 14px 16px;
  background: #ffffff;
  border: 1px solid #eef2f7;
  border-radius: 12px;
}

.stat-label {
  display: block;
  font-size: 12px;
  color: #8a9199;
}

.stat-value {
  display: block;
  margin-top: 6px;
  font-size: 24px;
  font-weight: 700;
  color: #2563eb;
}

.stat-value.success {
  color: #0d9488;
}

.stat-value.warning {
  color: #ea580c;
}

.empty {
  padding: 48px 0;
  text-align: center;
  font-size: 13px;
  color: #9aa5b1;
  background: #ffffff;
  border: 1px dashed #e2e8f0;
  border-radius: 12px;
}

.order-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.order-card {
  padding: 16px;
  background: #ffffff;
  border: 1px solid #eef2f7;
  border-radius: 12px;
  transition: box-shadow 0.2s ease;
}

.order-card:hover {
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.06);
}

.order-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.order-title {
  font-size: 15px;
  font-weight: 600;
  color: #1e293b;
}

.order-meta {
  margin-top: 4px;
  font-size: 12px;
  color: #8a9199;
}

.order-tags {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.order-body {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 16px;
  margin-top: 12px;
}

.field {
  font-size: 12px;
  color: #475569;
}

.field .label {
  display: inline-block;
  min-width: 60px;
  color: #94a3b8;
}

.order-actions {
  display: flex;
  justify-content: flex-end;
  gap: 4px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed #eef2f7;
}

.drawer-head {
  padding-bottom: 12px;
  border-bottom: 1px solid #eef2f7;
}

.timeline {
  margin-top: 16px;
}

.timeline-title {
  font-size: 13px;
  font-weight: 600;
  color: #1e293b;
}

.timeline-sub {
  margin-top: 2px;
  font-size: 12px;
  color: #8a9199;
}

@media (max-width: 768px) {
  .stat-row {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 8px;
  }
  .order-body {
    grid-template-columns: 1fr;
  }
  .order-head {
    flex-direction: column;
  }
  .order-tags {
    justify-content: flex-start;
  }
}
/* ---------- 与社区沟通 ---------- */

.talk-tabs {
  margin-top: 6px;
}

.talk-thread {
  height: 300px;
  overflow-y: auto;
  padding: 10px 4px;
  background: #f7f9fc;
  border-radius: 10px;
}

.talk-empty {
  padding: 28px 14px;
  font-size: 12px;
  line-height: 1.7;
  text-align: center;
}

.talk-bubble {
  max-width: 84%;
  margin-bottom: 10px;
  padding: 8px 11px;
  background: #fff;
  border: 1px solid #e6ecf2;
  border-radius: 10px;
}

.talk-bubble.from-family {
  margin-left: auto;
  background: #eef6ff;
  border-color: #cfe4fb;
  border-right: 3px solid #2f7be0;
}

.talk-bubble.from-community {
  margin-right: auto;
  border-left: 3px solid #f0a020;
}

.talk-bubble-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 3px;
}

.talk-sender {
  font-size: 12px;
  font-weight: 600;
  color: #334155;
}

.talk-time {
  font-size: 11px;
  color: #94a3b8;
  white-space: nowrap;
}

.talk-bubble-body {
  font-size: 13px;
  line-height: 1.65;
  color: #26364a;
  white-space: pre-wrap;
  word-break: break-word;
}

.talk-compose {
  margin-top: 10px;
}

.talk-compose-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 8px;
  font-size: 11px;
}

.talk-count {
  margin-left: 4px;
  padding: 0 5px;
  font-size: 11px;
  color: #2f7be0;
  background: #eef6ff;
  border-radius: 8px;
}

.visit-list {
  margin-top: 8px;
}

.visit-item {
  display: flex;
  gap: 10px;
  padding: 10px 0;
  border-bottom: 1px dashed #e8eef4;
}

.visit-item:last-child {
  border-bottom: none;
}

.visit-photo {
  flex: 0 0 84px;
  width: 84px;
  height: 84px;
  border-radius: 8px;
  cursor: zoom-in;
}

.visit-note-icon {
  display: flex;
  flex: 0 0 84px;
  align-items: center;
  justify-content: center;
  width: 84px;
  height: 84px;
  font-size: 12px;
  color: #64748b;
  background: #eef2f6;
  border-radius: 8px;
}

.visit-body {
  flex: 1 1 auto;
  min-width: 0;
}

.visit-meta {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  font-size: 12px;
  font-weight: 600;
  color: #334155;
}

.visit-text {
  margin-top: 4px;
  font-size: 13px;
  line-height: 1.6;
  color: #26364a;
  word-break: break-word;
}

.visit-addr {
  margin-top: 4px;
  font-size: 11px;
}

@media (max-width: 900px) {
  .talk-thread { height: 260px; }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
.page-head h2 {
  font-size: 25px;
  font-weight: 750;
  letter-spacing: -0.03em;
  color: var(--app-text, #102724);
}

.stat-card {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: 18px;
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04), 0 10px 26px -20px rgba(10, 47, 43, 0.3));
}

.stat-label {
  font-size: 12px;
  letter-spacing: 0.01em;
  color: var(--app-text-muted, #8a9a94);
}

.stat-value {
  font-size: 32px;
  font-weight: 750;
  letter-spacing: -0.03em;
  color: var(--app-text, #102724);
  font-variant-numeric: tabular-nums;
}

.stat-value.success { color: var(--app-primary, #0f766e); }
.stat-value.warning { color: #b0742c; }

.empty {
  background: var(--app-surface, #fffdf8);
  border: 1px dashed var(--app-border-strong, rgba(16, 39, 36, 0.16));
  border-radius: var(--app-radius-lg, 22px);
  color: var(--app-text-muted, #8a9a94);
}

.order-card {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04), 0 10px 26px -20px rgba(10, 47, 43, 0.3));
  transition: transform var(--app-transition, 0.24s ease), box-shadow var(--app-transition, 0.24s ease),
    border-color var(--app-transition, 0.24s ease);
}

.order-card:hover {
  transform: translateY(-2px);
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  box-shadow: var(--app-shadow-md, 0 2px 4px rgba(10, 47, 43, 0.04), 0 20px 44px -28px rgba(10, 47, 43, 0.4));
}

.order-title {
  font-size: 15.5px;
  font-weight: 700;
  letter-spacing: -0.015em;
  color: var(--app-text, #102724);
}

.order-meta,
.timeline-sub,
.talk-time {
  color: var(--app-text-muted, #8a9a94);
}

/* 留言/留痕：暖白气泡 + 低饱和主色，家属与社区各一条细色条区分 */
.talk-thread {
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
}

.talk-bubble {
  background: var(--app-surface, #fffdf8);
  border-color: var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
}

.talk-bubble.from-family {
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  border-right: 3px solid var(--page-accent, #0f766e);
}

.talk-bubble.from-community {
  border-left: 3px solid var(--app-accent, #d99a4e);
}

.timeline-title,
.talk-sender,
.visit-meta {
  font-weight: 700;
  color: var(--app-text, #102724);
}

.talk-count {
  color: var(--app-primary, #0f766e);
  background: var(--app-primary-soft, #e9f4f1);
}

.visit-note-icon {
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  color: var(--app-text-muted, #8a9a94);
}

/* 常用回复：低饱和胶囊，点一下填进输入框，不改变发送流程 */
.quick-replies {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-bottom: 8px;
}

.quick-replies-label {
  font-size: 11px;
  color: var(--app-text-muted, #8a9a94);
}

.quick-reply {
  padding: 4px 10px;
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: 999px;
  background: var(--app-surface, #fffdf8);
  color: var(--app-text-sub, #4d605b);
  font-size: 12px;
  cursor: pointer;
  transition: color var(--app-transition, 0.2s ease), border-color var(--app-transition, 0.2s ease),
    background var(--app-transition, 0.2s ease);
}

.quick-reply:hover,
.quick-reply:focus-visible {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  color: var(--app-primary, #0f766e);
  outline: none;
}

.quick-reply:focus-visible {
  box-shadow: 0 0 0 2px var(--page-accent-border, rgba(15, 118, 110, 0.28));
}

@media (prefers-reduced-motion: reduce) {
  .quick-reply {
    transition: none;
  }
}
</style>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Headset, Microphone } from '@element-plus/icons-vue'
import {
  chatWithAgent,
  getAgentTools,
  getLlmStatus,
  testLlm,
  listAgentAlerts,
  scanAgentAlerts,
  confirmAgentAlert,
  dismissAgentAlert
} from '../api/agent'
import { getElders } from '../utils/auth'

const SESSION_KEY = 'agent-session-id'

const elders = ref(getElders())
const activeElderId = ref(elders.value[0]?.id ?? null)
const tools = ref([])
const trace = ref([])
const provider = ref('本地规则引擎')
const llmStatus = ref(null)
const llmDialog = ref(false)
const llmTesting = ref(false)
const llmTestResult = ref(null)
const memoryRounds = ref(0)
const sessionId = ref(sessionStorage.getItem(SESSION_KEY) || '')
const alerts = ref([])
const scanning = ref(false)
const suggestions = ref([
  '最近用药情况怎么样？',
  '评估一下未来 24 小时的漏服风险',
  '最近有没有异常或不舒服的表达？',
  '现在有没有未处理的紧急呼救？',
  '帮我转给社区重点关注'
])

const input = ref('')
const sending = ref(false)
const chatRef = ref(null)
let seq = 0

// 语音交互：Chrome/Edge 使用浏览器语音识别，回复用 speechSynthesis 朗读
const SpeechRecognitionCtor = window.SpeechRecognition || window.webkitSpeechRecognition
const speechSupported = Boolean(SpeechRecognitionCtor)
const listening = ref(false)
const autoRead = ref(localStorage.getItem('agent-auto-read') === '1')
let recognition = null

function speak(text) {
  if (!text || !window.speechSynthesis) return
  window.speechSynthesis.cancel()
  const utterance = new SpeechSynthesisUtterance(String(text).replace(/[*#>`]/g, '').slice(0, 240))
  utterance.lang = 'zh-CN'
  utterance.rate = 1
  window.speechSynthesis.speak(utterance)
}

function readMessage(message) {
  speak(message.text)
}

function toggleAutoRead() {
  autoRead.value = !autoRead.value
  localStorage.setItem('agent-auto-read', autoRead.value ? '1' : '0')
  if (!autoRead.value) window.speechSynthesis?.cancel()
  ElMessage.success(autoRead.value ? '已开启自动朗读' : '已关闭自动朗读')
}

function startVoiceInput() {
  if (!speechSupported) {
    ElMessage.warning('当前浏览器不支持语音识别，建议使用 Chrome 或 Edge')
    return
  }
  if (listening.value) {
    recognition?.stop()
    return
  }
  recognition = new SpeechRecognitionCtor()
  recognition.lang = 'zh-CN'
  recognition.interimResults = true
  recognition.continuous = false
  recognition.onresult = (event) => {
    let text = ''
    for (let i = event.resultIndex; i < event.results.length; i += 1) {
      text += event.results[i][0].transcript
    }
    input.value = text
  }
  recognition.onerror = (event) => {
    listening.value = false
    ElMessage.warning(`语音识别未成功：${event.error || '请检查麦克风权限'}`)
  }
  recognition.onend = () => {
    listening.value = false
  }
  listening.value = true
  recognition.start()
}

const messages = ref([
  {
    id: ++seq,
    role: 'agent',
    text: '您好，我是银铃药守的 AI 照护助手。我会记住这几轮对话的上下文，可以查询用药计划、依从率、异常记录和风险分，也能把高风险老人转成社区工单。',
    steps: [],
    pendingAction: null,
    provider: '本地规则引擎',
    latencyMs: null
  }
])

const activeElderName = computed(
  () => elders.value.find((item) => item.id === activeElderId.value)?.name || '当前老人'
)

async function scrollToBottom() {
  await nextTick()
  if (chatRef.value) {
    chatRef.value.scrollTop = chatRef.value.scrollHeight
  }
}

function pushAgentMessage(data) {
  messages.value.push({
    id: ++seq,
    role: 'agent',
    text: data.reply || '暂时没有查到相关数据。',
    steps: data.steps || [],
    pendingAction: data.pendingAction || null,
    provider: data.provider,
    latencyMs: data.latencyMs
  })
  trace.value = data.steps || []
  provider.value = data.provider || '本地规则引擎'
  if (data.suggestions?.length) {
    suggestions.value = data.suggestions
  }
  if (autoRead.value) {
    speak(data.reply)
  }
}

async function handleSend(text) {
  const content = (text ?? input.value).trim()
  if (!content || sending.value) return

  messages.value.push({ id: ++seq, role: 'user', text: content, steps: [] })
  input.value = ''
  sending.value = true
  scrollToBottom()

  try {
    const data = await chatWithAgent({
      message: content,
      elderId: activeElderId.value,
      sessionId: sessionId.value || null
    })
    if (data.sessionId) {
      sessionId.value = data.sessionId
      sessionStorage.setItem(SESSION_KEY, data.sessionId)
    }
    memoryRounds.value = data.memoryRounds ?? memoryRounds.value
    pushAgentMessage(data)
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '智能体暂时不可用')
  } finally {
    sending.value = false
    scrollToBottom()
  }
}

/** 写操作二次确认：确认后携带 confirmAction 重新执行 */
async function handleConfirm(message) {
  const action = message.pendingAction
  if (!action || sending.value) return
  sending.value = true
  try {
    const data = await chatWithAgent({
      message: `帮我把${action.elderName}转给社区重点关注`,
      elderId: action.elderId,
      confirmAction: true,
      sessionId: sessionId.value || null
    })
    message.pendingAction = null
    memoryRounds.value = data.memoryRounds ?? memoryRounds.value
    pushAgentMessage(data)
    await refreshAlerts()
    ElMessage.success('已提交社区工单')
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '转工单失败')
  } finally {
    sending.value = false
    scrollToBottom()
  }
}

function handleCancel(message) {
  message.pendingAction = null
  messages.value.push({
    id: ++seq,
    role: 'agent',
    text: '好的，已取消转单。需要时随时告诉我。',
    steps: []
  })
  scrollToBottom()
}

async function refreshAlerts() {
  try {
    alerts.value = await listAgentAlerts()
  } catch {
    // 预警面板失败不影响对话主流程
  }
}

async function handleScan() {
  if (scanning.value) return
  scanning.value = true
  try {
    const result = await scanAgentAlerts()
    await refreshAlerts()
    if (result.created > 0) {
      ElMessage.warning(`巡检完成：${result.scanned} 位老人中发现 ${result.created} 条新预警`)
    } else {
      ElMessage.success(`巡检完成：${result.scanned} 位老人均未达到预警阈值`)
    }
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '巡检失败')
  } finally {
    scanning.value = false
  }
}

async function handleAlertConfirm(alert) {
  try {
    const data = await confirmAgentAlert(alert.id)
    await refreshAlerts()
    messages.value.push({
      id: ++seq,
      role: 'agent',
      text: `已把${alert.elderName}的巡检预警转为社区工单 ${data.orderNo}，SLA ${data.slaMinutes} 分钟，处理人 ${data.assigneeName || '待派单'}。`,
      steps: []
    })
    ElMessage.success('已转社区工单')
    scrollToBottom()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '转工单失败')
  }
}

async function handleAlertDismiss(alert) {
  try {
    await dismissAgentAlert(alert.id)
    await refreshAlerts()
    ElMessage.success('已忽略该预警')
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '操作失败')
  }
}

async function openLlmDialog() {
  llmDialog.value = true
  llmTestResult.value = null
  await refreshLlmStatus()
}

async function refreshLlmStatus() {
  try {
    llmStatus.value = await getLlmStatus()
  } catch {
    // 状态仅用于展示，失败不阻断对话
  }
}

async function handleLlmTest() {
  llmTesting.value = true
  try {
    const result = await testLlm()
    llmTestResult.value = result
    if (result?.ok) {
      ElMessage.success(`大模型接入正常，耗时 ${result.latencyMs}ms`)
    } else {
      ElMessage.warning(result?.message || '大模型未就绪，已自动使用本地规则引擎')
    }
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '大模型检测失败')
  } finally {
    llmTesting.value = false
    await refreshLlmStatus()
  }
}

onMounted(async () => {
  try {
    tools.value = await getAgentTools()
  } catch {
    // 工具清单仅用于展示，失败不影响对话
  }
  await refreshLlmStatus()
  await refreshAlerts()
  scrollToBottom()
})

onBeforeUnmount(() => {
  recognition?.abort()
  window.speechSynthesis?.cancel()
})
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>AI 照护助手</h2>
        <p class="sub">基于真实用药数据调用工具完成查询与干预，写操作需确认；每天 08:00 自动巡检。</p>
      </div>
      <div class="header-actions">
        <el-tag v-if="memoryRounds" type="success" effect="plain" size="small">
          已记住 {{ memoryRounds }} 轮对话
        </el-tag>
        <el-select
          v-if="elders.length > 1"
          v-model="activeElderId"
          size="small"
          class="elder-select"
          placeholder="选择老人"
        >
          <el-option v-for="elder in elders" :key="elder.id" :label="elder.name" :value="elder.id" />
        </el-select>
        <el-tag :type="provider.includes('大模型') ? 'success' : 'info'" effect="plain" size="small">
          {{ provider }}
        </el-tag>
        <el-button size="small" plain @click="openLlmDialog">
          {{ llmStatus?.configured ? '大模型接入' : '接入大模型' }}
        </el-button>
      </div>
    </div>

    <div class="agent-layout">
      <el-card shadow="never" class="chat-card">
        <div ref="chatRef" class="chat-body">
          <div
            v-for="message in messages"
            :key="message.id"
            class="message"
            :class="message.role"
          >
            <div v-if="message.role === 'agent'" class="avatar">AI</div>
            <div class="bubble">
              <div class="bubble-text">{{ message.text }}</div>

              <div v-if="message.pendingAction" class="action-card">
                <div class="action-title">{{ message.pendingAction.title }}</div>
                <div class="action-desc">{{ message.pendingAction.description }}</div>
                <div class="action-buttons">
                  <el-button size="small" type="primary" :loading="sending" @click="handleConfirm(message)">
                    确认转单
                  </el-button>
                  <el-button size="small" text :disabled="sending" @click="handleCancel(message)">
                    暂时不用
                  </el-button>
                </div>
              </div>

              <div v-if="message.steps?.length" class="msg-steps">
                <span v-for="(step, index) in message.steps" :key="index" class="msg-step">
                  {{ step.title }} · {{ step.durationMs }}ms
                </span>
              </div>

              <div v-if="message.latencyMs" class="bubble-meta">
                <span>{{ message.provider }} · 总耗时 {{ message.latencyMs }}ms</span>
                <button type="button" class="read-btn" @click="readMessage(message)">朗读</button>
              </div>
            </div>
          </div>

          <div v-if="sending" class="message agent">
            <div class="avatar">AI</div>
            <div class="bubble typing">正在调用工具查询真实数据…</div>
          </div>
        </div>

        <div class="suggestions">
          <button
            v-for="item in suggestions"
            :key="item"
            type="button"
            class="suggestion"
            @click="handleSend(item)"
          >
            {{ item }}
          </button>
        </div>

        <div class="voice-bar">
          <button
            type="button"
            class="voice-btn"
            :class="{ active: listening }"
            :disabled="!speechSupported"
            @click="startVoiceInput"
          >
            <el-icon><Microphone /></el-icon>
            {{ listening ? '正在聆听，再点结束' : '语音输入' }}
          </button>
          <button type="button" class="voice-btn" :class="{ active: autoRead }" @click="toggleAutoRead">
            <el-icon><Headset /></el-icon>
            {{ autoRead ? '自动朗读：开' : '自动朗读：关' }}
          </button>
          <span v-if="!speechSupported" class="voice-tip">当前浏览器不支持语音识别，可正常文字提问</span>
          <span v-else class="voice-tip">支持普通话语音提问，回复可一键朗读</span>
        </div>

        <div class="composer">
          <el-input
            v-model="input"
            type="textarea"
            :rows="2"
            resize="none"
            maxlength="500"
            placeholder="例如：王秀兰最近用药情况怎么样？"
            @keydown.enter.exact.prevent="handleSend()"
          />
          <el-button type="primary" :loading="sending" @click="handleSend()">发送</el-button>
        </div>
      </el-card>

      <div class="side">
        <el-card shadow="never" class="side-card">
          <div class="side-head">
            <span class="side-title">主动巡检预警</span>
            <el-button size="small" text type="primary" :loading="scanning" @click="handleScan">
              立即巡检
            </el-button>
          </div>
          <div v-if="alerts.length" class="alert-list">
            <div
              v-for="alert in alerts"
              :key="alert.id"
              class="alert-item"
              :class="alert.riskLevel"
            >
              <div class="alert-head">
                <span class="alert-name">{{ alert.elderName }}</span>
                <el-tag
                  size="small"
                  :type="alert.riskLevel === 'high' ? 'danger' : 'warning'"
                  effect="plain"
                >
                  风险 {{ alert.riskScore }}
                </el-tag>
              </div>
              <div class="alert-factors">{{ alert.factors || '依从性异常波动' }}</div>
              <div class="alert-meta">{{ alert.createdAt }} · {{ alert.canConfirm ? '待确认' : '已处理' }}</div>
              <div v-if="alert.canConfirm" class="alert-actions">
                <el-button size="small" type="primary" @click="handleAlertConfirm(alert)">转工单</el-button>
                <el-button size="small" text @click="handleAlertDismiss(alert)">忽略</el-button>
              </div>
            </div>
          </div>
          <el-empty v-else :image-size="44" description="暂无预警，可点击立即巡检" />
        </el-card>

        <el-card shadow="never" class="side-card">
          <div class="side-title">本次工具调用</div>
          <div v-if="trace.length" class="trace-list">
            <div v-for="(step, index) in trace" :key="index" class="trace-item">
              <span class="trace-index" :class="step.status">{{ index + 1 }}</span>
              <div class="trace-main">
                <div class="trace-head">
                  <span class="trace-title">{{ step.title }}</span>
                  <span class="trace-time">{{ step.durationMs }}ms</span>
                </div>
                <div class="trace-summary">{{ step.summary }}</div>
              </div>
            </div>
          </div>
          <el-empty v-else :image-size="48" description="提问后展示实际调用的工具与耗时" />
        </el-card>

        <el-card shadow="never" class="side-card">
          <div class="side-title">可用工具</div>
          <div class="tool-list">
            <div v-for="tool in tools" :key="tool.name" class="tool-item">
              <div class="tool-head">
                <span class="tool-name">{{ tool.title }}</span>
                <el-tag v-if="tool.mutating" size="small" type="warning" effect="plain">需确认</el-tag>
              </div>
              <div class="tool-desc">{{ tool.description }}</div>
            </div>
          </div>
        </el-card>
      </div>
    </div>

    <el-dialog v-model="llmDialog" title="华为云大模型接入状态" width="560px" append-to-body>
      <div class="llm-panel">
        <div class="llm-grid">
          <div class="llm-item">
            <span>接入状态</span>
            <strong :class="llmStatus?.configured ? 'ok' : 'warn'">
              {{ llmStatus?.configured ? '已配置' : '未配置' }}
            </strong>
          </div>
          <div class="llm-item">
            <span>服务商</span>
            <strong>{{ llmStatus?.provider || '本地规则引擎' }}</strong>
          </div>
          <div class="llm-item">
            <span>模型</span>
            <strong>{{ llmStatus?.model || '未配置' }}</strong>
          </div>
          <div class="llm-item">
            <span>接口地址</span>
            <strong class="mono">{{ llmStatus?.endpoint || '—' }}</strong>
          </div>
          <div class="llm-item">
            <span>累计调用</span>
            <strong>{{ llmStatus?.calls ?? 0 }} 次</strong>
          </div>
          <div class="llm-item">
            <span>平均耗时</span>
            <strong>{{ llmStatus?.avgLatencyMs ?? 0 }} ms</strong>
          </div>
        </div>

        <el-alert
          v-if="!llmStatus?.configured"
          type="warning"
          :closable="false"
          show-icon
          title="当前使用本地规则引擎"
        >
          <p class="llm-alert-text">配置以下环境变量并重启后端即可启用 Function Calling：</p>
          <ul class="llm-missing">
            <li v-for="item in llmStatus?.missing || []" :key="item">{{ item }}</li>
          </ul>
        </el-alert>
        <el-alert
          v-else-if="llmTestResult?.ok"
          type="success"
          :closable="false"
          show-icon
          :title="`接入成功 · ${llmTestResult.latencyMs}ms`"
          :description="llmTestResult.sample"
        />
        <el-alert
          v-else-if="llmTestResult"
          type="error"
          :closable="false"
          show-icon
          title="检测失败"
          :description="llmTestResult.message"
        />
        <p class="llm-hint">大模型不可用时，助手会自动降级为本地规则引擎，演示不受影响。</p>
      </div>
      <template #footer>
        <el-button @click="llmDialog = false">关闭</el-button>
        <el-button type="primary" :loading="llmTesting" @click="handleLlmTest">开始检测</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.header-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.elder-select {
  width: 150px;
}

.agent-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: 18px;
}

.chat-card {
  border-radius: var(--app-radius-lg);
  display: flex;
  flex-direction: column;
  min-height: 640px;
}

.chat-body {
  flex: 1;
  max-height: 560px;
  overflow-y: auto;
  padding: 10px 6px 14px;
  background-image: radial-gradient(600px 240px at 100% 0%, rgba(13, 148, 136, 0.045), transparent 70%);
}

.message {
  display: flex;
  gap: 10px;
  margin-bottom: 18px;
}

.message.user {
  justify-content: flex-end;
}

.avatar {
  flex: none;
  width: 34px;
  height: 34px;
  border-radius: 11px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #14b8a6, #0d9488);
  box-shadow: 0 4px 10px rgba(13, 148, 136, 0.24);
}

.bubble {
  max-width: 78%;
  padding: 12px 15px;
  border-radius: 4px 14px 14px 14px;
  background: #ffffff;
  border: 1px solid var(--app-border);
  box-shadow: var(--app-shadow-sm);
  font-size: 14px;
  line-height: 1.75;
  color: var(--app-text);
}

.message.user .bubble {
  max-width: 72%;
  border-radius: 14px 4px 14px 14px;
  background: linear-gradient(135deg, #14b8a6, #0d9488);
  border-color: transparent;
  box-shadow: 0 6px 16px rgba(13, 148, 136, 0.22);
  color: #ffffff;
}

.bubble-text {
  white-space: pre-wrap;
  word-break: break-word;
}

.bubble.typing {
  color: #8a9199;
  font-size: 13px;
}

.bubble-meta {
  margin-top: 8px;
  font-size: 11px;
  color: #94a3b8;
}

.msg-steps {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.msg-step {
  padding: 1px 8px;
  border-radius: 999px;
  background: #e6f4f2;
  font-size: 11px;
  color: #0f766e;
}

.action-card {
  margin-top: 12px;
  padding: 12px 14px;
  border-radius: var(--app-radius-md);
  background: linear-gradient(180deg, #fffdf5, #fffbeb);
  border: 1px solid #fde68a;
}

.action-title {
  font-size: 13px;
  font-weight: 600;
  color: #b45309;
}

.action-desc {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: #92400e;
}

.action-buttons {
  margin-top: 10px;
  display: flex;
  gap: 8px;
}

.suggestions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding: 14px 4px 0;
  border-top: 1px dashed var(--app-border);
}

.suggestion {
  padding: 5px 11px;
  border-radius: 999px;
  border: 1px solid #dcefe9;
  background: #f7fbfa;
  font-size: 12px;
  color: #0f766e;
  cursor: pointer;
  transition: all var(--app-transition);
}

.suggestion:hover {
  background: #e6f4f2;
  border-color: #a7e3d8;
  transform: translateY(-1px);
  box-shadow: 0 4px 10px rgba(13, 148, 136, 0.12);
}

.voice-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  padding-top: 10px;
}

.voice-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 12px;
  border-radius: 999px;
  border: 1px solid var(--app-border-strong);
  background: #ffffff;
  font-size: 12px;
  color: var(--app-text-sub);
  cursor: pointer;
  transition: all var(--app-transition);
}

.voice-btn:hover:not(:disabled) {
  border-color: #a7e3d8;
  color: var(--app-primary);
  background: #f4fbf9;
}

.voice-btn.active {
  border-color: var(--app-primary);
  background: var(--app-primary-soft);
  color: var(--app-primary-dark);
}

.voice-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.voice-tip {
  font-size: 11.5px;
  color: var(--app-text-muted);
}

.read-btn {
  margin-left: 8px;
  padding: 0;
  border: none;
  background: transparent;
  font-size: 11.5px;
  color: var(--app-primary);
  cursor: pointer;
}

.read-btn:hover {
  text-decoration: underline;
}

.composer {
  display: flex;
  align-items: flex-end;
  gap: 10px;
  padding-top: 10px;
}

.side {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.side-card {
  border-radius: var(--app-radius-lg);
}

.side-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
}

.side-title {
  margin-bottom: 12px;
  font-size: 14px;
  font-weight: 600;
  color: #1f2d3d;
}

.side-head .side-title {
  margin-bottom: 0;
}

.alert-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 300px;
  overflow-y: auto;
}

.alert-item {
  padding: 11px 13px;
  border-radius: var(--app-radius-md);
  background: #f8fafc;
  border: 1px solid var(--app-border);
  border-left: 3px solid #f59e0b;
  transition: all var(--app-transition);
}

.alert-item:hover {
  box-shadow: var(--app-shadow-sm);
  transform: translateY(-1px);
}

.alert-item.high {
  border-left-color: #ef4444;
  background: #fef2f2;
}

.alert-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.alert-name {
  font-size: 13px;
  font-weight: 600;
  color: #1f2d3d;
}

.alert-factors {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: #5b6b73;
  word-break: break-word;
}

.alert-meta {
  margin-top: 4px;
  font-size: 11px;
  color: #94a3b8;
}

.alert-actions {
  margin-top: 8px;
  display: flex;
  gap: 6px;
}

.trace-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.trace-item {
  display: flex;
  gap: 10px;
}

.trace-index {
  flex: none;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 11px;
  font-weight: 700;
  color: #ffffff;
  background: #0d9488;
}

.trace-index.failed {
  background: #ef4444;
}

.trace-main {
  min-width: 0;
}

.trace-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.trace-title {
  font-size: 13px;
  font-weight: 600;
  color: #1f2d3d;
}

.trace-time {
  font-size: 11px;
  color: #94a3b8;
  font-variant-numeric: tabular-nums;
}

.trace-summary {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.6;
  color: #5b6b73;
  word-break: break-word;
}

.tool-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.tool-item {
  padding: 11px 13px;
  border-radius: var(--app-radius-md);
  background: #f8fafc;
  border: 1px solid var(--app-border);
  transition: all var(--app-transition);
}

.tool-item:hover {
  background: #f2fbf9;
  border-color: #c9ebe4;
}

.tool-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.tool-name {
  font-size: 13px;
  font-weight: 600;
  color: #1f2d3d;
}

.tool-desc {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: #8a9199;
}

.llm-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.llm-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.llm-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md);
  background: #f8fafc;
}

.llm-item span {
  font-size: 12px;
  color: #8a9199;
}

.llm-item strong {
  font-size: 13px;
  color: #1e293b;
  word-break: break-all;
}

.llm-item strong.ok {
  color: #0f766e;
}

.llm-item strong.warn {
  color: #b45309;
}

.llm-item strong.mono {
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 12px;
}

.llm-alert-text {
  margin: 4px 0 6px;
  font-size: 12px;
}

.llm-missing {
  margin: 0;
  padding-left: 16px;
  font-size: 12px;
  line-height: 1.8;
}

.llm-hint {
  margin: 0;
  font-size: 12px;
  color: #8a9199;
  line-height: 1.6;
}

@media (max-width: 1100px) {
  .agent-layout {
    grid-template-columns: minmax(0, 1fr);
  }

  .side {
    flex-direction: row;
  }

  .side-card {
    flex: 1;
    min-width: 0;
  }
}

@media (max-width: 900px) {
  .header-actions {
    flex-wrap: wrap;
  }

  .side {
    flex-direction: column;
  }

  .side-card {
    flex: none;
  }

  .bubble,
  .message.user .bubble {
    max-width: 88%;
  }
}
</style>

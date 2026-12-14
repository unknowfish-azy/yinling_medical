<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, Camera, Headset, Microphone, Paperclip, Promotion, Search } from '@element-plus/icons-vue'
import {
  chatWithAgent,
  voiceCommand,
  getVoiceCatalog,
  getVoiceStatus,
  getAgentPersona,
  getAgentRoles,
  getAgentTools,
  getLlmStatus,
  testLlm,
  recognizeAgentImage,
  listAgentAlerts,
  scanAgentAlerts,
  confirmAgentAlert,
  confirmPendingAction,
  dismissAgentAlert,
  listProactiveDialogs,
  markProactiveRead,
  markProactiveReplied,
  dismissProactiveDialog
} from '../api/agent'
import { uploadCase } from '../api/caseDoc'
import {
  agentObjectContext,
  agentObjectLabel,
  clearAgentObject,
  setAgentObject
} from '../utils/agentContext'
import { getElders } from '../utils/auth'
import { renderMarkdown } from '../utils/markdown'
import { useSpeech } from '../composables/useSpeech'
import AgentGraphMini from '../components/AgentGraphMini.vue'
import AgentAvatar from '../components/AgentAvatar.vue'

const SESSION_KEY = 'agent-session-id'

/** 会话按老人隔离：同一家庭切换老人时不复用上一轮的上下文记忆 */
function sessionKeyOf(elderId) {
  return `${SESSION_KEY}:${elderId ?? 'none'}`
}

const route = useRoute()
const router = useRouter()

const elders = ref(getElders())
const activeElderId = ref(elders.value[0]?.id ?? null)
const tools = ref([])
const trace = ref([])
/** 步骤耗时文案：命中缓存时不显示 0ms，直接说明是复用结果 */
function stepLabel(step) {
  if (step.status === 'failed') return '取数失败'
  if (step.cached) return `缓存 · ${step.durationMs}ms`
  return `${step.durationMs}ms`
}

const provider = ref('本地规则引擎')
const llmStatus = ref(null)
const llmDialog = ref(false)
const llmTesting = ref(false)
const llmTestResult = ref(null)
const memoryRounds = ref(0)
const sessionId = ref(sessionStorage.getItem(sessionKeyOf(activeElderId.value)) || '')
const alerts = ref([])
const scanning = ref(false)
/** 侧栏预警只看高风险，避免每次巡检后一长串信息铺满 */
const alertFilter = ref('all')
const alertHighCount = computed(
  () => alerts.value.filter((item) => item.riskLevel === 'high').length
)
const filteredAlerts = computed(() =>
  alertFilter.value === 'high'
    ? alerts.value.filter((item) => item.riskLevel === 'high')
    : alerts.value
)
/** 右侧洞察面板：预警 / 轨迹 / 工具收进一个区域，用分页切换 */
const sideTab = ref('alerts')
const insightTabs = computed(() => [
  { key: 'alerts', label: '预警', count: alerts.value.length },
  { key: 'trace', label: '轨迹', count: trace.value.length },
  { key: 'tools', label: '工具', count: tools.value.length }
])
/** 工具清单按关键词过滤，13 个工具时不用一直往下翻 */
const toolKeyword = ref('')
const filteredTools = computed(() => {
  const keyword = toolKeyword.value.trim().toLowerCase()
  if (!keyword) return tools.value
  return tools.value.filter((tool) =>
    `${tool.title || ''} ${tool.description || ''} ${tool.name || ''}`
      .toLowerCase()
      .includes(keyword)
  )
})
const suggestions = ref([
  '今天吃药了吗？',
  '最近用药情况怎么样？',
  '这周比上周好还是差？',
  '评估一下未来 24 小时的漏服风险',
  '最近有没有异常或不舒服的表达？',
  '手环还有电吗？',
  '现在有没有未处理的紧急呼救？'
])

const input = ref('')
const inputRef = ref(null)
const sending = ref(false)
const chatRef = ref(null)
const copiedId = ref(null)
/** 病历附件上传：走现有病例档案接口，成功后直接在对话里回显 */
const fileInputRef = ref(null)
const uploading = ref(false)
/** 对话内拍照识别：药盒取药名、报告取指标 */
const imageInputRef = ref(null)
const recognizing = ref(false)
const imageKind = ref('box')
let seq = 0

/**
 * 在途问答登记。切换老人或连发时上一句还没回来，旧答复会带着旧老人的内容
 * 写进新老人的对话与会话记忆里；这里给每次请求编号并持有 AbortController，
 * 切换老人时取消旧请求，响应回来先比对编号与老人，不一致直接丢弃。
 */
let requestSeq = 0
let inflightRequest = null

function abortInflight() {
  if (!inflightRequest) return
  inflightRequest.controller.abort()
  inflightRequest = null
}

/** 响应是否已作废：编号被更新或老人已切换都算 */
function isStaleRequest(requestId, elderId) {
  return requestId !== requestSeq || activeElderId.value !== elderId
}

/** 当前页面打开的对象 id：让「这条改到 8 点」能落到具体那条计划/病例/记录上 */
const CONTEXT_KEYS = [
  'planId', 'caseId', 'taskId', 'reminderId', 'followupId',
  'alertId', 'noteId', 'recordId', 'vitalId', 'elderId'
]
function buildPageContext() {
  const query = route?.query || {}
  // 先取页面上打开的具体对象（若当前页匹配），再用 query 补缺
  const context = agentObjectContext(route?.path || '')
  CONTEXT_KEYS.forEach((key) => {
    if (key in context) return
    const value = query[key]
    if (value !== undefined && value !== null && String(value).trim()) {
      context[key] = String(value).trim()
    }
  })
  return context
}

/** 工作台里展示当前挂着的对象，避免用户不知道「这条」指的是哪一条 */
const objectContextLabel = computed(() => agentObjectLabel(route?.path || ''))

function clearObjectContext() {
  clearAgentObject()
}

// 换老人时对象上下文、对话内容与会话记忆都要切换，否则会把上一位老人的记录和答复混到新老人身上
watch(activeElderId, (value, old) => {
  if (!old || value === old) return
  // 在途问答先作废：否则 A 的答复回来会写进 B 的对话和会话记忆
  abortInflight()
  sending.value = false
  clearAgentObject()
  messages.value = [createWelcomeMessage()]
  trace.value = []
  memoryRounds.value = 0
  input.value = ''
  showJump.value = false
  sessionId.value = sessionStorage.getItem(sessionKeyOf(value)) || ''
})

/** 选文件前先确认已选老人：病例档案必须挂在具体老人名下 */
function pickAttachment() {
  if (uploading.value || sending.value) return
  if (!activeElderId.value) {
    ElMessage.warning('请先选择老人，再上传病历资料')
    return
  }
  fileInputRef.value?.click()
}

/** 上传病历：不经过模型，直接调用病例档案接口，再把结果作为一条对话回显 */
async function handleAttachment(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  if (file.size > 20 * 1024 * 1024) {
    ElMessage.warning('单个文件不能超过 20MB，请压缩或分页上传')
    return
  }
  const displayName = file.name || '病历资料'
  messages.value.push({ id: ++seq, role: 'user', text: `上传病历：${displayName}`, steps: [] })
  uploading.value = true
  scrollToBottom()
  try {
    const form = new FormData()
    form.append('elderId', activeElderId.value)
    form.append('title', displayName.replace(/\.[^.]+$/, ''))
    form.append('docType', 'other')
    form.append('file', file)
    const body = await uploadCase(form)
    if (body?.code !== 0) {
      throw new Error(body?.message || '上传失败，请重试')
    }
    const detail = body.data || {}
    const lines = [
      `已收好这份资料：**${detail.title || displayName}**`,
      `类型：${detail.docTypeLabel || '其他资料'} · 状态：${detail.statusLabel || '待核验'}`
    ]
    if (detail.hospital) lines.push(`医院：${detail.hospital}${detail.department ? ' · ' + detail.department : ''}`)
    if (detail.visitDate) lines.push(`就诊日期：${detail.visitDate}`)
    if (detail.summary) lines.push(`摘要：${detail.summary}`)
    // 刚上传的档案直接设为当前对象：接着问「解读一下这份资料」就能命中它
    if (detail.id) {
      setAgentObject('case', detail.id, detail.title || displayName)
    }
    const nextSuggestions = ['帮我解读一下这份资料', '这份报告和上次比指标有什么变化', '帮我准备下次复诊要带的材料']
    messages.value.push({
      id: ++seq,
      role: 'agent',
      text: lines.join('\n'),
      steps: []
    })
    suggestions.value = nextSuggestions
    ElMessage.success('病历已上传，可在「病例档案」中查看原件')
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '上传失败，请稍后重试')
  } finally {
    uploading.value = false
    scrollToBottom()
  }
}

/** 打开图片选择框：kind=box 药盒 / report 检查报告 */
function pickImage(kind) {
  if (recognizing.value || uploading.value || sending.value) return
  if (!activeElderId.value) {
    ElMessage.warning('请先选择老人，再识别图片')
    return
  }
  imageKind.value = kind
  imageInputRef.value?.click()
}

/** 图片识别：不经过模型，先调识别接口，再把结果作为对话回显 */
async function handleImage(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  if (!file.type || !file.type.startsWith('image/')) {
    ElMessage.warning('请选择图片文件（jpg/png/webp 等）')
    return
  }
  if (file.size > 10 * 1024 * 1024) {
    ElMessage.warning('图片不能超过 10MB，请压缩后再试')
    return
  }
  const label = imageKind.value === 'box' ? '药盒照片' : '检查报告'
  messages.value.push({ id: ++seq, role: 'user', text: `识别${label}：${file.name}`, steps: [] })
  recognizing.value = true
  scrollToBottom()
  try {
    const form = new FormData()
    form.append('file', file)
    form.append('kind', imageKind.value)
    if (activeElderId.value) form.append('elderId', activeElderId.value)
    const data = await recognizeAgentImage(form)
    messages.value.push({
      id: ++seq,
      role: 'agent',
      text: data.message || '识别完成',
      steps: []
    })
    if (Array.isArray(data.suggestions) && data.suggestions.length) {
      suggestions.value = data.suggestions
    }
    if (imageKind.value === 'box' && data.medicineName) {
      input.value = `「${data.medicineName}」这个药能不能吃？`
      inputRef.value?.focus?.()
    }
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '图片识别失败，请重试')
  } finally {
    recognizing.value = false
    scrollToBottom()
  }
}

/**
 * 智能体角色：后端下发，前端只渲染。
 * 切换角色会顺手清掉会话记忆——上一个模式的口吻与上下文串进下一个模式，
 * 典型症状是「沟通话术」里冒出上一轮依从复盘的统计数字，看着像答非所问。
 */
const roles = ref([])
const roleKey = ref('safety')
const activeRole = computed(() => roles.value.find((item) => item.key === roleKey.value) || null)
const toolCountLabel = computed(() => (tools.value.length ? `${tools.value.length} 个` : '多个'))

// 语音交互：Chrome/Edge 使用浏览器语音识别，回复用 speechSynthesis 朗读。
// 连续对话模式下，一句话说完自动发送、答复读完自动重新开麦。
const {
  supported: speechSupported,
  listening,
  interimText,
  awake,
  autoRead,
  speaking,
  speak,
  startVoiceInput,
  stopVoiceInput,
  toggleAutoRead
} = useSpeech({
  onResult: (text, isFinal) => {
    input.value = text
    if (!isFinal) return
    lastVoiceText.value = text
    if (!voiceMode.value) return
    // 连续对话：说完即发，不需要再点一次发送
    stopVoiceInput()
    handleSend(text, { fromVoice: true })
  },
  // 只喊了一声「小犀」：当作唤起，把光标放回输入框，不提交空问题
  onWake: () => {
    if (voiceMode.value) {
      ElMessage.info('我在，请接着说')
      return
    }
    inputRef.value?.focus?.()
    ElMessage.info('我在，您接着说就行')
  }
})

/** 连续语音对话：常驻聆听、自动发送、自动续听 */
const voiceMode = ref(false)
const voiceIntent = ref(null)
const lastVoiceText = ref('')
const voiceCatalog = ref(null)
const voiceStatus = ref(null)
const voiceHelpVisible = ref(false)
let voiceResumeTimer = null

const voiceLiveText = computed(() => {
  if (!voiceMode.value) return ''
  if (sending.value) return '正在执行，请稍等'
  if (speaking.value) return '正在朗读答复'
  if (listening.value) {
    return awake.value ? '正在聆听，请直接说' : '说「小犀」唤醒我'
  }
  return '准备聆听…'
})

function clearVoiceResume() {
  if (voiceResumeTimer) {
    clearTimeout(voiceResumeTimer)
    voiceResumeTimer = null
  }
}

/** 答复读完后再开麦：留 400ms 避免把尾音收进下一句 */
function scheduleVoiceResume(delay = 400) {
  clearVoiceResume()
  if (!voiceMode.value) return
  voiceResumeTimer = setTimeout(() => {
    voiceResumeTimer = null
    if (!voiceMode.value || sending.value) return
    if (speaking.value) {
      scheduleVoiceResume(600)
      return
    }
    startVoiceInput({ handsFree: true })
  }, delay)
}

watch(speaking, (value) => {
  if (!value && voiceMode.value && !sending.value) {
    scheduleVoiceResume(300)
  }
})

function toggleVoiceMode() {
  if (voiceMode.value) {
    voiceMode.value = false
    clearVoiceResume()
    stopVoiceInput()
    ElMessage.info('已退出连续语音对话')
    return
  }
  if (!speechSupported) {
    ElMessage.warning('当前浏览器不支持语音识别，建议使用 Chrome 或 Edge')
    return
  }
  voiceMode.value = true
  lastVoiceText.value = ''
  ElMessage.success('连续对话已开启，先说「小犀」唤醒我')
  startVoiceInput({ handsFree: true })
}

async function openVoiceHelp() {
  voiceHelpVisible.value = true
  if (voiceCatalog.value) return
  try {
    voiceCatalog.value = await getVoiceCatalog()
  } catch {
    // 目录只是帮助信息，取不到不影响语音问答
  }
}

function useVoiceExample(text) {
  if (!text) return
  voiceHelpVisible.value = false
  input.value = text
  handleSend(text, { fromVoice: voiceMode.value })
}

/** 形象动作优先级：在听 > 在想 > 在说。同一时刻只有一个动作说得清 */
const avatarState = computed(() => {
  if (listening.value) return 'listening'
  if (sending.value) return 'thinking'
  if (speaking.value) return 'speaking'
  return 'idle'
})

const avatarStatus = computed(
  () =>
    ({
      listening: '正在听你说',
      thinking: '正在核对数据',
      speaking: '正在为你朗读',
      idle: '在线，随时可以问'
    })[avatarState.value]
)

function readMessage(message) {
  speak(message.text)
}

/** 复制答复纯文本（带 markdown 原文，粘到微信里仍可读） */
async function copyMessage(message) {
  const text = message.text || ''
  if (!text) {
    ElMessage.info('这条还没有内容')
    return
  }
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
    } else {
      // http 内网访问时浏览器不给 clipboard 权限，退回 textarea 方案
      const area = document.createElement('textarea')
      area.value = text
      area.style.position = 'fixed'
      area.style.opacity = '0'
      document.body.appendChild(area)
      area.select()
      document.execCommand('copy')
      document.body.removeChild(area)
    }
    copiedId.value = message.id
    window.setTimeout(() => {
      if (copiedId.value === message.id) copiedId.value = null
    }, 1800)
  } catch {
    ElMessage.warning('复制失败，请手动选中文字')
  }
}

/** 重新生成：找到这条答复前面那次提问，原样再问一遍 */
async function regenerate(message) {
  if (sending.value) return
  const index = messages.value.findIndex((item) => item.id === message.id)
  let question = ''
  for (let i = index - 1; i >= 0; i -= 1) {
    if (messages.value[i].role === 'user') {
      question = messages.value[i].text
      break
    }
  }
  if (!question) {
    ElMessage.info('这条回答没有对应的提问，无法重新生成')
    return
  }
  messages.value.splice(index, 1)
  await handleSend(question, { reuseUserBubble: true })
}

/** 数字人形象名与欢迎语来自后端配置，前端只兜底默认值 */
const personaName = ref('小犀')
const personaGreeting = ref('')

function welcomeText() {
  const template = personaGreeting.value
  if (template) {
    return template
      .replaceAll('{name}', personaName.value)
      .replaceAll('{elder}', '当前老人')
  }
  return `您好，我是${personaName.value}，灵犀守护的照护决策智能体。我会记住对话上下文，调用 13 个照护工具核对用药、依从率、异常记录、位置轨迹与风险分，回答附完整调用依据；写操作（如转社区工单）会先请你确认。`
}

async function loadPersona() {
  try {
    const data = await getAgentPersona()
    if (data && data.name) {
      personaName.value = data.name || '小犀'
      personaGreeting.value = data.greeting || ''
    }
  } catch {
    // 配置接口不可用时沿用默认名称，不影响问答
  }
}

/** 新会话的欢迎语：清空对话与首次进入用同一份，避免两处文案漂移 */
function createWelcomeMessage() {
  return {
    id: ++seq,
    role: 'agent',
    text: welcomeText(),
    steps: [],
    pendingAction: null,
    provider: '本地规则引擎',
    latencyMs: null
  }
}

// 必须放在 persona 声明之后：初始化时就会调用 welcomeText 读取形象名
const messages = ref([createWelcomeMessage()])

const activeElderName = computed(
  () => elders.value.find((item) => item.id === activeElderId.value)?.name || '当前老人'
)

/** 向上翻历史消息时出现「回到最新」，不用手动滚很久 */
const showJump = ref(false)

function onChatScroll(event) {
  const el = event.target
  showJump.value = el.scrollHeight - el.scrollTop - el.clientHeight > 120
}

async function scrollToBottom() {
  await nextTick()
  if (chatRef.value) {
    chatRef.value.scrollTop = chatRef.value.scrollHeight
    showJump.value = false
  }
}

/**
 * 事实校验结论分三态。
 * 「数字挂错指标」比「数字没找到证据」更隐蔽：数字确实在工具结果里出现过，
 * 只是被安到了另一个指标上（依从率 82 写成风险分 82）。这两种情况不能都说成
 * 「未在证据中找到」，否则运营会把归属错误当成取数失败去排查。
 */
function factVerdict(check) {
  if (!check) {
    return { tone: 'info', label: '未校验' }
  }
  const misplaced = check.misattributed || []
  if (misplaced.length) {
    return { tone: 'warning', label: `${misplaced.length} 个数字挂错了指标` }
  }
  return check.grounded
    ? { tone: 'success', label: '数字均可溯源' }
    : { tone: 'warning', label: '部分数字未在证据中找到' }
}

function misattributedText(check) {
  const items = check?.misattributed || []
  return items.length ? items.join('、') : ''
}

function pushAgentMessage(data) {
  messages.value.push({
    id: ++seq,
    role: 'agent',
    text: data.reply || '暂时没有查到相关数据。',
    steps: data.steps || [],
    pendingAction: data.pendingAction || null,
    quickLinks: data.quickLinks || [],
    escalation: data.escalation || null,
    provider: data.provider,
    latencyMs: data.latencyMs,
    factCheck: data.factCheck || null,
    agentVersion: data.agentVersion || null,
    failedTools: data.failedTools || [],
    clarify: data.clarify || null,
    graph: data.graph || null,
    refused: data.refused === true,
    // 语音链路附加字段：朗读短句、命中的能力与页面导航
    spoken: data.spoken || null,
    navigation: data.navigation || null,
    voiceIntent: data.voice?.intent || null
  })
  trace.value = data.steps || []
  provider.value = data.provider || '本地规则引擎'
  voiceIntent.value = data.voice?.intent || null
  if (data.voiceCatalog) {
    voiceCatalog.value = data.voiceCatalog
  }
  if (data.suggestions?.length) {
    suggestions.value = data.suggestions
  }
  // 连续对话时无论是否打开自动朗读都要出声，否则用户不知道执行结果
  if (autoRead.value || voiceMode.value) {
    speak(data.spoken || data.reply)
  }
}

/**
 * 主动对话：巡检命中风险后系统先说的那一句。
 * 打开页面就展示，并立即标记已读——同一句话不该每次进来都重新弹一次。
 */
async function loadProactive() {
  try {
    const { unread } = await listProactiveDialogs()
    for (const dialog of unread) {
      messages.value.push({
        id: ++seq,
        role: 'agent',
        text: dialog.content,
        steps: [],
        pendingAction: null,
        provider: null,
        latencyMs: null,
        proactive: {
          id: dialog.id,
          title: dialog.title,
          facts: dialog.facts,
          severity: dialog.severity,
          suggestions: dialog.suggestions || [],
          handled: false
        }
      })
      markProactiveRead(dialog.id).catch(() => {})
    }
    if (unread.length) {
      await scrollToBottom()
    }
  } catch {
    // 主动对话只是加分项：取不到不影响正常问答
  }
}

/** 点了快捷回复：记「已回复」，随后这条话术就变成一次普通提问 */
async function handleProactiveReply(message, text) {
  const proactive = message.proactive
  if (!proactive || proactive.handled || sending.value) return
  proactive.handled = true
  markProactiveReplied(proactive.id).catch(() => {})
  await handleSend(text)
}

/** 先不用：今天不再展示这句，但巡检记录仍然保留 */
async function handleProactiveDismiss(message) {
  const proactive = message.proactive
  if (!proactive) return
  proactive.handled = true
  try {
    await dismissProactiveDialog(proactive.id)
    ElMessage.success('已忽略这次主动提醒')
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '操作失败')
  }
}

async function handleSend(text, options = {}) {
  const content = (text ?? input.value).trim()
  if (!content || sending.value) return

  const fromVoice = options.fromVoice === true
  // 语音模式下的文字点击也走语音通道：同一套「整理→理解→执行→朗读」链路
  const viaVoice = fromVoice || voiceMode.value
  if (fromVoice) {
    // 发送期间先收麦，避免把自己的播报收进下一句
    stopVoiceInput()
  }

  // 重新生成时沿用原来的提问气泡，不再插一条一模一样的
  if (!options.reuseUserBubble) {
    messages.value.push({ id: ++seq, role: 'user', text: content, steps: [] })
  }
  voiceIntent.value = null
  input.value = ''
  sending.value = true
  scrollToBottom()

  // 老人与会话在发起瞬间冻结：等待期间切了老人，这次请求的答复与 sessionId
  // 也只能记到发起时那位老人名下，不能跟着 activeElderId 漂到新老人身上
  const requestElderId = activeElderId.value
  const requestSessionId = sessionId.value || null
  const requestId = ++requestSeq
  abortInflight()
  const controller = new AbortController()
  inflightRequest = { id: requestId, elderId: requestElderId, controller }

  try {
    const context = buildPageContext()
    const data = viaVoice
      ? await voiceCommand({
        text: content,
        elderId: requestElderId,
        confirm: false,
        sessionId: requestSessionId,
        role: roleKey.value,
        page: route?.path || '',
        pageTitle: route?.meta?.title || '',
        pageContext: context,
        signal: controller.signal
      })
      : await chatWithAgent({
        message: content,
        elderId: requestElderId,
        sessionId: requestSessionId,
        role: roleKey.value,
        page: route?.path || '',
        pageTitle: route?.meta?.title || '',
        pageContext: context,
        signal: controller.signal
      })
    // 已经切了老人或被新请求顶掉：这份答复属于上一轮，直接丢弃
    if (isStaleRequest(requestId, requestElderId)) return
    if (data.sessionId) {
      sessionId.value = data.sessionId
      sessionStorage.setItem(sessionKeyOf(requestElderId), data.sessionId)
    }
    memoryRounds.value = data.memoryRounds ?? memoryRounds.value
    applyVoiceResult(data)
  } catch (error) {
    // 取消与过期响应都不是故障，不打扰用户
    if (isStaleRequest(requestId, requestElderId)) return
    if (error?.code === 'ERR_CANCELED' || error?.name === 'CanceledError') return
    ElMessage.error(error?.friendlyMessage || error?.message || '智能体暂时不可用')
  } finally {
    if (inflightRequest?.id === requestId) inflightRequest = null
    if (!isStaleRequest(requestId, requestElderId)) {
      sending.value = false
      scrollToBottom()
      if (voiceMode.value) scheduleVoiceResume(500)
    }
  }
}

/**
 * 语音结果的统一落地：重复、退出、导航、普通答复。
 * 导航放在朗读之后立即执行：用户说完「打开预警页面」不该还停在对话页。
 */
function applyVoiceResult(data) {
  if (!data) return
  if (data.repeat) {
    const last = [...messages.value].reverse().find((item) => item.role === 'agent' && item.text)
    messages.value.push({
      id: ++seq,
      role: 'agent',
      text: last ? '好的，我再说一遍。' : '刚才还没有可重复的答复。',
      steps: []
    })
    if (last) speak(last.spoken || last.text)
    scrollToBottom()
    return
  }
  if (data.exitVoice) {
    voiceMode.value = false
    clearVoiceResume()
    stopVoiceInput()
  }
  if (data.reply) {
    pushAgentMessage(data)
  }
  const path = data.navigation?.path
  if (path === '__back__') {
    router.back()
  } else if (path && path !== route?.path) {
    router.push(path)
  }
}

/** 待确认动作对应的处理页面：对话里完成操作，也能一眼跳回原页面核对 */
function actionPath(tool) {
  return {
    'plan.create': '/plan',
    'plan.update': '/plan',
    'plan.updateRemind': '/plan',
    'dose.mark': '/plan',
    'dose.cancel': '/plan',
    'stock.refill': '/plan',
    'reminder.send': '/remind',
    'followup.create': '/health-track',
    'sos.ack': '/emergency',
    'notify.ack': '/notify-settings',
    'case.delete': '/cases',
    'caregiver.submit': '/caregiver',
    'geofence.save': '/location',
    'geofence.delete': '/location',
    'notify.preference.update': '/notify-settings',
    'family.approve': '/care',
    'family.reject': '/care',
    'family.member.remove': '/care',
    'family.transferPrimary': '/care',
    'care.visitPrep': '/tasks',
    'alert.confirm': '/alerts',
    'alert.dismiss': '/alerts',
    'followup.reschedule': '/health-track',
    'followup.complete': '/health-track',
    'followup.cancel': '/health-track',
    'followup.restore': '/health-track',
    'case.createTask': '/tasks',
    'workorder.create': '/community-care',
    'vital.record': '/health-track',
    'task.create': '/tasks',
    'task.complete': '/tasks',
    'elder.profile.update': '/care',
    'device.bind': '/device',
    'device.unbind': '/device',
    'device.restart': '/device',
    'device.calibrate': '/device',
    'workflow.medicationSetup': '/plan'
  }[tool] || null
}

/**
 * 报告解读后的下一步：解读结果里通常已经有「要复查的项目」，
 * 直接给一键入口，省得用户再琢磨怎么把这句话说清楚。
 */
function isReportExplain(message) {
  return message.role === 'agent'
    && !message.pendingAction
    && (message.steps || []).some((step) => step.tool === 'case.explain')
}

async function askReportFollowUp(message, text) {
  if (sending.value) return
  message.reportFollowUpDone = true
  await handleSend(text)
}

function openActionPage(message) {
  const path = actionPath(message.pendingAction?.tool)
  if (path && router) router.push(path)
}

/** 应用调取：后端按本轮工具给出的页面入口，点一下直接跳过去 */
function openQuickLink(link) {
  if (link?.path && router) router.push(link.path)
}

/**
 * 转人工：按钮把后端给的句子再问一遍，写操作仍走二次确认，
 * 前端不直接调用工单/通知接口
 */
async function handleEscalation(message, action) {
  if (sending.value || !action?.message) return
  message.escalationDone = true
  await handleSend(action.message)
}

/** 写操作二次确认：优先按服务端待办 id 执行，兼容旧的无 id 工单确认 */
async function handleConfirm(message) {
  const action = message.pendingAction
  if (!action || sending.value) return
  sending.value = true
  try {
    const data = action.id
      ? await confirmPendingAction(action.id)
      : await chatWithAgent({
        message: `帮我把${action.elderName}转给社区重点关注`,
        elderId: action.elderId,
        confirmAction: true,
        sessionId: sessionId.value || null
      })
    if (data?.needsSecondConfirm) {
      await ElMessageBox.confirm(
        data.reply || '这是高风险操作，执行后可能无法自行恢复，请再确认一次。',
        '高风险操作二次确认',
        { confirmButtonText: '仍要执行', cancelButtonText: '取消', type: 'warning' }
      )
      const confirmed = await confirmPendingAction(action.id, true)
      message.pendingAction = null
      pushAgentMessage(confirmed)
      await refreshAlerts()
      ElMessage.success('已按您的确认执行')
      return
    }
    message.pendingAction = null
    memoryRounds.value = data.memoryRounds ?? memoryRounds.value
    pushAgentMessage(data)
    await refreshAlerts()
    ElMessage.success('已按您的确认执行')
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '执行失败，请稍后重试')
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
    text: '好的，已取消这次操作。需要时随时告诉我。',
    steps: []
  })
  scrollToBottom()
}

/** 清空对话：连同会话记忆和工具轨迹一起重置，开一段干净的新会话 */
async function handleClearChat() {
  try {
    await ElMessageBox.confirm(
      '清空后当前会话的上下文记忆会被重置，工具调用轨迹也会清除。确定开始新会话吗？',
      '清空对话',
      { confirmButtonText: '清空', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }
  messages.value = [createWelcomeMessage()]
  sessionId.value = ''
  sessionStorage.removeItem(sessionKeyOf(activeElderId.value))
  memoryRounds.value = 0
  trace.value = []
  input.value = ''
  showJump.value = false
  scrollToBottom()
  ElMessage.success('已开启新会话')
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

/** 切换角色：换模式等于换话题，清掉会话记忆与轮数，快捷问题跟着换 */
function pickRole(key) {
  if (!key || key === roleKey.value) return
  roleKey.value = key
  sessionId.value = ''
  sessionStorage.removeItem(sessionKeyOf(activeElderId.value))
  memoryRounds.value = 0
  const role = roles.value.find((item) => item.key === key)
  if (role?.quickQuestions?.length) {
    suggestions.value = role.quickQuestions
  }
}

onMounted(async () => {
  await loadPersona()
  // 首屏欢迎语是先于配置渲染的，读到配置后补上正确的形象名
  if (messages.value.length === 1 && messages.value[0].role === 'agent') {
    messages.value[0].text = welcomeText()
  }
  try {
    tools.value = await getAgentTools()
  } catch {
    // 工具清单仅用于展示，失败不影响对话
  }
  try {
    const data = await getAgentRoles()
    roles.value = data.items || []
    if (data.defaultRole) roleKey.value = data.defaultRole
  } catch {
    // 角色清单取不到就只保留默认角色，不阻断问答
  }
  await refreshLlmStatus()
  await refreshAlerts()
  await loadProactive()
  try {
    voiceStatus.value = await getVoiceStatus()
  } catch {
    // 语音状态只影响提示文案，取不到时按浏览器识别处理
  }
  scrollToBottom()
})

onBeforeUnmount(() => {
  abortInflight()
  clearVoiceResume()
  stopVoiceInput()
})
</script>

<template>
  <div class="page">
    <section class="agent-stage">
      <div class="stage-grid" aria-hidden="true"></div>
      <div class="stage-glow stage-glow-a" aria-hidden="true"></div>
      <div class="stage-glow stage-glow-b" aria-hidden="true"></div>

      <div class="stage-top">
        <div class="stage-copy">
          <div class="hero-eyebrow">
            <span class="live-dot"></span>
            CARE DECISION AGENT · {{ personaName }}在线
          </div>
          <h1>照护决策智能体</h1>
          <p class="sub">调用 {{ toolCountLabel }}照护工具核对多源数据，回答附完整调用轨迹；写操作需二次确认，每天 08:00 主动巡检，发现风险会先开口找你。</p>

          <div v-if="roles.length > 1" class="role-bar">
            <div class="role-chips">
              <button
                v-for="item in roles"
                :key="item.key"
                class="role-chip"
                :class="{ active: roleKey === item.key }"
                :title="item.desc"
                @click="pickRole(item.key)"
              >
                {{ item.label }}
              </button>
            </div>
            <p class="role-desc" :title="activeRole?.desc">
              {{ activeRole?.desc }}
              <span class="role-note">切换模式会开启一段新对话</span>
            </p>
          </div>
        </div>

        <div class="stage-avatar">
          <AgentAvatar
            class="header-avatar"
            variant="full"
            :role="roleKey"
            :state="avatarState"
            :size="196"
            :label="personaName"
          />
          <span class="avatar-badge" :class="`state-${avatarState}`">
            <i class="dot" aria-hidden="true" />{{ personaName }} · {{ avatarStatus }}
          </span>
        </div>
      </div>

      <div class="stage-foot">
        <div class="stage-stats">
          <div class="stage-stat">
            <b>{{ tools.length || '—' }}</b>
            <span>可调用工具</span>
          </div>
          <div class="stage-stat">
            <b>{{ alerts.length }}</b>
            <span>待处理预警</span>
          </div>
          <div class="stage-stat">
            <b>{{ memoryRounds }}</b>
            <span>会话记忆</span>
          </div>
        </div>
        <div class="stage-focus">
          <span>当前关注</span>
          <b>{{ activeElderName }}</b>
        </div>
        <div class="stage-actions">
          <span class="hero-provider" :class="{ live: provider.includes('大模型') }">
            <i></i>{{ provider }}
          </span>
          <el-select
            v-if="elders.length > 1"
            v-model="activeElderId"
            size="small"
            class="elder-select stage-elder"
            placeholder="选择老人"
            :disabled="sending"
          >
            <el-option v-for="elder in elders" :key="elder.id" :label="elder.name" :value="elder.id" />
          </el-select>
          <el-button class="hero-llm-btn" size="small" @click="openLlmDialog">
            {{ llmStatus?.configured ? '大模型接入' : '接入大模型' }}
          </el-button>
        </div>
      </div>
    </section>

    <section class="agent-workspace">
      <div class="chat-pane">
        <div class="chat-head">
          <div class="chat-head-left">
            <span class="chat-live"><i></i>对话工作台</span>
            <span class="chat-status">{{ provider }}</span>
          </div>
          <div class="chat-head-right">
            <span v-if="memoryRounds" class="chat-memory">记忆 {{ memoryRounds }} 轮</span>
            <button type="button" class="chat-clear" @click="handleClearChat">清空对话</button>
          </div>
        </div>

        <div ref="chatRef" class="chat-body" @scroll="onChatScroll">
          <div
            v-for="message in messages"
            :key="message.id"
            class="message"
            :class="message.role"
          >
            <AgentAvatar
              v-if="message.role === 'agent'"
              class="avatar"
              :role="roleKey"
              :size="34"
              :motion="false"
            />
            <div class="bubble" :class="{ 'bubble-proactive': message.proactive }">
              <div v-if="message.proactive" class="proactive-head">
                <span class="proactive-tag" :class="'sev-' + message.proactive.severity">主动提醒</span>
                <span class="proactive-title">{{ message.proactive.title }}</span>
              </div>
              <div class="bubble-text md" v-html="renderMarkdown(message.text)"></div>

              <!-- 用药类提问附一张在服关系图：话说了「哪两种冲」，图上直接指出来 -->
              <AgentGraphMini v-if="message.graph" :graph="message.graph" />

              <div v-if="message.proactive?.facts" class="proactive-facts" :title="message.proactive.facts">
                依据：{{ message.proactive.facts }}
              </div>

              <div v-if="message.proactive && !message.proactive.handled" class="proactive-replies">
                <button
                  v-for="item in message.proactive.suggestions"
                  :key="item"
                  type="button"
                  class="suggestion"
                  @click="handleProactiveReply(message, item)"
                >
                  {{ item }}
                </button>
                <button type="button" class="proactive-skip" @click="handleProactiveDismiss(message)">
                  先不用
                </button>
              </div>

              <div v-if="message.pendingAction" class="action-card">
                <div class="action-title">{{ message.pendingAction.title }}</div>
                <div class="action-desc">{{ message.pendingAction.description }}</div>
                <div class="action-buttons">
                  <el-button size="small" type="primary" :loading="sending" @click="handleConfirm(message)">
                    {{ message.pendingAction.tool === 'workorder.create' ? '确认转单' : '确认执行' }}
                  </el-button>
                  <el-button size="small" text :disabled="sending" @click="handleCancel(message)">
                    暂时不用
                  </el-button>
                  <el-button
                    v-if="actionPath(message.pendingAction.tool)"
                    size="small"
                    text
                    @click="openActionPage(message)"
                  >
                    去页面核对
                  </el-button>
                </div>
              </div>

              <!-- 应用调取：这一轮查过的模块，直接给一排入口 -->
              <div v-if="message.quickLinks?.length" class="quick-links">
                <button
                  v-for="link in message.quickLinks"
                  :key="link.path"
                  type="button"
                  class="quick-link"
                  :title="link.description"
                  @click="openQuickLink(link)"
                >
                  {{ link.label }}
                  <span class="quick-link-arrow">→</span>
                </button>
              </div>

              <!-- 转人工：答不上来或紧急场景，给社区与家属各一个出口 -->
              <div
                v-if="message.escalation?.actions?.length && !message.escalationDone"
                class="escalation"
              >
                <span class="escalation-reason">{{ message.escalation.reason }}</span>
                <div class="escalation-actions">
                  <button
                    v-for="action in message.escalation.actions"
                    :key="action.tool"
                    type="button"
                    class="escalation-btn"
                    :disabled="sending"
                    @click="handleEscalation(message, action)"
                  >
                    {{ action.label }}
                  </button>
                </div>
              </div>

              <div v-if="message.steps?.length" class="msg-steps">
                <span
                  v-for="(step, index) in message.steps"
                  :key="index"
                  class="msg-step"
                  :class="{ 'msg-step-failed': step.status === 'failed' }"
                >
                  {{ step.title }} · {{ stepLabel(step) }}
                </span>
              </div>

              <div
                v-if="isReportExplain(message) && !message.reportFollowUpDone"
                class="report-next"
              >
                <button
                  type="button"
                  class="suggestion"
                  :disabled="sending"
                  @click="askReportFollowUp(message, '把这份报告里要复查的加到待办')"
                >
                  把要复查的加到待办
                </button>
                <button
                  type="button"
                  class="suggestion"
                  :disabled="sending"
                  @click="askReportFollowUp(message, '这份报告和上次同类报告比，指标有什么变化')"
                >
                  和上次对比
                </button>
                <button
                  type="button"
                  class="suggestion"
                  :disabled="sending"
                  @click="askReportFollowUp(message, '帮我准备下次复诊要带的资料')"
                >
                  准备复诊材料
                </button>
              </div>

              <div v-if="message.failedTools?.length" class="msg-warn">
                以下数据没取到，结论可能不完整：{{ message.failedTools.join('、') }}
              </div>

              <div v-if="message.clarify" class="msg-warn">
                需要确认是哪位老人后再继续，未执行任何操作。
              </div>

              <div v-if="message.factCheck && message.factCheck.checked" class="msg-check">
                <el-tag
                  size="small"
                  :type="factVerdict(message.factCheck).tone"
                  effect="plain"
                >
                  {{ factVerdict(message.factCheck).label }}
                </el-tag>
                <span class="check-detail">
                  核对 {{ message.factCheck.checked }} 个数字，可溯源率 {{ Math.round((message.factCheck.groundedRate ?? 0) * 100) }}%
                </span>
              </div>

              <div v-if="misattributedText(message.factCheck)" class="msg-check-sub">
                指标归属不一致：{{ misattributedText(message.factCheck) }}
              </div>

              <div v-if="message.refused" class="msg-warn">
                该问题超出服务范围（不提供诊断与调药建议），已建议转诊。
              </div>

              <div v-if="message.latencyMs" class="bubble-meta">
                <span>{{ message.provider }} · 总耗时 {{ message.latencyMs }}ms</span>
                <span v-if="message.agentVersion" class="bubble-version" :title="'提示词 / 意图表 / 标注集版本'">
                  {{ message.agentVersion }}
                </span>
                <button type="button" class="read-btn" @click="readMessage(message)">朗读</button>
                <button type="button" class="read-btn" @click="copyMessage(message)">
                  {{ copiedId === message.id ? '已复制' : '复制' }}
                </button>
                <button
                  type="button"
                  class="read-btn"
                  :disabled="sending"
                  @click="regenerate(message)"
                >
                  重新生成
                </button>
              </div>
            </div>
          </div>

          <div v-if="sending" class="message agent">
            <AgentAvatar class="avatar" :role="roleKey" state="thinking" :size="34" />
            <div class="bubble typing">正在调用工具查询真实数据…</div>
          </div>

          <!-- 首次进入时的能力链路，占住留白同时说明小犀的工作方式 -->
          <div v-if="messages.length <= 1" class="chat-onboarding">
            <span class="flow-step">用药记录</span>
            <span class="flow-arrow">→</span>
            <span class="flow-step">异常预警</span>
            <span class="flow-arrow">→</span>
            <span class="flow-step">风险预测</span>
            <span class="flow-arrow">→</span>
            <span class="flow-step strong">照护建议</span>
          </div>
        </div>

        <button v-if="showJump" type="button" class="jump-latest" @click="scrollToBottom">
          回到最新
          <el-icon><ArrowDown /></el-icon>
        </button>

        <div class="chat-dock">
          <div v-if="objectContextLabel" class="object-context">
            <span>正在针对：<strong>{{ objectContextLabel }}</strong></span>
            <button type="button" class="object-clear" @click="clearObjectContext">清除</button>
          </div>
          <div class="suggestions">
            <span class="dock-label">快捷提问</span>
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

          <!-- 连续对话状态：把「是否在听、听到了什么」直接摊开，减少用户猜 -->
          <div v-if="voiceLiveText" class="voice-live" :class="{ on: voiceMode }">
            <span class="voice-live-dot"></span>
            <span class="voice-live-text">{{ voiceLiveText }}</span>
            <span v-if="interimText" class="voice-live-heard">“{{ interimText }}”</span>
            <span v-else-if="lastVoiceText" class="voice-live-heard">“{{ lastVoiceText }}”</span>
            <span v-if="voiceIntent?.title" class="voice-live-intent">已听懂：{{ voiceIntent.title }}</span>
          </div>

          <div class="voice-bar">
            <button
              type="button"
              class="voice-btn"
              :class="{ active: listening && !voiceMode }"
              :disabled="!speechSupported || voiceMode"
              @click="startVoiceInput()"
            >
              <el-icon><Microphone /></el-icon>
              {{ listening && !voiceMode ? '正在聆听，再点结束' : '语音输入' }}
            </button>
            <button
              type="button"
              class="voice-btn"
              :class="{ active: voiceMode }"
              :disabled="!speechSupported"
              @click="toggleVoiceMode"
            >
              <el-icon><Promotion /></el-icon>
              {{ voiceMode ? '连续对话：开' : '连续对话：关' }}
            </button>
            <button type="button" class="voice-btn" @click="openVoiceHelp">
              语音能说什么
            </button>
            <button type="button" class="voice-btn" :class="{ active: autoRead }" @click="toggleAutoRead">
              <el-icon><Headset /></el-icon>
              {{ autoRead ? '自动朗读：开' : '自动朗读：关' }}
            </button>
            <button
              type="button"
              class="voice-btn"
              :class="{ active: uploading }"
              :disabled="uploading"
              @click="pickAttachment"
            >
              <el-icon><Paperclip /></el-icon>
              {{ uploading ? '上传中…' : '上传病历' }}
            </button>
            <input
              ref="fileInputRef"
              type="file"
              class="file-input"
              accept=".jpg,.jpeg,.png,.webp,.bmp,.pdf,.heic"
              @change="handleAttachment"
            />
            <button
              type="button"
              class="voice-btn"
              :class="{ active: recognizing && imageKind === 'box' }"
              :disabled="recognizing"
              @click="pickImage('box')"
            >
              <el-icon><Camera /></el-icon>
              {{ recognizing && imageKind === 'box' ? '识别中…' : '药盒识别' }}
            </button>
            <button
              type="button"
              class="voice-btn"
              :class="{ active: recognizing && imageKind === 'report' }"
              :disabled="recognizing"
              @click="pickImage('report')"
            >
              <el-icon><Camera /></el-icon>
              {{ recognizing && imageKind === 'report' ? '识别中…' : '报告识别' }}
            </button>
            <input
              ref="imageInputRef"
              type="file"
              class="file-input"
              accept="image/*"
              @change="handleImage"
            />
            <span v-if="!speechSupported" class="voice-tip">当前浏览器不支持语音识别，可正常文字提问</span>
            <span v-else-if="voiceMode" class="voice-tip">连续对话中：说「小犀」唤醒，说完自动发送，答复读完自动续听</span>
            <span v-else class="voice-tip">支持普通话语音提问，回复可一键朗读；点「连续对话」可免手操作</span>
          </div>

          <div class="composer">
            <div class="composer-field">
              <el-input
                ref="inputRef"
                v-model="input"
                type="textarea"
                :rows="2"
                resize="none"
                maxlength="500"
                placeholder="例如：王秀兰最近用药情况怎么样？"
                @keydown.enter.exact.prevent="handleSend()"
              />
              <div class="composer-bar">
                <span>Enter 发送 · Shift + Enter 换行</span>
                <span>{{ input.length }}/500</span>
              </div>
            </div>
            <el-button class="send-btn" type="primary" :loading="sending" @click="handleSend()">
              <el-icon><Promotion /></el-icon>
              发送
            </el-button>
          </div>
        </div>
      </div>

      <aside class="insight-pane">
        <div class="insight-head">
          <div class="insight-title">运行洞察</div>
          <div class="insight-tabs" role="tablist" aria-label="运行洞察">
            <button
              v-for="tab in insightTabs"
              :key="tab.key"
              type="button"
              role="tab"
              class="insight-tab"
              :class="{ active: sideTab === tab.key }"
              :aria-selected="sideTab === tab.key"
              @click="sideTab = tab.key"
            >
              {{ tab.label }}
              <span v-if="tab.count" class="tab-count">{{ tab.count }}</span>
            </button>
          </div>
        </div>

        <div class="insight-body">
          <div v-show="sideTab === 'alerts'" class="insight-panel" role="tabpanel">
            <div class="panel-head">
              <span class="panel-hint">每天 08:00 自动巡检</span>
              <el-button size="small" text type="primary" :loading="scanning" @click="handleScan">
                立即巡检
              </el-button>
            </div>
            <div v-if="alerts.length" class="alert-filter">
              <button
                type="button"
                class="alert-filter-chip"
                :class="{ active: alertFilter === 'all' }"
                @click="alertFilter = 'all'"
              >
                全部 {{ alerts.length }}
              </button>
              <button
                type="button"
                class="alert-filter-chip danger"
                :class="{ active: alertFilter === 'high' }"
                @click="alertFilter = 'high'"
              >
                高风险 {{ alertHighCount }}
              </button>
            </div>
            <div v-if="filteredAlerts.length" class="alert-list">
              <div
                v-for="alert in filteredAlerts"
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
            <el-empty
              v-else-if="alerts.length"
              :image-size="48"
              description="当前筛选下没有预警"
            />
            <el-empty v-else :image-size="56" description="暂无预警，可点击立即巡检" />
          </div>

          <div v-show="sideTab === 'trace'" class="insight-panel" role="tabpanel">
            <div class="panel-head">
              <span class="panel-hint">本次对话实际调用的工具与耗时</span>
            </div>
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
            <el-empty v-else :image-size="56" description="提问后展示实际调用的工具与耗时" />
          </div>

          <div v-show="sideTab === 'tools'" class="insight-panel" role="tabpanel">
            <el-input
              v-model="toolKeyword"
              size="small"
              class="tool-search"
              placeholder="搜索工具名称或能力"
              clearable
            >
              <template #prefix>
                <el-icon><Search /></el-icon>
              </template>
            </el-input>
            <div v-if="filteredTools.length" class="tool-list">
              <div v-for="tool in filteredTools" :key="tool.name" class="tool-item">
                <div class="tool-head">
                  <span class="tool-name">{{ tool.title }}</span>
                  <el-tag v-if="tool.mutating" size="small" type="warning" effect="plain">需确认</el-tag>
                </div>
                <div class="tool-desc">{{ tool.description }}</div>
              </div>
            </div>
            <el-empty v-else :image-size="48" description="没有匹配的工具" />
          </div>
        </div>
      </aside>
    </section>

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

    <!-- 语音能力目录：把所有页面与业务域的说法摊开，解决「不知道能说什么」 -->
    <el-dialog v-model="voiceHelpVisible" title="语音能做什么" width="680px" class="voice-help-dialog">
      <p v-if="voiceStatus" class="voice-help-note">
        {{ voiceStatus.note }} 能力覆盖 {{ voiceStatus.commandCount }} 项、页面 {{ voiceStatus.moduleCount }} 个。
      </p>
      <div class="voice-help-body">
        <section v-for="(items, group) in voiceCatalog?.capabilityGroups || {}" :key="group" class="voice-help-group">
          <h4>{{ group }}</h4>
          <div class="voice-help-items">
            <button
              v-for="item in items"
              :key="item.id"
              type="button"
              class="voice-help-item"
              @click="useVoiceExample(item.examples && item.examples[0])"
            >
              {{ item.examples && item.examples[0] }}
            </button>
          </div>
        </section>
      </div>
      <template #footer>
        <span class="voice-help-foot">点一句即可直接发送；连续对话中也可以直接说。</span>
        <el-button @click="voiceHelpVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.bubble-proactive {
  border-left: 3px solid #f59e0b;
  background: #fffbeb;
}

.proactive-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.proactive-tag {
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11px;
  color: #fff;
  background: #f59e0b;
}

.proactive-tag.sev-critical {
  background: #ef4444;
}

.proactive-tag.sev-info {
  background: #6b7280;
}

.proactive-title {
  font-size: 13px;
  font-weight: 600;
  color: #92400e;
}

.proactive-facts {
  margin-top: 6px;
  font-size: 11px;
  color: #9ca3af;
  line-height: 1.6;
  word-break: break-all;
}

.proactive-replies {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.report-next {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.proactive-skip {
  padding: 4px 10px;
  border: 1px dashed #d1d5db;
  border-radius: 999px;
  background: transparent;
  color: #9ca3af;
  font-size: 12px;
  cursor: pointer;
}

.proactive-skip:hover {
  color: #6b7280;
  border-color: #9ca3af;
}
.header-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.elder-select {
  width: 150px;
}

/* 角色切换条：只做「换口吻/换关注点」，不做权限，所以用轻量 chip 而不是 tab */
.role-bar {
  margin: 12px 0 0;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.role-chips {
  display: inline-flex;
  gap: 4px;
  padding: 3px;
  background: #f1f5f9;
  border-radius: 999px;
}

.role-chip {
  border: none;
  background: transparent;
  color: #64748b;
  font-size: 12.5px;
  padding: 5px 14px;
  border-radius: 999px;
  cursor: pointer;
  transition: background 0.15s ease, color 0.15s ease;
}

.role-chip:hover {
  color: #0f766e;
}

.role-chip.active {
  background: #ffffff;
  color: #0d9488;
  font-weight: 600;
  box-shadow: 0 1px 4px rgba(15, 23, 42, 0.08);
}

.role-desc {
  margin: 0;
  font-size: 12px;
  color: #94a3b8;
}

.role-note {
  margin-left: 6px;
  color: #cbd5e1;
}

@media (max-width: 720px) {
  .role-bar {
    align-items: flex-start;
    flex-direction: column;
  }

  .role-chips {
    overflow-x: auto;
    max-width: 100%;
  }

  /* 窄屏让位给标题：立绘缩到 146 高，状态标签换到下一行 */
  .header-avatar :deep(.av-svg) {
    width: 84px;
    height: 147px;
  }

  .avatar-badge {
    margin-left: 0;
    margin-top: 4px;
  }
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
}

/* 形象：头部回答「谁在跟我说话」，气泡回答「这句是谁说的」，两处同一张脸 */
.header-id {
  display: flex;
  align-items: center;
  gap: 14px;
  min-width: 0;
}

.header-text {
  min-width: 0;
}

.avatar-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-left: 12px;
  padding: 3px 9px 3px 8px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 0;
  color: #0f766e;
  background: rgba(13, 148, 136, 0.09);
  vertical-align: 3px;
  white-space: nowrap;
}

.avatar-badge .dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
  box-shadow: 0 0 0 3px rgba(13, 148, 136, 0.13);
  animation: agent-live 2.6s var(--ease-in-out) infinite;
}

/* 状态越「忙」，呼吸点越快：不看文字也能感觉它在做事 */
.avatar-badge.state-thinking .dot {
  animation-duration: 900ms;
}

.avatar-badge.state-listening .dot {
  animation-duration: 1.1s;
}

.avatar-badge.state-speaking .dot {
  animation-duration: 640ms;
}

@keyframes agent-live {
  0%,
  100% {
    opacity: 1;
    transform: scale(1);
  }
  50% {
    opacity: 0.42;
    transform: scale(0.72);
  }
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

.md :deep(strong) {
  font-weight: 650;
}

.md :deep(.md-li) {
  display: block;
  position: relative;
  padding-left: 14px;
}

.md :deep(.md-li)::before {
  content: '';
  position: absolute;
  left: 2px;
  top: 0.74em;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: #2dd4bf;
}

.md :deep(.md-h) {
  display: block;
  margin: 6px 0 4px;
  font-weight: 650;
}

.md :deep(pre) {
  margin: 8px 0;
  padding: 10px 12px;
  overflow-x: auto;
  white-space: pre;
  font-size: 12px;
  color: #d7f7ef;
  background: #0f2f2b;
  border-radius: 8px;
}

.md :deep(code) {
  padding: 1px 5px;
  font-size: 12.5px;
  color: #0a776e;
  background: #eef4f3;
  border-radius: 5px;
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

.msg-step-failed {
  color: var(--el-color-danger);
}

.bubble-version {
  margin-left: 8px;
  color: var(--el-text-color-placeholder);
  font-size: 11px;
}

.msg-warn {
  margin-top: 8px;
  padding: 6px 10px;
  border-radius: 6px;
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
  font-size: 12px;
  line-height: 1.6;
}

.msg-check {
  margin-top: 8px;
  display: flex;
  align-items: center;
  gap: 8px;
}

.check-detail {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.msg-check-sub {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--el-color-warning-dark-2);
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

.quick-links {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}

.quick-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 5px 11px;
  border-radius: 999px;
  border: 1px solid #c7e3ff;
  background: #f2f8ff;
  font-size: 12px;
  color: #1d4ed8;
  cursor: pointer;
  transition: all var(--app-transition);
}

.quick-link:hover {
  background: #e3f0ff;
  border-color: #93c5fd;
  transform: translateY(-1px);
  box-shadow: 0 4px 10px rgba(37, 99, 235, 0.14);
}

.quick-link-arrow {
  font-size: 11px;
  opacity: 0.7;
}

.escalation {
  margin-top: 10px;
  padding: 9px 11px;
  border: 1px dashed #f5d9a8;
  border-radius: 10px;
  background: #fffbf2;
}

.escalation-reason {
  display: block;
  font-size: 12px;
  color: #8a5a12;
  line-height: 1.5;
}

.escalation-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 7px;
}

.escalation-btn {
  padding: 5px 11px;
  border-radius: 999px;
  border: 1px solid #f0c987;
  background: #fff4de;
  font-size: 12px;
  color: #9a5b00;
  cursor: pointer;
  transition: all var(--app-transition);
}

.escalation-btn:hover {
  background: #ffe9c4;
  border-color: #e0ad55;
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

/* 连续对话状态条：听没听、听到了什么、听懂了什么，一眼可见 */
.voice-live {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
  padding: 8px 12px;
  border-radius: 12px;
  border: 1px solid var(--app-border-strong);
  background: var(--app-surface-2, #faf7ef);
  font-size: 12px;
  color: var(--app-text-sub);
}

.voice-live.on {
  border-color: var(--app-primary);
  background: var(--app-primary-soft);
}

.voice-live-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--app-primary);
  animation: voice-live-pulse 1.4s ease-in-out infinite;
}

.voice-live-heard {
  color: var(--app-text);
  max-width: 46%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.voice-live-intent {
  margin-left: auto;
  padding: 1px 8px;
  border-radius: 999px;
  background: #ffffff;
  border: 1px solid var(--app-border-strong);
  font-size: 11px;
  color: var(--app-primary-dark);
}

@keyframes voice-live-pulse {
  0%, 100% { opacity: 0.35; transform: scale(0.85); }
  50% { opacity: 1; transform: scale(1.05); }
}

.voice-help-note {
  margin: 0 0 12px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--app-text-muted);
}

.voice-help-body {
  max-height: 52vh;
  overflow-y: auto;
  padding-right: 4px;
}

.voice-help-group h4 {
  margin: 14px 0 8px;
  font-size: 13px;
  color: var(--app-text);
}

.voice-help-items {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.voice-help-item {
  padding: 6px 12px;
  border-radius: 999px;
  border: 1px solid var(--app-border-strong);
  background: #ffffff;
  font-size: 12px;
  color: var(--app-text-sub);
  cursor: pointer;
  transition: all var(--app-transition);
}

.voice-help-item:hover {
  border-color: var(--app-primary);
  color: var(--app-primary-dark);
  background: var(--app-primary-soft);
}

.voice-help-foot {
  margin-right: auto;
  font-size: 12px;
  color: var(--app-text-muted);
}

@media (prefers-reduced-motion: reduce) {
  .voice-live-dot {
    animation: none;
  }
}

/* 病历上传入口用按钮触发，原生 file 控件只做选择器不占布局 */
.file-input {
  display: none;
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
  max-height: calc(100vh - 430px);
  overflow-y: auto;
  padding-right: 4px;
}

.side-card {
  border-radius: var(--app-radius-lg);
  flex: none;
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

/* ---------------------------------------------------------------------------
   智能体工作台
   深色指挥舱头部 + 对话工作区 + 洞察侧栏，替代原来一条标题 + 三张等宽卡片
   ------------------------------------------------------------------------- */
.agent-hero {
  position: relative;
  overflow: hidden;
  margin-bottom: 14px;
  padding: 20px 26px 0;
  border-radius: 26px;
  color: #f8fafc;
  background:
    radial-gradient(90% 130% at 92% -20%, rgba(167, 139, 250, 0.32), transparent 58%),
    radial-gradient(120% 160% at 82% -30%, #5b21b6 0%, #3b0764 46%, #14061f 100%);
  box-shadow: 0 28px 64px -24px rgba(31, 7, 61, 0.6), inset 0 1px 0 rgba(255, 255, 255, 0.08);
}

.hero-grid {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.05) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.05) 1px, transparent 1px);
  background-size: 42px 42px;
  -webkit-mask-image: radial-gradient(90% 120% at 80% 0%, #000, transparent 72%);
  mask-image: radial-gradient(90% 120% at 80% 0%, #000, transparent 72%);
  opacity: 0.55;
}

.hero-main {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
}

.hero-avatar-shell {
  flex: none;
  display: flex;
  align-items: flex-end;
  justify-content: center;
  width: 132px;
  height: 152px;
  overflow: hidden;
  border-radius: 20px;
  background: linear-gradient(165deg, rgba(255, 255, 255, 0.16), rgba(255, 255, 255, 0.04));
  border: 1px solid rgba(255, 255, 255, 0.12);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.16);
}

.hero-eyebrow {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.18em;
  color: #c4b5fd;
}

.live-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #c4b5fd;
  box-shadow: 0 0 0 3px rgba(196, 181, 253, 0.18);
  animation: heroBlink 2.2s ease-in-out infinite;
}

@keyframes heroBlink {
  0%,
  100% {
    opacity: 1;
    box-shadow: 0 0 0 3px rgba(196, 181, 253, 0.18);
  }
  50% {
    opacity: 0.55;
    box-shadow: 0 0 0 7px rgba(196, 181, 253, 0.04);
  }
}

.agent-hero h2 {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin: 7px 0 8px;
  font-size: 26px;
  letter-spacing: -0.5px;
  color: #ffffff;
}

.agent-hero .sub {
  max-width: 720px;
  margin: 0;
  padding-left: 0;
  font-size: 13px;
  line-height: 1.7;
  color: rgba(237, 233, 254, 0.7);
}

.agent-hero .avatar-badge {
  margin-left: 0;
  color: #ddd6fe;
  background: rgba(196, 181, 253, 0.14);
  border: 1px solid rgba(196, 181, 253, 0.22);
}

.agent-hero .avatar-badge .dot {
  box-shadow: 0 0 0 3px rgba(196, 181, 253, 0.18);
}

.agent-hero .header-actions {
  flex-direction: column;
  align-items: flex-end;
  gap: 10px;
}

.hero-provider {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: 999px;
  font-size: 11.5px;
  color: #ddd6fe;
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.1);
  white-space: nowrap;
}

.hero-provider i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #a78bfa;
}

.hero-provider.live i {
  background: #4ade80;
  box-shadow: 0 0 0 3px rgba(74, 222, 128, 0.16);
}

.agent-hero :deep(.el-select__wrapper) {
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.14);
  box-shadow: none;
}

.agent-hero :deep(.el-select__selected-item) {
  color: #f5f3ff;
}

.agent-hero :deep(.el-select__caret) {
  color: rgba(255, 255, 255, 0.6);
}

.agent-hero .hero-llm-btn {
  color: #ede9fe;
  background: rgba(255, 255, 255, 0.08);
  border-color: rgba(255, 255, 255, 0.18);
}

.agent-hero .hero-llm-btn:hover {
  color: #ffffff;
  background: rgba(255, 255, 255, 0.16);
  border-color: rgba(255, 255, 255, 0.3);
}

.hero-foot {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 34px;
  margin: 18px -26px 0;
  padding: 12px 26px;
  background: rgba(10, 4, 20, 0.28);
  border-top: 1px solid rgba(255, 255, 255, 0.08);
}

.hero-metric {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.hero-metric b {
  font-size: 22px;
  font-weight: 700;
  letter-spacing: -0.5px;
  color: #ffffff;
  font-variant-numeric: tabular-nums;
}

.hero-metric span {
  font-size: 11.5px;
  color: rgba(237, 233, 254, 0.55);
}

.hero-focus {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
  padding: 6px 12px;
  border-radius: 999px;
  font-size: 12px;
  color: #ede9fe;
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.1);
}

.hero-focus-label {
  font-size: 11px;
  color: rgba(237, 233, 254, 0.55);
}

.role-bar {
  margin: 12px 0 14px;
  padding: 8px 14px;
  background: #ffffff;
  border: 1px solid var(--app-border);
  border-radius: 16px;
  box-shadow: var(--app-shadow-sm);
}

.role-label {
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.14em;
  color: var(--app-text-muted);
}

.role-chips {
  background: #f3f1fb;
}

.role-chip:hover,
.role-chip.active {
  color: var(--page-ink, var(--page-primary));
}

.role-desc {
  flex: 1;
  min-width: 180px;
}

.chat-card {
  position: relative;
  height: calc(100vh - 430px);
  min-height: 560px;
  max-height: 800px;
  display: flex;
  flex-direction: column;
}

.chat-card :deep(.el-card__body) {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  padding: 0;
}

.chat-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 13px 18px;
  border-bottom: 1px solid var(--app-border);
  background: linear-gradient(180deg, #faf9ff, #ffffff);
  border-radius: 18px 18px 0 0;
}

.chat-head-left,
.chat-head-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.chat-live {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 13.5px;
  font-weight: 650;
  color: var(--app-text);
}

.chat-live i {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--page-accent);
  box-shadow: 0 0 0 3px var(--page-accent-soft);
}

.chat-status {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  color: var(--page-ink, var(--page-primary));
  background: var(--page-accent-soft);
}

.chat-memory {
  font-size: 11.5px;
  color: var(--app-text-muted);
}

.chat-clear {
  padding: 4px 10px;
  border: 1px solid var(--app-border);
  border-radius: 999px;
  background: #ffffff;
  font-size: 11.5px;
  color: var(--app-text-muted);
  cursor: pointer;
  transition: all var(--app-transition);
}

.chat-clear:hover {
  color: #b91c1c;
  border-color: #fecaca;
  background: #fef2f2;
}

.chat-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 18px 20px 10px;
  background:
    radial-gradient(700px 300px at 100% 0%, var(--page-accent-soft), transparent 70%),
    linear-gradient(180deg, #fcfdff, #ffffff 40%);
  scroll-behavior: smooth;
}

.bubble {
  max-width: 76%;
  padding: 13px 16px;
  border-radius: 6px 16px 16px 16px;
}

.message.user .bubble {
  border-radius: 16px 6px 16px 16px;
  background: linear-gradient(135deg, #8b5cf6, #6d28d9);
  box-shadow: 0 8px 20px rgba(109, 40, 217, 0.22);
}

.jump-latest {
  position: absolute;
  right: 18px;
  bottom: 206px;
  z-index: 4;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 6px 12px;
  border-radius: 999px;
  border: 1px solid var(--page-accent-border);
  background: #ffffff;
  color: var(--page-ink, var(--page-primary));
  font-size: 12px;
  cursor: pointer;
  box-shadow: 0 8px 20px -8px var(--page-accent-border);
}

.jump-latest:hover {
  transform: translateY(-1px);
}

.chat-dock {
  padding: 0 18px 16px;
  background: #ffffff;
  border-radius: 0 0 18px 18px;
}

.object-context {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 10px;
  padding: 6px 10px;
  border-radius: 8px;
  border: 1px solid #dcefe9;
  background: #f4fbf9;
  font-size: 12px;
  color: var(--app-text-muted);
}

.object-context strong {
  color: var(--app-primary, #0f766e);
}

.object-clear {
  border: none;
  background: transparent;
  color: var(--app-text-muted);
  font-size: 12px;
  cursor: pointer;
  text-decoration: underline;
}

.suggestions {
  align-items: center;
  padding: 12px 0 0;
}

.dock-label {
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.12em;
  color: var(--app-text-muted);
}

.suggestion {
  border-color: var(--page-accent-border);
  background: var(--page-accent-soft);
  color: var(--page-ink, var(--page-primary));
}

.suggestion:hover {
  background: var(--page-accent-soft);
  border-color: var(--page-accent);
  box-shadow: 0 4px 10px var(--page-accent-soft);
}

.composer-field {
  flex: 1;
  min-width: 0;
  padding: 4px 6px 2px;
  border: 1px solid var(--app-border-strong);
  border-radius: 14px;
  background: #fbfbfe;
  transition: border-color var(--app-transition), box-shadow var(--app-transition);
}

.composer-field:focus-within {
  border-color: var(--page-accent);
  background: #ffffff;
  box-shadow: 0 0 0 3px var(--page-accent-soft);
}

.composer-field :deep(.el-textarea__inner) {
  padding: 8px 8px 4px;
  background: transparent;
  box-shadow: none;
  font-size: 14px;
}

.composer-field :deep(.el-textarea__inner:focus) {
  box-shadow: none;
}

.composer-bar {
  display: flex;
  justify-content: space-between;
  padding: 0 8px 5px;
  font-size: 10.5px;
  color: var(--app-text-muted);
}

.send-btn {
  height: 44px;
  padding: 0 20px;
  border-radius: 12px;
}

.send-btn .el-icon {
  margin-right: 4px;
}

.side-title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
}

.side-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 20px;
  height: 20px;
  padding: 0 6px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  color: var(--page-ink, var(--page-primary));
  background: var(--page-accent-soft);
}

.side-count.danger {
  color: #b91c1c;
  background: #fee2e2;
}

.alert-filter {
  display: flex;
  gap: 6px;
  margin-bottom: 10px;
}

.alert-filter-chip {
  padding: 4px 10px;
  border: 1px solid var(--app-border);
  border-radius: 999px;
  background: #ffffff;
  font-size: 11.5px;
  color: var(--app-text-muted);
  cursor: pointer;
  transition: all var(--app-transition);
}

.alert-filter-chip.active {
  font-weight: 600;
  color: var(--page-ink, var(--page-primary));
  border-color: var(--page-accent-border);
  background: var(--page-accent-soft);
}

.alert-filter-chip.danger.active {
  color: #b91c1c;
  border-color: #fecaca;
  background: #fef2f2;
}

.trace-item {
  position: relative;
}

.trace-item:not(:last-child)::before {
  content: '';
  position: absolute;
  left: 11px;
  top: 24px;
  bottom: -12px;
  width: 1px;
  background: var(--app-border);
}

.tool-search {
  margin-bottom: 10px;
}

.tool-search :deep(.el-input__wrapper) {
  border-radius: 10px;
  background: #f7f8fc;
  box-shadow: none;
  border: 1px solid var(--app-border);
}

.tool-list {
  max-height: 280px;
  overflow-y: auto;
  padding-right: 2px;
}

.tool-item:hover {
  background: var(--page-accent-soft);
  border-color: var(--page-accent-border);
}

/* ---------------------------------------------------------------------------
   身份舞台 + 一体化工作区
   舞台承担第一视觉，工作区把对话与洞察放在同一块平面上，不再拆成多张卡片
   ------------------------------------------------------------------------- */
.agent-stage {
  position: relative;
  overflow: hidden;
  margin-bottom: 16px;
  padding: 26px 34px 0;
  border-radius: 30px;
  color: #f8fafc;
  background:
    radial-gradient(80% 120% at 88% -30%, rgba(167, 139, 250, 0.38), transparent 60%),
    radial-gradient(120% 170% at 78% -30%, #4c1d95 0%, #2e1065 48%, #12071f 100%);
  box-shadow: 0 32px 70px -30px rgba(31, 7, 61, 0.7), inset 0 1px 0 rgba(255, 255, 255, 0.08);
}

.stage-grid {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.045) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.045) 1px, transparent 1px);
  background-size: 48px 48px;
  -webkit-mask-image: radial-gradient(90% 130% at 75% 0%, #000, transparent 74%);
  mask-image: radial-gradient(90% 130% at 75% 0%, #000, transparent 74%);
  opacity: 0.6;
}

.stage-glow {
  position: absolute;
  border-radius: 50%;
  pointer-events: none;
}

.stage-glow-a {
  top: -220px;
  right: 10%;
  width: 420px;
  height: 420px;
  background: radial-gradient(circle, rgba(196, 181, 253, 0.35), transparent 65%);
}

.stage-glow-b {
  bottom: -170px;
  left: -120px;
  width: 320px;
  height: 320px;
  background: radial-gradient(circle, rgba(245, 158, 11, 0.14), transparent 65%);
}

.stage-top {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 36px;
  min-height: 196px;
}

.stage-copy {
  max-width: 720px;
}

.stage-copy h1 {
  margin: 8px 0 10px;
  font-size: 40px;
  font-weight: 700;
  line-height: 1.1;
  letter-spacing: -1.2px;
  color: #ffffff;
}

.agent-stage .sub {
  max-width: 640px;
  margin: 0;
  padding-left: 0;
  font-size: 13.5px;
  line-height: 1.75;
  color: rgba(237, 233, 254, 0.7);
}

.agent-stage .role-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px 14px;
  margin: 18px 0 0;
  padding: 0;
  background: transparent;
  border: none;
  box-shadow: none;
}

.agent-stage .role-chips {
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.1);
}

.agent-stage .role-chip {
  color: rgba(237, 233, 254, 0.72);
}

.agent-stage .role-chip:hover {
  color: #ffffff;
  background: rgba(255, 255, 255, 0.08);
}

.agent-stage .role-chip.active {
  color: #3b0764;
  background: #ede9fe;
}

.agent-stage .role-desc {
  flex: 1;
  min-width: 0;
  max-width: 560px;
  margin: 0;
  font-size: 11.5px;
  color: rgba(237, 233, 254, 0.55);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.agent-stage .role-note {
  margin-left: 6px;
  color: rgba(237, 233, 254, 0.34);
}

.stage-avatar {
  position: relative;
  flex: none;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
}

.stage-avatar::before {
  content: '';
  position: absolute;
  left: 50%;
  top: 46%;
  width: 250px;
  height: 250px;
  transform: translate(-50%, -50%);
  border-radius: 50%;
  background: radial-gradient(circle, rgba(167, 139, 250, 0.32), transparent 66%);
  pointer-events: none;
}

.stage-avatar .header-avatar {
  position: relative;
  z-index: 1;
  filter: drop-shadow(0 24px 34px rgba(8, 3, 16, 0.45));
}

.agent-stage .avatar-badge {
  position: relative;
  z-index: 1;
  margin-left: 0;
  color: #ddd6fe;
  background: rgba(196, 181, 253, 0.14);
  border: 1px solid rgba(196, 181, 253, 0.22);
}

.agent-stage .avatar-badge .dot {
  box-shadow: 0 0 0 3px rgba(196, 181, 253, 0.18);
}

.stage-foot {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 16px 24px;
  margin: 6px -34px 0;
  padding: 14px 34px;
  background: rgba(8, 3, 16, 0.32);
  border-top: 1px solid rgba(255, 255, 255, 0.08);
  backdrop-filter: blur(8px);
}

.stage-stats {
  display: flex;
  align-items: baseline;
  gap: 26px;
}

.stage-stat {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.stage-stat + .stage-stat {
  padding-left: 26px;
  border-left: 1px solid rgba(255, 255, 255, 0.1);
}

.stage-stat b {
  font-size: 24px;
  font-weight: 700;
  letter-spacing: -0.6px;
  color: #ffffff;
  font-variant-numeric: tabular-nums;
}

.stage-stat span {
  font-size: 11.5px;
  color: rgba(237, 233, 254, 0.55);
}

.stage-focus {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: #ede9fe;
}

.stage-focus span {
  font-size: 11px;
  color: rgba(237, 233, 254, 0.55);
}

.stage-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-left: auto;
}

.agent-stage .hero-llm-btn {
  color: #ede9fe;
  background: rgba(255, 255, 255, 0.08);
  border-color: rgba(255, 255, 255, 0.18);
}

.agent-stage .hero-llm-btn:hover {
  color: #ffffff;
  background: rgba(255, 255, 255, 0.16);
  border-color: rgba(255, 255, 255, 0.3);
}

.agent-stage :deep(.el-select__wrapper) {
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.14);
  box-shadow: none;
}

.agent-stage :deep(.el-select__selected-item) {
  color: #f5f3ff;
}

.agent-stage :deep(.el-select__caret) {
  color: rgba(255, 255, 255, 0.6);
}

.agent-workspace {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 368px;
  height: calc(100vh - 500px);
  min-height: 520px;
  max-height: 760px;
  overflow: hidden;
  background: #ffffff;
  border: 1px solid var(--app-border);
  border-radius: 26px;
  box-shadow: 0 26px 60px -38px rgba(15, 23, 42, 0.35);
}

.chat-pane {
  position: relative;
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}

.chat-pane .chat-head {
  border-radius: 0;
}

.chat-pane .chat-body {
  flex: 1;
  min-height: 0;
  max-height: none;
}

.chat-pane .chat-dock {
  border-radius: 0;
}

.chat-pane .jump-latest {
  bottom: 208px;
}

.insight-pane {
  display: flex;
  flex-direction: column;
  min-height: 0;
  border-left: 1px solid var(--app-border);
  background: linear-gradient(180deg, #fbfaff, #ffffff 40%);
}

.insight-head {
  padding: 16px 18px 12px;
  border-bottom: 1px solid var(--app-border);
}

.insight-title {
  margin-bottom: 10px;
  font-size: 15px;
  font-weight: 650;
  letter-spacing: -0.2px;
  color: var(--app-text);
}

.insight-tabs {
  display: flex;
  gap: 4px;
  padding: 4px;
  background: #f2effc;
  border-radius: 12px;
}

.insight-tab {
  flex: 1;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 7px 8px;
  border: none;
  border-radius: 9px;
  background: transparent;
  font-size: 12.5px;
  color: var(--app-text-muted);
  cursor: pointer;
  transition: all var(--app-transition);
}

.insight-tab:hover {
  color: var(--app-text);
}

.insight-tab.active {
  font-weight: 600;
  color: #5b21b6;
  background: #ffffff;
  box-shadow: 0 2px 8px rgba(76, 29, 149, 0.12);
}

.tab-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 600;
  color: #6d28d9;
  background: #ede9fe;
}

.insight-tab.active .tab-count {
  color: #ffffff;
  background: #7c3aed;
}

.insight-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 14px 18px 18px;
}

.insight-panel {
  min-height: 100%;
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
}

.panel-hint {
  font-size: 11.5px;
  color: var(--app-text-muted);
}

.insight-body .tool-list {
  max-height: none;
}

.chat-onboarding {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 8px;
  max-width: 520px;
  margin: 20px auto 0;
  padding: 14px 18px;
  border: 1px dashed var(--app-border);
  border-radius: 16px;
  background: rgba(255, 255, 255, 0.6);
  font-size: 12px;
  color: var(--app-text-muted);
}

.flow-step {
  padding: 4px 10px;
  border-radius: 999px;
  background: #f5f2fd;
  color: #5b21b6;
  font-weight: 500;
}

.flow-step.strong {
  color: #ffffff;
  background: var(--page-accent);
}

.flow-arrow {
  color: #c4b5fd;
}

@media (max-width: 1200px) {
  .agent-workspace {
    grid-template-columns: minmax(0, 1fr);
    height: auto;
    min-height: 0;
    max-height: none;
  }

  .chat-pane {
    height: 620px;
  }

  .insight-pane {
    border-top: 1px solid var(--app-border);
    border-left: none;
  }

  .insight-body {
    max-height: 420px;
  }
}

@media (max-width: 900px) {
  .stage-top {
    flex-direction: column;
    align-items: flex-start;
    gap: 10px;
  }

  .stage-avatar {
    align-self: center;
  }

  .stage-avatar::before {
    width: 190px;
    height: 190px;
  }

  .stage-avatar :deep(.av-svg) {
    height: 150px;
    width: auto;
  }

  .stage-copy h1 {
    font-size: 32px;
  }

  .stage-actions {
    margin-left: 0;
  }
}

@media (max-width: 720px) {
  .agent-stage {
    padding: 20px 18px 0;
    border-radius: 22px;
  }

  .agent-stage .role-desc {
    white-space: normal;
    max-width: none;
  }

  .stage-copy h1 {
    font-size: 27px;
    letter-spacing: -0.6px;
  }

  .stage-avatar :deep(.av-svg) {
    height: 130px;
    width: auto;
  }

  .stage-foot {
    margin: 8px -18px 0;
    padding: 12px 18px;
  }

  .stage-stats {
    flex-wrap: wrap;
    gap: 12px 16px;
  }

  .stage-stat + .stage-stat {
    padding-left: 16px;
  }

  .chat-pane {
    height: auto;
    min-height: 640px;
  }

  .composer {
    flex-direction: column;
    align-items: stretch;
  }

  .send-btn {
    width: 100%;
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

@media (max-width: 900px) {
  .hero-main {
    flex-direction: column;
  }

  .hero-avatar-shell {
    width: 120px;
    height: 140px;
  }

  .agent-hero .header-actions {
    flex-direction: row;
    flex-wrap: wrap;
    align-items: center;
  }

  .hero-foot {
    flex-wrap: wrap;
    gap: 18px 26px;
  }

  .hero-focus {
    margin-left: 0;
  }

  .jump-latest {
    bottom: 240px;
  }
}

@media (max-width: 720px) {
  .agent-hero {
    padding: 20px 18px 0;
    border-radius: 22px;
  }

  .hero-avatar-shell {
    width: 112px;
    height: 152px;
  }

  .agent-hero h2 {
    font-size: 22px;
  }

  .hero-foot {
    margin: 18px -18px 0;
    padding: 12px 18px;
  }

  .chat-head {
    flex-wrap: wrap;
  }

  .composer {
    flex-direction: column;
    align-items: stretch;
  }

  .send-btn {
    width: 100%;
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 指挥舱头部：紫色收敛为深墨青，柔光改为薄荷与琥珀 */
.agent-stage {
  border-radius: 24px;
  background: radial-gradient(85% 120% at 88% -28%, rgba(61, 214, 191, 0.26), transparent 60%),
    linear-gradient(150deg, #0d3b36 0%, #0a2f2b 48%, #082521 100%);
  box-shadow: var(--app-shadow-lg, 0 30px 72px -34px rgba(10, 47, 43, 0.48)),
    inset 0 1px 0 rgba(255, 255, 255, 0.06);
}
.stage-glow-a { background: radial-gradient(circle, rgba(61, 214, 191, 0.28), transparent 65%); }
.stage-glow-b { background: radial-gradient(circle, rgba(217, 154, 78, 0.16), transparent 65%); }
.hero-eyebrow { color: var(--page-accent-light, #5eead4); letter-spacing: 0.14em; }
.live-dot { background: var(--app-mint, #3dd6bf); box-shadow: 0 0 0 3px rgba(61, 214, 191, 0.18); }
.stage-copy h1 { font-size: 38px; font-weight: 750; letter-spacing: -0.035em; }
.agent-stage .sub { color: rgba(234, 255, 251, 0.66); }
.agent-stage .role-chip { color: rgba(234, 255, 251, 0.72); }
.agent-stage .role-desc,
.agent-stage .role-note,
.stage-stat span,
.stage-focus span { color: rgba(234, 255, 251, 0.55); }
.stage-focus { color: rgba(234, 255, 251, 0.82); }
.hero-provider { color: #d8fff8; }
.agent-stage :deep(.el-select__selected-item) { color: #eafffb; }
.agent-stage .role-chip.active { color: #06322c; background: var(--app-mint, #3dd6bf); }
.agent-stage .avatar-badge {
  color: #d8fff8;
  background: rgba(61, 214, 191, 0.14);
  border-color: rgba(61, 214, 191, 0.26);
}
.stage-avatar::before { background: radial-gradient(circle, rgba(61, 214, 191, 0.26), transparent 66%); }
.hero-provider i { background: var(--app-mint, #3dd6bf); }
.stage-stat b { font-weight: 750; }

/* 工作区：暖白平面，气泡与侧栏统一到新色板 */
.agent-workspace {
  background: var(--app-surface, #fffdf8);
  border-radius: 22px;
  box-shadow: var(--app-shadow-md);
}
.chat-head { background: linear-gradient(180deg, var(--app-surface-2, #faf7ef), var(--app-surface, #fffdf8)); }
.chat-body {
  background: radial-gradient(700px 300px at 100% 0%, var(--page-accent-soft, rgba(15, 118, 110, 0.1)), transparent 70%),
    linear-gradient(180deg, var(--app-surface-2, #faf7ef), var(--app-surface, #fffdf8) 46%);
}
.bubble { background: var(--app-surface, #fffdf8); border-radius: 6px 16px 16px 16px; }
.message.user .bubble {
  background: linear-gradient(135deg, #149287, var(--app-primary, #0f766e));
  box-shadow: 0 8px 20px -10px rgba(15, 118, 110, 0.45);
}
.bubble-proactive { border-left-color: var(--app-accent, #d99a4e); background: var(--app-accent-soft, #fbf2e4); }
.proactive-tag { color: #8a5a1e; background: var(--app-accent-soft, #fbf2e4); }
.proactive-tag.sev-critical { color: #a63a47; background: var(--app-danger-soft, #fbeef0); }
.proactive-tag.sev-info { color: var(--app-text-sub, #4d605b); background: rgba(16, 39, 36, 0.06); }
.proactive-title { color: #8a5a1e; }
.chat-dock { background: var(--app-surface, #fffdf8); }
.composer-field { background: var(--app-surface-2, #faf7ef); }
.composer-field:focus-within { background: var(--app-surface, #fffdf8); }
.chat-clear,
.alert-filter-chip,
.jump-latest { background: var(--app-surface, #fffdf8); }

/* 洞察侧栏：紫色底与白色卡改为暖纸底 */
.insight-pane { background: linear-gradient(180deg, var(--app-surface-2, #faf7ef), var(--app-surface, #fffdf8) 46%); }
.insight-tabs { background: var(--app-surface-2, #faf7ef); }
.insight-tab.active {
  color: var(--app-primary, #0f766e);
  background: var(--app-surface, #fffdf8);
  box-shadow: var(--app-shadow-sm);
}
.tab-count,
.insight-tab.active .tab-count { color: var(--app-primary, #0f766e); background: var(--page-accent-soft, rgba(15, 118, 110, 0.1)); }
.alert-item,
.tool-item { background: var(--app-surface-2, #faf7ef); }
.alert-item.high { background: var(--app-danger-soft, #fbeef0); border-left-color: var(--app-danger, #d95563); }
.alert-item:not(.high) { border-left-color: var(--app-accent, #d99a4e); }
.chat-onboarding { background: rgba(250, 247, 239, 0.7); }
.flow-step { background: var(--page-accent-soft, rgba(15, 118, 110, 0.1)); color: var(--app-primary, #0f766e); }
.flow-arrow { color: var(--app-text-muted, #8a9a94); }
.side-title,
.insight-title { font-weight: 700; letter-spacing: -0.015em; }
</style>

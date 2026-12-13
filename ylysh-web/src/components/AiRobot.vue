<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  chatWithAgent,
  confirmPendingAction,
  dismissPendingAction,
  getAgentPersona,
  listAgentAlerts,
  recognizeAgentImage,
  scanAgentAlerts,
  streamChatWithAgent,
  submitAgentFeedback,
  synthesizeSpeech
} from '../api/agent'
import { agentObjectContext } from '../utils/agentContext'
import { getPlanList } from '../api/plan'
import { recognizeSpeech } from '../api/record'
import { startRecording } from '../utils/recorder'
import { getElders, getToken, getUser } from '../utils/auth'
import {
  getRobotItem,
  maskPhone,
  setRobotItem
} from '../utils/robotStorage'
import { useEventStream } from '../composables/useEventStream'
import AgentGraphMini from './AgentGraphMini.vue'
import AgentAvatar from './AgentAvatar.vue'
import RealTalkingHead from './RealTalkingHead.vue'
import realAvatarUrl from '../assets/digital-human/nurse-real.webp'
import realHeadUrl from '../assets/digital-human/nurse-head.webp'
import { realignLipSync, simulateLipSync, stopLipSync } from '../composables/useLipSync'
import { createSpeechQueue, splitSentences } from '../composables/useSpeechQueue'
import { playBrowserSpeech } from '../utils/browserSpeech'
import { useSosState } from '../composables/useSosState'
import { extractAfterWake, WAKE_WORDS } from '../utils/wakeWord'
import { isWeakNetwork } from '../utils/network'
import { loadVoices, pickBestVoice, sortVoices } from '../utils/voicePicker'

// 本地存储前缀：历史、会话、位置、老人选择都按用户维度隔离
const STORAGE_PREFIX = 'yinling_ai_robot'
const MAX_STORE = 20
const MAX_RENDER = 40
const MAX_HOLD = 60

// 音色模式：auto 走后端云端音色，其余走浏览器本机音色。
// 方言没有专门音色时，至少把 lang 切对，让系统用最接近的口音读。
const VOICE_MODES = {
  auto: { label: '自动（云端音色）', lang: 'zh-CN', rate: 1.02, voice: null },
  mandarin: { label: '普通话（本机）', lang: 'zh-CN', rate: 1.02, voice: /zh-CN|chinese|中文|普通话/i },
  cantonese: { label: '粤语（本机）', lang: 'zh-HK', rate: 0.94, voice: /yue|zh-HK|粤|cantonese|香港/i },
  sichuan: { label: '四川话（本机）', lang: 'zh-CN', rate: 0.96, voice: /四川|sichuan|西南|sc[-_ ]?cn/i },
  minnan: { label: '闽南话（本机）', lang: 'zh-TW', rate: 0.94, voice: /闽南|minnan|hokkien|台湾|taiwan/i }
}
const VOICE_MODE_KEYS = Object.keys(VOICE_MODES)

const route = useRoute()
const router = useRouter()

/** 页面上下文：当前打开的具体对象优先，其次路由 query */
function buildPageContext() {
  const query = route.query || {}
  const context = agentObjectContext(route.path || '')
  ;['planId', 'caseId', 'taskId', 'reminderId', 'followupId', 'alertId',
    'noteId', 'recordId', 'vitalId', 'elderId'].forEach((key) => {
    if (key in context) return
    const value = query[key]
    if (value !== undefined && value !== null && String(value).trim()) {
      context[key] = String(value).trim()
    }
  })
  return context
}

const open = ref(false)
const sending = ref(false)
const retrying = ref(false)
const unread = ref(false)
/** 待处理预警条数：球上显示数字角标，点开前就知道有几件事 */
const pendingAlertCount = ref(0)
/** 下一次用药：从用药计划算出的最近提醒，球旁显示倒计时 */
const nextDose = ref(null)
const nowTick = ref(Date.now())
/** 页面主动提示：进入某页时在球旁冒一句，不点开也知道这页能做什么 */
const hint = ref('')
/** 长按球弹出的快捷指令 */
const quickMenuOpen = ref(false)
/** 划词提问：选中页面文字后浮出的入口 */
const selectedText = ref('')
const recognizing = ref(false)
const imageInputRef = ref(null)
const input = ref('')
const listRef = ref(null)
const inputRef = ref(null)
const panelRef = ref(null)
const fabRef = ref(null)
const listening = ref(false)
const scanning = ref(false)
const copiedId = ref(null)
const emotion = ref('idle')
const viewportWidth = ref(typeof window === 'undefined' ? 1280 : window.innerWidth)
const viewportHeight = ref(typeof window === 'undefined' ? 800 : window.innerHeight)

const speakEnabled = ref(getRobotItem(`${STORAGE_PREFIX}_speak`, '0') === '1')
// 语音批：连续对话、每日播报、大字与音色偏好，全部按用户维度持久化
const continuousEnabled = ref(getRobotItem(`${STORAGE_PREFIX}_continuous`, '0') === '1')
/** 全局语音唤醒：常驻监听唤醒词，面板收起时也能喊「小犀」叫出来 */
const wakeEnabled = ref(getRobotItem(`${STORAGE_PREFIX}_wake`, '1') === '1')
const wakeListening = ref(false)
const dailyBriefEnabled = ref(getRobotItem(`${STORAGE_PREFIX}_daily_brief`, '0') === '1')
const largeText = ref(getRobotItem(`${STORAGE_PREFIX}_large`, '0') === '1')
/** 老人模式：大字 + 语音优先 + 连续对话，适合长辈自己拿着用 */
const elderMode = ref(getRobotItem(`${STORAGE_PREFIX}_elder_mode`, '0') === '1')
/** 悬浮形象：real 写实全身 / cartoon 卡通全身 / portrait 小头像 */
const legacyAvatarStyle = getRobotItem(`${STORAGE_PREFIX}_avatar_style`, '')
const savedAvatarStyle = getRobotItem(`${STORAGE_PREFIX}_avatar_style_v2`, '')
  || (legacyAvatarStyle === 'portrait' ? 'portrait' : '')
const avatarStyle = ref(
  ['real', 'cartoon', 'portrait'].includes(savedAvatarStyle) ? savedAvatarStyle : 'real'
)
/** 说话时是否在旁边放大显示写实口型特写 */
const lipCloseupEnabled = ref(getRobotItem(`${STORAGE_PREFIX}_lip_closeup`, '1') !== '0')
const savedVoiceMode = getRobotItem(`${STORAGE_PREFIX}_voice_mode`, 'auto')
const voiceMode = ref(VOICE_MODE_KEYS.includes(savedVoiceMode) ? savedVoiceMode : 'auto')
/** 本机具体音色：为空时按方言自动匹配，选中后优先用它 */
const selectedVoiceURI = ref(getRobotItem(`${STORAGE_PREFIX}_voice_uri`, ''))
const localVoices = ref([])
/** 头部设置浮层：大字、连续对话、每日播报与音色集中在这里 */
const settingsOpen = ref(false)
const DAILY_BRIEF_TIME = '08:30'
const DAILY_BRIEF_PROMPT = '请用简短的话播报今天最需要家属关注的三件事。'

const elders = ref([])
const elderId = ref(null)
const messages = ref([])
const sessionId = ref('')
const backendSuggestions = ref([])

// 悬浮球位置：以 right/bottom 记录，拖拽后按浏览器窗口范围收敛
const pos = ref(readPosition())
// 自动避让：悬浮球压到页面按钮/表单项时向上抬升，不持久化，换页或窗口变化后重新计算
const autoLift = ref(0)
// 右侧栏位被按钮占满时向左让位，避免只上下找位置仍压住按钮
const autoShift = ref(0)
// 页面提示气泡空间不足时会挡住页面按钮，此时先隐藏气泡保按钮可点
const suppressHint = ref(false)
let avoidTimer = null
let avoidInterval = null
// 弹窗遮罩关闭后立即重新避让：遮罩期间跳过了计算，不及时补算会让数字人短暂压在按钮上
let overlayObserver = null

let seq = 1
// 记录当前消息实际所属的存储键，切换老人时先把旧会话写回旧键
let activeHistoryKey = ''
let saveTimer = null
let idleTimer = null
let alertTimer = null
let hintTimer = null
let selectionTimer = null
let longPressTimer = null
let dailyBriefTimer = null
let resumeListenTimer = null
let autoSendTimer = null
let doseTimer = null
let doseTickTimer = null
let doseWarnedAt = 0
let speakSeq = 0
let streamTask = null
/** 正在出声：头部形象据此切到「说话」态，否则嘴上说着、脸还在待机微笑 */
const robotSpeaking = ref(false)
/** 当前正在播报的那条答复：用户中途打断时给它记一笔「播报已打断」 */
let speakingMessage = null
/** 当前浏览器朗读的句子链：逐句接力，stop() 一并作废 */
let browserChain = null
let backgroundScrollLocked = false
const typingTimers = new Map()

const recognitionCtor = typeof window === 'undefined'
  ? null
  : window.SpeechRecognition || window.webkitSpeechRecognition
const voiceSupported = Boolean(recognitionCtor)
let recognition = null

/** 不支持 Web Speech API 的浏览器（如 Firefox）：按住说话录音，上传后端 ASR 兜底 */
const fallbackRecording = ref(false)
const fallbackBusy = ref(false)
let fallbackRecorder = null
let fallbackStartedAt = 0

/**
 * 全局语音唤醒：独立于问答收音的常驻监听。
 * 面板收起、切换页面时都保持，只要听到「小犀」就打开面板接话。
 */
let wakeRecognition = null
let wakeGeneration = 0
let wakeRestartTimer = null
/** 是否已经过一次用户手势：浏览器不允许无手势自动开麦 */
let wakeArmed = false
let wakeKickHandler = null
/** 页面内其它语音控件（如新增用药弹窗）正在用麦克风时让出 */
let voiceBusyElsewhere = false
/** 刚被唤醒：悬浮球短暂点亮，给「她听到我了」的确定反馈 */
const wakeCueActive = ref(false)
let wakeCueTimer = null
/** 唤醒提示音的共享 AudioContext：用户首次手势时创建，避免自动播放被拦截 */
let wakeAudioCtx = null
/** 静默环境下的重连退避：连续无语音时逐步拉长间隔，减少空转占麦 */
let wakeIdleBackoff = 400
/** 最近一次用户交互时间：长时间无交互后进一步降频，交互后恢复 */
let lastInteractionAt = Date.now()
const WAKE_QUIET_MS = 3 * 60 * 1000
/** 播报刚开始的一小段不响应唤醒，避免把自己的开场白误当成用户打断 */
let bargeGuardUntil = 0

const elderName = computed(() => {
  const elder = elders.value.find((item) => item.id === elderId.value)
  return elder?.name || '未绑定老人'
})

// 数字人形象与唤醒配置：后端 care.agent.persona.* 是唯一来源，
// 前端只保留一份兜底默认值，避免接口未就绪时名字变成空
const persona = ref({
  name: '小犀',
  avatar: '数字健康助手·灵犀',
  voice: '',
  wakeWords: [],
  greeting: ''
})
const personaName = computed(() => persona.value.name || '小犀')
const personaInitial = computed(() => (personaName.value || '犀').slice(0, 1))
/** 配置词优先，再并上内置同音写法：换名字后仍能容忍 ASR 的常见转写 */
const personaWakeWords = computed(() => {
  const configured = Array.isArray(persona.value.wakeWords) ? persona.value.wakeWords : []
  return [...new Set([...configured, ...WAKE_WORDS])]
})

// 独立页面（登录、社区端、管理端、大屏）不显示，AI 助手页与智能入口页也不重复显示
// 家庭端所有页面（含首页）都常驻显示；登录、大屏、社区与后台是 standalone，不叠加。
// /agent 已有整页对话，悬浮球只在球形态保留，避免整页重复
const visible = computed(
  () => !route.meta.standalone && !manuallyHidden.value
)

// 呼救弹窗打开时数字人整体让位：隐藏本体与面板，确保 SOS 按钮不被任何悬浮元素压住
const { sosDialogOpen } = useSosState()
const robotVisible = computed(() => visible.value && !sosDialogOpen.value)

watch(sosDialogOpen, (active) => {
  if (!active) return
  open.value = false
  quickMenuOpen.value = false
  settingsOpen.value = false
  // 让出声音通道，避免数字人播报盖住呼救警报
  stopSpeaking()
})

// 数字人可手动收起：收起后只在右下角留一个恢复入口，避免长期遮挡页面按钮
const HIDDEN_KEY = 'ylysh-robot-hidden'
const manuallyHidden = ref(false)
try {
  manuallyHidden.value = localStorage.getItem(HIDDEN_KEY) === '1'
} catch {
  // 隐私模式读不到就默认展开
}
const restoreVisible = computed(
  () => manuallyHidden.value && !route.meta.standalone && !sosDialogOpen.value
)

function setRobotHidden(hidden) {
  manuallyHidden.value = hidden
  try {
    localStorage.setItem(HIDDEN_KEY, hidden ? '1' : '0')
  } catch {
    // 写不进去只影响刷新后是否记住
  }
}

// 不同页面给出不同的快捷问题，减少用户组织语言的成本
const ROUTE_QUESTIONS = {
  '/home': ['今天哪位老人需要重点关注？', '帮我看看今天的照护安排', '最近有漏服或异常吗？'],
  '/dashboard': ['今天老人的状态怎么样？', '未来 24 小时漏服风险如何？', '哪位老人需要重点关注？'],
  '/tasks': ['今天还有哪些照护任务没完成？', '帮我建一个明天上午的提醒', '哪些任务已经逾期了？'],
  '/alerts': ['现在有哪些待处理预警？', '严重漏服应该怎么干预？', '帮我确认最近的预警'],
  '/records': ['最近有哪些漏服记录？', '哪类药最容易漏服？', '今天的用药情况怎么样？'],
  '/plan': ['今天还有哪些药没吃？', '怎么调整提醒时间更合适？', '帮我生成本周照护周报'],
  '/plan/safety': ['现在吃的药之间有没有冲突？', '这个剂量对老人安全吗？', '肾功能不好需要调整哪味药？'],
  '/weekly': ['帮我总结本周健康情况', '本周依从率变化如何？', '下周需要重点注意什么？'],
  '/medical-report': ['帮我解读最近的就诊报告', '有哪些指标需要复查？', '用药方案需要调整吗？'],
  '/cases': ['最近上传的病历里有什么要注意的？', '帮我对比一下前后两次检查', '这份报告需要复查哪几项？'],
  '/emergency': ['最近有紧急呼救吗？', 'SOS 触发后应该怎么处理？', '帮我检查呼救联系人设置'],
  '/community-care': ['社区工单处理到哪一步了？', '帮我转一个社区工单', '社区医生什么时候上门？'],
  '/care': ['家里还有谁在照护老人？', '怎么邀请家人一起照护？', '主联系人能做什么？'],
  '/remind': ['今天发的提醒家人都看到了吗？', '帮我给老人发一条吃药提醒', '哪些提醒没有回执？'],
  '/health-track': ['最近的血压血糖趋势怎么样？', '下次复诊是什么时候？', '需要提前准备哪些检查资料？'],
  '/travel-pack': ['帮我整理一份就医随身资料', '去医院要带哪些材料？', '帮我把最近用药列清楚'],
  '/caregiver': ['我最近照护压力有点大，怎么办？', '怎么和家人分工更合理？', '有哪些喘息服务可以用？'],
  '/location': ['老人今天去过哪里？', '有没有走出安全范围？', '帮我设置一个电子围栏'],
  '/elders': ['帮我看看每位老人的情况', '怎么新增一位老人？', '哪位老人档案还没补全？'],
  '/notify-settings': ['哪些情况会通知我？', '怎么让紧急情况同时通知家人？', '为什么我没收到提醒？'],
  '/effect': ['这段时间的照护效果怎么样？', '依从率和风险在往哪走？', '哪项干预最有效？'],
  '/depth': ['帮我做一次深度照护分析', '最近的风险主要来自哪里？', '下一步最该先改什么？'],
  '/kg': ['用药知识库里有漏服处理的说明吗？', '帮我查一下二甲双胍怎么吃', '有哪些防跌倒的护理知识？'],
  '/kg/library': ['有没有关于漏服处理的科普？', '帮我找高血压用药的注意事项', '家属应该学哪些照护知识？'],
  '/kg/quiz': ['帮我出几道用药安全题', '我答错的题怎么理解？', '哪些知识还需要补一补？'],
  '/kg/review': ['帮我复习一下最近的护理知识', '哪些知识点我还没掌握？', '帮我安排一次知识复盘'],
  '/rehearsal': ['帮我演练一次紧急情况处理', '老人摔倒时第一步做什么？', '我的处理流程哪里不对？'],
  '/device': ['智能药盒在线吗？电量还有多少？', '设备多久没上报数据了？', '手环测的体征正常吗？'],
  '/elderly': ['今天该做哪些照护？', '老人今天的用药记录怎么样？', '有需要马上处理的异常吗？']
}
const DEFAULT_QUESTIONS = [
  '今天的用药情况怎么样？',
  '哪位老人需要重点关注？',
  '最近有漏服风险吗？',
  '帮我生成本周照护周报'
]

// 语音直达：命令词 → 家庭端页面。只认「打开/去/看看」这类动作词，
// 普通提问（如「今天用药情况怎么样」）不会被误判成跳页。
const VOICE_COMMANDS = [
  { path: '/home', label: '首页', words: ['首页', '主页'] },
  { path: '/dashboard', label: '数据看板', words: ['数据看板', '看板', '仪表盘'] },
  { path: '/agent', label: '智能助手', words: ['智能助手', '助手页', '对话页'] },
  { path: '/alerts', label: '预警中心', words: ['预警', '告警', '警报'] },
  { path: '/tasks', label: '照护任务', words: ['照护任务', '待办任务', '任务'] },
  { path: '/plan', label: '用药计划', words: ['用药计划', '吃药计划', '排药'] },
  { path: '/plan/safety', label: '用药安全', words: ['用药安全', '安全体检', '药物冲突'] },
  { path: '/records', label: '用药记录', words: ['用药记录', '服药记录', '吃药记录', '漏服记录'] },
  { path: '/remind', label: '提醒记录', words: ['提醒记录', '发过的提醒', '提醒回执'] },
  { path: '/weekly', label: '健康周报', words: ['健康周报', '周报'] },
  { path: '/medical-report', label: '就诊报告', words: ['就诊报告', '检查报告', '报告单'] },
  { path: '/cases', label: '病历档案', words: ['病历', '病历档案'] },
  { path: '/elders', label: '老人档案', words: ['老人档案', '老人列表', '家人档案'] },
  { path: '/device', label: '设备管理', words: ['设备', '药盒', '手环'] },
  { path: '/location', label: '位置轨迹', words: ['位置轨迹', '轨迹', '定位'] },
  { path: '/travel-pack', label: '就医随身包', words: ['随身包', '就医资料', '随身资料'] },
  { path: '/community-care', label: '社区照护', words: ['社区照护', '社区'] },
  { path: '/kg', label: '知识库', words: ['知识库', '护理知识'] },
  { path: '/kg/library', label: '药品知识库', words: ['药品知识库', '药品库', '用药科普'] },
  { path: '/kg/quiz', label: '知识测验', words: ['知识测验', '做题', '答题'] },
  { path: '/kg/review', label: '知识复盘', words: ['知识复盘', '复习', '复盘'] },
  { path: '/rehearsal', label: '沟通演练', words: ['沟通演练', '演练', '模拟对话'] },
  { path: '/emergency', label: '紧急呼救', words: ['紧急呼救', '急救', '呼救'] },
  { path: '/health-track', label: '健康跟踪', words: ['健康跟踪', '血压血糖', '血压', '血糖'] },
  { path: '/notify-settings', label: '通知设置', words: ['通知设置', '提醒设置'] },
  { path: '/effect', label: '效果评估', words: ['效果评估', '照护效果'] },
  { path: '/depth', label: '深度分析', words: ['深度分析'] },
  { path: '/audit', label: '隐私与访问记录', words: ['访问记录', '隐私记录', '审计日志'] },
  { path: '/caregiver', label: '照护者支持', words: ['照护压力', '喘息服务'] },
  { path: '/care', label: '家庭照护', words: ['家庭照护', '家人协作'] }
]

const VOICE_NAV_PATTERN = /打开|进入|跳到|切换|回到|带我去|去一下|看一下|看看|查看/

/**
 * 页内动作白名单：只在语音里命中明确动作词时执行，
 * 不新建后端接口，全部落到已有路由与页面 query 上。
 */
const PAGE_ACTIONS = [
  {
    id: 'plan.create',
    test: /(新增|添加|新建|录入|加)(一个|一条|个|条)?(用药|药品|药)(计划|提醒|记录)?/,
    path: '/plan',
    query: { action: 'create' },
    label: '新增用药'
  },
  {
    id: 'records.severe',
    test: /(严重漏服|严重漏吃|严重没吃)/,
    path: '/records',
    query: { status: '7' },
    label: '严重漏服记录'
  }
]

/** 最近一次语音触发的本地动作：只记录可逆的切换老人与跳页 */
let lastVoiceAction = null

/** 当前最后一条待确认操作：语音「确认/取消」直接作用在它上面 */
const pendingMessage = computed(() => {
  for (let index = messages.value.length - 1; index >= 0; index -= 1) {
    const message = messages.value[index]
    if (message.role === 'agent' && message.pendingAction) return message
  }
  return null
})

/**
 * 语音对确认卡片的回答。否定优先：「不要确认」绝不能被当成确认，
 * 宁可什么都不做，也不要在写操作上听反。
 */
function classifyVoiceReply(text) {
  const t = String(text || '').replace(/[\s，。！？、,.!?]/g, '')
  if (!t || t.length > 16) return null
  if (/(取消|不要|不用|不必|无需|别|算了|先不|暂不|不确认|不同意|不对|错了|撤回|撤销|不了|不行|不好|停止)/.test(t)) {
    return 'cancel'
  }
  if (/(确认|确定|同意|执行|提交|可以|没问题|好的|好|行|是的|对|嗯|办吧|就这样|继续)/.test(t)) {
    return 'confirm'
  }
  return null
}

/** 语音切换老人：必须同时出现切换动作词与已知老人姓名 */
function matchElderSwitch(text) {
  const t = String(text || '').replace(/\s+/g, '')
  if (!/(切换|切到|换成|换到|看看|查看|看下)/.test(t)) return null
  return elders.value.find((elder) => elder?.name && t.includes(elder.name)) || null
}

function matchPageAction(text) {
  const t = String(text || '').replace(/\s+/g, '')
  if (!VOICE_NAV_PATTERN.test(t)) return null
  return PAGE_ACTIONS.find((action) => action.test.test(t)) || null
}

/** 最长关键词优先：「用药记录」比「记录」更具体，避免跳到错误页面 */
function matchVoiceCommand(text) {
  const normalized = String(text || '').replace(/\s+/g, '')
  if (!VOICE_NAV_PATTERN.test(normalized)) return null
  let best = null
  VOICE_COMMANDS.forEach((command) => {
    command.words.forEach((word) => {
      if (!normalized.includes(word)) return
      if (!best || word.length > best.word.length) {
        best = { ...command, word }
      }
    })
  })
  return best
}

/** 命中语音指令：收起面板、跳页，再补一句确认播报 */
function runVoiceCommand(command) {
  if (!command) return false
  open.value = false
  lastVoiceAction = { type: 'nav', prevPath: route.path }
  if (route.path !== command.path) router.push(command.path)
  const message = pushAgent({
    text: `好的，已为您打开${command.label}。`,
    provider: '语音指令',
    proactive: true
  })
  setEmotion('happy', 2200)
  // 面板收起会先停掉正在播的内容，延迟一下再念确认，避免被自己打断
  window.setTimeout(() => speak(`已为您打开${command.label}`, { message }), 320)
  return true
}

/** 页内动作：带 query 跳转，由目标页面自己决定是否弹窗或筛选 */
function runPageAction(action) {
  if (!action) return false
  open.value = false
  lastVoiceAction = { type: 'nav', prevPath: route.path }
  router.push({ path: action.path, query: action.query })
  const message = pushAgent({
    text: `好的，已为您打开${action.label}。`,
    provider: '语音指令',
    proactive: true
  })
  setEmotion('happy', 2200)
  window.setTimeout(() => speak(`已为您打开${action.label}`, { message }), 320)
  return true
}

/**
 * 语音本地命令拦截：确认/取消待办、撤销刚才的操作、切换老人、页内动作。
 * 返回 true 表示已在本地处理完，不再交给大模型。
 */
function handleLocalCommand(text) {
  const content = String(text || '').trim()
  if (!content) return false

  // 有待确认的写操作时，「确认/取消」直接作用在卡片上，绝不透传给模型
  const pending = pendingMessage.value
  if (pending) {
    const verdict = classifyVoiceReply(content)
    if (verdict) {
      messages.value.push(createMessage('user', content))
      trimMessages()
      if (verdict === 'cancel') dismissAction(pending)
      else confirmAction(pending)
      return true
    }
  }

  // 撤销刚才的操作：只回滚可逆的本地动作；真正的写操作交给后端已有的撤销语义
  if (/(撤销|撤回)(刚才|上一步|上一个|上一次|上回)?(的)?(操作|动作|指令|跳转)?/.test(content)) {
    if (lastVoiceAction?.type === 'elder') {
      messages.value.push(createMessage('user', content))
      trimMessages()
      elderId.value = lastVoiceAction.prev ?? null
      switchElder()
      lastVoiceAction = null
      return true
    }
    if (lastVoiceAction?.type === 'nav') {
      messages.value.push(createMessage('user', content))
      trimMessages()
      router.push(lastVoiceAction.prevPath || '/home')
      lastVoiceAction = null
      return true
    }
    return false
  }

  const elder = matchElderSwitch(content)
  if (elder) {
    messages.value.push(createMessage('user', content))
    trimMessages()
    lastVoiceAction = { type: 'elder', prev: elderId.value }
    elderId.value = elder.id
    switchElder()
    return true
  }

  const action = matchPageAction(content)
  if (action) {
    messages.value.push(createMessage('user', content))
    trimMessages()
    runPageAction(action)
    return true
  }
  return false
}

const quickQuestions = computed(() => {
  const routeQuestions = ROUTE_QUESTIONS[route.path]
  if (routeQuestions) return routeQuestions
  if (backendSuggestions.value.length) return backendSuggestions.value.slice(0, 4)
  return DEFAULT_QUESTIONS
})

const renderMessages = computed(() => messages.value.slice(-MAX_RENDER))
const hasHiddenMessages = computed(() => messages.value.length > MAX_RENDER)
// 面板与人物之间的间距：小头像贴近球，全身形象贴着人物侧面
const panelGap = computed(() => (avatarStyle.value === 'portrait' ? 82 : 8))
// 上下可用空间都要扣掉间距和 8px 安全边；之前少扣了 66px，贴边时面板会顶出视口，
// 导致面板头部按钮或底部发送按钮被裁掉
const panelSpace = computed(() => {
  const margin = 8
  const gap = panelGap.value
  return {
    above: viewportHeight.value - (pos.value.bottom + autoLift.value) - gap - margin,
    below: pos.value.bottom + autoLift.value + avatarHeight.value - gap - margin
  }
})
// 哪边空间大就朝哪边展开，避免小屏或贴边时面板超出屏幕
const panelBelow = computed(() => panelSpace.value.below > panelSpace.value.above)
// 面板朝向按人物在视口中的实际中心判断：有些布局里 fixed 的包含块比视口窄，
// 直接用 right 偏移量会在桌面端判反，导致面板整体展开到屏幕外
const panelNearLeft = computed(() => {
  // 读取偏移量，保证避让位置变化时重新计算
  const offset = pos.value.right + autoShift.value
  const el = fabRef.value
  if (el?.getBoundingClientRect) {
    const r = el.getBoundingClientRect()
    if (r.width > 0) return r.left + r.width / 2 < viewportWidth.value / 2
  }
  return offset > viewportWidth.value / 2
})
// 全身形象比小球高得多，面板高度与拖动边界都要按实际形象尺寸算
const avatarHeight = computed(() => {
  const mobile = viewportWidth.value <= 640
  if (avatarStyle.value === 'real') return mobile ? 188 : 288
  if (avatarStyle.value === 'cartoon') return mobile ? 152 : 208
  return mobile ? 58 : 66
})
const fabWidth = computed(() => {
  const mobile = viewportWidth.value <= 640
  if (avatarStyle.value === 'real') return mobile ? 66 : 100
  if (avatarStyle.value === 'cartoon') return mobile ? 86 : 120
  return mobile ? 58 : 66
})
/** 写实口型特写尺寸：桌面大一点，手机收小 */
const facecamSize = computed(() => (viewportWidth.value <= 640 ? 96 : 132))
// 移动端软键盘弹出时 visualViewport 会变小，面板高度跟随可视区域收敛
const panelMaxHeight = computed(() => {
  if (avatarStyle.value !== 'portrait') {
    // 面板贴在人物侧面：人在上半屏就向下展开，在下半屏就向上展开
    const available = panelBelow.value ? panelSpace.value.below : panelSpace.value.above
    return `${Math.max(200, Math.min(620, available))}px`
  }
  return `${Math.max(200, Math.min(620, viewportHeight.value - 132))}px`
})
// 移动端整屏面板直接跟随 visualViewport 高度：软键盘弹出时发送按钮不会被顶到键盘后面
const panelStyle = computed(() => {
  if (viewportWidth.value <= 640) {
    return { height: `${viewportHeight.value}px`, maxHeight: 'none' }
  }
  return { maxHeight: panelMaxHeight.value }
})

// 下次用药倒计时：球形态显示，面板打开后让位给对话
const nextDoseText = computed(() => {
  const dose = nextDose.value
  if (!dose) return ''
  const diff = dose.at - nowTick.value
  if (diff <= 0) return `已到用药时间：${dose.medicineName}`
  const minutes = Math.ceil(diff / 60000)
  const hours = Math.floor(minutes / 60)
  const rest = minutes % 60
  const left = hours > 0 ? `${hours} 小时${rest ? ` ${rest} 分` : ''}` : `${minutes} 分钟`
  const who = elders.value.length > 1 && dose.elderName ? `${dose.elderName} · ` : ''
  return `${who}下次用药 ${dose.time} · ${dose.medicineName}（${left}后）`
})

const nextDoseSoon = computed(
  () => Boolean(nextDose.value) && nextDose.value.at - nowTick.value <= 10 * 60 * 1000
)

// 悬浮球里的数字人状态：和面板头部共用同一套形象与口型
const fabAvatarState = computed(() => {
  if (robotSpeaking.value) return 'speaking'
  if (listening.value) return 'listening'
  if (sending.value || scanning.value) return 'thinking'
  return 'idle'
})

// 本机音色候选：按当前方言优先过滤，过滤不到就退回全部中文音色。
// 自动模式下也给全部候选——云端音色不可用时，用户仍能自己挑一个像真人的。
const localVoiceOptions = computed(() => {
  if (voiceMode.value === 'auto') return localVoices.value
  const config = VOICE_MODES[voiceMode.value] || VOICE_MODES.mandarin
  const matched = localVoices.value.filter(
    (voice) => !config.voice || config.voice.test(`${voice.lang} ${voice.name}`)
  )
  return matched.length ? matched : localVoices.value
})

// 一段会话期间共享一条 SSE 连接：SOS 等强提醒直接推送到小机器人
useEventStream((event) => {
  if (event.type !== 'sos') return
  const name = event.elderlyName || event.elderName || '您绑定的老人'
  const text = `收到 ${name} 的 SOS 呼救，已同步家属与社区，请立即联系老人确认情况。`
  const message = pushAgent({
    text,
    provider: '实时告警',
    proactive: true,
    facts: [
      { label: '事件类型', value: event.eventType || 'SOS' },
      { label: '发生时间', value: event.createTime || formatNow() }
    ]
  })
  unread.value = true
  setEmotion('alert', 8000)
  speak(text, { message })
})

/** 读取后端的数字人配置；失败时沿用内置默认，不影响对话 */
async function loadPersona() {
  try {
    const data = await getAgentPersona()
    if (data && data.name) {
      persona.value = {
        name: data.name || '小犀',
        avatar: data.avatar || '',
        voice: data.voice || '',
        wakeWords: Array.isArray(data.wakeWords) ? data.wakeWords : [],
        greeting: data.greeting || ''
      }
    }
  } catch {
    // 配置接口不可用不是故障：名字与唤醒词保留默认值即可
  }
}

/** 页面提示：只给「这页最该做的一件事」，没有就返回空 */
function pageHint() {
  const path = route.path
  if (path === '/alerts') {
    return pendingAlertCount.value > 0
      ? `有 ${pendingAlertCount.value} 条待处理预警，点我逐条看`
      : '当前没有待处理预警'
  }
  if (path === '/dashboard') {
    return pendingAlertCount.value > 0
      ? `有 ${pendingAlertCount.value} 条预警待处理`
      : '今天的照护状态已同步'
  }
  const hints = {
    '/home': '今天想先看哪一位老人？',
    '/plan': '要看今天还没吃的药吗？',
    '/records': '要核对最近的漏服记录吗？',
    '/weekly': '要我总结本周情况吗？',
    '/emergency': '要检查呼救联系人吗？',
    '/tasks': '要看看今天还有哪些任务吗？',
    '/location': '要看看老人今天去过哪吗？',
    '/device': '要检查设备在线和电量吗？'
  }
  return hints[path] || ''
}

function showPageHint(text) {
  if (hintTimer) window.clearTimeout(hintTimer)
  hint.value = text || ''
  if (hint.value) {
    hintTimer = window.setTimeout(() => { hint.value = '' }, 6000)
  }
}

/** 刷新待处理预警数：角标与页面提示共用这一份数据 */
async function refreshPendingAlerts() {
  if (!getToken()) return
  try {
    const alerts = await listAgentAlerts(elderId.value)
    pendingAlertCount.value = (Array.isArray(alerts) ? alerts : [])
      .filter((item) => item.status === 0).length
  } catch {
    // 预警数量拿不到不影响对话，角标保持原值
  }
}

const QUICK_ACTIONS = [
  { label: '今日用药', text: '今天还有哪些药没吃？' },
  { label: '待处理预警', text: '现在有哪些待处理预警？' },
  { label: '转社区', text: '帮我把这个情况转给社区跟进' },
  { label: '发提醒', text: '帮我给老人发一条吃药提醒' }
]

function runQuickAction(action) {
  quickMenuOpen.value = false
  open.value = true
  nextTick(() => send(action.text))
}

/** 划词提问：选中一段页面文字后，球旁出现入口 */
function onSelectionMouseUp(event) {
  if (open.value) return
  const target = event.target
  if (target?.closest?.('input, textarea, select, [contenteditable="true"], .ai-robot')) return
  const text = String(window.getSelection?.()?.toString() || '').replace(/\s+/g, ' ').trim()
  if (text.length < 4 || text.length > 200) return
  selectedText.value = text
  if (selectionTimer) window.clearTimeout(selectionTimer)
  selectionTimer = window.setTimeout(() => { selectedText.value = '' }, 10000)
}

function askSelection() {
  const text = selectedText.value
  selectedText.value = ''
  if (!text) return
  open.value = true
  nextTick(() => send(`请解释这段话，并结合老人情况说明：${text}`))
}

function pickImage() {
  if (recognizing.value || sending.value) return
  imageInputRef.value?.click()
}

function handleImage(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  uploadImage(file)
}

/** 支持直接粘贴剪贴板里的截图（Win+Shift+S 后 Ctrl+V） */
function onPasteImage(event) {
  const items = Array.from(event.clipboardData?.items || [])
  const image = items.find((item) => item.type?.startsWith('image/'))
  if (!image) return
  event.preventDefault()
  uploadImage(image.getAsFile())
}

async function uploadImage(file) {
  if (!file || recognizing.value || sending.value) return
  if (!file.type?.startsWith('image/')) return
  if (file.size > 10 * 1024 * 1024) {
    pushAgent({ text: '图片超过 10MB，请压缩或截小一点再试。', provider: '图片提问', proactive: true })
    return
  }
  messages.value.push(createMessage('user', `图片提问：${file.name || '截图'}`))
  trimMessages()
  recognizing.value = true
  setEmotion('thinking')
  scrollToBottom()
  try {
    const form = new FormData()
    form.append('file', file)
    form.append('kind', 'report')
    if (elderId.value) form.append('elderId', elderId.value)
    const data = await recognizeAgentImage(form)
    pushAgent({
      text: data.message || '图片识别完成。',
      provider: '图片识别',
      facts: data.medicineName ? [{ label: '识别到的药品', value: data.medicineName }] : []
    })
    if (Array.isArray(data.suggestions) && data.suggestions.length) {
      backendSuggestions.value = data.suggestions
    }
  } catch {
    pushAgent({
      text: '图片识别没有成功，请换一张清晰的照片或截图再试。',
      provider: '连接异常',
      proactive: true
    })
    setEmotion('alert', 3000)
  } finally {
    recognizing.value = false
    if (!open.value) unread.value = true
    scrollToBottom()
  }
}

onMounted(async () => {
  await loadPersona()
  loadLocalVoices()
  window.speechSynthesis?.addEventListener?.('voiceschanged', loadLocalVoices)
  elders.value = getElders()
  const savedElderId = Number(getRobotItem(`${STORAGE_PREFIX}_elder`))
  elderId.value = elders.value.find((item) => item.id === savedElderId)?.id
    ?? elders.value[0]?.id
    ?? null
  loadSession()
  loadHistory()
  document.addEventListener('keydown', onKeydown)
  document.addEventListener('mouseup', onSelectionMouseUp)
  document.addEventListener('visibilitychange', onVisibilityChange)
  window.addEventListener('resize', onResize)
  window.visualViewport?.addEventListener('resize', onViewportResize)
  // 读取上一次保存的位置后立即按当前窗口收敛一次，避免换小屏/改分辨率后人物停在屏幕外
  nextTick(() => {
    onResize()
    scheduleAvoid(500)
  })
  // 滚动时页面按钮会移到球下面，停稳后重新避让；capture 以便捕获内部滚动容器
  window.addEventListener('scroll', onPageScroll, { passive: true, capture: true })
  // 页面数据是异步渲染的，定时补算一次，避免接口晚于首次避让计算把球压在按钮上
  avoidInterval = window.setInterval(() => {
    if (!open.value && !dragging.value) recalcAvoid()
  }, 2500)
  // 弹窗遮罩由 Element Plus 直接挂到 body，监听增删即可在关闭后马上补算避让
  overlayObserver = new MutationObserver(() => {
    if (!modalOpen()) scheduleAvoid(120)
  })
  overlayObserver.observe(document.body, { childList: true })
  scheduleSummary()
  await refreshPendingAlerts()
  showPageHint(pageHint())
  // 每日播报：30 秒轮询足够；启动时先补检一次，避免过了点才打开页面就一直不播
  dailyBriefTimer = window.setInterval(checkDailyBrief, 30000)
  checkDailyBrief()
  // 下次用药：启动算一次，每 30 分钟刷新；倒计时每 30 秒走一格
  refreshNextDose()
  doseTimer = window.setInterval(refreshNextDose, 30 * 60 * 1000)
  doseTickTimer = window.setInterval(() => {
    nowTick.value = Date.now()
    if (!nextDose.value) return
    if (nowTick.value > nextDose.value.at + 60000) {
      refreshNextDose()
      return
    }
    // 进入 10 分钟窗口时只提醒一次，避免每次 tick 都打断当前对话
    const soon = nextDose.value.at - nowTick.value <= 10 * 60 * 1000
    if (!soon || doseWarnedAt === nextDose.value.at) return
    doseWarnedAt = nextDose.value.at
    const dose = nextDose.value
    const who = dose.elderName || '老人'
    const text = `提醒一下，${dose.time} 该给${who}服用${dose.medicineName}了。`
    const message = pushAgent({ text, provider: '用药倒计时', proactive: true })
    setEmotion('alert', 6000)
    speak(text, { message })
  }, 30000)
  // 页面内其它语音控件（如新增用药弹窗）会广播占用状态，避免两个实例抢麦
  window.addEventListener('yinling-voice-busy', onVoiceBusy)
  // 语音唤醒默认开启时，把连续对话与朗读一并打开：否则喊醒后还要再按一次麦克风，
  // 答完也听不见声音。只在用户从未设置过这两个偏好时执行，不覆盖手动选择。
  if (wakeEnabled.value) {
    if (getRobotItem(`${STORAGE_PREFIX}_continuous`) == null) {
      continuousEnabled.value = true
      setRobotItem(`${STORAGE_PREFIX}_continuous`, '1')
    }
    if (getRobotItem(`${STORAGE_PREFIX}_speak`) == null) {
      speakEnabled.value = true
      setRobotItem(`${STORAGE_PREFIX}_speak`, '1')
    }
  }
  // 全局语音唤醒：首次手势后常驻监听，任何家庭端页面喊「小犀」都能叫出来
  armWakeWord()
})

/** 回到前台补刷新：后台期间可能错过预警、用药提醒与每日播报 */
function onVisibilityChange() {
  if (document.visibilityState !== 'visible') {
    stopWakeListening()
    return
  }
  refreshPendingAlerts()
  refreshNextDose()
  checkDailyBrief()
  scheduleWakeStart()
}

// 换页后面板关闭、内容重新布局，先回到用户拖拽的位置再重新找不遮挡的位置
watch(() => route.path, () => {
  suppressHint.value = false
  autoLift.value = 0
  autoShift.value = 0
  scheduleAvoid(500)
})

onBeforeUnmount(() => {
  document.removeEventListener('keydown', onKeydown)
  document.removeEventListener('mouseup', onSelectionMouseUp)
  document.removeEventListener('visibilitychange', onVisibilityChange)
  window.removeEventListener('scroll', onPageScroll, true)
  if (avoidTimer) {
    window.clearTimeout(avoidTimer)
    avoidTimer = null
  }
  if (avoidInterval) {
    window.clearInterval(avoidInterval)
    avoidInterval = null
  }
  if (overlayObserver) {
    overlayObserver.disconnect()
    overlayObserver = null
  }
  window.removeEventListener('resize', onResize)
  window.visualViewport?.removeEventListener('resize', onViewportResize)
  window.speechSynthesis?.removeEventListener?.('voiceschanged', loadLocalVoices)
  window.removeEventListener('yinling-voice-busy', onVoiceBusy)
  if (wakeKickHandler) {
    document.removeEventListener('pointerdown', wakeKickHandler, true)
    document.removeEventListener('keydown', wakeKickHandler, true)
    wakeKickHandler = null
  }
  stopWakeListening()
  if (wakeCueTimer) {
    window.clearTimeout(wakeCueTimer)
    wakeCueTimer = null
  }
  try {
    wakeAudioCtx?.close?.()
  } catch {
    // 关闭失败不影响卸载
  }
  wakeAudioCtx = null
  if (saveTimer) window.clearTimeout(saveTimer)
  if (idleTimer) window.clearTimeout(idleTimer)
  if (alertTimer) window.clearTimeout(alertTimer)
  if (hintTimer) window.clearTimeout(hintTimer)
  if (selectionTimer) window.clearTimeout(selectionTimer)
  if (longPressTimer) window.clearTimeout(longPressTimer)
  if (dailyBriefTimer) window.clearInterval(dailyBriefTimer)
  if (resumeListenTimer) window.clearTimeout(resumeListenTimer)
  if (autoSendTimer) window.clearTimeout(autoSendTimer)
  if (doseTimer) window.clearInterval(doseTimer)
  if (doseTickTimer) window.clearInterval(doseTickTimer)
  typingTimers.forEach((timer) => window.clearInterval(timer))
  typingTimers.clear()
  stopSpeaking()
  if (recognition) recognition.stop()
  saveHistory()
  setRobotItem(sessionKey(), sessionId.value || '')
  unlockBackgroundScroll()
  if (streamTask) {
    streamTask.abort?.()
    streamTask = null
  }
})

watch(open, (value) => {
  if (value) {
    // 面板打开后由问答收音接管麦克风，唤醒监听先让位
    stopWakeListening()
    unread.value = false
    lockBackgroundScroll()
    // 老人模式不自动聚焦输入框，否则手机软键盘会顶掉麦克风
    if (!elderMode.value) nextTick(() => inputRef.value?.focus())
    scrollToBottom()
    if (elderMode.value) scheduleResumeListening()
  } else {
    settingsOpen.value = false
    stopSpeaking()
    unlockBackgroundScroll()
    fabRef.value?.focus?.()
    // 面板收起后恢复常驻唤醒，用户随时喊一声就能再叫出来
    scheduleWakeStart()
  }
})

// 生成期间必须收麦，否则自己的声音会被识别成下一句指令；
// 播报期间则保留唤醒监听，让用户能喊「小犀」直接打断（回声由 bargeGuard 兜一层）
watch([robotSpeaking, sending], () => {
  if (sending.value) stopWakeListening()
  else if (!open.value) scheduleWakeStart()
})

// 数据源必须是 getter（route.path 是取值表达式，直接传会得到字符串而监听失效）；
// 首屏刷新与提示由 onMounted 负责，这里只响应后续切页，故 immediate 为 false；
// route.path 是字符串，无需 deep。回调参数顺序为 Vue 规范的新值、旧值。
watch(
  () => route.path,
  (newPath, oldPath) => {
    if (newPath === oldPath) return
    backendSuggestions.value = []
    // 切页时收起临时的浮层，并按新页面给一句主动提示
    quickMenuOpen.value = false
    settingsOpen.value = false
    selectedText.value = ''
    refreshPendingAlerts().then(() => showPageHint(pageHint()))
    // 切换页面时同步页面上下文，下一次提问会带上新的页面标识
    // 从登录页等独立页面进入家庭端后，重新拉起常驻唤醒
    scheduleWakeStart()
  },
  { immediate: false, deep: false }
)

watch(messages, () => {
  if (saveTimer) window.clearTimeout(saveTimer)
  saveTimer = window.setTimeout(saveHistory, 500)
}, { deep: true })

// ------------------------------------------------------------------
// 存储与上下文
// ------------------------------------------------------------------

function userKey() {
  const user = getUser()
  return user?.id ?? user?.username ?? 'guest'
}

function historyKey() {
  return `${STORAGE_PREFIX}_history_${userKey()}_${elderId.value ?? 'all'}`
}

function sessionKey() {
  return `${STORAGE_PREFIX}_session_${userKey()}_${elderId.value ?? 'all'}`
}

function summaryKey() {
  return `${STORAGE_PREFIX}_summary_${userKey()}_${elderId.value ?? 'all'}`
}

function loadSession() {
  sessionId.value = getRobotItem(sessionKey(), '') || ''
}

function loadHistory() {
  typingTimers.forEach((timer) => window.clearInterval(timer))
  typingTimers.clear()
  activeHistoryKey = historyKey()
  const stored = getRobotItem(activeHistoryKey, [])
  if (Array.isArray(stored) && stored.length) {
    messages.value = stored.map((message) => ({
      ...message,
      steps: message.steps || [],
      facts: message.facts || [],
      feedback: message.feedback || null,
      at: message.at || Date.now()
    }))
    seq = Math.max(seq, ...messages.value.map((message) => Number(message.id) || 0)) + 1
  } else {
    messages.value = [createMessage('agent', welcomeText(), { provider: '本地规则引擎' })]
  }
  nextTick(scrollToBottom)
}

function saveHistory() {
  const payload = messages.value.slice(-MAX_STORE).map((message) => ({
    ...message,
    text: message.fullText || message.text,
    fullText: undefined,
    typing: undefined,
    // 关系图不落本地：它是「提问那一刻」的在服快照，隔天回看只会误导，
    // 而且几十个节点存进 localStorage 会白白吃掉配额。
    graph: undefined
  }))
  setRobotItem(activeHistoryKey || historyKey(), payload)
}

function readPosition() {
  const saved = getRobotItem(`${STORAGE_PREFIX}_pos`, null)
  if (saved && Number.isFinite(saved.right) && Number.isFinite(saved.bottom)) {
    return { right: saved.right, bottom: saved.bottom }
  }
  return { right: 26, bottom: 150 }
}

/** 移动端打开面板时锁定背景滚动，避免聊天列表与页面滚动互相抢手势 */
function lockBackgroundScroll() {
  if (typeof window === 'undefined' || backgroundScrollLocked) return
  if (!window.matchMedia?.('(max-width: 640px)').matches) return
  document.body.style.overflow = 'hidden'
  backgroundScrollLocked = true
}

function unlockBackgroundScroll() {
  if (typeof document === 'undefined' || !backgroundScrollLocked) return
  document.body.style.overflow = ''
  backgroundScrollLocked = false
}

// ------------------------------------------------------------------
// 消息
// ------------------------------------------------------------------

function createMessage(role, text, extra = {}) {
  return {
    id: seq++,
    role,
    text,
    steps: [],
    facts: [],
    pendingAction: null,
    quickLinks: [],
    escalation: null,
    provider: '',
    feedback: null,
    at: Date.now(),
    ...extra
  }
}

function welcomeText() {
  const template = persona.value.greeting
  if (template) {
    return template
      .replaceAll('{name}', personaName.value)
      .replaceAll('{elder}', elderName.value)
  }
  return `您好，我是${personaName.value}，您的照护决策智能体。当前关注「${elderName.value}」，用药、风险预警、位置轨迹、社区工单都可以问我，每次回答都会附上依据。`
}

function pushAgent(data) {
  const message = createMessage('agent', data.text, {
    steps: data.steps || [],
    facts: data.facts || [],
    pendingAction: data.pendingAction || null,
    provider: data.provider || '',
    degraded: data.degraded || false,
    proactive: data.proactive || false,
    actionable: data.actionable !== false && !data.proactive
  })
  messages.value.push(message)
  trimMessages()
  // 情绪联动：主动消息里出现紧急/稳定等词，球同步变色
  const inferred = inferEmotion(message.text)
  if (inferred) setEmotion(inferred, inferred === 'alert' ? 6000 : 2600)
  if (!open.value) unread.value = true
  scrollToBottom()
  return message
}

function trimMessages() {
  if (messages.value.length > MAX_HOLD) {
    messages.value = messages.value.slice(-MAX_HOLD)
  }
}

async function scrollToBottom() {
  await nextTick()
  if (listRef.value) {
    listRef.value.scrollTop = listRef.value.scrollHeight
  }
}

function stepLabel(step) {
  if (!step) return ''
  if (typeof step === 'string') return step
  return step.title || step.tool || step.name || step.action || '已执行工具'
}

function formatTime(value) {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  return date.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
}

function formatNow() {
  return new Date().toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
}

// ------------------------------------------------------------------
// 对话
// ------------------------------------------------------------------

async function send(text, options = {}) {
  const content = (text ?? input.value).trim()
  if (!content || sending.value) return
  if (recognition && listening.value) recognition.stop()
  // 本地可执行指令（确认/取消、撤销、切老人、页内动作）在这里截住，不绕大模型
  if (!options.skipPushUser && handleLocalCommand(content)) {
    input.value = ''
    return
  }
  if (!options.skipPushUser) {
    messages.value.push(createMessage('user', content))
    trimMessages()
  }
  input.value = ''
  sending.value = true
  retrying.value = false
  setEmotion('thinking')
  scrollToBottom()

  const payload = {
    message: content,
    elderId: elderId.value,
    sessionId: sessionId.value || null,
    // 页面上下文：后端按当前页面优先编排对应工具
    page: route.path,
    pageTitle: route.meta?.title || '',
    pageContext: buildPageContext()
  }
  // 先插入占位消息，流式增量直接写进气泡，避免整段等待
  const reply = pushAgent({ text: '', provider: '正在生成…', actionable: false })
  try {
    await streamReply(payload, reply)
  } catch (streamError) {
    reply.text = ''
    let recovered = false
    // 网络类中断先尝试断线恢复：后端 60 秒内缓存了完整结果时直接回放，避免重复生成
    if (!streamError?.friendlyMessage) {
      try {
        await streamReply({ ...payload, resume: true }, reply)
        recovered = true
      } catch {
        // 回放失败，继续走同步接口
      }
    }
    if (!recovered) {
      retrying.value = true
      try {
        const data = await requestWithRetry(payload)
        reply.text = data.reply || '暂时没有查到相关数据。'
        applyReplyMeta(reply, data)
        const inferred = inferEmotion(reply.text)
        if (inferred) setEmotion(inferred, inferred === 'alert' ? 6000 : 2600)
        typeOut(reply)
        speak(reply.text, { message: reply })
      } catch (error) {
        reply.text = error?.friendlyMessage || '智能助手暂时连不上，已自动重试，请稍后再试。'
        reply.provider = '连接异常（已自动重试）'
        reply.degraded = true
        reply.actionable = true
        typeOut(reply)
        setEmotion('alert', 4000)
      }
    }
  } finally {
    sending.value = false
    retrying.value = false
    streamTask = null
    scrollToBottom()
    // 关掉朗读时没有「播完」的时点，连续对话在这里续上
    if (!speakEnabled.value) scheduleResumeListening()
  }
}

/** 读取 SSE 流：delta 直接追加到气泡，done 时补齐工具轨迹与来源 */
async function streamReply(payload, message) {
  const handle = streamChatWithAgent(payload, {
    onMeta(data) {
      rememberSession(data.sessionId)
    },
    onDelta(chunk) {
      message.text += chunk
      message.provider = '流式生成'
      scrollToBottom()
    },
    onReset() {
      message.text = ''
    },
    onDone(data) {
      rememberSession(data.sessionId)
      if (Array.isArray(data.suggestions) && data.suggestions.length) {
        backendSuggestions.value = data.suggestions
      }
      if (!message.text) message.text = data.reply || ''
      applyReplyMeta(message, data)
    }
  })
  streamTask = handle
  await handle.done
  if (!message.text) message.text = '暂时没有查到相关数据。'
  message.actionable = true
  const inferred = inferEmotion(message.text)
  if (inferred) {
    setEmotion(inferred, inferred === 'alert' ? 6000 : 2600)
  } else if (!message.pendingAction) {
    setEmotion('happy', 2200)
  }
  speak(message.text, { message })
}

/** 统一写入答复元信息：工具轨迹、待确认动作、来源与本地模式标记 */
function applyReplyMeta(message, data) {
  message.steps = data.steps || []
  message.pendingAction = data.pendingAction || null
  // 应用调取：这一轮查过哪些模块，就给哪些页面入口
  message.quickLinks = data.quickLinks || []
  // 转人工出口：答不上来或紧急场景，给社区与家属各一个按钮
  message.escalation = data.escalation || null
  message.graph = data.graph || null
  message.provider = data.provider || '未知来源'
  message.localMode = data.llmConfigured === false
  message.degraded = false
  message.actionable = true
}

/** 应用调取：点击入口直接跳到对应页面，面板保持打开以便继续追问 */
function openQuickLink(link) {
  if (link?.path && router) router.push(link.path)
}

/**
 * 转人工：按钮只是把后端给的那句话再问一遍，
 * 真正的建单/通知仍走二次确认，前端不直接调写接口
 */
function handleEscalation(message, action) {
  if (sending.value || !action?.message) return
  message.escalationDone = true
  send(action.message)
}

function rememberSession(id) {
  if (!id) return
  sessionId.value = id
  setRobotItem(sessionKey(), id)
}

/** 请求失败按指数退避重试：仅网络类错误重试，业务错误直接抛出 */
async function requestWithRetry(payload) {
  const maxRetries = 2
  for (let attempt = 0; ; attempt++) {
    try {
      return await chatWithAgent(payload)
    } catch (error) {
      const retryable = !error?.friendlyMessage
      if (!retryable || attempt >= maxRetries) {
        throw error
      }
      retrying.value = true
      await new Promise((resolve) => window.setTimeout(resolve, 300 * Math.pow(3, attempt)))
    }
  }
}

/** 回复逐字展示，长文本按比例加速，避免等待过久 */
function typeOut(message) {
  const fullText = message.text || ''
  if (!fullText) return
  message.fullText = fullText
  message.typing = true
  message.text = ''
  const timer = window.setInterval(() => {
    const remaining = fullText.length - message.text.length
    if (remaining <= 0) {
      window.clearInterval(timer)
      typingTimers.delete(message.id)
      message.text = fullText
      message.typing = false
      delete message.fullText
      scrollToBottom()
      return
    }
    const step = Math.max(1, Math.min(4, Math.ceil(remaining / 40)))
    message.text = fullText.slice(0, message.text.length + step)
    scrollToBottom()
  }, 24)
  typingTimers.set(message.id, timer)
}

async function confirmAction(message) {
  const action = message.pendingAction
  if (!action || sending.value) return
  message.pendingAction = null
  sending.value = true
  setEmotion('thinking')
  try {
    // 优先按服务端待办 id 确认：刷新页面后仍可执行，且服务端幂等防重复派单
    const data = action.id
      ? await confirmPendingAction(action.id)
      : await requestWithRetry({
        message: `帮我把${action.elderName || '这位老人'}转给社区重点关注`,
        elderId: action.elderId || elderId.value,
        confirmAction: true,
        sessionId: sessionId.value || null,
        page: route.path,
        pageTitle: route.meta?.title || '',
        pageContext: buildPageContext()
      })
    if (data.sessionId) {
      rememberSession(data.sessionId)
    }
    const reply = pushAgent({
      text: data.reply || '已提交。',
      steps: data.steps || [],
      pendingAction: data.pendingAction || null,
      quickLinks: data.quickLinks || [],
      provider: data.provider || '本地规则引擎',
      actionable: true
    })
    typeOut(reply)
    setEmotion('happy', 2600)
    speak(data.reply || '', { message: reply })
  } catch (error) {
    const reply = pushAgent({
      text: error?.friendlyMessage || '执行失败，请稍后再试。',
      provider: '执行失败',
      degraded: true,
      actionable: true
    })
    typeOut(reply)
    setEmotion('alert', 4000)
  } finally {
    sending.value = false
    retrying.value = false
    scrollToBottom()
  }
}

function dismissAction(message) {
  const action = message.pendingAction
  message.pendingAction = null
  if (action?.id) {
    dismissPendingAction(action.id).catch(() => {
      // 忽略取消失败，本地已不再展示该操作
    })
  }
  messages.value.push(createMessage('agent', '好的，已取消这次操作。如果需要，我可以再帮您处理。', {
    provider: '本地规则引擎'
  }))
  scrollToBottom()
}

function regenerate(message) {
  const index = messages.value.findIndex((item) => item.id === message.id)
  if (index < 0) return
  const question = [...messages.value.slice(0, index)].reverse().find((item) => item.role === 'user')
  if (!question) return
  messages.value.splice(index, 1)
  send(question.text, { skipPushUser: true })
}

/** 接着听被打断的答复：force 表示这是用户点「继续朗读」，不受静音开关限制 */
function resumeSpeak(message) {
  if (!message?.text) return
  speak(message.text, { force: true, message })
}

async function copyMessage(message) {
  try {
    await navigator.clipboard.writeText(message.text)
    copiedId.value = message.id
    window.setTimeout(() => {
      if (copiedId.value === message.id) copiedId.value = null
    }, 1600)
  } catch {
    // 浏览器不支持剪贴板时保持静默
  }
}

function setFeedback(message, value) {
  const next = message.feedback === value ? null : value
  message.feedback = next
  if (!next) return
  // 反馈连同本次回答的通道与工具轨迹落库，供评测报告与差评样本复盘
  const index = messages.value.findIndex((item) => item.id === message.id)
  const question = [...messages.value.slice(0, Math.max(0, index))]
    .reverse()
    .find((item) => item.role === 'user')?.text || ''
  submitAgentFeedback({
    rating: next,
    elderId: elderId.value,
    question,
    answer: message.text,
    sessionId: sessionId.value || '',
    provider: message.provider || '',
    steps: message.steps || []
  }).catch(() => {
    // 上报失败不影响本地交互
  })
}

// ------------------------------------------------------------------
// 多老人切换
// ------------------------------------------------------------------

function switchElder() {
  // 先把当前消息写回上一位老人的存储键，再加载新老人的历史
  if (saveTimer) {
    window.clearTimeout(saveTimer)
    saveTimer = null
  }
  saveHistory()
  stopSpeaking()
  setRobotItem(`${STORAGE_PREFIX}_elder`, String(elderId.value ?? ''))
  sessionId.value = ''
  setRobotItem(sessionKey(), '')
  backendSuggestions.value = []
  loadHistory()
  doseWarnedAt = 0
  refreshNextDose()
  messages.value.push(createMessage('agent', `已切换到「${elderName.value}」的照护数据，接下来我会基于这位老人的记录回答。`, {
    provider: '本地规则引擎'
  }))
  scrollToBottom()
}

// ------------------------------------------------------------------
// 主动提醒与巡检
// ------------------------------------------------------------------

function scheduleSummary() {
  if (!getToken() || route.meta.standalone) return
  const today = new Date().toISOString().slice(0, 10)
  if (getRobotItem(summaryKey(), '') === today) return
  window.setTimeout(loadSummary, 1800)
}

/** 打开页面后播报今日摘要：只提示待确认预警，不打扰无风险家庭 */
async function loadSummary() {
  if (!getToken()) return
  try {
    const alerts = await listAgentAlerts(elderId.value)
    const pending = (Array.isArray(alerts) ? alerts : []).filter((item) => item.status === 0)
    if (!pending.length) return
    const top = [...pending].sort((a, b) => (b.riskScore || 0) - (a.riskScore || 0))[0]
    const text = `今日共有 ${pending.length} 条待确认预警，风险最高的是 ${top.elderName}（${top.riskScore ?? '—'} 分）：${top.factors || '暂无明细'}。需要我帮您逐条处理吗？`
    const message = pushAgent({
      text,
      provider: '今日摘要',
      proactive: true,
      facts: [
        { label: '待确认预警', value: `${pending.length} 条`, tone: 'warn' },
        { label: '最高风险', value: `${top.elderName} ${top.riskScore ?? '—'} 分`, tone: 'danger' },
        { label: '生成时间', value: formatNow() }
      ]
    })
    unread.value = true
    setEmotion('alert', 6000)
    speak(text, { message })
    setRobotItem(summaryKey(), new Date().toISOString().slice(0, 10))
  } catch {
    // 摘要失败不影响正常问答
  }
}

// ------------------------------------------------------------------
// 下次用药倒计时
// ------------------------------------------------------------------

/**
 * 从用药计划算当前老人最近一次提醒。
 * 只算「下一次」：已过点的提醒落到明天，避免把今天漏服误当成待服。
 */
async function refreshNextDose() {
  if (!getToken() || route.meta.standalone) return
  try {
    const plans = await getPlanList()
    const now = new Date()
    const candidates = (Array.isArray(plans) ? plans : [])
      .filter((plan) => plan.status === undefined || Number(plan.status) === 1)
      .filter((plan) => elderId.value == null || plan.elderId == null
        || Number(plan.elderId) === Number(elderId.value))
      .map((plan) => {
        const time = String(plan.remindTime || '').slice(0, 5)
        const [hour, minute] = time.split(':').map(Number)
        if (!Number.isFinite(hour) || !Number.isFinite(minute)) return null
        const at = new Date(now)
        at.setHours(hour, minute, 0, 0)
        if (at.getTime() <= now.getTime()) at.setDate(at.getDate() + 1)
        return {
          at: at.getTime(),
          time,
          medicineName: plan.medicineName || '用药提醒',
          dosage: plan.dosage || '',
          elderName: elders.value.find((item) => Number(item.id) === Number(plan.elderId))?.name || ''
        }
      })
      .filter(Boolean)
      .sort((a, b) => a.at - b.at)
    nextDose.value = candidates[0] || null
  } catch {
    // 计划接口失败不影响对话，倒计时保持原值
  }
}

function openDoseQuestion() {
  open.value = true
  nextTick(() => send('今天下一次用药是什么时候？'))
}

/** 一键巡检：立即扫描当前家庭绑定的老人，并主动汇报结果 */
async function runScan() {
  if (scanning.value || sending.value) return
  scanning.value = true
  setEmotion('thinking')
  try {
    const result = await scanAgentAlerts(elderId.value)
    const alerts = await listAgentAlerts(elderId.value)
    const pending = (Array.isArray(alerts) ? alerts : []).filter((item) => item.status === 0)
    const created = result?.created ?? result?.newAlerts ?? result?.count ?? 0
    const text = `巡检完成：新增 ${created} 条预警，当前待确认 ${pending.length} 条。`
    const message = pushAgent({
      text,
      provider: '一键巡检',
      proactive: true,
      facts: [
        { label: '新增预警', value: `${created} 条` },
        { label: '待确认', value: `${pending.length} 条`, tone: pending.length ? 'warn' : 'ok' },
        { label: '巡检时间', value: formatNow() }
      ]
    })
    // 巡检出预警就转红，确实干净才笑
    if (pending.length || created > 0) setEmotion('alert', 5000)
    else setEmotion('happy', 2400)
    speak(text, { message })
    if (!open.value) unread.value = true
  } catch {
    pushAgent({
      text: '巡检没有成功，请稍后再试。',
      provider: '连接异常',
      proactive: true
    })
    setEmotion('alert', 4000)
  } finally {
    scanning.value = false
  }
}

function clearHistory() {
  messages.value = [createMessage('agent', welcomeText(), { provider: '本地规则引擎' })]
  backendSuggestions.value = []
  try {
    setRobotItem(historyKey(), [])
  } catch {
    // 忽略
  }
}

// ------------------------------------------------------------------
// 每日播报：每天固定时刻主动播报「今日三件事」
// ------------------------------------------------------------------

function todayKey() {
  const now = new Date()
  return `${now.getFullYear()}-${now.getMonth() + 1}-${now.getDate()}`
}

function markDailyBriefDone() {
  setRobotItem(`${STORAGE_PREFIX}_daily_brief_day`, todayKey())
}

/**
 * 主动播报今日三件事：和正常问答共用会话与页面上下文，
 * 但不插用户气泡，结果以 proactive 消息落进对话流并强制朗读。
 */
async function runDailyBrief(manual = false) {
  if (sending.value) return
  if (!manual && !dailyBriefEnabled.value) return
  settingsOpen.value = false
  sending.value = true
  setEmotion('thinking')
  try {
    const data = await chatWithAgent({
      message: DAILY_BRIEF_PROMPT,
      elderId: elderId.value,
      sessionId: sessionId.value || null,
      page: route.path,
      pageTitle: route.meta?.title || '',
      pageContext: buildPageContext()
    })
    if (data.sessionId) rememberSession(data.sessionId)
    if (Array.isArray(data.suggestions) && data.suggestions.length) {
      backendSuggestions.value = data.suggestions
    }
    const reply = pushAgent({
      text: data.reply || '今天暂时没有需要特别关注的事项。',
      provider: data.provider || '每日播报',
      proactive: true,
      facts: [
        { label: '播报时间', value: formatNow() },
        { label: '关注老人', value: elderName.value }
      ]
    })
    if (!open.value) unread.value = true
    const mood = inferEmotion(reply.text)
    if (!mood) setEmotion('happy', 2600)
    speak(reply.text, { force: true, message: reply })
  } catch {
    pushAgent({
      text: '今天的播报没取到，请稍后再试。',
      provider: '连接异常',
      proactive: true
    })
    setEmotion('alert', 3000)
    if (!open.value) unread.value = true
  } finally {
    sending.value = false
  }
}

function broadcastNow() {
  if (sending.value) return
  markDailyBriefDone()
  runDailyBrief(true)
}

/** 到点且当天未播过才播；先落标记再发请求，避免轮询重复触发 */
function checkDailyBrief() {
  // 正在问答、正在收音或正在说话时都不抢麦，等下一轮 30 秒再补
  if (!dailyBriefEnabled.value || sending.value || listening.value || robotSpeaking.value) return
  const now = new Date()
  const current = `${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}`
  if (current < DAILY_BRIEF_TIME) return
  if (getRobotItem(`${STORAGE_PREFIX}_daily_brief_day`, '') === todayKey()) return
  markDailyBriefDone()
  runDailyBrief()
}

function toggleDailyBrief(event) {
  dailyBriefEnabled.value = event?.target ? event.target.checked : !dailyBriefEnabled.value
  setRobotItem(`${STORAGE_PREFIX}_daily_brief`, dailyBriefEnabled.value ? '1' : '0')
  if (dailyBriefEnabled.value) checkDailyBrief()
}

// ------------------------------------------------------------------
// 语音输入与朗读
// ------------------------------------------------------------------

// ------------------------------------------------------------------
// 全局语音唤醒：任何家庭端页面、面板收起时都能喊「小犀」
// ------------------------------------------------------------------

/** 复用同一个 AudioContext：反复新建会耗浏览器句柄，且首次创建有延迟 */
function ensureWakeAudio() {
  if (typeof window === 'undefined') return null
  const Ctx = window.AudioContext || window.webkitAudioContext
  if (!Ctx) return null
  try {
    if (!wakeAudioCtx) wakeAudioCtx = new Ctx()
    if (wakeAudioCtx.state === 'suspended') wakeAudioCtx.resume?.()
  } catch {
    return null
  }
  return wakeAudioCtx
}

/** 唤醒提示音：两声上行短音，轻但不含糊，让用户确认「喊中了」 */
function playWakeCue() {
  const ctx = ensureWakeAudio()
  if (!ctx) return
  try {
    const now = ctx.currentTime
    ;[880, 1320].forEach((freq, index) => {
      const osc = ctx.createOscillator()
      const gain = ctx.createGain()
      osc.type = 'sine'
      osc.frequency.value = freq
      const start = now + index * 0.09
      gain.gain.setValueAtTime(0.0001, start)
      gain.gain.exponentialRampToValueAtTime(0.12, start + 0.02)
      gain.gain.exponentialRampToValueAtTime(0.0001, start + 0.14)
      osc.connect(gain)
      gain.connect(ctx.destination)
      osc.start(start)
      osc.stop(start + 0.16)
    })
  } catch {
    // 音频设备不可用时静默，不影响唤醒本身
  }
}

/** 点亮悬浮球 1.2 秒：配提示音形成视听双反馈 */
function flashWakeCue() {
  wakeCueActive.value = true
  if (wakeCueTimer) window.clearTimeout(wakeCueTimer)
  wakeCueTimer = window.setTimeout(() => {
    wakeCueActive.value = false
    wakeCueTimer = null
  }, 1200)
}

function wakeShouldRun() {
  if (!wakeEnabled.value || !voiceSupported || !visible.value) return false
  // 播报期间保留唤醒监听：用户喊一声就能打断（barge-in），不再被自己的声音挡在门外
  if (open.value || sending.value || voiceBusyElsewhere) return false
  if (typeof document === 'undefined') return false
  return document.visibilityState !== 'hidden'
}

function stopWakeListening() {
  wakeListening.value = false
  wakeGeneration += 1
  if (wakeRestartTimer) {
    window.clearTimeout(wakeRestartTimer)
    wakeRestartTimer = null
  }
  const rec = wakeRecognition
  wakeRecognition = null
  if (rec) {
    rec.onresult = null
    rec.onerror = null
    rec.onend = null
    try {
      rec.abort?.()
    } catch {
      // 已经结束的实例 abort 会抛错，忽略即可
    }
  }
}

/**
 * 唤醒命中后的分流：
 * 1. 「小犀，打开预警」→ 直接跳页，不绕大模型；
 * 2. 「小犀，帮我添加阿司匹林」→ 打开面板，把整句交给智能体执行；
 * 3. 只喊名字 → 打开面板并开始收音，等下一句。
 */
function handleWake(text) {
  // 播报中被喊停：先闭嘴再接管，避免自己的声音继续盖住用户
  if (robotSpeaking.value) interruptSpeech()
  lastInteractionAt = Date.now()
  wakeIdleBackoff = 400
  playWakeCue()
  flashWakeCue()
  stopWakeListening()
  const { rest } = extractAfterWake(text, personaWakeWords.value)
  const question = (rest || '').trim()
  if (question) {
    // 本地可执行动作优先：确认/取消待办、切换老人、页内动作，
    // 避免「查看漏服记录」被笼统的跳页命令抢走，也避免「确认」被当成提问发给模型
    const localAction = matchElderSwitch(question)
      || matchPageAction(question)
      || (pendingMessage.value && classifyVoiceReply(question))
    if (localAction) {
      open.value = true
      window.setTimeout(() => handleLocalCommand(question), 120)
      return
    }
    const command = matchVoiceCommand(question)
    if (command) {
      runVoiceCommand(command)
      return
    }
    open.value = true
    window.setTimeout(() => send(question), 140)
    return
  }
  open.value = true
  setEmotion('happy', 1800)
  // 面板正在展开，稍等一拍再收音，避免和面板动画、播报抢占
  window.setTimeout(() => {
    if (open.value && voiceSupported && !listening.value) startListening()
  }, 260)
}

function startWakeListening() {
  if (!wakeShouldRun() || wakeListening.value) return
  // 问答用的识别器先收起来，两个实例会抢麦克风
  if (recognition) {
    try {
      recognition.stop()
    } catch {
      // 未启动的实例 stop 可能抛错，忽略
    }
  }
  stopWakeListening()
  const myGen = ++wakeGeneration
  const rec = new recognitionCtor()
  wakeRecognition = rec
  rec.lang = (VOICE_MODES[voiceMode.value] || VOICE_MODES.auto).lang
  rec.continuous = true
  rec.interimResults = true
  rec.onresult = (event) => {
    let finalText = ''
    for (let index = event.resultIndex; index < event.results.length; index += 1) {
      const result = event.results[index]
      if (result.isFinal) finalText += result[0]?.transcript || ''
    }
    if (!finalText.trim()) return
    // 播报刚开始的一小段忽略唤醒：那多半是她自己的开场白被麦克风收回来了
    if (Date.now() < bargeGuardUntil) return
    // 只有句首出现唤醒词才算叫她，路过的人声不响应
    const { hit } = extractAfterWake(finalText.trim(), personaWakeWords.value)
    if (!hit) return
    handleWake(finalText.trim())
  }
  rec.onerror = (event) => {
    const error = event?.error || ''
    wakeListening.value = false
    if (error === 'not-allowed' || error === 'service-not-allowed') {
      // 多半是还没有用户手势：保持开关，等下一次点击页面再拉起
      wakeArmed = false
      registerWakeKick()
      return
    }
    if (error === 'no-speech' || error === 'aborted') return
  }
  rec.onend = () => {
    wakeListening.value = false
    if (myGen !== wakeGeneration || !wakeShouldRun()) return
    // 浏览器静默一段时间会自己断开，重新拉起才能一直等唤醒词。
    // 连续静默时逐步拉长间隔；长时间无交互再降频，避免在安静环境里一直空转占麦。
    const quiet = Date.now() - lastInteractionAt > WAKE_QUIET_MS
    const delay = quiet ? 3000 : wakeIdleBackoff
    wakeIdleBackoff = Math.min(Math.round(wakeIdleBackoff * 1.8), 2400)
    wakeRestartTimer = window.setTimeout(() => {
      wakeRestartTimer = null
      if (myGen === wakeGeneration && wakeShouldRun()) startWakeListening()
    }, delay)
  }
  try {
    rec.start()
    wakeListening.value = true
  } catch {
    wakeListening.value = false
  }
}

function scheduleWakeStart() {
  if (!wakeShouldRun() || wakeListening.value || wakeRestartTimer) return
  wakeRestartTimer = window.setTimeout(() => {
    wakeRestartTimer = null
    startWakeListening()
  }, 600)
}

/** 用户手势监听常驻：每次点击/按键都尝试恢复唤醒，浏览器要求手势时靠它兜底 */
function registerWakeKick() {
  if (wakeKickHandler) return
  wakeKickHandler = () => {
    wakeArmed = true
    lastInteractionAt = Date.now()
    wakeIdleBackoff = 400
    // 首次手势顺便解锁音频，唤醒提示音才发得出声
    ensureWakeAudio()
    startWakeListening()
  }
  document.addEventListener('pointerdown', wakeKickHandler, true)
  document.addEventListener('keydown', wakeKickHandler, true)
}

/** 首次手势后才允许开麦：先试一次，失败就等用户点击页面再拉起 */
function armWakeWord() {
  if (!wakeEnabled.value || !voiceSupported) return
  startWakeListening()
  registerWakeKick()
}

function toggleWakeWord(event) {
  wakeEnabled.value = event?.target ? event.target.checked : !wakeEnabled.value
  setRobotItem(`${STORAGE_PREFIX}_wake`, wakeEnabled.value ? '1' : '0')
  if (!wakeEnabled.value) {
    stopWakeListening()
    return
  }
  // 语音唤醒的预期就是「喊一声就能对话」：顺带打开朗读与连续对话，仍可单独关闭
  speakEnabled.value = true
  setRobotItem(`${STORAGE_PREFIX}_speak`, '1')
  continuousEnabled.value = true
  setRobotItem(`${STORAGE_PREFIX}_continuous`, '1')
  wakeArmed = true
  armWakeWord()
}

/** 页面内其它语音控件占用麦克风时让出，结束后再恢复唤醒监听 */
function onVoiceBusy(event) {
  voiceBusyElsewhere = Boolean(event?.detail?.busy)
  if (voiceBusyElsewhere) stopWakeListening()
  else scheduleWakeStart()
}

function toggleListen() {
  if (!recognitionCtor) return
  if (listening.value) {
    recognition?.stop()
    return
  }
  startListening()
}

// ------------------------------------------------------------------
// 按住说话：不支持 Web Speech API 的浏览器降级链路
// ------------------------------------------------------------------

function fallbackAvailable() {
  return Boolean(navigator?.mediaDevices?.getUserMedia)
}

async function startFallbackRecording(event) {
  if (voiceSupported || fallbackRecording.value || fallbackBusy.value) return
  if (!fallbackAvailable()) {
    pushAgent({
      text: '当前浏览器不支持语音录音，请换用 Chrome 或 Edge 再试。',
      provider: '本地规则引擎',
      actionable: true
    })
    return
  }
  try {
    event?.currentTarget?.setPointerCapture?.(event.pointerId)
  } catch {
    // 部分浏览器不支持指针捕获，松开时仍在按钮上即可
  }
  try {
    fallbackRecorder = await startRecording()
    fallbackStartedAt = Date.now()
    fallbackRecording.value = true
    setEmotion('thinking')
  } catch (error) {
    pushAgent({
      text: error?.message || '麦克风打开失败，请检查浏览器权限。',
      provider: '本地规则引擎',
      actionable: true
    })
  }
}

async function stopFallbackRecording() {
  if (!fallbackRecording.value || !fallbackRecorder) return
  fallbackRecording.value = false
  const duration = Date.now() - fallbackStartedAt
  fallbackBusy.value = true
  setEmotion('thinking')
  try {
    const blob = await fallbackRecorder.stop()
    fallbackRecorder = null
    if (duration < 500) {
      pushAgent({
        text: '说话时间太短，请按住按钮说完再松开。',
        provider: '本地规则引擎',
        actionable: true
      })
      return
    }
    const text = await recognizeSpeech(blob)
    if (!text) {
      pushAgent({ text: '没有听清，请再按住说一次。', provider: '本地规则引擎', actionable: true })
      return
    }
    setEmotion('happy', 1800)
    handleFallbackText(text)
  } catch (error) {
    pushAgent({
      text: error?.friendlyMessage || error?.message || '语音识别失败，请稍后重试。',
      provider: '本地规则引擎',
      degraded: true,
      actionable: true
    })
    setEmotion('alert', 3000)
  } finally {
    fallbackBusy.value = false
  }
}

function cancelFallbackRecording() {
  if (!fallbackRecording.value) return
  fallbackRecording.value = false
  try {
    fallbackRecorder?.cancel?.()
  } catch {
    // 已结束的录音 cancel 可能抛错，忽略
  }
  fallbackRecorder = null
  setEmotion('idle')
}

/** 按住说话是主动开口，不需要唤醒词：识别文本直接按指令分流 */
function handleFallbackText(rawText) {
  const text = String(rawText || '').trim()
  if (!text) return
  const { hit, rest } = extractAfterWake(text, personaWakeWords.value)
  const content = (hit && rest ? rest : text).trim()
  open.value = true
  if (!content) {
    pushAgent({ text: '我在，请说指令。', provider: '本地规则引擎', proactive: true })
    return
  }
  if (handleLocalCommand(content)) return
  const command = matchVoiceCommand(content)
  if (command) {
    runVoiceCommand(command)
    return
  }
  send(content)
}

/** 连续对话：一句答完自动重新收音；面板收起、手动关麦或正在生成时都不抢麦 */
function scheduleResumeListening() {
  cancelResumeListening()
  if (!voiceSupported || !autoListenEnabled() || !open.value) return
  resumeListenTimer = window.setTimeout(() => {
    resumeListenTimer = null
    if (!open.value || !autoListenEnabled() || sending.value || listening.value) return
    startListening()
  }, 700)
}

/** 老人模式下本身就是语音优先，视为开启连续对话 */
function autoListenEnabled() {
  return continuousEnabled.value || elderMode.value
}

function cancelResumeListening() {
  if (resumeListenTimer) {
    window.clearTimeout(resumeListenTimer)
    resumeListenTimer = null
  }
}

function toggleContinuous(event) {
  continuousEnabled.value = event?.target ? event.target.checked : !continuousEnabled.value
  setRobotItem(`${STORAGE_PREFIX}_continuous`, continuousEnabled.value ? '1' : '0')
  if (!continuousEnabled.value && !elderMode.value) cancelResumeListening()
}

function toggleLargeText(event) {
  largeText.value = event?.target ? event.target.checked : !largeText.value
  setRobotItem(`${STORAGE_PREFIX}_large`, largeText.value ? '1' : '0')
}

function changeAvatarStyle(event) {
  const value = event?.target?.value
  avatarStyle.value = ['real', 'cartoon', 'portrait'].includes(value) ? value : 'real'
  setRobotItem(`${STORAGE_PREFIX}_avatar_style_v2`, avatarStyle.value)
  // 形象尺寸变了，按新尺寸把人物收回屏幕内
  nextTick(() => onResize())
}

function toggleLipCloseup(event) {
  lipCloseupEnabled.value = event?.target ? event.target.checked : !lipCloseupEnabled.value
  setRobotItem(`${STORAGE_PREFIX}_lip_closeup`, lipCloseupEnabled.value ? '1' : '0')
}

/** 老人模式：一次把大字、朗读、连续对话都打开，减少长辈自己设置的成本 */
function toggleElderMode(event) {
  elderMode.value = event?.target ? event.target.checked : !elderMode.value
  setRobotItem(`${STORAGE_PREFIX}_elder_mode`, elderMode.value ? '1' : '0')
  if (elderMode.value) {
    largeText.value = true
    setRobotItem(`${STORAGE_PREFIX}_large`, '1')
    speakEnabled.value = true
    setRobotItem(`${STORAGE_PREFIX}_speak`, '1')
    continuousEnabled.value = true
    setRobotItem(`${STORAGE_PREFIX}_continuous`, '1')
  } else {
    cancelResumeListening()
  }
}

function changeVoiceMode(event) {
  const value = event?.target?.value
  voiceMode.value = VOICE_MODE_KEYS.includes(value) ? value : 'auto'
  setRobotItem(`${STORAGE_PREFIX}_voice_mode`, voiceMode.value)
  // 换了方言就清掉上一方言的具体音色，交给自动匹配
  selectedVoiceURI.value = ''
  setRobotItem(`${STORAGE_PREFIX}_voice_uri`, '')
  // 换音色后正在播的旧音色立即停掉，下一句才用新设置
  stopSpeaking()
}

/** 读取系统已安装的中文音色；Chrome 首次可能为空，voiceschanged 后会再补一次 */
function loadLocalVoices() {
  if (typeof window === 'undefined' || !window.speechSynthesis?.getVoices) return
  try {
    const list = loadVoices()
      .filter((voice) => /^(zh|yue)|chinese|中文|普通话|粤|香港|台湾/i.test(`${voice.lang} ${voice.name}`))
      .map((voice) => ({ uri: voice.voiceURI, name: voice.name, lang: voice.lang }))
    // 像真人的音色排前面（Natural / Neural / Google 优先），别让用户从「慧慧」开始试
    localVoices.value = sortVoices(list, { lang: 'zh-CN' })
  } catch {
    localVoices.value = []
  }
}

function changeLocalVoice(event) {
  selectedVoiceURI.value = event?.target?.value || ''
  setRobotItem(`${STORAGE_PREFIX}_voice_uri`, selectedVoiceURI.value)
  stopSpeaking()
  // 选完立刻读一句，用户不用先问一句才知道换没换成
  previewLocalVoice()
}

/** 音色试听：直接走本机语音，保证听到的就是刚选的那个音色 */
function previewLocalVoice() {
  if (typeof window === 'undefined' || !window.speechSynthesis) return
  const config = VOICE_MODES[voiceMode.value] || VOICE_MODES.auto
  const voice = pickBestVoice(loadVoices(), {
    lang: config.lang,
    match: voiceMode.value === 'auto' ? null : config.voice,
    preferredURI: selectedVoiceURI.value
  })
  window.speechSynthesis.cancel()
  const utterance = new SpeechSynthesisUtterance('您好，我是小犀，以后就用这个声音陪您聊天。')
  utterance.lang = config.lang
  utterance.rate = config.rate || 1.02
  if (voice) utterance.voice = voice
  let settled = false
  const done = () => {
    if (settled) return
    settled = true
    robotSpeaking.value = false
    stopLipSync()
  }
  utterance.onstart = () => {
    robotSpeaking.value = true
    // 试听与正式播报同语速，口型节奏才对得上
    simulateLipSync(utterance.text, { rate: utterance.rate })
  }
  utterance.onend = done
  utterance.onerror = done
  robotSpeaking.value = true
  window.speechSynthesis.speak(utterance)
}

function startListening() {
  // 打断：先让数字人闭嘴（含在途 TTS 请求），避免把喇叭里的声音又收进来
  interruptSpeech()
  recognition = new recognitionCtor()
  recognition.lang = (VOICE_MODES[voiceMode.value] || VOICE_MODES.auto).lang
  recognition.interimResults = true
  recognition.continuous = false
  const base = input.value.trim()
  // 识别器可能把同一句话分几次吐出（先给半句、再补后半句），
  // 只截「本次增量」会把前半句盖掉：一律先拼成整句，再在整句上找唤醒词
  let finalized = ''
  let autoSent = false
  let commandDone = false
  recognition.onresult = (event) => {
    let interim = ''
    for (let index = event.resultIndex; index < event.results.length; index++) {
      const chunk = event.results[index][0].transcript
      if (event.results[index].isFinal) finalized += chunk
      else interim += chunk
    }
    const full = finalized + interim
    // 只保留唤醒词之后的内容：「嗯、小犀，我妈妈今天吃药了吗」→「我妈妈今天吃药了吗」
    const { hit, rest, wakeOnly } = extractAfterWake(full, personaWakeWords.value)
    if (hit) {
      if (wakeOnly) {
        // 单喊一声只是叫她出来，别把「小犀」当成问题发出去
        open.value = true
        return
      }
      input.value = base ? `${base} ${rest}` : rest
    } else {
      input.value = base ? `${base} ${full}` : full
    }
    const spoken = (hit && rest ? rest : full).trim()
    // 语音直达：完整一句命中页面指令时直接跳页，不再走大模型
    if (finalized.trim() && !commandDone && spoken) {
      const command = matchVoiceCommand(spoken)
      if (command) {
        commandDone = true
        if (listening.value) recognition?.stop()
        runVoiceCommand(command)
        return
      }
    }
    // 连续对话：识别到完整一句就自动发送，不用再点一次麦克风
    if (!finalized.trim() || autoSent || !autoListenEnabled() || !open.value) return
    // 太短的碎片（环境噪声常被识别成一两个字）不自动发问，避免连续对话空转
    if (spoken.length < 2) return
    autoSent = true
    if (autoSendTimer) window.clearTimeout(autoSendTimer)
    autoSendTimer = window.setTimeout(() => {
      autoSendTimer = null
      if (listening.value) recognition?.stop()
      send(base ? `${base} ${spoken}` : spoken)
    }, 260)
  }
  recognition.onend = () => {
    listening.value = false
  }
  recognition.onerror = () => {
    listening.value = false
  }
  listening.value = true
  try {
    recognition.start()
  } catch {
    // 浏览器可能在没有用户手势时拒绝启动，别让异常冒到控制台
    listening.value = false
  }
}

function toggleSpeak() {
  speakEnabled.value = !speakEnabled.value
  setRobotItem(`${STORAGE_PREFIX}_speak`, speakEnabled.value ? '1' : '0')
  if (!speakEnabled.value) interruptSpeech()
}

/** 分句流水播报：第一句合成完就响，播放期间预取下一句 */
const ttsQueue = createSpeechQueue({
  synthesize: (sentence) => synthesizeSpeech(sentence.slice(0, 300)),
  // 每一句真正开播时重新上护盾：合成往返可能比 600ms 长，
  // 在 speak() 开头设的截止时间到这时早已过期，自己的声音会被当成唤醒词
  onSentence: () => {
    bargeGuardUntil = Date.now() + 1200
  }
})

/** 优先复用后端 TTS，失败或返回为空时降级浏览器语音合成 */
async function speak(text, options = {}) {
  if (!speakEnabled.value && !options.force && !elderMode.value) return
  const plain = toPlainText(text)
  if (!plain) return
  // 播报开头一小段不响应唤醒，避免把自己的声音当成用户插话
  bargeGuardUntil = Date.now() + 600
  // 播报前先收麦，避免把音箱里的答复当成用户说话
  if (recognition && listening.value) recognition.stop()
  stopSpeaking()
  // 记下这条答复：用户喊停时才说得清「哪一条被打断了」；
  // 重新完整播一遍后，旧的打断标记就失效
  const speakingOf = options.message || null
  speakingMessage = speakingOf
  if (speakingOf) speakingOf.interrupted = false
  // 除自动外全部走本机音色：方言与自选音色都由浏览器朗读；
  // 弱网/省流量下也直接本机朗读，别让老人对着「联网中」干等一次 TTS 往返
  if (voiceMode.value !== 'auto' || isWeakNetwork()) {
    browserSpeak(plain, speakingOf)
    return
  }
  // 每次播报分配序号：异步 TTS 返回时若已有更新的播报，直接丢弃旧音频
  const seq = ++speakSeq
  robotSpeaking.value = true
  let played = false
  try {
    played = await ttsQueue.enqueue(plain.slice(0, 300))
  } catch {
    played = false
  }
  // 已经换了新答复：旧队列的结果一概不用
  if (seq !== speakSeq) return
  // 队列已经把整段播完（或被打断），这里必须收口：
  // 少了这一行，云端音色正常播完时形象会一直停在「说话」，再也不回待机
  robotSpeaking.value = false
  speakingMessage = null
  if (!played) {
    // 首句就没音频（未开通云端 TTS 或全部失败），整体降级浏览器朗读
    browserSpeak(plain, speakingOf)
  } else {
    // 连续对话：这一轮答完，隔一小段自动重新收音
    scheduleResumeListening()
  }
}

/**
 * 浏览器音色兜底：按句串联播，避免 Chrome 把一条长答复在 15 秒处截断。
 * 每句单独接口型，也让「说到哪一句」和嘴对得上。
 */
function browserSpeak(text, message = null) {
  if (typeof window === 'undefined' || !window.speechSynthesis) return
  const sentences = splitSentences(text)
  if (!sentences.length) return
  window.speechSynthesis.cancel()
  const config = VOICE_MODES[voiceMode.value] || VOICE_MODES.auto
  // 手选音色优先；没选就按方言关键词过滤，再在候选里挑最像真人的那个
  const voice = pickBestVoice(loadVoices(), {
    lang: config.lang,
    match: voiceMode.value === 'auto' ? null : config.voice,
    preferredURI: selectedVoiceURI.value
  })
  speakingMessage = message
  robotSpeaking.value = true
  bargeGuardUntil = Date.now() + 800

  // 用 let 先声明再赋值：语音引擎不可用时 playBrowserSpeech 会同步回调，
  // 原来的 const 会在回调里触发「Cannot access 'chain' before initialization」
  let chain
  const speechRate = config.rate || 1.02
  chain = playBrowserSpeech(sentences, {
    gap: 150,
    // onend 丢失时按语速估算上限兜底，避免状态永久停在「说话中」
    timeoutFor(sentence) {
      return Math.max(4000, (sentence.length * 210) / Math.max(0.5, speechRate) + 2500)
    },
    build(sentence) {
      const utterance = new SpeechSynthesisUtterance(sentence)
      utterance.lang = config.lang
      utterance.rate = speechRate
      if (voice) utterance.voice = voice
      // 字符级对时：修正固定语速表与真实音色之间的累积漂移
      utterance.onboundary = (event) => {
        const index = Number(event?.charIndex)
        if (Number.isFinite(index)) realignLipSync(sentence, index)
      }
      return utterance
    },
    onStart(sentence) {
      if (browserChain !== chain) return
      // 开口这一刻再续一次护盾，避免起音被自家麦克风收成唤醒词
      bargeGuardUntil = Date.now() + 1000
      simulateLipSync(sentence, { rate: speechRate })
    },
    onAllDone() {
      if (browserChain !== chain) return
      browserChain = null
      speakingMessage = null
      robotSpeaking.value = false
      stopLipSync()
      scheduleResumeListening()
    }
  })
  browserChain = chain
}

function stopSpeaking() {
  // 序号自增使所有在途 TTS 请求失效，避免旧语音盖住新答复
  speakSeq++
  // 新的播报/操作开始，之前挂起的「自动收音」必须作废
  cancelResumeListening()
  // 队列自己管音频句柄：这里 stop 会连预取和在途合成一起作废
  ttsQueue.stop()
  // 浏览器朗读是按句接力的，停的时候连「下一句」的定时器一起清掉
  browserChain?.stop()
  browserChain = null
  if (typeof window !== 'undefined' && window.speechSynthesis) {
    window.speechSynthesis.cancel()
  }
  robotSpeaking.value = false
  speakingMessage = null
  stopLipSync()
}

/**
 * 用户主动打断（喊「小犀」、点开麦克风、关朗读）：
 * 先把正在播的那条答复标成「播报已打断」，再闭嘴。
 * 与 stopSpeaking 分开，是因为换音色、切老人、新播报顶掉旧播报都不算打断。
 */
function interruptSpeech() {
  if (robotSpeaking.value && speakingMessage) {
    speakingMessage.interrupted = true
  }
  stopSpeaking()
}

function toPlainText(text) {
  return String(text || '')
    .replace(/```[\s\S]*?```/g, ' ')
    .replace(/\[([^\]]+)\]\([^)]+\)/g, '$1')
    .replace(/[*#`>]/g, '')
    .replace(/\s+/g, ' ')
    .trim()
}

// ------------------------------------------------------------------
// 轻量 Markdown 渲染（先转义再加格式，避免注入）
// ------------------------------------------------------------------

function escapeHtml(text) {
  return String(text)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

function renderMarkdown(text) {
  // 先做手机号脱敏再转义，避免家庭成员手机号出现在对话气泡中
  let html = escapeHtml(maskPhone(text))
  html = html.replace(/```([\s\S]*?)```/g, (_, code) => `<pre class="md-code">${code.trim()}</pre>`)
  html = html.replace(/`([^`]+)`/g, '<code>$1</code>')
  html = html.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
  html = html.replace(/^### (.+)$/gm, '<span class="md-h">$1</span>')
  html = html.replace(/^## (.+)$/gm, '<span class="md-h">$1</span>')
  html = html.replace(/\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)/g, '<a href="$2" target="_blank" rel="noopener">$1</a>')
  html = html.replace(/^[-*] (.+)$/gm, '<span class="md-li">$1</span>')
  html = html.replace(/\n/g, '<br>')
  return html
}

// ------------------------------------------------------------------
// 情绪状态与拖拽
// ------------------------------------------------------------------

/**
 * 从答复内容判断情绪：紧急/风险转红，完成/稳定转笑。
 * 只做关键词兜底，真正的风险分级仍以后端为准。
 */
function inferEmotion(text) {
  const content = String(text || '')
  if (/SOS|呼救|跌倒|胸痛|呼吸困难|昏迷|出血|急救|120|高风险|严重漏服|紧急/.test(content)) {
    return 'alert'
  }
  if (/已完成|已处理|正常|稳定|安全|放心|没有异常|依从率.{0,6}(上升|提高)/.test(content)) {
    return 'happy'
  }
  return ''
}

function setEmotion(next, duration = 0) {
  if (idleTimer) {
    window.clearTimeout(idleTimer)
    idleTimer = null
  }
  if (alertTimer) {
    window.clearTimeout(alertTimer)
    alertTimer = null
  }
  emotion.value = next
  if (duration > 0) {
    const timer = window.setTimeout(() => {
      emotion.value = 'idle'
    }, duration)
    if (next === 'alert') alertTimer = timer
    else idleTimer = timer
  }
}

function onKeydown(event) {
  // Ctrl/Cmd+J 全局唤起：不管面板是否打开都能用
  if ((event.ctrlKey || event.metaKey) && (event.key === 'j' || event.key === 'J')) {
    event.preventDefault()
    open.value = !open.value
    if (open.value) nextTick(() => inputRef.value?.focus())
    return
  }
  if (event.key === 'Escape') {
    if (settingsOpen.value) {
      settingsOpen.value = false
      return
    }
    if (open.value) {
      open.value = false
      return
    }
    if (quickMenuOpen.value) quickMenuOpen.value = false
    return
  }
  if (!open.value) return
  // 焦点陷阱：Tab 只在面板内循环，避免焦点跑出弹层
  if (event.key !== 'Tab' || !panelRef.value) return
  const focusable = Array.from(panelRef.value.querySelectorAll(
    'button, [href], textarea, select, input, [tabindex]:not([tabindex="-1"])'
  )).filter((element) => !element.disabled && element.offsetParent !== null)
  if (!focusable.length) return
  const first = focusable[0]
  const last = focusable[focusable.length - 1]
  if (event.shiftKey && document.activeElement === first) {
    event.preventDefault()
    last.focus()
  } else if (!event.shiftKey && document.activeElement === last) {
    event.preventDefault()
    first.focus()
  }
}

/** 当前悬浮形象的尺寸：写实、卡通和小头像差很多，拖动边界不能写死 */
function fabSize() {
  const el = fabRef.value
  if (el?.offsetWidth && el?.offsetHeight) {
    return { width: el.offsetWidth, height: el.offsetHeight }
  }
  return { width: fabWidth.value, height: avatarHeight.value }
}

function onResize() {
  const nextWidth = window.innerWidth
  const nextHeight = window.innerHeight
  const changed = nextWidth !== viewportWidth.value || nextHeight !== viewportHeight.value
  viewportWidth.value = nextWidth
  viewportHeight.value = nextHeight
  const { width, height } = fabSize()
  pos.value = {
    right: clamp(pos.value.right, 8, Math.max(8, nextWidth - width - 8)),
    bottom: clamp(pos.value.bottom, 8, Math.max(8, nextHeight - height - 8))
  }
  if (!changed) return
  // 视口变化后旧偏移量不再适用，回到基准位重新避让，避免累积偏移把人物顶出屏幕
  autoLift.value = 0
  autoShift.value = 0
  scheduleAvoid(300)
}

/** 软键盘弹出/收起时只更新可视高度，不改变悬浮球位置，避免面板跳动 */
function onViewportResize() {
  const height = window.visualViewport?.height
  if (height) {
    viewportHeight.value = height
  }
}

function clamp(value, min, max) {
  return Math.min(Math.max(value, min), max)
}

const dragState = { active: false, moved: false, startX: 0, startY: 0, startRight: 0, startBottom: 0 }
const dragging = ref(false)
let suppressClick = false

function onPointerDown(event) {
  if (event.button !== undefined && event.button !== 0) return
  dragState.active = true
  dragState.moved = false
  dragState.startX = event.clientX
  dragState.startY = event.clientY
  dragState.startRight = pos.value.right
  dragState.startBottom = pos.value.bottom
  dragging.value = true
  event.currentTarget?.setPointerCapture?.(event.pointerId)
  // 长按 520ms 弹快捷指令；期间一旦拖动就取消
  if (longPressTimer) window.clearTimeout(longPressTimer)
  longPressTimer = window.setTimeout(() => {
    longPressTimer = null
    if (dragState.moved) return
    quickMenuOpen.value = true
    suppressClick = true
  }, 520)
}

function onPointerMove(event) {
  if (!dragState.active) return
  // 阻止拖拽时页面跟随滚动，聊天列表内部滚动不受影响
  if (event.cancelable) event.preventDefault()
  const dx = event.clientX - dragState.startX
  const dy = event.clientY - dragState.startY
  if (Math.abs(dx) > 4 || Math.abs(dy) > 4) {
    dragState.moved = true
    if (longPressTimer) {
      window.clearTimeout(longPressTimer)
      longPressTimer = null
    }
  }
  const { width, height } = fabSize()
  pos.value = {
    right: clamp(dragState.startRight - dx, 8, Math.max(8, viewportWidth.value - width - 8)),
    bottom: clamp(dragState.startBottom - dy, 8, Math.max(8, viewportHeight.value - height - 8))
  }
}

function onPointerUp(event) {
  if (!dragState.active) return
  dragState.active = false
  dragging.value = false
  if (longPressTimer) {
    window.clearTimeout(longPressTimer)
    longPressTimer = null
  }
  event.currentTarget?.releasePointerCapture?.(event.pointerId)
  if (dragState.moved) {
    // 靠近左右边缘时吸边，避免人物悬在内容中间挡字
    const { width } = fabSize()
    const maxRight = Math.max(8, viewportWidth.value - width - 8)
    if (pos.value.right <= 96) {
      pos.value = { ...pos.value, right: 8 }
    } else if (pos.value.right >= maxRight - 96) {
      pos.value = { ...pos.value, right: maxRight }
    }
    // 拖拽结束后浏览器仍会补发一次 click，这里标记后忽略，避免误开面板
    suppressClick = true
    setRobotItem(`${STORAGE_PREFIX}_pos`, pos.value)
    window.setTimeout(() => {
      suppressClick = false
    }, 0)
  }
}

/** 数字人整体占据的区域：本体 + 收起按钮 + 上方提示气泡/快捷指令，避免只躲球却让气泡压住按钮 */
function floatingRect() {
  const root = fabRef.value?.closest('.ai-robot')
  if (!root) return null
  const els = [
    fabRef.value,
    root.querySelector('.robot-mini'),
    root.querySelector('.page-hint'),
    root.querySelector('.dose-chip'),
    root.querySelector('.selection-chip'),
    root.querySelector('.quick-menu')
  ].filter(Boolean)
  let left = Infinity, top = Infinity, right = -Infinity, bottom = -Infinity
  for (const el of els) {
    const s = getComputedStyle(el)
    if (s.display === 'none' || s.visibility === 'hidden' || Number(s.opacity) === 0) continue
    const r = el.getBoundingClientRect()
    if (r.width < 2 || r.height < 2) continue
    left = Math.min(left, r.left)
    top = Math.min(top, r.top)
    right = Math.max(right, r.right)
    bottom = Math.max(bottom, r.bottom)
  }
  if (!Number.isFinite(left)) return null
  return { left, top, right, bottom, width: right - left, height: bottom - top }
}

/** 页面里所有可见的交互元素矩形，用于精确判断是否压住按钮（点采样会漏掉窄按钮） */
function pageInteractiveRects() {
  const rects = []
  for (const el of document.querySelectorAll('button, a, input, select, textarea, [role="button"], .sos-bar')) {
    if (el.closest('.ai-robot')) continue
    const s = getComputedStyle(el)
    if (s.display === 'none' || s.visibility === 'hidden' || Number(s.opacity) === 0) continue
    const r = el.getBoundingClientRect()
    if (r.width < 4 || r.height < 4) continue
    if (r.bottom <= 0 || r.top >= window.innerHeight || r.right <= 0 || r.left >= window.innerWidth) continue
    rects.push(r)
  }
  return rects
}

function intersectsAny(rect, rects) {
  for (const r of rects) {
    const w = Math.min(rect.right, r.right) - Math.max(rect.left, r.left)
    const h = Math.min(rect.bottom, r.bottom) - Math.max(rect.top, r.top)
    if (w > 6 && h > 6) return true
  }
  return false
}

/** 两块矩形重叠的较小边面积，用来度量压住按钮的程度 */
function overlapScore(rect, rects) {
  let score = 0
  for (const r of rects) {
    const w = Math.min(rect.right, r.right) - Math.max(rect.left, r.left)
    const h = Math.min(rect.bottom, r.bottom) - Math.max(rect.top, r.top)
    if (w > 6 && h > 6) score += w * h
  }
  return score
}

/**
 * 避让求解：按障碍物四边对齐生成候选位，位移代价始终相对「用户拖拽的基准位」计算。
 * 这样既能覆盖移动端按钮之间的窄空档（固定步长会跳过），
 * 又能在空档恢复后自动回到原位，不会停在某次弹窗期间的临时角落。
 */
function findFreePosition(rect) {
  const obstacles = pageInteractiveRects()
  // rect 是当前实际位置，加上已生效偏移量即得到基准位
  const base = {
    left: rect.left + autoShift.value,
    top: rect.top + autoLift.value,
    width: rect.width,
    height: rect.height
  }
  base.right = base.left + base.width
  base.bottom = base.top + base.height
  if (!intersectsAny(base, obstacles)) return { lift: 0, shift: 0, overlap: 0 }
  const leftLimit = Math.max(8, window.innerWidth - base.width - 8)
  const topLimit = Math.max(8, window.innerHeight - base.height - 8)
  const xs = new Set([clamp(base.left, 8, leftLimit)])
  const ys = new Set([clamp(base.top, 8, topLimit)])
  for (const o of obstacles) {
    xs.add(clamp(o.left - base.width - 8, 8, leftLimit))
    xs.add(clamp(o.right + 8, 8, leftLimit))
    ys.add(clamp(o.top - base.height - 8, 8, topLimit))
    ys.add(clamp(o.bottom + 8, 8, topLimit))
  }
  // 只允许向上/向左让位：基准位已贴边，再向下/向右会越出视口
  const maxShift = Math.max(0, base.left - 8)
  const maxLift = Math.max(0, base.top - 8)
  let best = null
  for (const left of xs) {
    for (const top of ys) {
      const shift = clamp(base.left - left, 0, maxShift)
      const lift = clamp(base.top - top, 0, maxLift)
      const achieved = {
        left: base.left - shift,
        top: base.top - lift,
        right: base.left - shift + base.width,
        bottom: base.top - lift + base.height
      }
      const score = overlapScore(achieved, obstacles)
      // 位移代价：优先少动，其次尽量少横向跨屏，避免人物在大屏上乱跳
      const cost = score * 10 + shift * 1.6 + lift
      if (!best || cost < best.cost) best = { cost, overlap: score, lift, shift }
    }
  }
  return best
}

/** 弹窗遮罩打开时整个页面都不可操作，此时不该为了躲按钮把人物推到角落 */
function modalOpen() {
  for (const el of document.querySelectorAll('.el-overlay, .el-dialog__wrapper')) {
    const s = getComputedStyle(el)
    if (s.display !== 'none' && s.visibility !== 'hidden' && Number(s.opacity) !== 0) return true
  }
  return false
}

function recalcAvoid() {
  if (open.value || dragging.value || !visible.value || sosDialogOpen.value) return
  // 遮罩打开期间页面不可操作，先不动；同时短周期重试，关闭后 400ms 内自动补算
  if (modalOpen()) {
    scheduleAvoid(400)
    return
  }
  const rect = floatingRect()
  if (!rect) return
  const found = findFreePosition(rect)
  if (!found) return
  // 气泡占住了唯一空位：先收起气泡，保证页面按钮优先可点
  if (found.overlap > 0 && !suppressHint.value && document.querySelector('.ai-robot .page-hint')) {
    suppressHint.value = true
    nextTick(() => recalcAvoid())
    return
  }
  autoLift.value = found.lift
  autoShift.value = found.shift
}

function scheduleAvoid(delay = 260) {
  if (avoidTimer) window.clearTimeout(avoidTimer)
  avoidTimer = window.setTimeout(() => {
    avoidTimer = null
    recalcAvoid()
  }, delay)
}

function onPageScroll() {
  scheduleAvoid(320)
}

function onFabClick() {
  if (suppressClick) {
    suppressClick = false
    return
  }
  // 快捷菜单开着时，点球先收起菜单，不直接开面板
  if (quickMenuOpen.value) {
    quickMenuOpen.value = false
    return
  }
  open.value = !open.value
  scheduleAvoid(open.value ? 0 : 300)
}
</script>

<template>
  <div
    v-if="robotVisible"
    class="ai-robot"
    :class="{ 'large-text': largeText, 'elder-mode': elderMode, 'style-full': avatarStyle !== 'portrait' }"
    :style="{
      right: `${pos.right + autoShift}px`,
      bottom: `${pos.bottom + autoLift}px`,
      '--robot-w': `${fabWidth}px`,
      '--robot-h': `${avatarHeight}px`
    }"
  >
    <transition name="robot-pop">
      <section
        v-if="open"
        ref="panelRef"
        class="robot-panel"
        :class="{ below: panelBelow, 'left-anchor': panelNearLeft, alert: emotion === 'alert' }"
        :style="panelStyle"
        role="dialog"
        aria-modal="true"
        aria-label="照护决策智能体"
      >
        <header class="robot-head">
          <div class="robot-avatar small">
            <img
              v-if="avatarStyle === 'real'"
              class="robot-head-real"
              :class="{ speaking: robotSpeaking }"
              :src="realHeadUrl"
              alt=""
            />
            <AgentAvatar
              v-else
              :size="34"
              :motion="false"
              :label="personaName"
              :mood="emotion"
              :state="sending ? 'thinking' : robotSpeaking ? 'speaking' : 'idle'"
            />
          </div>
          <div class="robot-title">
            <strong>{{ personaName }} · 照护决策智能体</strong>
            <label class="elder-switch">
              <span v-if="elderMode" class="elder-badge">老人模式</span>
              <span class="sr-only">选择要关注的老人</span>
              <select v-model.number="elderId" :disabled="!elders.length" @change="switchElder">
                <option v-for="elder in elders" :key="elder.id" :value="elder.id">
                  {{ elder.name }}
                </option>
                <option v-if="!elders.length" :value="null">未绑定老人</option>
              </select>
            </label>
          </div>
          <div class="head-actions">
            <button
              type="button"
              class="head-btn"
              :disabled="scanning"
              :aria-label="scanning ? '巡检中' : '一键巡检'"
              @click="runScan"
            >
              {{ scanning ? '巡检中' : '巡检' }}
            </button>
            <button
              type="button"
              class="head-btn"
              :aria-pressed="speakEnabled"
              :aria-label="speakEnabled ? '关闭语音朗读' : '开启语音朗读'"
              @click="toggleSpeak"
            >
              {{ speakEnabled ? '静音' : '朗读' }}
            </button>
            <button
              type="button"
              class="head-btn gear"
              :class="{ on: settingsOpen }"
              :aria-pressed="settingsOpen"
              aria-label="语音与显示设置"
              title="语音与显示设置"
              @click="settingsOpen = !settingsOpen"
            >
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <circle cx="12" cy="12" r="3.2" fill="none" stroke="currentColor" stroke-width="1.8" />
                <path
                  d="M12 3.2v2.1M12 18.7v2.1M4.8 12H2.7M21.3 12h-2.1M6.9 6.9 5.4 5.4M18.6 18.6l-1.5-1.5M17.1 6.9l1.5-1.5M5.4 18.6l1.5-1.5"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="1.8"
                  stroke-linecap="round"
                />
              </svg>
            </button>
            <button type="button" class="robot-close" aria-label="收起助手" @click="open = false">×</button>
          </div>
        </header>

        <!-- 面板内口型画中画：对话过程中也能看到嘴型 -->
        <RealTalkingHead
          v-if="avatarStyle === 'real' && lipCloseupEnabled && robotSpeaking && !settingsOpen"
          class="panel-facecam"
          :size="96"
          :speaking="robotSpeaking"
        />

        <!-- 语音与显示设置：连续对话、每日播报、大字与音色 -->
        <div v-if="settingsOpen" class="robot-settings" role="group" aria-label="数字人设置">
          <label class="setting-row">
            <span>老人模式<small>大字 + 语音优先 + 连续对话，适合长辈自己用</small></span>
            <input type="checkbox" :checked="elderMode" @change="toggleElderMode" />
          </label>
          <label class="setting-row">
            <span>数字人形象<small>写实立绘、卡通全身或小头像</small></span>
            <select :value="avatarStyle" @change="changeAvatarStyle">
              <option value="real">写实全身</option>
              <option value="cartoon">卡通全身</option>
              <option value="portrait">小头像</option>
            </select>
          </label>
          <label v-if="avatarStyle === 'real'" class="setting-row">
            <span>口型同步特写<small>说话时在旁边放大显示写实口型</small></span>
            <input type="checkbox" :checked="lipCloseupEnabled" @change="toggleLipCloseup" />
          </label>
          <label class="setting-row">
            <span>语音唤醒<small>任何页面喊「小犀」即可唤醒，直接说要办的事</small></span>
            <input type="checkbox" :checked="wakeEnabled" @change="toggleWakeWord" />
          </label>
          <label class="setting-row">
            <span>连续对话<small>答完自动继续听，不用再按麦克风</small></span>
            <input type="checkbox" :checked="continuousEnabled" @change="toggleContinuous" />
          </label>
          <label class="setting-row">
            <span>每日播报<small>每天 {{ DAILY_BRIEF_TIME }} 语音播报今日三件事</small></span>
            <input type="checkbox" :checked="dailyBriefEnabled" @change="toggleDailyBrief" />
          </label>
          <label class="setting-row">
            <span>大字模式<small>放大对话文字，老人也看得清</small></span>
            <input type="checkbox" :checked="largeText" @change="toggleLargeText" />
          </label>
          <label class="setting-row">
            <span>朗读音色<small>优先云端音色；用不了时自动挑最像真人的本机音色</small></span>
            <select :value="voiceMode" @change="changeVoiceMode">
              <option value="auto">自动</option>
              <option value="mandarin">普通话</option>
              <option value="cantonese">粤语</option>
              <option value="sichuan">四川话</option>
              <option value="minnan">闽南话</option>
            </select>
          </label>
          <label v-if="localVoices.length" class="setting-row">
            <span>本机音色<small>带 Natural / Neural 的最像真人；想更自然建议用 Edge 打开</small></span>
            <select :value="selectedVoiceURI" @change="changeLocalVoice">
              <option value="">自动匹配</option>
              <option v-for="voice in localVoiceOptions" :key="voice.uri" :value="voice.uri">
                {{ voice.name }}
              </option>
            </select>
          </label>
          <button type="button" class="setting-broadcast" :disabled="sending" @click="broadcastNow">
            {{ sending ? '播报中…' : '立即播报今日三件事' }}
          </button>
          <p class="setting-note">语音直达：说「打开预警」「看看周报」，可直接跳到对应页面；说「帮我添加阿司匹林」等写操作会先给出待确认卡片。</p>
        </div>

        <div ref="listRef" class="robot-body" aria-live="polite">
          <p v-if="hasHiddenMessages" class="history-hint">仅展示最近 {{ MAX_RENDER }} 条消息</p>
          <div
            v-for="message in renderMessages"
            :key="message.id"
            class="msg"
            :class="[message.role, { proactive: message.proactive }]"
          >
            <div class="msg-avatar">{{ message.role === 'agent' ? personaInitial : '我' }}</div>
            <div class="bubble">
              <div
                v-if="message.role === 'agent'"
                class="md"
                v-html="renderMarkdown(message.text)"
              ></div>
              <p v-else>{{ maskPhone(message.text) }}</p>

              <!-- 用户中途喊停：明确标出来，避免误以为已经听完 -->
              <p v-if="message.interrupted" class="msg-interrupted">
                <span>播报已打断，没听完</span>
                <button type="button" @click="resumeSpeak(message)">继续朗读</button>
              </p>

              <div v-if="message.facts?.length" class="msg-facts">
                <div v-for="fact in message.facts" :key="fact.label" class="fact">
                  <span>{{ fact.label }}</span>
                  <b :class="fact.tone">{{ maskPhone(fact.value) }}</b>
                </div>
              </div>

              <!-- 用药类提问附在服关系图，窄面板里也能点节点看详情 -->
              <AgentGraphMini v-if="message.graph" :graph="message.graph" />

              <!-- 应用调取：本轮查过的模块给一排可点入口 -->
              <div v-if="message.quickLinks?.length" class="msg-links">
                <button
                  v-for="link in message.quickLinks"
                  :key="link.path"
                  type="button"
                  class="msg-link"
                  :title="link.description"
                  @click="openQuickLink(link)"
                >
                  {{ link.label }}
                  <span aria-hidden="true">→</span>
                </button>
              </div>

              <!-- 转人工：答不上来或紧急场景，给社区与家属各一个出口 -->
              <div
                v-if="message.escalation?.actions?.length && !message.escalationDone"
                class="msg-escalation"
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

              <div v-if="message.steps?.length && !elderMode" class="msg-steps">
                <span v-for="(step, index) in message.steps" :key="index">{{ stepLabel(step) }}</span>
              </div>

              <div v-if="message.pendingAction" class="msg-confirm">
                <p>检测到需要您确认的操作，是否现在执行？</p>
                <div class="confirm-actions">
                  <button type="button" class="confirm-btn" :disabled="sending" @click="confirmAction(message)">
                    {{ message.pendingAction.tool === 'workorder.create' ? '确认转社区工单' : '确认执行' }}
                  </button>
                  <button type="button" class="cancel-btn" :disabled="sending" @click="dismissAction(message)">
                    暂不处理
                  </button>
                </div>
              </div>

              <div v-if="message.actionable && !elderMode" class="msg-actions">
                <button type="button" :aria-label="copiedId === message.id ? '已复制' : '复制回答'" @click="copyMessage(message)">
                  {{ copiedId === message.id ? '已复制' : '复制' }}
                </button>
                <button
                  type="button"
                  :class="{ on: message.feedback === 'up' }"
                  aria-label="回答有帮助"
                  @click="setFeedback(message, 'up')"
                >
                  有帮助
                </button>
                <button
                  type="button"
                  :class="{ on: message.feedback === 'down' }"
                  aria-label="回答需要改进"
                  @click="setFeedback(message, 'down')"
                >
                  需改进
                </button>
                <button type="button" aria-label="重新生成回答" @click="regenerate(message)">重新生成</button>
              </div>

              <span v-if="message.provider && !elderMode" class="msg-meta">
                来源：{{ message.provider }}
                <template v-if="message.localMode"> · 本地模式</template>
                <template v-if="message.degraded"> · 已降级</template>
                · {{ formatTime(message.at) }}
              </span>
            </div>
          </div>

          <div v-if="sending" class="msg agent">
            <div class="msg-avatar">{{ personaInitial }}</div>
            <div class="bubble typing">
              <span></span><span></span><span></span>
              <em>{{ retrying ? '网络波动，正在重试…' : '正在思考' }}</em>
            </div>
          </div>
        </div>

        <div v-if="quickQuestions.length" class="robot-quick">
          <button v-for="question in quickQuestions" :key="question" type="button" @click="send(question)">
            {{ question }}
          </button>
        </div>

        <form class="robot-composer" @submit.prevent="send()">
          <button
            v-if="voiceSupported"
            type="button"
            class="mic-btn"
            :class="{ listening }"
            :aria-label="listening ? '正在聆听，点击停止' : '语音输入'"
            @click="toggleListen"
          >
            <svg viewBox="0 0 24 24" aria-hidden="true">
              <rect x="9" y="3" width="6" height="11" rx="3" />
              <path d="M5 11a7 7 0 0 0 14 0" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" />
              <line x1="12" y1="18" x2="12" y2="21" stroke="currentColor" stroke-width="2" stroke-linecap="round" />
            </svg>
          </button>
          <!-- 不支持 Web Speech API 的浏览器：按住说话录音，松手上传后端识别 -->
          <button
            v-else
            type="button"
            class="mic-btn hold-btn"
            :class="{ listening: fallbackRecording }"
            :disabled="fallbackBusy || sending"
            :aria-label="fallbackBusy ? '正在识别录音' : (fallbackRecording ? '正在录音，松开识别' : '按住说话')"
            :title="fallbackRecording ? '松开结束并识别' : '按住说话，松手识别'"
            @pointerdown.prevent="startFallbackRecording"
            @pointerup.prevent="stopFallbackRecording"
            @pointercancel.prevent="cancelFallbackRecording"
          >
            <svg viewBox="0 0 24 24" aria-hidden="true">
              <rect x="9" y="3" width="6" height="11" rx="3" />
              <path d="M5 11a7 7 0 0 0 14 0" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" />
              <line x1="12" y1="18" x2="12" y2="21" stroke="currentColor" stroke-width="2" stroke-linecap="round" />
            </svg>
          </button>
          <!-- 图片/截图提问：文件选择或直接 Ctrl+V 粘贴截图 -->
          <button
            v-if="!elderMode"
            type="button"
            class="image-btn"
            :disabled="recognizing || sending"
            :aria-label="recognizing ? '正在识别图片' : '图片提问'"
            :title="recognizing ? '正在识别图片' : '上传报告截图或药盒照片'"
            @click="pickImage"
          >
            {{ recognizing ? '识别中' : '图片' }}
          </button>
          <input
            ref="imageInputRef"
            type="file"
            class="file-input"
            accept="image/*"
            @change="handleImage"
          />
          <textarea
            ref="inputRef"
            v-model="input"
            rows="1"
            maxlength="300"
            :placeholder="listening ? '正在聆听，请说话…' : fallbackRecording ? '正在录音，松开识别…' : !voiceSupported ? '按住左侧麦克风说话，或直接输入…' : elderMode ? '直接说话，或点麦克风' : '问问用药、风险或社区情况…'"
            aria-label="向 照护决策智能体提问"
            @keydown.enter.exact.prevent="send()"
            @paste="onPasteImage"
          ></textarea>
          <button type="submit" :disabled="!input.trim() || sending">
            {{ sending ? '思考中' : '发送' }}
          </button>
        </form>
        <p class="robot-tip">
          AI 建议仅供参考，紧急情况请直接拨打 120 或使用 SOS 呼救
          <button type="button" class="clear-btn" @click="clearHistory">清空对话</button>
        </p>
      </section>
    </transition>

    <!-- 下次用药：球形态显示倒计时，点一下直接问下一次用药 -->
    <button
      v-if="nextDoseText && !open && !hint && !selectedText && !quickMenuOpen"
      type="button"
      class="dose-chip"
      :class="{ soon: nextDoseSoon }"
      @click="openDoseQuestion"
    >
      <span class="dose-dot" aria-hidden="true"></span>
      {{ nextDoseText }}
    </button>

    <!-- 页面主动提示：只在球形态出现，点开面板后让位给对话 -->
    <div
      v-if="hint && !suppressHint && !open && !selectedText && !quickMenuOpen"
      class="page-hint"
      role="status"
    >{{ hint }}</div>

    <!-- 划词提问：选中页面文字后浮出入口 -->
    <button v-if="selectedText && !open" type="button" class="selection-chip" @click="askSelection">
      问小犀：{{ selectedText.slice(0, 14) }}{{ selectedText.length > 14 ? '…' : '' }}
    </button>

    <!-- 长按快捷指令：常用动作一步直达 -->
    <div v-if="quickMenuOpen && !open" class="quick-menu" role="menu" aria-label="快捷指令">
      <button
        v-for="action in QUICK_ACTIONS"
        :key="action.label"
        type="button"
        role="menuitem"
        @click="runQuickAction(action)"
      >
        {{ action.label }}
      </button>
    </div>

    <button
      type="button"
      class="robot-mini"
      title="收起数字人（右下角可恢复）"
      aria-label="收起数字人"
      @click.stop="setRobotHidden(true)"
    >
      ×
    </button>

    <button
      ref="fabRef"
      type="button"
      class="robot-fab"
      :class="[
        `emotion-${emotion}`,
        `state-${fabAvatarState}`,
        {
          active: open,
          dragging,
          'wake-hit': wakeCueActive,
          'style-full': avatarStyle !== 'portrait',
          'style-real': avatarStyle === 'real'
        }
      ]"
      :aria-label="open ? '收起 照护决策智能体' : (wakeCueActive ? '已唤醒，请说指令' : (wakeListening ? '语音唤醒监听中，喊小犀即可打开 照护决策智能体' : '打开 照护决策智能体'))"
      :title="wakeListening ? '喊「小犀」即可唤醒' : ''"
      :aria-expanded="open"
      @pointerdown="onPointerDown"
      @pointermove="onPointerMove"
      @pointerup="onPointerUp"
      @pointercancel="onPointerUp"
      @click="onFabClick"
    >
      <span class="robot-halo"></span>
      <span v-if="wakeCueActive" class="wake-tip" aria-hidden="true">我在</span>
      <img
        v-if="avatarStyle === 'real'"
        class="robot-real"
        :class="{ 'is-speaking': fabAvatarState === 'speaking', 'is-thinking': fabAvatarState === 'thinking' }"
        :src="realAvatarUrl"
        alt=""
        draggable="false"
      />
      <AgentAvatar
        v-else-if="avatarStyle === 'cartoon'"
        class="robot-avatar-full"
        :state="fabAvatarState"
        :size="200"
        variant="full"
        :label="personaName"
        :mood="emotion"
      />
      <AgentAvatar
        v-else
        class="robot-avatar"
        :state="fabAvatarState"
        :size="46"
        variant="portrait"
        :label="personaName"
        :mood="emotion"
      />
      <span
        v-if="!open && (pendingAlertCount > 0 || unread)"
        class="unread-dot"
        :class="{ count: pendingAlertCount > 0 }"
      >{{ pendingAlertCount > 0 ? (pendingAlertCount > 9 ? '9+' : pendingAlertCount) : '' }}</span>
    </button>

    <!-- 写实口型特写：全身立绘的脸太小，说话时在旁边放大一张，跟真实 TTS 音量同步 -->
    <RealTalkingHead
      v-if="avatarStyle === 'real' && lipCloseupEnabled && robotSpeaking && !open"
      class="robot-facecam"
      :class="{ 'near-left': panelNearLeft }"
      :size="facecamSize"
      :speaking="robotSpeaking"
    />
  </div>

  <button
    v-if="restoreVisible"
    type="button"
    class="robot-restore"
    title="重新显示数字人"
    @click="setRobotHidden(false)"
  >
    数字人
  </button>
</template>

<style scoped>
.ai-robot {
  position: fixed;
  right: 26px;
  /* 避开右下角的演示引导按钮，两者竖向排列 */
  bottom: 150px;
  /* 低于 Element Plus 弹窗遮罩（2000 起递增）：弹窗/SOS 强提醒打开时数字人不应压住操作按钮 */
  z-index: 1900;
}

.robot-fab {
  position: relative;
  width: 66px;
  height: 66px;
  border: none;
  border-radius: 24px;
  background: linear-gradient(145deg, #f3fbf5, #d7efdf);
  box-shadow: 0 14px 30px rgba(47, 107, 71, 0.28);
  cursor: grab;
  transition: transform 0.25s ease, box-shadow 0.25s ease, background 0.25s ease;
  display: grid;
  place-items: center;
  touch-action: none;
}

.robot-fab:hover {
  transform: translateY(-4px) scale(1.03);
  box-shadow: 0 18px 36px rgba(47, 107, 71, 0.34);
}

/* 收起按钮：只在悬浮态露出，避免长期遮挡页面右侧操作 */
.robot-mini {
  position: absolute;
  top: -7px;
  right: -7px;
  z-index: 3;
  width: 22px;
  height: 22px;
  display: grid;
  place-items: center;
  padding: 0;
  font-size: 14px;
  line-height: 1;
  color: #475569;
  background: rgba(255, 255, 255, 0.94);
  border: 1px solid rgba(15, 23, 42, 0.12);
  border-radius: 50%;
  cursor: pointer;
  opacity: 0;
  transition: opacity 0.2s ease;
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.16);
}

.ai-robot:hover .robot-mini,
.robot-mini:focus-visible {
  opacity: 1;
}

/* 收起后的恢复入口：贴在原位置，不占内容区 */
.robot-restore {
  position: fixed;
  right: 18px;
  bottom: 150px;
  z-index: 1900;
  padding: 8px 12px;
  font-family: inherit;
  font-size: 12px;
  color: #0f766e;
  background: rgba(255, 253, 248, 0.94);
  border: 1px solid rgba(15, 118, 110, 0.25);
  border-radius: 999px;
  cursor: pointer;
  box-shadow: 0 8px 20px -10px rgba(15, 23, 42, 0.4);
}

.robot-restore:hover {
  border-color: #0f766e;
}

.robot-fab.active {
  transform: scale(0.94);
}

.robot-fab.dragging {
  cursor: grabbing;
  transition: none;
}

/* 告警时整体转红，思考时柔和高亮 */
.robot-fab.emotion-alert {
  background: linear-gradient(145deg, #fff1f2, #fecdd3);
  box-shadow: 0 14px 30px rgba(185, 28, 28, 0.3);
}

.robot-fab.emotion-thinking {
  background: linear-gradient(145deg, #f2fbf6, #cdeedd);
}

.robot-fab.emotion-happy {
  background: linear-gradient(145deg, #f4fdf7, #dcf6e4);
}

/* 唤醒命中：外圈点亮一下，配合提示音让用户知道「她听到了」 */
.robot-fab.wake-hit {
  box-shadow: 0 0 0 3px rgba(16, 185, 129, 0.35), 0 16px 34px rgba(47, 107, 71, 0.36);
}

.robot-fab.style-full.wake-hit {
  box-shadow: none;
}

.robot-fab.wake-hit .robot-halo {
  border-color: rgba(16, 185, 129, 0.92);
  animation-duration: 0.8s;
}

.wake-tip {
  position: absolute;
  top: -8px;
  left: 50%;
  transform: translate(-50%, -100%);
  z-index: 4;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
  line-height: 1.5;
  white-space: nowrap;
  color: #ffffff;
  background: #0f766e;
  box-shadow: 0 6px 16px rgba(15, 118, 110, 0.35);
  pointer-events: none;
  animation: wake-tip-in 0.18s ease;
}

@keyframes wake-tip-in {
  from {
    opacity: 0;
    transform: translate(-50%, -80%);
  }
  to {
    opacity: 1;
    transform: translate(-50%, -100%);
  }
}

.robot-halo {
  position: absolute;
  inset: -7px;
  border-radius: 30px;
  border: 1px solid rgba(143, 214, 111, 0.55);
  animation: halo 2.6s ease-out infinite;
}

.robot-fab.emotion-alert .robot-halo {
  border-color: rgba(239, 68, 68, 0.6);
  animation-duration: 1.2s;
}

/* 悬浮球里直接放数字人头像：和面板头部是同一个形象，说话时口型同步 */
.robot-avatar {
  position: relative;
  z-index: 1;
  animation: float 3.4s ease-in-out infinite;
}

/* 全身数字人：去掉卡片底座，像角色一样站在页面角落 */
.robot-fab.style-full {
  width: 120px;
  height: 208px;
  border-radius: 0;
  background: transparent;
  box-shadow: none;
  overflow: visible;
}

.robot-fab.style-full:hover {
  transform: translateY(-4px);
  box-shadow: none;
}

.robot-fab.style-full.active {
  transform: scale(0.96);
}

/* 写实全身：人物更修长，容器也更高 */
.robot-fab.style-real {
  width: 100px;
  height: 288px;
}

.robot-real {
  width: auto;
  height: 100%;
  max-width: 100%;
  object-fit: contain;
  object-position: bottom center;
  pointer-events: none;
  user-select: none;
  -webkit-user-drag: none;
  filter: drop-shadow(0 0 1px rgba(22, 58, 39, 0.28))
    drop-shadow(0 12px 18px rgba(22, 58, 39, 0.22));
}

.robot-real.is-speaking {
  animation: real-talk 1.3s ease-in-out infinite;
}

.robot-real.is-thinking {
  opacity: 0.96;
}

/* 写实口型特写：默认在人物左侧，人物靠近左侧时翻到右侧 */
.robot-facecam {
  position: absolute;
  right: calc(100% + 10px);
  top: 18px;
  z-index: 3;
  pointer-events: none;
  animation: facecam-in 0.2s ease;
}

.robot-facecam.near-left {
  right: auto;
  left: calc(100% + 10px);
}

/* 面板内的口型画中画：固定在对话区右上角，不挡输入框；层级低于头部按钮 */
.panel-facecam {
  position: absolute;
  top: 64px;
  right: 14px;
  z-index: 2;
  pointer-events: none;
  animation: facecam-in 0.2s ease;
}

.robot-fab.style-full .robot-halo {
  inset: auto auto -6px 50%;
  width: 86px;
  height: 18px;
  border: none;
  border-radius: 50%;
  background: radial-gradient(ellipse at center, rgba(47, 107, 71, 0.22), rgba(47, 107, 71, 0) 70%);
  transform: translateX(-50%);
  animation: full-halo 3.2s ease-in-out infinite;
}

.robot-fab.style-full.emotion-alert .robot-halo {
  background: radial-gradient(ellipse at center, rgba(239, 68, 68, 0.3), rgba(239, 68, 68, 0) 70%);
  animation-duration: 1.6s;
}

/* 全身形象的收音/思考状态用地光颜色区分，不改人物本身 */
.robot-fab.style-full.state-listening .robot-halo {
  background: radial-gradient(ellipse at center, rgba(59, 130, 246, 0.26), rgba(59, 130, 246, 0) 70%);
  animation-duration: 1.8s;
}

.robot-fab.style-full.state-thinking .robot-halo {
  background: radial-gradient(ellipse at center, rgba(234, 179, 8, 0.26), rgba(234, 179, 8, 0) 70%);
}

.robot-fab.style-full .unread-dot {
  top: 24px;
  right: 4px;
}

.robot-avatar-full {
  width: 114px;
  height: 200px;
  filter: drop-shadow(0 12px 16px rgba(22, 58, 39, 0.2));
  transform-origin: 50% 100%;
  animation: avatar-rise 0.55s cubic-bezier(0.22, 1, 0.36, 1);
}

.robot-avatar-full svg {
  width: 100%;
  height: 100%;
}

.unread-dot {
  position: absolute;
  top: 8px;
  right: 8px;
  width: 11px;
  height: 11px;
  border-radius: 50%;
  background: #ef4444;
  border: 2px solid #fff;
}

/* 有待处理预警时用数字角标，比一个红点更能说明「有几件事」 */
.unread-dot.count {
  top: 4px;
  right: 4px;
  width: auto;
  min-width: 18px;
  height: 18px;
  padding: 0 4px;
  border-radius: 9px;
  display: grid;
  place-items: center;
  font-size: 10px;
  font-weight: 700;
  line-height: 1;
  color: #fff;
}

/* 球旁主动提示 / 划词入口 / 快捷指令共用一个锚点，互斥出现 */
.page-hint,
.selection-chip,
.quick-menu,
.dose-chip {
  position: absolute;
  right: 0;
  /* 统一放到人物上方：全身立绘高 188/288px，原来固定 78px 会落在身体内部 */
  bottom: calc(100% + 10px);
  z-index: 2;
  /* 绝对定位 + right:0 时宽度会被 66px 的父容器限制，显式用内容宽度向左展开 */
  width: max-content;
  max-width: min(260px, calc(100vw - 24px));
}

/* 横屏/矮视口上方没有空间，气泡改到人物左侧，底边对齐 */
@media (max-height: 560px) {
  .page-hint,
  .selection-chip,
  .quick-menu,
  .dose-chip {
    bottom: 0;
    right: calc(100% + 10px);
  }

  .page-hint::after {
    display: none;
  }
}

.dose-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 12px;
  border: 1px solid #d9ebdf;
  border-radius: 12px;
  background: #fff;
  box-shadow: 0 10px 24px rgba(22, 58, 39, 0.14);
  font-size: 12px;
  line-height: 1.4;
  color: #2f6b47;
  text-align: left;
  cursor: pointer;
  animation: hint-in 0.24s ease;
}

.dose-chip.soon {
  border-color: #f3c9a6;
  background: #fff8ef;
  color: #9a5b18;
}

.dose-dot {
  flex: none;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #52a678;
}

.dose-chip.soon .dose-dot {
  background: #e08c2f;
  animation: pulse 1.6s infinite;
}

.page-hint {
  max-width: 236px;
  padding: 8px 12px;
  border-radius: 12px;
  border: 1px solid #d9ebdf;
  background: #fff;
  box-shadow: 0 10px 24px rgba(22, 58, 39, 0.14);
  font-size: 12px;
  line-height: 1.5;
  color: #2f6b47;
  animation: hint-in 0.24s ease;
}

.page-hint::after {
  content: '';
  position: absolute;
  right: 22px;
  bottom: -6px;
  width: 11px;
  height: 11px;
  background: #fff;
  border-right: 1px solid #d9ebdf;
  border-bottom: 1px solid #d9ebdf;
  transform: rotate(45deg);
}

.selection-chip {
  max-width: 236px;
  padding: 8px 12px;
  border: 1px solid #bcd7f7;
  border-radius: 12px;
  background: #f2f8ff;
  box-shadow: 0 10px 24px rgba(29, 78, 216, 0.16);
  font-size: 12px;
  color: #1d4ed8;
  cursor: pointer;
  text-align: left;
  animation: hint-in 0.2s ease;
}

.quick-menu {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 6px;
  animation: hint-in 0.18s ease;
}

.quick-menu button {
  padding: 7px 14px;
  border: 1px solid #cfe6d9;
  border-radius: 999px;
  background: #fff;
  box-shadow: 0 8px 18px rgba(22, 58, 39, 0.12);
  font-size: 12px;
  color: #2f6b47;
  cursor: pointer;
  transition: all 0.16s ease;
}

.quick-menu button:hover {
  background: #eef8f1;
  border-color: #9ed3b3;
}

@keyframes hint-in {
  from { opacity: 0; transform: translateY(6px); }
  to { opacity: 1; transform: translateY(0); }
}

.robot-panel {
  position: absolute;
  right: 0;
  bottom: 82px;
  width: 384px;
  max-width: calc(100vw - 24px);
  max-height: min(620px, calc(100vh - 200px));
  display: flex;
  flex-direction: column;
  border-radius: 20px;
  overflow: hidden;
  background: #fff;
  box-shadow: 0 24px 60px rgba(22, 58, 39, 0.26);
  border: 1px solid rgba(47, 107, 71, 0.1);
  /* 面板整体在人物之上，但仍在 Element Plus 弹窗遮罩（2000）之下 */
  z-index: 20;
}

/* 球被拖到左半屏时面板向右展开，拖到上半屏时面板向下展开 */
.robot-panel.left-anchor {
  right: auto;
  left: 0;
}

.robot-panel.below {
  bottom: auto;
  top: 82px;
}

/* 情绪联动：预警态时面板描边转红，和悬浮球保持一致 */
.robot-panel.alert {
  border-color: rgba(185, 28, 28, 0.28);
  box-shadow: 0 24px 60px rgba(185, 28, 28, 0.18);
}

.robot-head {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 14px;
  background: linear-gradient(135deg, #2f6b47, #4b9a66);
  color: #fff;
  /* 高于面板内的口型画中画与消息区，保证巡检/静音/设置/关闭按钮始终可见可点 */
  position: relative;
  z-index: 8;
}

/* 形象组件自带描边与尺寸，这里只留位置，别再套白底卡片 */
.robot-avatar.small {
  width: 34px;
  height: 34px;
  flex: none;
  display: grid;
  place-items: center;
}

.robot-head-real {
  width: 100%;
  height: 100%;
  display: block;
  border-radius: 50%;
  object-fit: cover;
  object-position: 50% 18%;
}

.robot-head-real.speaking {
  animation: head-pulse 1.2s ease-in-out infinite;
}

.robot-title {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.robot-title strong {
  font-size: 14px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.elder-switch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.elder-badge {
  padding: 1px 6px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.22);
  border: 1px solid rgba(255, 255, 255, 0.4);
  font-size: 10px;
  line-height: 1.5;
  white-space: nowrap;
}

.elder-switch select {
  max-width: 130px;
  border: 1px solid rgba(255, 255, 255, 0.32);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.14);
  color: #fff;
  font-size: 11px;
  padding: 2px 6px;
  outline: none;
  cursor: pointer;
}

.elder-switch select option {
  color: #1f3d2c;
}

.head-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: none;
}

.head-btn {
  border: 1px solid rgba(255, 255, 255, 0.28);
  background: rgba(255, 255, 255, 0.12);
  color: #fff;
  border-radius: 8px;
  font-size: 11px;
  padding: 4px 7px;
  cursor: pointer;
}

.head-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.head-btn.gear {
  width: 26px;
  height: 24px;
  padding: 0;
  display: grid;
  place-items: center;
}

.head-btn.gear svg {
  width: 15px;
  height: 15px;
}

.head-btn.on {
  background: #fff;
  color: #2f6b47;
}

/* 设置浮层：盖在消息列表上方，不挤压对话高度 */
.robot-settings {
  position: absolute;
  top: 60px;
  left: 12px;
  right: 12px;
  z-index: 6;
  display: flex;
  flex-direction: column;
  gap: 9px;
  padding: 12px;
  max-height: calc(100% - 72px);
  overflow-y: auto;
  background: #fff;
  border: 1px solid #dcebe1;
  border-radius: 14px;
  box-shadow: 0 18px 40px rgba(22, 58, 39, 0.2);
  animation: hint-in 0.16s ease;
}

.setting-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  font-size: 12px;
  color: #1f3d2c;
  cursor: pointer;
}

.setting-row > span {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.setting-row small {
  font-size: 10px;
  font-weight: 400;
  color: #7b9486;
}

.setting-row input[type='checkbox'] {
  flex: none;
  width: 18px;
  height: 18px;
  accent-color: #2f6b47;
  cursor: pointer;
}

.setting-row select {
  flex: none;
  border: 1px solid #cfe6d9;
  border-radius: 8px;
  background: #f7fbf8;
  color: #1f3d2c;
  font-size: 12px;
  padding: 3px 6px;
  outline: none;
  cursor: pointer;
}

.setting-broadcast {
  border: none;
  border-radius: 10px;
  background: #2f6b47;
  color: #fff;
  font-size: 12px;
  padding: 8px 10px;
  cursor: pointer;
}

.setting-broadcast:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.setting-note {
  margin: 0;
  font-size: 10px;
  line-height: 1.5;
  color: #7b9486;
}

.robot-close {
  width: 26px;
  height: 26px;
  border: none;
  border-radius: 9px;
  background: rgba(255, 255, 255, 0.16);
  color: #fff;
  font-size: 18px;
  line-height: 1;
  cursor: pointer;
}

.robot-body {
  flex: 1;
  min-height: 220px;
  overflow-y: auto;
  padding: 16px 14px 8px;
  background: linear-gradient(180deg, #f7fbf8, #ffffff 40%);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.history-hint {
  margin: 0;
  text-align: center;
  font-size: 10px;
  color: #9bb3a3;
}

.msg {
  display: flex;
  gap: 8px;
  align-items: flex-start;
}

.msg.user {
  flex-direction: row-reverse;
}

.msg-avatar {
  flex: none;
  width: 28px;
  height: 28px;
  border-radius: 9px;
  display: grid;
  place-items: center;
  font-size: 12px;
  font-weight: 600;
  background: #e8f7ee;
  color: #2f6b47;
}

.msg.user .msg-avatar {
  background: #2f6b47;
  color: #fff;
}

.bubble {
  max-width: 78%;
  padding: 10px 12px;
  border-radius: 14px;
  background: #fff;
  border: 1px solid #e8f1eb;
  box-shadow: 0 4px 14px rgba(22, 58, 39, 0.05);
  font-size: 13px;
  line-height: 1.65;
  color: #1f3d2c;
}

.msg.proactive .bubble {
  border-color: #f6e3b8;
  background: #fffdf6;
}

.msg.user .bubble {
  background: #2f6b47;
  border-color: #2f6b47;
  color: #fff;
}

.bubble p {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-word;
}

.md {
  word-break: break-word;
}

.md :deep(.md-h) {
  display: block;
  font-weight: 600;
  margin: 4px 0 2px;
}

.md :deep(.md-li) {
  display: block;
  padding-left: 10px;
  position: relative;
}

.md :deep(.md-li)::before {
  content: '•';
  position: absolute;
  left: 0;
  color: #6fa483;
}

.md :deep(code) {
  background: #f0f7f2;
  border-radius: 4px;
  padding: 0 4px;
  font-size: 12px;
}

.md :deep(.md-code) {
  background: #f4f8f5;
  border-radius: 8px;
  padding: 8px;
  margin: 6px 0;
  overflow-x: auto;
  font-size: 12px;
}

.md :deep(a) {
  color: #2f6b47;
  text-decoration: underline;
}

.msg-facts {
  margin-top: 8px;
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.fact {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 92px;
  padding: 6px 9px;
  border-radius: 9px;
  background: #f7fbf8;
  border: 1px solid #e4f0e9;
}

.fact span {
  font-size: 10px;
  color: #8fa79a;
}

.fact b {
  font-size: 13px;
  color: #1f3d2c;
}

.fact b.warn {
  color: #b45309;
}

.fact b.danger {
  color: #b91c1c;
}

.fact b.ok {
  color: #15803d;
}

.msg-steps {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 8px;
}

.msg-links {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 9px;
}

.msg-link {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid #c7e3ff;
  background: #f2f8ff;
  font-size: 11px;
  color: #1d4ed8;
  cursor: pointer;
  transition: all 0.18s ease;
}

.msg-link:hover {
  background: #e3f0ff;
  border-color: #93c5fd;
}

.msg-escalation {
  margin-top: 9px;
  padding: 8px 10px;
  border: 1px dashed #f5d9a8;
  border-radius: 10px;
  background: #fffbf2;
}

.escalation-reason {
  display: block;
  font-size: 11px;
  color: #8a5a12;
  line-height: 1.5;
}

.escalation-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 6px;
}

.escalation-btn {
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid #f0c987;
  background: #fff4de;
  font-size: 11px;
  color: #9a5b00;
  cursor: pointer;
  transition: all 0.18s ease;
}

.escalation-btn:hover {
  background: #ffe9c4;
  border-color: #e0ad55;
}

.msg-steps span {
  font-size: 10px;
  padding: 2px 7px;
  border-radius: 999px;
  background: #f0f7f2;
  color: #4b7a5d;
}

.msg-meta {
  display: inline-block;
  margin-top: 6px;
  font-size: 10px;
  color: #9bb3a3;
}

/* 被打断的答复：一行小提示把「没听完」说清楚，点一下接着听 */
.msg-interrupted {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 7px 0 0;
  padding: 4px 8px;
  border-radius: 8px;
  background: #fff8eb;
  border: 1px solid #f6e3b8;
  font-size: 11px;
  color: #8a6414;
}

.msg-interrupted button {
  border: none;
  background: transparent;
  color: #b45309;
  font-size: 11px;
  font-weight: 600;
  padding: 0;
  cursor: pointer;
  text-decoration: underline;
}

.msg-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 7px;
  padding-top: 6px;
  border-top: 1px dashed #edf4ef;
}

.msg-actions button {
  border: none;
  background: transparent;
  color: #8aa695;
  font-size: 10px;
  padding: 2px 5px;
  border-radius: 6px;
  cursor: pointer;
}

.msg-actions button:hover {
  background: #f1f8f3;
  color: #3f7a58;
}

.msg-actions button.on {
  color: #2f6b47;
  background: #e8f7ee;
}

.msg-confirm {
  margin-top: 10px;
  padding: 9px 10px;
  border-radius: 10px;
  background: #fff8eb;
  border: 1px solid #f6e3b8;
}

.msg-confirm p {
  font-size: 12px;
  color: #8a6414;
}

.confirm-actions {
  display: flex;
  gap: 8px;
  margin-top: 8px;
}

.confirm-btn,
.cancel-btn {
  flex: 1;
  border: none;
  border-radius: 8px;
  padding: 6px 8px;
  font-size: 12px;
  cursor: pointer;
}

.confirm-btn {
  background: #2f6b47;
  color: #fff;
}

.cancel-btn {
  background: #f1f5f2;
  color: #566b5d;
}

.typing {
  display: flex;
  gap: 4px;
  align-items: center;
  min-height: 34px;
}

.typing span {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #8db89c;
  animation: typing 1.2s infinite ease-in-out;
}

.typing span:nth-child(2) {
  animation-delay: 0.15s;
}

.typing span:nth-child(3) {
  animation-delay: 0.3s;
}

.typing em {
  margin-left: 4px;
  font-style: normal;
  font-size: 11px;
  color: #8fa79a;
}

.robot-quick {
  display: flex;
  gap: 6px;
  overflow-x: auto;
  padding: 8px 12px;
  border-top: 1px solid #f0f4f1;
  background: #fff;
}

.robot-quick button {
  flex: none;
  border: 1px solid #dcebe1;
  background: #f7fbf8;
  color: #3f6b52;
  border-radius: 999px;
  padding: 6px 11px;
  font-size: 11px;
  cursor: pointer;
  white-space: nowrap;
}

.robot-quick button:hover {
  background: #eaf6ee;
}

.robot-composer {
  position: relative;
  z-index: 5;
  display: flex;
  gap: 8px;
  padding: 10px 12px 6px;
  border-top: 1px solid #f0f4f1;
  background: #fff;
}

.robot-composer textarea {
  flex: 1;
  resize: none;
  border: 1px solid #dcebe1;
  border-radius: 12px;
  padding: 9px 11px;
  font-size: 13px;
  line-height: 1.5;
  max-height: 84px;
  outline: none;
  font-family: inherit;
}

.robot-composer textarea:focus {
  border-color: #8bc6a1;
  box-shadow: 0 0 0 3px rgba(139, 198, 161, 0.16);
}

.mic-btn {
  flex: none;
  width: 38px;
  border: 1px solid #dcebe1;
  border-radius: 12px;
  background: #f7fbf8;
  color: #3f7a58;
  display: grid;
  place-items: center;
  cursor: pointer;
}

.mic-btn svg {
  width: 18px;
  height: 18px;
  fill: currentColor;
}

.mic-btn.listening {
  border-color: #f0a3a3;
  color: #b91c1c;
  background: #fff1f2;
  animation: pulse 1.4s infinite;
}

.image-btn {
  flex: none;
  padding: 0 10px;
  border: 1px solid #dcebe1;
  border-radius: 12px;
  background: #f7fbf8;
  color: #3f7a58;
  font-size: 12px;
  cursor: pointer;
}

.image-btn:disabled {
  opacity: 0.6;
  cursor: default;
}

.hold-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.file-input {
  display: none;
}

.robot-composer button[type='submit'] {
  flex: none;
  border: none;
  border-radius: 12px;
  padding: 0 16px;
  background: #2f6b47;
  color: #fff;
  font-size: 12px;
  cursor: pointer;
}

.robot-composer button[type='submit']:disabled {
  background: #c3d8cb;
  cursor: not-allowed;
}

.robot-tip {
  margin: 0;
  padding: 0 12px 10px;
  font-size: 10px;
  color: #a3b7aa;
  text-align: center;
}

.clear-btn {
  margin-left: 6px;
  border: none;
  background: transparent;
  color: #8aa695;
  font-size: 10px;
  text-decoration: underline;
  cursor: pointer;
}

.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

.robot-pop-enter-active,
.robot-pop-leave-active {
  transition: opacity 0.2s ease, transform 0.24s ease;
  transform-origin: bottom right;
}

.robot-pop-enter-from,
.robot-pop-leave-to {
  opacity: 0;
  transform: translateY(12px) scale(0.96);
}

@keyframes float {
  0%, 100% { transform: translateY(0); }
  50% { transform: translateY(-3px); }
}

@keyframes full-halo {
  0%, 100% { transform: translateX(-50%) scale(0.94); opacity: 0.7; }
  50% { transform: translateX(-50%) scale(1.06); opacity: 1; }
}

@keyframes real-talk {
  0%, 100% { transform: translateY(0) scale(1); }
  50% { transform: translateY(-2px) scale(1.006); }
}

@keyframes head-pulse {
  0%, 100% { box-shadow: 0 0 0 0 rgba(82, 166, 120, 0.45); }
  50% { box-shadow: 0 0 0 5px rgba(82, 166, 120, 0); }
}

@keyframes facecam-in {
  from { opacity: 0; transform: translateY(8px) scale(0.94); }
  to { opacity: 1; transform: translateY(0) scale(1); }
}

@keyframes avatar-rise {
  from { opacity: 0; transform: translateY(16px) scale(0.96); }
  to { opacity: 1; transform: translateY(0) scale(1); }
}

@keyframes halo {
  0% { transform: scale(0.92); opacity: 0.9; }
  70% { transform: scale(1.18); opacity: 0; }
  100% { opacity: 0; }
}

@keyframes typing {
  0%, 60%, 100% { transform: translateY(0); opacity: 0.5; }
  30% { transform: translateY(-4px); opacity: 1; }
}

@keyframes pulse {
  0%, 100% { box-shadow: 0 0 0 0 rgba(239, 68, 68, 0.25); }
  50% { box-shadow: 0 0 0 6px rgba(239, 68, 68, 0); }
}

/* 大字模式：只放大阅读相关内容，按钮与布局不跟着膨胀 */
.ai-robot.large-text .bubble,
.ai-robot.large-text .bubble p,
.ai-robot.large-text .bubble .md {
  font-size: 15.5px;
  line-height: 1.85;
}

.ai-robot.large-text .msg-meta,
.ai-robot.large-text .msg-steps {
  font-size: 11.5px;
}

.ai-robot.large-text .robot-quick button {
  font-size: 13px;
}

.ai-robot.large-text .robot-composer textarea {
  font-size: 15px;
}

.ai-robot.large-text .page-hint {
  font-size: 14px;
}

/* 老人模式：更大的字和按钮，只保留说话相关入口 */
.ai-robot.elder-mode .bubble,
.ai-robot.elder-mode .bubble p,
.ai-robot.elder-mode .bubble .md {
  font-size: 17px;
  line-height: 1.9;
}

.ai-robot.elder-mode .msg-avatar {
  width: 34px;
  height: 34px;
  font-size: 14px;
}

.ai-robot.elder-mode .msg-facts b {
  font-size: 14px;
}

.ai-robot.elder-mode .robot-quick button {
  font-size: 14px;
  padding: 9px 14px;
}

.ai-robot.elder-mode .robot-composer textarea {
  min-height: 44px;
  font-size: 16px;
}

.ai-robot.elder-mode .mic-btn {
  width: 46px;
  height: 46px;
  border-radius: 16px;
}

.ai-robot.elder-mode .robot-composer button[type='submit'] {
  min-height: 46px;
  font-size: 14px;
}

.ai-robot.elder-mode .robot-tip {
  font-size: 12px;
}

/* 全身模式：面板贴着数字人侧面打开，不压住人物 */
@media (min-width: 641px) {
  .ai-robot.style-full .robot-panel {
    right: calc(var(--robot-w, 120px) + 12px);
    bottom: 8px;
  }

  .ai-robot.style-full .robot-panel.left-anchor {
    right: auto;
    left: calc(var(--robot-w, 120px) + 12px);
  }

  .ai-robot.style-full .robot-panel.below {
    top: 8px;
    bottom: auto;
  }

  .ai-robot.style-full .page-hint,
  .ai-robot.style-full .dose-chip,
  .ai-robot.style-full .selection-chip,
  .ai-robot.style-full .quick-menu {
    bottom: calc(var(--robot-h, 208px) + 8px);
  }
}

@media (max-width: 640px) {
  .ai-robot {
    right: 16px;
    bottom: 84px;
  }

  .robot-fab {
    width: 58px;
    height: 58px;
    border-radius: 20px;
  }

  .robot-fab.style-full {
    width: 86px;
    height: 152px;
  }

  .robot-fab.style-real {
    width: 66px;
    height: 188px;
  }

  .robot-avatar-full {
    width: 82px;
    height: 146px;
  }

  /* 窄屏上人物本体接近屏幕高度的三分之一，气泡若仍在头顶，
     整体会高到塞不进页面按钮之间的空档；改为并排在人物左侧，只占人物自身高度 */
  .ai-robot.style-full .page-hint,
  .ai-robot.style-full .dose-chip,
  .ai-robot.style-full .selection-chip,
  .ai-robot.style-full .quick-menu {
    right: calc(100% + 10px);
    bottom: 12px;
    max-width: min(230px, calc(100vw - 116px));
  }

  /* 气泡在人物左侧时，箭头改为指向右侧的人物 */
  .ai-robot.style-full .page-hint::after {
    right: -6px;
    bottom: 18px;
    transform: rotate(-45deg);
  }

  .robot-facecam {
    top: 10px;
  }

  .panel-facecam {
    top: 58px;
    right: 10px;
  }

  .robot-panel,
  .robot-panel.below,
  .robot-panel.left-anchor {
    position: fixed;
    inset: 0;
    width: 100%;
    max-width: 100%;
    /* 高度由 panelStyle 跟随 visualViewport，软键盘弹出时发送按钮仍在可视区 */
    height: 100dvh;
    max-height: 100dvh;
    border-radius: 0;
    padding-top: env(safe-area-inset-top);
    padding-bottom: env(safe-area-inset-bottom);
  }

  .robot-body {
    min-height: 0;
  }

  .elder-switch select {
    max-width: 104px;
  }
}

@media (hover: none) {
  /* 触屏没有 hover：收起按钮常驻，否则悬浮球挡住页面按钮时无法手动让位 */
  .robot-mini {
    opacity: 1;
    width: 26px;
    height: 26px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .robot-avatar,
  .robot-avatar-full,
  .robot-real,
  .robot-head-real,
  .robot-halo,
  .robot-facecam,
  .typing span,
  .mic-btn.listening {
    animation: none;
  }
}
</style>

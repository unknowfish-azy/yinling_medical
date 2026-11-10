<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getPendingRecord, confirmVoice, confirmVoiceText } from '../api/record'
import { verifyEvidence } from '../api/evidence'
import { broadcastAvatar } from '../api/avatar'
import { getElderFamily, getTodayPlans } from '../api/elder'
import { triggerSos } from '../api/emergency'
import { startRecording } from '../utils/recorder'
import {
  blobToDataUrl,
  dataUrlToBlob,
  getOfflineQueue,
  offlineQueueSize,
  queueOfflineConfirm,
  removeOfflineConfirm
} from '../utils/offlineConfirm'
import { clearElderAuth, getElderUser } from '../utils/auth'
import ElderLocationCard from '../components/ElderLocationCard.vue'

const router = useRouter()
// 当前登录的老人（老人端账号登录后缓存）
const elderUser = getElderUser()
const elderName = elderUser?.name || '老人'
const elderId = elderUser?.id ?? null

// 适老化设置：字号三档 + 高对比，保存在本地，下次进入自动生效
const FONT_STEPS = [
  { key: 'normal', label: '字号 标准' },
  { key: 'large', label: '字号 大' },
  { key: 'xlarge', label: '字号 特大' }
]
const fontStep = ref(Number(localStorage.getItem('elder-font-step') || 0) || 0)
const highContrast = ref(localStorage.getItem('elder-contrast') === '1')
// 语音播报开关：默认开启，关闭后不再自动播报，仍可手动点「播放语音提醒」
const voiceOn = ref(localStorage.getItem('elder-voice') !== '0')
const fontScaleClass = computed(() => FONT_STEPS[fontStep.value]?.key || 'normal')
const fontLabel = computed(() => FONT_STEPS[fontStep.value]?.label || '字号 标准')

function cycleFont() {
  fontStep.value = (fontStep.value + 1) % FONT_STEPS.length
  localStorage.setItem('elder-font-step', String(fontStep.value))
}

function toggleContrast() {
  highContrast.value = !highContrast.value
  localStorage.setItem('elder-contrast', highContrast.value ? '1' : '0')
}

function toggleVoice() {
  voiceOn.value = !voiceOn.value
  localStorage.setItem('elder-voice', voiceOn.value ? '1' : '0')
  if (voiceOn.value) {
    speak('语音播报已开启')
  } else if ('speechSynthesis' in window) {
    window.speechSynthesis.cancel()
  }
}

const medicineName = ref('—')
const medicineDose = ref('')
const remindTime = ref('--:--')
const pendingId = ref(null)

const holding = ref(false)
const processing = ref(false)
const confirmed = ref(false)
// 语音确认失败后的兜底入口：重试录音 / 改用文字确认
const fallbackVisible = ref(false)
const transcript = ref('')
const confirmedAt = ref('')
const evidenceType = ref('')

// 数字人播报
const avatarText = ref('')
const avatarProvider = ref('华为云 SIS 实时合成')
const avatarBusy = ref(false)
const avatarSpeaking = ref(false)
// 数字人情绪/动作状态：idle 待机 / talking 播报 / listening 聆听 / comfort 安抚
const avatarMood = ref('idle')
// 打字机字幕
const displayText = ref('')
const avatarHistory = ref([])
let avatarAudio = null
let typeTimer = null

// 守护家属（亲人头像）
const family = ref([])
const familyLoading = ref(true)

// 今日用药时间轴：让老人一眼看清今天还剩几次药
const todayPlans = ref([])
const todaySummary = ref({ total: 0, taken: 0, remaining: 0 })
const todayLoading = ref(true)

// 离线打卡：断网时先存本地，联网后自动补传
const online = ref(typeof navigator === 'undefined' ? true : navigator.onLine)
const offlineCount = ref(offlineQueueSize())
let flushing = false
let flushTimer = null

// 到点全屏强提醒：支持「稍后 5 分钟再提醒」
const remindOpen = ref(false)
let snoozeTimer = null
let snoozeUntil = 0
// 重新演示时先不弹全屏提醒，避免挡住操作
let suppressRemindOnce = false

const moodText = computed(
  () =>
    ({
      idle: '待机中 · 随时为您服务',
      talking: '正在为您播报',
      listening: '正在聆听您说话',
      comfort: '安抚模式 · 已通知家人'
    })[avatarMood.value]
)

const typing = computed(() => displayText.value.length < avatarText.value.length)

// 服药证据链：拍照 + 语音双因子
const photoInput = ref(null)
const photoBlob = ref(null)
const photoPreview = ref('')
const verifyResult = ref(null)
const verifyLoading = ref(false)

// SOS 紧急呼叫
const sosSending = ref(false)
const lastSosAt = ref('')

// 一键打卡：点一下自动录音，倒计时结束自动提交
const countdown = ref(0)
let countdownTimer = null

let recorder = null

// 浏览器语音指令：持续监听「我吃药了」，命中后直接确认，无需按住按钮
const SpeechRecognition =
  typeof window !== 'undefined' ? window.SpeechRecognition || window.webkitSpeechRecognition : null
const speechSupported = Boolean(SpeechRecognition)
const SPEECH_CONFIRM_PATTERN = /(吃|服)(药|用)?(了|过|完|啦)/
const speechListening = ref(false)
const speechHint = ref('可直接说「我吃药了」，听到后自动打卡')
const speechText = ref('')
let speechRecognition = null
let speechRestartTimer = null
let speechPaused = false

const reminderText = computed(
  () =>
    `${elderName}，现在该吃药了。${medicineName.value}，${medicineDose.value}，请按时服用。`
)

/** 加载该老人最近一条"待确认"的语音记录，没有则不展示具体药品 */
async function loadPending() {
  try {
    const pending = await getPendingRecord()
    if (!pending) {
      pendingId.value = null
      return
    }
    pendingId.value = pending.id
    medicineName.value = pending.medicineName || '—'
    medicineDose.value = pending.dosage ? `${pending.dosage} · 口服` : ''
    remindTime.value = pending.remindTime ? pending.remindTime.slice(0, 5) : '--:--'
    maybeOpenReminder()
    if (!remindOpen.value) maybeAutoStartSpeech()
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  }
}

/** 加载今日用药时间轴，确认服药后刷新状态 */
async function loadTodayPlans() {
  todayLoading.value = true
  try {
    const data = await getTodayPlans()
    todayPlans.value = Array.isArray(data.items) ? data.items : []
    todaySummary.value = {
      total: Number(data.total) || 0,
      taken: Number(data.taken) || 0,
      remaining: Number(data.remaining) || 0
    }
  } catch {
    todayPlans.value = []
  } finally {
    todayLoading.value = false
  }
}

/** 打卡内容先落本地，联网后由 flushOfflineQueue 补传 */
function saveOffline(entry, tip = '网络不可用，已先保存在手机里，联网后自动补传') {
  const size = queueOfflineConfirm(entry)
  offlineCount.value = size
  ElMessage({ type: 'warning', duration: 5000, message: tip })
  clearCountdown()
  fallbackVisible.value = false
  if (!confirmed.value) resumeSpeech()
}

/** 把离线队列逐条补传；业务判定失败（如没听清）不再重试，避免死循环 */
async function flushOfflineQueue() {
  if (flushing || !navigator.onLine) return
  const queue = getOfflineQueue()
  if (!queue.length) {
    offlineCount.value = 0
    return
  }
  flushing = true
  let success = 0
  try {
    for (const item of queue) {
      let body
      try {
        if (item.audioDataUrl) {
          const photo = item.photoDataUrl ? dataUrlToBlob(item.photoDataUrl) : null
          body = await confirmVoice(item.voiceRecordId, dataUrlToBlob(item.audioDataUrl), photo, true)
        } else {
          body = await confirmVoiceText(item.voiceRecordId, item.text, true)
        }
      } catch {
        // 仍然连不上服务器，保留队列下次再试
        break
      }
      if (body?.code === 0 || /已经确认/.test(body?.message || '')) {
        removeOfflineConfirm(item.id)
        success += 1
      } else {
        removeOfflineConfirm(item.id)
      }
    }
  } finally {
    flushing = false
    offlineCount.value = offlineQueueSize()
  }
  if (success) {
    ElMessage.success(`已自动补传 ${success} 条离线打卡`)
    await Promise.all([loadPending(), loadTodayPlans()])
  }
}

/** 在线状态变化：恢复联网立即补传，断网时给出提示 */
function handleOnline() {
  online.value = true
  flushOfflineQueue()
}

function handleOffline() {
  online.value = false
  ElMessage({ type: 'warning', duration: 4000, message: '网络已断开，打卡会先保存在手机里' })
}

/** 到点全屏强提醒：有未确认提醒且不在稍后提醒窗口内时自动弹出 */
function maybeOpenReminder() {
  if (!pendingId.value || confirmed.value || remindOpen.value) return
  if (suppressRemindOnce) {
    suppressRemindOnce = false
    return
  }
  if (Date.now() < snoozeUntil) return
  stopSpeechRecognition()
  remindOpen.value = true
  speakReminder()
}

/** 稍后 5 分钟再提醒 */
function snoozeReminder() {
  remindOpen.value = false
  stopSpeech()
  snoozeUntil = Date.now() + 5 * 60 * 1000
  ElMessage.info('好的，5 分钟后再提醒您')
  resumeSpeech()
  if (snoozeTimer) window.clearTimeout(snoozeTimer)
  snoozeTimer = window.setTimeout(() => {
    snoozeTimer = null
    if (pendingId.value && !confirmed.value) {
      stopSpeechRecognition()
      remindOpen.value = true
      speakReminder()
    }
  }, 5 * 60 * 1000)
}

/** 弹窗里直接说「我吃了」：关闭弹窗并开始一键录音 */
function confirmFromReminder() {
  remindOpen.value = false
  stopSpeech()
  if (!holding.value && !processing.value) toggleRecord()
}

/** 关闭全屏提醒但页面保持可用 */
function closeReminder() {
  remindOpen.value = false
  stopSpeech()
  resumeSpeech()
}

/** 点家属头像一键拨号，比分 SOS 更轻量 */
async function callFamily(item) {
  const phone = String(item?.phone || '').trim()
  if (!phone) {
    ElMessage.warning('还没有登记家属电话，可点下方 SOS 紧急呼叫')
    return
  }
  try {
    await ElMessageBox.confirm(
      `拨打 ${item.nickname || '家人'}（${item.relation || '家属'}）的电话：${phone}`,
      '联系家人',
      { confirmButtonText: '拨打电话', cancelButtonText: '取消', type: 'info' }
    )
  } catch {
    return
  }
  window.location.href = `tel:${phone}`
}

/** 加载守护该老人的家属，用于亲人头像展示 */
async function loadFamily() {
  familyLoading.value = true
  try {
    family.value = await getElderFamily()
  } catch (error) {
    family.value = []
  } finally {
    familyLoading.value = false
  }
}

/** 打字机字幕：逐字显示数字人播报内容 */
function typeText(text) {
  if (typeTimer) window.clearInterval(typeTimer)
  const full = text || ''
  let index = 0
  displayText.value = ''
  typeTimer = window.setInterval(() => {
    index += 1
    displayText.value = full.slice(0, index)
    if (index >= full.length) {
      window.clearInterval(typeTimer)
      typeTimer = null
    }
  }, 45)
}

/** 记录播报历史，仅保留最近 5 条 */
function pushHistory(type, text, provider) {
  avatarHistory.value.unshift({
    id: `${Date.now()}-${avatarHistory.value.length}`,
    type,
    text,
    provider,
    time: new Date().toLocaleTimeString('zh-CN', {
      hour: '2-digit',
      minute: '2-digit',
      hour12: false
    })
  })
  if (avatarHistory.value.length > 5) avatarHistory.value.length = 5
}

function speak(text) {
  if (!('speechSynthesis' in window)) {
    ElMessage.warning('当前浏览器不支持语音播放')
    return
  }
  window.speechSynthesis.cancel()
  const utterance = new SpeechSynthesisUtterance(text)
  utterance.lang = 'zh-CN'
  utterance.rate = 0.85
  utterance.pitch = 1
  window.speechSynthesis.speak(utterance)
}

function speakReminder(force = false) {
  if (!force && !voiceOn.value) return
  speak(reminderText.value)
}

function stopSpeech() {
  if ('speechSynthesis' in window) window.speechSynthesis.cancel()
}

/** 停止数字人音频并复位口型动画 */
function stopAvatarAudio() {
  if (avatarAudio) {
    avatarAudio.onended = null
    avatarAudio.onerror = null
    avatarAudio.pause()
    avatarAudio = null
  }
  avatarSpeaking.value = false
  if (avatarMood.value === 'talking') avatarMood.value = 'idle'
}

/** 数字人播报：优先播放华为云 TTS 音频，失败时降级为浏览器语音 */
async function broadcast(type = 'remind') {
  if (avatarBusy.value) return
  avatarBusy.value = true
  stopSpeech()
  stopAvatarAudio()
  avatarMood.value = type === 'comfort' ? 'comfort' : 'talking'
  try {
    const data = await broadcastAvatar(type)
    avatarText.value = data.text || reminderText.value
    typeText(avatarText.value)
    if (data.audioBase64) {
      avatarAudio = new Audio(`data:${data.mime || 'audio/mpeg'};base64,${data.audioBase64}`)
      avatarSpeaking.value = true
      avatarAudio.onended = () => {
        avatarSpeaking.value = false
        avatarMood.value = 'idle'
      }
      avatarAudio.onerror = () => {
        avatarSpeaking.value = false
        avatarMood.value = 'idle'
        speak(avatarText.value)
      }
      await avatarAudio.play()
      avatarProvider.value = data.voice || '华为云 SIS 实时合成'
    } else {
      speak(avatarText.value)
      avatarProvider.value = data.fallback ? '云端语音未开通 · 本地播报' : '本地播报'
      window.setTimeout(() => {
        avatarMood.value = 'idle'
      }, 2600)
    }
    pushHistory(type, avatarText.value, avatarProvider.value)
  } catch (error) {
    const text =
      type === 'comfort'
        ? '别着急，家属已经收到消息了。您先慢慢坐下，深呼吸。'
        : reminderText.value
    avatarText.value = text
    typeText(text)
    speak(text)
    avatarProvider.value = '接口不可用 · 本地播报'
    pushHistory(type, text, avatarProvider.value)
    ElMessage.warning('数字人接口暂不可用，已切换本地语音')
  } finally {
    avatarBusy.value = false
  }
}

/** 图片压缩：最长边 1080px、JPEG 0.72，避免上传原图 */
function compressPhoto(file) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => {
      const img = new Image()
      img.onload = () => {
        const scale = Math.min(1, 1080 / Math.max(img.width, img.height))
        const canvas = document.createElement('canvas')
        canvas.width = Math.round(img.width * scale)
        canvas.height = Math.round(img.height * scale)
        canvas.getContext('2d').drawImage(img, 0, 0, canvas.width, canvas.height)
        canvas.toBlob(
          (blob) =>
            blob
              ? resolve({ blob, preview: canvas.toDataURL('image/jpeg', 0.72) })
              : reject(new Error('图片处理失败')),
          'image/jpeg',
          0.72
        )
      }
      img.onerror = () => reject(new Error('图片读取失败'))
      img.src = reader.result
    }
    reader.onerror = () => reject(new Error('文件读取失败'))
    reader.readAsDataURL(file)
  })
}

async function onPhotoChange(event) {
  const file = event.target.files?.[0]
  // 清空 value，允许重新选择同一张照片
  event.target.value = ''
  if (!file) return
  try {
    const { blob, preview } = await compressPhoto(file)
    photoBlob.value = blob
    photoPreview.value = preview
    ElMessage.success('照片已留存，正在核对药品')
    runVerify(blob)
  } catch (error) {
    ElMessage.error(error?.message || '照片处理失败')
  }
}

/** 拍照后立即做 OCR 药品核验，把证据链从"吃没吃"升级为"吃对没有" */
async function runVerify(blob) {
  verifyResult.value = null
  if (!blob) return
  if (!pendingId.value) {
    verifyResult.value = {
      status: 'unverified',
      statusText: '未关联提醒',
      detail: '当前没有待确认的用药提醒，照片将在确认时一并提交给家属复核。',
      confidence: 0
    }
    return
  }
  verifyLoading.value = true
  try {
    const result = await verifyEvidence(pendingId.value, blob, true)
    verifyResult.value = result
    if (result.status === 'matched') {
      ElMessage.success('药品核对一致，可以语音确认了')
    } else if (result.status === 'mismatch') {
      ElMessage.warning('照片中的药名与计划不一致，请核对是否吃错药')
    } else if (result.status === 'uncertain') {
      ElMessage.warning('药名只识别到一部分，家属会再帮你复核')
    } else if (result.status === 'degraded') {
      ElMessage.info('云端识别暂不可用，照片已留存，家属可人工复核')
    }
  } catch (error) {
    verifyResult.value = {
      status: 'degraded',
      statusText: '核验未完成',
      detail: '照片已留存，但本次未能完成药品核对，家属可查看照片复核。',
      confidence: 0
    }
  } finally {
    verifyLoading.value = false
  }
}

function clearPhoto() {
  photoBlob.value = null
  photoPreview.value = ''
  verifyResult.value = null
  verifyLoading.value = false
}

function clearCountdown() {
  if (countdownTimer) {
    window.clearInterval(countdownTimer)
    countdownTimer = null
  }
  countdown.value = 0
}

/** 确认成功后的统一收尾：写入识别文本、停止监听、语音回执 */
function applyConfirmed(data) {
  transcript.value = data?.asrText || ''
  evidenceType.value = data?.evidenceType || 'voice'
  confirmed.value = true
  fallbackVisible.value = false
  remindOpen.value = false
  if (snoozeTimer) {
    window.clearTimeout(snoozeTimer)
    snoozeTimer = null
  }
  confirmedAt.value = new Date().toLocaleTimeString('zh-CN', {
    hour: '2-digit',
    minute: '2-digit',
    hour12: false
  })
  stopSpeechRecognition()
  speak('好的，已经帮您记录。今天的药记得按时吃，有不舒服再叫家里人。')
  loadTodayPlans()
}

/** 语音指令命中后直接提交识别文本，与录音确认共用后端判定逻辑 */
async function confirmByText(text) {
  if (!pendingId.value || processing.value || confirmed.value || holding.value) return
  if (!navigator.onLine) {
    saveOffline({ voiceRecordId: pendingId.value, text })
    speechHint.value = '当前离线，已保存在手机里，联网后自动补传'
    return
  }
  processing.value = true
  speechHint.value = `听到「${text}」，正在确认…`
  try {
    const body = await confirmVoiceText(pendingId.value, text)
    if (body.code === 0) {
      applyConfirmed(body.data)
      return
    }
    speechHint.value = body.message || '没有听清，请再说一次「我吃药了」'
    fallbackVisible.value = true
    ElMessage({ type: 'warning', duration: 4000, message: speechHint.value })
  } catch (error) {
    if (!error?.response) {
      saveOffline({ voiceRecordId: pendingId.value, text })
      speechHint.value = '网络异常，已保存在手机里，联网后自动补传'
    } else {
      speechHint.value = '网络异常，请稍后再说一次'
      fallbackVisible.value = true
    }
  } finally {
    processing.value = false
  }
}

/** 重试录音：清空兜底提示，重新走一键打卡流程 */
function retryRecord() {
  if (processing.value) return
  fallbackVisible.value = false
  toggleRecord()
}

/** 改用文字确认：没听清时直接输入「我吃药了」，复用后端同一套判定逻辑 */
async function switchToTextConfirm() {
  if (processing.value) return
  let text = ''
  try {
    const { value } = await ElMessageBox.prompt(
      '没听清也没关系，直接输入「我吃药了」也能完成打卡',
      '改用文字确认',
      {
        confirmButtonText: '确认打卡',
        cancelButtonText: '取消',
        inputValue: '我吃药了',
        inputPlaceholder: '例如：我吃药了'
      }
    )
    text = (value || '').trim()
  } catch {
    return
  }
  if (!text) return
  fallbackVisible.value = false
  await confirmByText(text)
}

function scheduleSpeechRestart() {
  if (speechRestartTimer) return
  speechRestartTimer = window.setTimeout(() => {
    speechRestartTimer = null
    if (!speechPaused && !confirmed.value && pendingId.value) startSpeechRecognition()
  }, 600)
}

function startSpeechRecognition() {
  if (!speechSupported || speechListening.value || confirmed.value) return
  if (!pendingId.value) return

  if (!speechRecognition) {
    speechRecognition = new SpeechRecognition()
    speechRecognition.lang = 'zh-CN'
    speechRecognition.continuous = true
    speechRecognition.interimResults = false
    speechRecognition.onresult = (event) => {
      const result = event.results?.[event.results.length - 1]
      const text = (result?.[0]?.transcript || '').trim()
      if (!text) return
      speechText.value = text
      if (SPEECH_CONFIRM_PATTERN.test(text)) {
        confirmByText(text)
      } else {
        speechHint.value = `听到「${text}」，请说「我吃药了」`
      }
    }
    speechRecognition.onend = () => {
      speechListening.value = false
      if (!speechPaused && !confirmed.value && pendingId.value) scheduleSpeechRestart()
    }
    speechRecognition.onerror = (event) => {
      speechListening.value = false
      if (event.error === 'not-allowed' || event.error === 'service-not-allowed') {
        speechPaused = true
        speechHint.value = '浏览器未授权麦克风，点上方按钮可重新开启语音指令'
      }
    }
  }

  try {
    speechRecognition.start()
    speechListening.value = true
    speechPaused = false
    speechHint.value = '正在聆听，请直接说「我吃药了」'
  } catch {
    speechListening.value = false
  }
}

function stopSpeechRecognition() {
  speechPaused = true
  if (speechRestartTimer) {
    window.clearTimeout(speechRestartTimer)
    speechRestartTimer = null
  }
  if (speechRecognition) {
    try {
      speechRecognition.stop()
    } catch {
      // 已停止
    }
  }
  speechListening.value = false
}

function toggleSpeech() {
  if (speechListening.value) {
    stopSpeechRecognition()
    speechHint.value = '语音指令已关闭，可点按钮重新开启'
    return
  }
  speechPaused = false
  startSpeechRecognition()
}

/** 麦克风已授权时自动开启监听（首次仍需用户主动点击授权） */
async function maybeAutoStartSpeech() {
  if (!speechSupported || !pendingId.value || confirmed.value || speechListening.value) return
  try {
    const permission = await navigator.permissions?.query({ name: 'microphone' })
    if (permission?.state === 'granted') startSpeechRecognition()
  } catch {
    // 浏览器不支持权限查询时保持手动开启
  }
}

function resumeSpeech() {
  if (!speechSupported || confirmed.value) return
  speechPaused = false
  startSpeechRecognition()
}

/** 一键打卡：点一下开始录音，6 秒倒计时结束后自动提交；再次点击可提前结束 */
async function toggleRecord() {
  if (processing.value || confirmed.value) return
  if (holding.value) {
    await finishRecord()
    return
  }
  stopSpeech()
  stopAvatarAudio()
  fallbackVisible.value = false
  // 手动录音期间暂停语音指令，避免同一条语音被提交两次
  stopSpeechRecognition()
  try {
    recorder = await startRecording()
    holding.value = true
    avatarMood.value = 'listening'
    clearCountdown()
    countdown.value = 6
    countdownTimer = window.setInterval(() => {
      countdown.value -= 1
      if (countdown.value <= 0) finishRecord()
    }, 1000)
  } catch (error) {
    recorder = null
    ElMessage.error(error?.message || '无法启动麦克风，请允许浏览器录音权限')
  }
}

async function finishRecord() {
  if (!holding.value) return
  holding.value = false
  clearCountdown()
  if (avatarMood.value === 'listening') avatarMood.value = 'idle'

  const current = recorder
  recorder = null
  if (!current) return

  processing.value = true
  let blob = null
  try {
    blob = await current.stop()
    // 16k/16bit/单声道 ≈ 32KB/s，少于 0.5 秒基本不可能包含有效语句
    if (blob.size < 16000) {
      ElMessage.warning('录音太短了，请点一下按钮把话说完整')
      fallbackVisible.value = true
      return
    }
    if (!pendingId.value) {
      ElMessage.warning('当前没有待确认的用药提醒，暂时无需打卡')
      return
    }
    if (!navigator.onLine) {
      const audioDataUrl = await blobToDataUrl(blob)
      saveOffline(
        {
          voiceRecordId: pendingId.value,
          audioDataUrl,
          photoDataUrl: photoPreview.value || ''
        },
        '当前离线，录音已保存在手机里，联网后自动补传'
      )
      return
    }

    const body = await confirmVoice(pendingId.value, blob, photoBlob.value)
    if (body.code === 0) {
      applyConfirmed(body.data)
      return
    }

    // 未识别出"吃了/吃过了"等关键词，或命中需关注词，均不打卡
    fallbackVisible.value = true
    ElMessage({
      type: 'warning',
      duration: 5000,
      message: body.message || '没有听清，请再说一次“我吃药了”'
    })
    speak('没有听清，请再说一次，我吃药了。')
  } catch (error) {
    // 无响应说明网络断了：录音先落本地，等联网自动补传
    if (!error?.response && blob && blob.size >= 16000 && pendingId.value) {
      try {
        const audioDataUrl = await blobToDataUrl(blob)
        saveOffline({
          voiceRecordId: pendingId.value,
          audioDataUrl,
          photoDataUrl: photoPreview.value || ''
        })
      } catch {
        // 本地存储失败时保持兜底入口，由老人重试
        fallbackVisible.value = true
      }
    } else {
      fallbackVisible.value = true
    }
  } finally {
    processing.value = false
    // 手动录音结束后恢复语音指令监听
    if (!confirmed.value) resumeSpeech()
  }
}

/** SOS 触发后的老人端语音安慰：先告知已通知家属，再引导深呼吸、坐下休息 */
function speakComfort() {
  if (!('speechSynthesis' in window)) return
  window.speechSynthesis.cancel()
  const lines = [
    '已经帮您呼叫家属了，请别着急，家人马上就来。',
    '您先慢慢坐下，深呼吸，有不舒服就再按一次呼救。'
  ]
  lines.forEach((text) => {
    const utterance = new SpeechSynthesisUtterance(text)
    utterance.lang = 'zh-CN'
    utterance.rate = 0.8
    utterance.pitch = 1
    window.speechSynthesis.speak(utterance)
  })
}

/** SOS 紧急呼叫：二次确认后调用后端 /api/emergency/sos */
async function sendSos() {
  if (sosSending.value) return
  try {
    await ElMessageBox.confirm('确认要呼叫家属吗？确认后会立即通知家人。', '紧急呼救', {
      confirmButtonText: '立即呼救',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch (error) {
    return
  }

  sosSending.value = true
  try {
    const body = await triggerSos(elderName, elderId)
    if (body.code === 0) {
      lastSosAt.value = new Date().toLocaleTimeString('zh-CN', {
        hour: '2-digit',
        minute: '2-digit',
        hour12: false
      })
      ElMessage.success('呼救已发出，家属会马上收到通知')
      speakComfort()
      return
    }
    ElMessage.warning(body.message || '呼救发送失败，请再试一次')
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    sosSending.value = false
  }
}

function reset() {
  confirmed.value = false
  fallbackVisible.value = false
  transcript.value = ''
  confirmedAt.value = ''
  evidenceType.value = ''
  holding.value = false
  processing.value = false
  avatarMood.value = 'idle'
  remindOpen.value = false
  snoozeUntil = 0
  if (snoozeTimer) {
    window.clearTimeout(snoozeTimer)
    snoozeTimer = null
  }
  clearCountdown()
  clearPhoto()
  suppressRemindOnce = true
  loadPending()
  loadTodayPlans()
  resumeSpeech()
}

function logout() {
  clearElderAuth()
  ElMessage.success('已退出登录')
  router.replace('/elder-login')
}

onMounted(() => {
  loadPending()
  loadFamily()
  loadTodayPlans()
  flushOfflineQueue()
  window.addEventListener('online', handleOnline)
  window.addEventListener('offline', handleOffline)
  // 队列未清空时定时重试，网络恢复后无需老人手动操作
  flushTimer = window.setInterval(() => {
    if (offlineCount.value > 0) flushOfflineQueue()
  }, 30000)
})

onBeforeUnmount(() => {
  clearCountdown()
  if (typeTimer) window.clearInterval(typeTimer)
  if (snoozeTimer) window.clearTimeout(snoozeTimer)
  if (flushTimer) window.clearInterval(flushTimer)
  window.removeEventListener('online', handleOnline)
  window.removeEventListener('offline', handleOffline)
  if (recorder) recorder.cancel()
  stopSpeechRecognition()
  stopAvatarAudio()
  if ('speechSynthesis' in window) window.speechSynthesis.cancel()
})
</script>

<template>
  <div class="elder-page" :class="[fontScaleClass, { contrast: highContrast }]">
    <div class="elder-shell">
      <header class="elder-header">
        <div>
          <div class="elder-title">银铃药守</div>
          <div class="elder-sub">{{ elderName }} · 今日用药</div>
        </div>
        <div class="a11y-tools">
          <button type="button" class="elder-tool" @click="cycleFont">{{ fontLabel }}</button>
          <button
            type="button"
            class="elder-tool"
            :class="{ active: voiceOn }"
            @click="toggleVoice"
          >
            {{ voiceOn ? '语音提醒 开' : '语音提醒 关' }}
          </button>
          <button
            type="button"
            class="elder-tool"
            :class="{ active: highContrast }"
            @click="toggleContrast"
          >
            高对比
          </button>
          <button type="button" class="elder-logout" @click="logout">退出登录</button>
        </div>
      </header>

      <section v-if="!online || offlineCount" class="offline-banner" :class="{ offline: !online }">
        <span class="offline-dot"></span>
        <span v-if="!online">当前离线，打卡会先保存在手机里，联网后自动补传</span>
        <span v-else>有 {{ offlineCount }} 条离线打卡待补传，正在自动重试</span>
      </section>

      <section class="today-card">
        <div class="today-head">
          <span class="today-title">今天的药</span>
          <span class="today-count">
            {{
              todayLoading
                ? '加载中…'
                : todaySummary.total
                  ? `已吃 ${todaySummary.taken} / 共 ${todaySummary.total}`
                  : '暂无计划'
            }}
          </span>
        </div>
        <div v-if="todayLoading" class="today-list">
          <span v-for="n in 3" :key="n" class="today-skeleton app-skeleton"></span>
        </div>
        <div v-else-if="todayPlans.length" class="today-list">
          <div v-for="plan in todayPlans" :key="plan.planId" class="today-item" :class="plan.state">
            <span class="today-time">{{ plan.remindTime || '--:--' }}</span>
            <span class="today-name">{{ plan.medicineName }}</span>
            <span class="today-dose">{{ plan.dosage }}</span>
            <span class="today-state">{{ plan.stateText }}</span>
          </div>
        </div>
        <div v-else class="today-empty">今天还没有用药计划</div>
        <p v-if="!todayLoading && todaySummary.total" class="today-tip">
          {{
            todaySummary.remaining
              ? `今天还剩 ${todaySummary.remaining} 次药，吃完记得点下方大按钮`
              : '今天的药都吃完啦，真棒'
          }}
        </p>
      </section>

      <section class="family-card">
        <div class="family-head">
          <span class="family-title">守护您的家人</span>
          <span class="family-count">
            {{ familyLoading ? '加载中…' : family.length ? `${family.length} 位家属` : '暂未绑定' }}
          </span>
        </div>
        <div v-if="familyLoading" class="family-list">
          <span v-for="n in 3" :key="n" class="family-skeleton app-skeleton"></span>
        </div>
        <div v-else-if="family.length" class="family-list">
          <button
            v-for="item in family"
            :key="item.id"
            type="button"
            class="family-item"
            @click="callFamily(item)"
          >
            <span class="family-avatar">{{ item.avatarText }}</span>
            <span class="family-name">{{ item.nickname }}</span>
            <span class="family-relation">{{ item.relation }}</span>
            <span class="family-call">打电话</span>
          </button>
        </div>
        <div v-else class="family-empty">还没有绑定家属，请联系社区工作人员</div>
        <p v-if="!familyLoading && family.length" class="family-tip">
          点一下家人头像，就能直接打电话
        </p>
      </section>

      <ElderLocationCard />

      <template v-if="!confirmed">
        <section class="avatar-card">
          <div class="avatar-stage">
            <div class="avatar-figure" :class="[avatarMood, { talking: avatarSpeaking }]">
              <svg viewBox="0 0 120 120" class="avatar-svg" aria-hidden="true">
                <circle cx="60" cy="58" r="40" fill="#fde8d7" />
                <path d="M22 52 Q30 14 60 14 Q90 14 98 52 Q80 38 60 38 Q40 38 22 52Z" fill="#ffffff" />
                <rect x="46" y="11" width="28" height="9" rx="4.5" fill="#ef4444" opacity="0.9" />
                <circle cx="46" cy="58" r="3.8" fill="#3f3f46" class="avatar-eye" />
                <circle cx="74" cy="58" r="3.8" fill="#3f3f46" class="avatar-eye" />
                <path d="M50 76 Q60 84 70 76" stroke="#b45309" stroke-width="3" fill="none" stroke-linecap="round" class="avatar-mouth" />
                <circle cx="37" cy="70" r="5" fill="#fca5a5" opacity="0.45" />
                <circle cx="83" cy="70" r="5" fill="#fca5a5" opacity="0.45" />
              </svg>
              <span v-if="avatarSpeaking || avatarMood === 'listening'" class="avatar-wave"></span>
              <span v-if="avatarMood === 'comfort'" class="avatar-heart">♥</span>
            </div>
            <div class="avatar-info">
              <div class="avatar-name">数字护士 · 银铃</div>
              <div class="avatar-mood" :class="avatarMood">{{ moodText }}</div>
              <div class="avatar-provider">{{ avatarProvider }}</div>
              <p class="avatar-bubble">
                <span>{{ displayText || avatarText || '点下面的按钮，我念给您听' }}</span>
                <span v-if="typing" class="avatar-caret"></span>
              </p>
            </div>
          </div>
          <div class="avatar-actions">
            <el-button class="avatar-btn primary" :loading="avatarBusy" @click="broadcast('remind')">
              数字人播报提醒
            </el-button>
            <el-button class="avatar-btn" :disabled="avatarBusy" @click="broadcast('comfort')">
              安抚一下
            </el-button>
          </div>
          <div v-if="avatarHistory.length" class="avatar-history">
            <div class="history-title">最近播报</div>
            <div v-for="item in avatarHistory.slice(0, 3)" :key="item.id" class="history-item">
              <span class="history-time">{{ item.time }}</span>
              <span class="history-type" :class="item.type">{{
                item.type === 'comfort' ? '安抚' : '提醒'
              }}</span>
              <span class="history-text">{{ item.text }}</span>
            </div>
          </div>
        </section>

        <section class="card due-card">
          <div class="due-row">
            <span class="due-label">该吃药了</span>
            <span class="due-time">{{ remindTime }}</span>
          </div>
          <div class="pill-name">{{ medicineName }}</div>
          <div class="pill-dose">{{ medicineDose }}</div>

          <el-button class="tts-btn" size="large" @click="speakReminder(true)">播放语音提醒</el-button>
          <p class="tts-tip">听不清？点上面的按钮，再听一遍</p>
        </section>

        <section class="evidence-card">
          <div class="evidence-head">
            <span>服药双因子取证</span>
            <span class="evidence-count">{{ (photoBlob ? 1 : 0) + (confirmed ? 1 : 0) }}/2</span>
          </div>
          <div class="evidence-steps">
            <div class="evidence-step" :class="{ done: !!photoBlob }">
              <span class="step-dot">{{ photoBlob ? '✓' : '1' }}</span>
              拍照留存
            </div>
            <div class="evidence-step" :class="{ done: confirmed }">
              <span class="step-dot">{{ confirmed ? '✓' : '2' }}</span>
              语音确认
            </div>
          </div>
          <input
            ref="photoInput"
            class="photo-input"
            type="file"
            accept="image/*"
            capture="environment"
            @change="onPhotoChange"
          />
          <div class="photo-area">
            <img v-if="photoPreview" :src="photoPreview" class="photo-thumb" alt="服药照片预览" />
            <div class="photo-actions">
              <el-button class="photo-btn" @click="photoInput?.click()">
                {{ photoBlob ? '重新拍照' : '拍照留存' }}
              </el-button>
              <el-button v-if="photoBlob" link type="danger" @click="clearPhoto">删除</el-button>
            </div>
          </div>
          <div v-if="verifyLoading || verifyResult" class="verify-box" :class="verifyResult?.status">
            <div class="verify-head">
              <span class="verify-tag">{{ verifyLoading ? '识别中' : verifyResult?.statusText }}</span>
              <span v-if="!verifyLoading && verifyResult?.confidence" class="verify-score">
                置信度 {{ verifyResult.confidence }}%
              </span>
            </div>
            <p class="verify-detail">
              {{ verifyLoading ? '正在识别照片中的药名，并与用药计划比对…' : verifyResult?.detail }}
            </p>
            <p v-if="!verifyLoading && verifyResult?.recognizedMedicine" class="verify-ocr">
              识别文字：{{ verifyResult.recognizedMedicine }}
            </p>
          </div>
          <p class="photo-tip">照片会同步给家属，并自动核对是否与用药计划一致</p>
        </section>

        <section class="talk-zone">
          <div v-if="speechSupported && !confirmed" class="speech-row">
            <button
              type="button"
              class="speech-btn"
              :class="{ listening: speechListening }"
              @click="toggleSpeech"
            >
              <span class="speech-dot"></span>
              {{ speechListening ? '语音指令已开启 · 正在聆听' : '开启语音指令（免按键）' }}
            </button>
            <p class="speech-tip">{{ speechHint }}</p>
          </div>

          <p class="talk-hint">
            {{ holding ? '正在听您说话，请说“我吃药了”' : '点一下下面的大按钮，说“我吃药了”' }}
          </p>

          <button
            type="button"
            class="talk-btn"
            :class="{ holding, processing }"
            aria-label="一键打卡，确认吃药"
            @click="toggleRecord"
            @contextmenu.prevent
          >
            <span v-if="holding" class="ring"></span>
            <span v-if="holding" class="ring ring-2"></span>
            <span class="talk-title">{{ holding ? `${countdown} 秒` : '一键打卡' }}</span>
            <span class="talk-sub">{{ holding ? '再说一次 · 点按可结束' : '点一下 · 确认吃药' }}</span>
          </button>

          <p v-if="processing" class="talk-status">正在识别语音…</p>

          <div v-if="fallbackVisible && !processing" class="fallback-zone">
            <p class="fallback-tip">没听清？可以重试录音，或改用文字确认</p>
            <div class="fallback-actions">
              <el-button class="fallback-btn" @click="retryRecord">重试录音</el-button>
              <el-button class="fallback-btn primary" @click="switchToTextConfirm">改用文字确认</el-button>
            </div>
          </div>
        </section>
      </template>

      <section v-else class="success-card">
        <div class="check">✓</div>
        <h2>已确认服药</h2>
        <p class="success-time">{{ confirmedAt }} · {{ medicineName }}</p>
        <div class="quote">“{{ transcript }}”</div>
        <div class="evidence-done" :class="{ both: evidenceType === 'both' }">
          {{ evidenceType === 'both' ? '双因子取证完成：照片 + 语音' : '语音取证完成' }}
        </div>
        <p class="success-tip">已同步给家属，今天的用药记录已更新</p>
        <el-button class="reset-btn" size="large" @click="reset">重新演示</el-button>
      </section>

      <section class="sos-zone">
        <button type="button" class="sos-btn" :disabled="sosSending" @click="sendSos">
          <span class="sos-main">SOS 紧急呼叫</span>
          <span class="sos-sub">{{ sosSending ? '正在发出呼救…' : '点击后立即通知家属' }}</span>
        </button>
        <p v-if="lastSosAt" class="sos-last">
          最近一次呼救：{{ lastSosAt }} · 家属已收到，请坐下休息
        </p>
      </section>

      <!-- 到点全屏强提醒：字号更大、按钮更少，避免老人错过吃药时间 -->
      <div v-if="remindOpen && !confirmed" class="remind-mask" role="dialog" aria-modal="true">
        <div class="remind-panel">
          <div class="remind-label">该吃药了</div>
          <div class="remind-time">{{ remindTime }}</div>
          <div class="remind-name">{{ medicineName }}</div>
          <div class="remind-dose">{{ medicineDose }}</div>
          <p class="remind-tip">吃完点下面的大按钮，说一句「我吃药了」</p>
          <button type="button" class="remind-primary" @click="confirmFromReminder">
            我吃了 · 现在打卡
          </button>
          <button type="button" class="remind-secondary" @click="snoozeReminder">
            稍后 5 分钟再提醒
          </button>
          <button type="button" class="remind-close" @click="closeReminder">先关掉提醒</button>
        </div>
      </div>

      <footer class="elder-footer">点一下即真实录音，经华为云 ASR 识别后由后端判定是否打卡</footer>
    </div>
  </div>
</template>

<style scoped>
.elder-page {
  min-height: 100vh;
  padding: 24px 16px 32px;
  display: flex;
  justify-content: center;
  background: linear-gradient(165deg, #0d9488 0%, #0f766e 55%, #114e49 100%);
}

.elder-shell {
  width: 100%;
  max-width: 480px;
  display: flex;
  flex-direction: column;
  gap: 20px;
  color: #ffffff;
}

.elder-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.elder-title {
  font-size: 28px;
  font-weight: 700;
  letter-spacing: 1px;
}

.elder-sub {
  margin-top: 6px;
  font-size: 17px;
  color: rgba(255, 255, 255, 0.85);
}

.elder-logout {
  font-size: 16px;
  color: #ffffff;
  background: rgba(255, 255, 255, 0.12);
  padding: 9px 16px;
  border: 1px solid rgba(255, 255, 255, 0.5);
  border-radius: 999px;
  cursor: pointer;
}

/* 适老化工具条 */
.a11y-tools {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.elder-tool {
  font-size: 14px;
  color: #ffffff;
  background: rgba(255, 255, 255, 0.12);
  border: 1px solid rgba(255, 255, 255, 0.5);
  border-radius: 999px;
  padding: 8px 12px;
  cursor: pointer;
}

.elder-tool.active {
  background: #ffffff;
  color: #0f766e;
  font-weight: 600;
}

/* 字号三档：整体等比放大，避免逐个元素调字号 */
.elder-page.large .elder-shell {
  zoom: 1.12;
}

.elder-page.xlarge .elder-shell {
  zoom: 1.25;
}

/* 高对比：纯黑正文 + 2px 描边 + 更深背景 */
.elder-page.contrast {
  background: #03302b;
}

.elder-page.contrast .elder-sub,
.elder-page.contrast .family-count,
.elder-page.contrast .family-relation,
.elder-page.contrast .avatar-provider {
  color: #ffffff;
}

.elder-page.contrast .family-card,
.elder-page.contrast .avatar-card,
.elder-page.contrast .card,
.elder-page.contrast .evidence-card,
.elder-page.contrast .success-card {
  color: #000000;
  border: 2px solid #000000;
}

/* 亲人守护卡 */
.family-card {
  background: rgba(255, 255, 255, 0.14);
  border: 1px solid rgba(255, 255, 255, 0.3);
  border-radius: 20px;
  padding: 14px 18px;
}

.family-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 16px;
}

.family-title {
  font-weight: 600;
  letter-spacing: 1px;
}

.family-count {
  font-size: 14px;
  color: rgba(255, 255, 255, 0.8);
}

.family-list {
  display: flex;
  gap: 14px;
  margin-top: 12px;
  overflow-x: auto;
  padding-bottom: 2px;
}

.family-skeleton {
  flex: 0 0 62px;
  width: 62px;
  height: 62px;
  border-radius: 50%;
  opacity: 0.5;
}

.family-item {
  flex: 0 0 auto;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  min-width: 66px;
}

.family-avatar {
  width: 58px;
  height: 58px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 24px;
  font-weight: 700;
  color: #0d9488;
  background: #ffffff;
  border: 3px solid rgba(255, 255, 255, 0.6);
  border-radius: 50%;
  box-shadow: 0 6px 16px rgba(4, 30, 27, 0.28);
}

.family-name {
  font-size: 15px;
  font-weight: 600;
  color: #ffffff;
}

.family-relation {
  font-size: 12px;
  color: rgba(255, 255, 255, 0.75);
}

.family-empty {
  margin-top: 10px;
  font-size: 15px;
  color: rgba(255, 255, 255, 0.8);
}

.avatar-card {
  background: #ffffff;
  border-radius: 20px;
  padding: 18px 18px 16px;
  color: #10302c;
  box-shadow: 0 12px 30px rgba(6, 40, 36, 0.18);
}

.avatar-stage {
  display: flex;
  align-items: center;
  gap: 14px;
}

.avatar-figure {
  position: relative;
  flex: 0 0 104px;
  width: 104px;
  height: 104px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(160deg, #e6f4f2, #cfeae5);
  transition: background 0.3s ease;
}

.avatar-figure.listening {
  background: linear-gradient(160deg, #fef3c7, #fde68a);
  animation: avatarNod 1.6s ease-in-out infinite;
}

.avatar-figure.comfort {
  background: linear-gradient(160deg, #ffe4e6, #fecdd3);
}

@keyframes avatarNod {
  0%,
  100% {
    transform: translateY(0);
  }
  50% {
    transform: translateY(-4px);
  }
}

.avatar-svg {
  width: 88px;
  height: 88px;
}

.avatar-heart {
  position: absolute;
  top: -4px;
  right: -4px;
  width: 30px;
  height: 30px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 16px;
  color: #ffffff;
  background: #fb7185;
  border-radius: 50%;
  box-shadow: 0 4px 12px rgba(251, 113, 133, 0.5);
  animation: heartFloat 1.4s ease-in-out infinite;
}

@keyframes heartFloat {
  0%,
  100% {
    transform: translateY(0) scale(1);
  }
  50% {
    transform: translateY(-5px) scale(1.06);
  }
}

.avatar-figure .avatar-mouth {
  transform-box: fill-box;
  transform-origin: center;
}

.avatar-figure.talking .avatar-mouth {
  animation: mouthMove 0.26s ease-in-out infinite alternate;
}

@keyframes mouthMove {
  from {
    transform: scaleY(0.4);
  }
  to {
    transform: scaleY(1.5);
  }
}

.avatar-wave {
  position: absolute;
  inset: -6px;
  border-radius: 50%;
  border: 2px solid rgba(13, 148, 136, 0.45);
  animation: avatarPulse 1.2s ease-out infinite;
}

@keyframes avatarPulse {
  0% {
    transform: scale(0.94);
    opacity: 0.9;
  }
  100% {
    transform: scale(1.18);
    opacity: 0;
  }
}

.avatar-info {
  flex: 1;
  min-width: 0;
}

.avatar-name {
  font-size: 19px;
  font-weight: 700;
}

.avatar-mood {
  display: inline-block;
  margin-top: 5px;
  padding: 2px 10px;
  font-size: 12px;
  color: #0a776e;
  background: #e6f4f2;
  border-radius: 999px;
}

.avatar-mood.talking {
  color: #0e7490;
  background: #e0f2fe;
}

.avatar-mood.listening {
  color: #92400e;
  background: #fef3c7;
}

.avatar-mood.comfort {
  color: #9f1239;
  background: #ffe4e6;
}

.avatar-provider {
  margin-top: 5px;
  font-size: 12px;
  color: #0d9488;
}

.avatar-bubble {
  margin: 8px 0 0;
  padding: 10px 12px;
  min-height: 62px;
  font-size: 18px;
  line-height: 1.6;
  color: #1f2d2a;
  background: #f4faf9;
  border-radius: 12px;
}

.avatar-caret {
  display: inline-block;
  width: 3px;
  height: 18px;
  margin-left: 2px;
  vertical-align: -3px;
  background: #0d9488;
  animation: caretBlink 0.8s step-end infinite;
}

@keyframes caretBlink {
  50% {
    opacity: 0;
  }
}

.avatar-history {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px dashed #d8e6e3;
}

.history-title {
  font-size: 13px;
  font-weight: 600;
  color: #6b7b83;
  margin-bottom: 8px;
}

.history-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 6px 0;
  font-size: 14px;
  color: #3f4b52;
}

.history-time {
  flex: 0 0 auto;
  color: #8a9199;
  font-variant-numeric: tabular-nums;
}

.history-type {
  flex: 0 0 auto;
  padding: 0 8px;
  font-size: 12px;
  line-height: 20px;
  color: #0d9488;
  background: #e6f4f2;
  border-radius: 999px;
}

.history-type.comfort {
  color: #9f1239;
  background: #ffe4e6;
}

.history-text {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  display: -webkit-box;
  -webkit-line-clamp: 1;
  -webkit-box-orient: vertical;
}

.avatar-actions {
  display: flex;
  gap: 10px;
  margin-top: 14px;
}

.avatar-btn {
  flex: 1;
  height: 54px;
  font-size: 17px;
  border-radius: 14px;
}

.avatar-btn.primary {
  color: #ffffff;
  background: #0d9488;
  border-color: #0d9488;
}

.avatar-btn.primary:hover {
  background: #0a776e;
  border-color: #0a776e;
  color: #ffffff;
}

.evidence-card {
  background: #ffffff;
  border-radius: 20px;
  padding: 16px 18px;
  color: #10302c;
  box-shadow: 0 12px 30px rgba(6, 40, 36, 0.18);
}

.evidence-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 18px;
  font-weight: 600;
}

.evidence-count {
  color: #0d9488;
  font-variant-numeric: tabular-nums;
}

.evidence-steps {
  display: flex;
  gap: 10px;
  margin-top: 12px;
}

.evidence-step {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 10px;
  background: #f5f7f9;
  font-size: 16px;
  color: #5b6b73;
}

.evidence-step.done {
  background: #e6f4f2;
  color: #0d9488;
  font-weight: 600;
}

.step-dot {
  width: 26px;
  height: 26px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 15px;
  color: #ffffff;
  background: #dfe5ea;
}

.evidence-step.done .step-dot {
  background: #0d9488;
}

.photo-input {
  display: none;
}

.photo-area {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 12px;
}

.photo-thumb {
  width: 72px;
  height: 72px;
  object-fit: cover;
  border-radius: 10px;
  border: 2px solid #b3e0db;
}

.photo-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.photo-btn {
  height: 52px;
  font-size: 17px;
  border-radius: 12px;
}

.photo-tip {
  margin: 10px 0 0;
  font-size: 14px;
  color: #5b6b73;
}

.verify-box {
  margin-top: 12px;
  padding: 12px 14px;
  border-radius: 14px;
  border: 1px solid #cbd5e1;
  background: #f8fafc;
}

.verify-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.verify-tag {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 14px;
  font-weight: 600;
  background: #e2e8f0;
  color: #475569;
}

.verify-score {
  font-size: 13px;
  color: #64748b;
}

.verify-detail {
  margin: 8px 0 0;
  font-size: 14px;
  line-height: 1.6;
  color: #334155;
}

.verify-ocr {
  margin: 6px 0 0;
  font-size: 13px;
  color: #64748b;
  word-break: break-all;
}

.verify-box.matched {
  border-color: #99f6e4;
  background: #f0fdfa;
}

.verify-box.matched .verify-tag {
  background: #ccfbf1;
  color: #0f766e;
}

.verify-box.mismatch {
  border-color: #fecaca;
  background: #fef2f2;
}

.verify-box.mismatch .verify-tag {
  background: #fee2e2;
  color: #b91c1c;
}

.verify-box.uncertain {
  border-color: #fde68a;
  background: #fffbeb;
}

.verify-box.uncertain .verify-tag {
  background: #fef3c7;
  color: #b45309;
}

.verify-box.unreadable,
.verify-box.degraded,
.verify-box.unverified {
  border-color: #cbd5e1;
  background: #f8fafc;
}

.evidence-done {
  display: inline-block;
  margin-top: 14px;
  padding: 7px 16px;
  border-radius: 999px;
  font-size: 16px;
  color: #5b6b73;
  background: #eef2f6;
}

.evidence-done.both {
  color: #0d9488;
  background: #e6f4f2;
  font-weight: 600;
}

.card {
  background: #ffffff;
  border-radius: 20px;
  padding: 22px 20px;
  color: #10302c;
  box-shadow: 0 12px 30px rgba(6, 40, 36, 0.18);
}

.due-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.due-label {
  font-size: 21px;
  font-weight: 600;
  color: #0d9488;
}

.due-time {
  font-size: 40px;
  font-weight: 700;
  color: #10302c;
  font-variant-numeric: tabular-nums;
}

.pill-name {
  margin-top: 14px;
  font-size: 30px;
  font-weight: 700;
  line-height: 1.35;
}

.pill-dose {
  margin-top: 8px;
  font-size: 20px;
  color: #45565e;
}

.tts-btn {
  margin-top: 18px;
  width: 100%;
  height: 60px;
  font-size: 19px;
  font-weight: 600;
  color: #0d9488;
  background: #e6f4f2;
  border: 1px solid #b3e0db;
  border-radius: 14px;
}

.tts-btn:hover {
  background: #d5eeea;
  color: #0a776e;
}

.tts-tip {
  margin: 10px 0 0;
  font-size: 16px;
  color: #5b6b73;
  text-align: center;
}

.talk-zone {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 8px 0 4px;
}

.speech-row {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  margin-bottom: 10px;
}

.speech-btn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 9px 20px;
  font-size: 16px;
  font-weight: 600;
  color: #0f766e;
  background: rgba(13, 148, 136, 0.1);
  border: 1px solid rgba(13, 148, 136, 0.35);
  border-radius: 999px;
  cursor: pointer;
  transition: background 0.2s ease, color 0.2s ease;
}

.speech-btn.listening {
  color: #ffffff;
  background: #0d9488;
  border-color: #0d9488;
}

.speech-dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background: currentColor;
}

.speech-btn.listening .speech-dot {
  animation: speech-pulse 1.2s ease-in-out infinite;
}

@keyframes speech-pulse {
  0%, 100% { opacity: 1; transform: scale(1); }
  50% { opacity: 0.35; transform: scale(1.4); }
}

.speech-tip {
  margin: 0;
  font-size: 15px;
  color: #5b6b73;
  text-align: center;
}

.talk-hint {
  margin: 0 0 18px;
  font-size: 20px;
  font-weight: 600;
  color: #ffffff;
  text-align: center;
  text-shadow: 0 2px 8px rgba(4, 30, 27, 0.4);
}

.talk-btn {
  position: relative;
  width: 236px;
  height: 236px;
  border: none;
  border-radius: 50%;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: #ffffff;
  background: linear-gradient(150deg, #fbbf24, #f59e0b 55%, #d97706);
  box-shadow: 0 18px 44px rgba(120, 70, 5, 0.5), inset 0 -6px 18px rgba(120, 70, 5, 0.25);
  transition: transform 0.12s ease, background 0.2s ease, color 0.2s ease;
  -webkit-tap-highlight-color: transparent;
  touch-action: none;
  user-select: none;
}

.talk-btn::after {
  content: '';
  position: absolute;
  inset: 10px;
  border: 2px dashed rgba(255, 255, 255, 0.55);
  border-radius: 50%;
  pointer-events: none;
}

.talk-btn.talk-btn:active {
  transform: scale(0.97);
}

.talk-btn.holding {
  background: linear-gradient(150deg, #34d399, #0d9488 60%, #0f766e);
  box-shadow: 0 18px 44px rgba(6, 78, 59, 0.55), inset 0 -6px 18px rgba(6, 78, 59, 0.25);
}

.talk-btn.processing {
  opacity: 0.7;
}

.talk-title {
  font-size: 30px;
  font-weight: 700;
  letter-spacing: 2px;
  font-variant-numeric: tabular-nums;
}

.talk-sub {
  font-size: 16px;
  opacity: 0.92;
}

.ring {
  position: absolute;
  inset: -10px;
  border-radius: 50%;
  border: 3px solid rgba(251, 191, 36, 0.75);
  animation: pulse 1.4s ease-out infinite;
}

.ring-2 {
  inset: -22px;
  border-color: rgba(251, 191, 36, 0.35);
  animation-delay: 0.35s;
}

@keyframes pulse {
  0% {
    transform: scale(0.94);
    opacity: 0.9;
  }
  70% {
    transform: scale(1.06);
    opacity: 0;
  }
  100% {
    opacity: 0;
  }
}

.talk-status {
  margin-top: 18px;
  font-size: 16px;
  color: rgba(255, 255, 255, 0.9);
}

.fallback-zone {
  margin-top: 16px;
  padding: 14px 16px;
  width: 100%;
  background: rgba(255, 255, 255, 0.14);
  border: 1px solid rgba(255, 255, 255, 0.35);
  border-radius: 16px;
  text-align: center;
}

.fallback-tip {
  margin: 0 0 10px;
  font-size: 17px;
  color: #ffffff;
}

.fallback-actions {
  display: flex;
  gap: 10px;
}

.fallback-btn {
  flex: 1;
  height: 56px;
  font-size: 18px;
  border-radius: 12px;
}

.fallback-btn.primary {
  color: #0f766e;
  background: #ffffff;
  border-color: #ffffff;
  font-weight: 600;
}

.fallback-btn.primary:hover {
  color: #0a776e;
  background: #e6f4f2;
  border-color: #e6f4f2;
}

.success-card {
  background: #ffffff;
  border-radius: 20px;
  padding: 34px 24px 30px;
  text-align: center;
  color: #10302c;
  box-shadow: 0 12px 30px rgba(6, 40, 36, 0.18);
}

.check {
  width: 96px;
  height: 96px;
  margin: 0 auto 18px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 52px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #14b8a6, #0d9488);
}

.success-card h2 {
  margin: 0 0 10px;
  font-size: 32px;
}

.success-time {
  margin: 0;
  font-size: 19px;
  color: #45565e;
}

.quote {
  margin: 20px 0 0;
  padding: 14px 16px;
  font-size: 21px;
  color: #0f766e;
  background: #e6f4f2;
  border-radius: 12px;
}

.success-tip {
  margin: 16px 0 0;
  font-size: 16px;
  color: #5b6b73;
}

.reset-btn {
  margin-top: 22px;
  width: 100%;
  height: 58px;
  font-size: 19px;
  border-radius: 14px;
}

.elder-footer {
  text-align: center;
  font-size: 12px;
  color: rgba(255, 255, 255, 0.6);
}

.sos-zone {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}

.sos-btn {
  width: 100%;
  min-height: 88px;
  border: none;
  border-radius: 18px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  color: #ffffff;
  background: linear-gradient(135deg, #ef4444, #b91c1c);
  box-shadow: 0 12px 28px rgba(120, 20, 20, 0.45);
  transition: transform 0.12s ease, opacity 0.2s ease;
  -webkit-tap-highlight-color: transparent;
}

.sos-btn:active {
  transform: scale(0.98);
}

.sos-btn:disabled {
  opacity: 0.72;
  cursor: default;
}

.sos-main {
  font-size: 26px;
  font-weight: 700;
  letter-spacing: 2px;
}

.sos-sub {
  font-size: 15px;
  opacity: 0.9;
}

.sos-last {
  margin: 0;
  font-size: 15px;
  color: rgba(255, 255, 255, 0.85);
}

/* 离线打卡提示 */
.offline-banner {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 16px;
  font-size: 16px;
  line-height: 1.5;
  color: #78350f;
  background: #fef3c7;
  border: 1px solid #fcd34d;
  border-radius: 14px;
}

.offline-banner.offline {
  color: #7f1d1d;
  background: #fee2e2;
  border-color: #fca5a5;
}

.offline-dot {
  flex: none;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: currentColor;
  animation: offlineBlink 1.2s ease-in-out infinite;
}

@keyframes offlineBlink {
  50% {
    opacity: 0.3;
  }
}

/* 今日用药时间轴 */
.today-card {
  background: #ffffff;
  border-radius: 20px;
  padding: 16px 18px 14px;
  color: #10302c;
  box-shadow: 0 12px 30px rgba(6, 40, 36, 0.18);
}

.today-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.today-title {
  font-size: 21px;
  font-weight: 700;
}

.today-count {
  font-size: 15px;
  color: #0d9488;
  font-weight: 600;
}

.today-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 12px;
}

.today-skeleton {
  height: 54px;
  border-radius: 12px;
  opacity: 0.6;
}

.today-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 12px;
  background: #f5f8f8;
  border: 1px solid #e4eceb;
}

.today-time {
  flex: none;
  font-size: 18px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  color: #10302c;
}

.today-name {
  flex: 1;
  min-width: 0;
  font-size: 18px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.today-dose {
  flex: none;
  font-size: 14px;
  color: #5b6b73;
}

.today-state {
  flex: none;
  padding: 4px 10px;
  font-size: 14px;
  font-weight: 600;
  border-radius: 999px;
  color: #45565e;
  background: #e6ebee;
}

.today-item.taken {
  background: #e6f4f2;
  border-color: #b3e0db;
}

.today-item.taken .today-state {
  color: #ffffff;
  background: #0d9488;
}

.today-item.pending {
  background: #fff7e6;
  border-color: #fcd34d;
}

.today-item.pending .today-state,
.today-item.attention .today-state {
  color: #ffffff;
  background: #d97706;
}

.today-item.missed {
  background: #fee2e2;
  border-color: #fca5a5;
}

.today-item.missed .today-state {
  color: #ffffff;
  background: #dc2626;
}

.today-empty {
  margin-top: 10px;
  font-size: 16px;
  color: #5b6b73;
}

.today-tip {
  margin: 10px 0 0;
  font-size: 16px;
  color: #0f766e;
  font-weight: 600;
}

/* 亲人一键拨号 */
.family-item {
  border: none;
  background: transparent;
  padding: 0;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
}

.family-item:active {
  transform: scale(0.96);
}

.family-call {
  padding: 2px 10px;
  font-size: 13px;
  font-weight: 600;
  color: #0f766e;
  background: #ffffff;
  border-radius: 999px;
}

.family-tip {
  margin: 12px 0 0;
  font-size: 14px;
  color: rgba(255, 255, 255, 0.8);
  text-align: center;
}

/* 到点全屏强提醒 */
.remind-mask {
  position: fixed;
  inset: 0;
  z-index: 3000;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  background: rgba(3, 32, 28, 0.92);
}

.remind-panel {
  width: 100%;
  max-width: 420px;
  padding: 30px 24px 24px;
  text-align: center;
  color: #10302c;
  background: #ffffff;
  border: 4px solid #f59e0b;
  border-radius: 24px;
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.45);
  animation: remindPop 0.28s ease-out;
}

@keyframes remindPop {
  from {
    transform: scale(0.9);
    opacity: 0;
  }
  to {
    transform: scale(1);
    opacity: 1;
  }
}

.remind-label {
  font-size: 26px;
  font-weight: 700;
  color: #b45309;
  letter-spacing: 2px;
}

.remind-time {
  margin-top: 8px;
  font-size: 62px;
  font-weight: 800;
  line-height: 1.1;
  color: #10302c;
  font-variant-numeric: tabular-nums;
}

.remind-name {
  margin-top: 12px;
  font-size: 34px;
  font-weight: 700;
  line-height: 1.3;
  word-break: break-all;
}

.remind-dose {
  margin-top: 6px;
  font-size: 21px;
  color: #45565e;
}

.remind-tip {
  margin: 16px 0 0;
  font-size: 18px;
  line-height: 1.6;
  color: #5b6b73;
}

.remind-primary {
  width: 100%;
  min-height: 82px;
  margin-top: 20px;
  border: none;
  border-radius: 16px;
  font-size: 25px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #14b8a6, #0d9488);
  box-shadow: 0 12px 26px rgba(6, 120, 105, 0.35);
  cursor: pointer;
}

.remind-secondary {
  width: 100%;
  min-height: 62px;
  margin-top: 12px;
  border: 2px solid #0d9488;
  border-radius: 14px;
  font-size: 20px;
  font-weight: 600;
  color: #0d9488;
  background: #ffffff;
  cursor: pointer;
}

.remind-close {
  margin-top: 12px;
  padding: 8px 16px;
  font-size: 16px;
  color: #8a9199;
  background: transparent;
  border: none;
  text-decoration: underline;
  cursor: pointer;
}

.remind-primary:active,
.remind-secondary:active {
  transform: scale(0.98);
}
</style>

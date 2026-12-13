import { onBeforeUnmount, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { realignLipSync, simulateLipSync, stopLipSync } from './useLipSync'
import { splitSentences } from './useSpeechQueue'
import { extractAfterWake } from '../utils/wakeWord'
import { loadVoices, pickBestVoice } from '../utils/voicePicker'
import { playBrowserSpeech } from '../utils/browserSpeech'

const AUTO_READ_KEY = 'agent-auto-read'

function readAutoRead() {
  try {
    return localStorage.getItem(AUTO_READ_KEY) === '1'
  } catch {
    return false
  }
}

/** 自动朗读是全局偏好：首页与助手页共享同一状态，切换页面后保持 */
const autoRead = ref(readAutoRead())

/** 是否正在朗读：智能体形象据此切到「说话」状态 */
export const speaking = ref(false)

/** 当前这一轮朗读的句子链，用来忽略被 cancel 掉的旧句子回调 */
let chain = null

/**
 * 朗读回答：去掉 Markdown 标记并截断，只看前 240 字避免过长播报。
 * rate/pitch 给「换一个说话人」的场景用：陪练页的王秀兰 72 岁，语速要慢一些、
 * 声音沉一些，否则老人和家庭端助手是同一副嗓子。
 * @param {string} text
 * @param {{ rate?: number, pitch?: number }} options
 */
export function speak(text, { rate = 1, pitch = 1 } = {}) {
  if (typeof window === 'undefined' || !window.speechSynthesis || !text) {
    speaking.value = false
    stopLipSync()
    return
  }
  window.speechSynthesis.cancel()
  chain?.stop()
  const plain = String(text).replace(/[*#>`]/g, '').slice(0, 240)
  const sentences = splitSentences(plain)
  if (!sentences.length) return
  // 系统默认音色常常是 SAPI 的「慧慧」，换成本机里最像真人的中文音色
  const voice = pickBestVoice(loadVoices(), { lang: 'zh-CN' })
  speaking.value = true
  chain = playBrowserSpeech(sentences, {
    gap: 120,
    // onend 丢失时的兜底：按语速估算上限，超时强制进入下一句，避免状态卡在 speaking
    timeoutFor(sentence) {
      return Math.max(4000, (sentence.length * 210) / Math.max(0.5, rate) + 2500)
    },
    build(sentence) {
      const utterance = new SpeechSynthesisUtterance(sentence)
      utterance.lang = 'zh-CN'
      utterance.rate = rate
      utterance.pitch = pitch
      if (voice) utterance.voice = voice
      // 字符级边界事件：浏览器说「正在读第 N 个字」时把包络拉回对的位置，
      // 修掉固定语速表与真实语音之间的累积漂移（远程音色差异最大）。
      utterance.onboundary = (event) => {
        const index = Number(event?.charIndex)
        if (Number.isFinite(index)) realignLipSync(sentence, index)
      }
      return utterance
    },
    // 真正出声了才动嘴：浏览器可能把这次 speak 丢掉，那时嘴不能空张一长段
    onStart(sentence) {
      // rate 必须与 utterance.rate 一致，否则慢速播报会「声已停、嘴还在动」
      simulateLipSync(sentence, { rate })
    },
    onAllDone() {
      chain = null
      speaking.value = false
      stopLipSync()
    }
  })
}

/**
 * 立刻掐断朗读，并作废当前那一句。
 * 只调 speechSynthesis.cancel() 不够：被取消的句子 onend 仍会晚到，
 * 它会把紧接着开始的新一句的状态和口型一起抹掉。
 */
export function stopSpeak() {
  chain?.stop()
  chain = null
  try {
    window.speechSynthesis?.cancel()
  } catch {
    // 无语音合成的环境忽略
  }
  speaking.value = false
  stopLipSync()
}

/**
 * 语音提问 + 自动朗读（Chrome/Edge）。
 * @param {{
 *   onResult?: (text: string, isFinal?: boolean) => void,
 *   onWake?: (wake: string) => void
 * }} options onResult 拿到的是「唤醒词之后」的内容；onWake 只在用户单喊名字时触发
 *
 * 两种模式：
 * 1. 默认：点一次说一句，识别结果回填输入框，和以前一致；
 * 2. handsFree：常驻聆听，喊「小犀」唤醒后连续对话，插话即打断播报，
 *    识别器静默断开会自动重连。唤醒窗口 2 分钟，避免环境人声一直被当成指令。
 */
export function useSpeech({ onResult, onWake } = {}) {
  const SpeechRecognitionCtor = window.SpeechRecognition || window.webkitSpeechRecognition
  const supported = Boolean(SpeechRecognitionCtor)
  const listening = ref(false)
  const interimText = ref('')
  const handsFree = ref(false)
  const awake = ref(false)
  let recognition = null
  let generation = 0
  let manualStop = true
  let restartTimer = null
  let awakeUntil = 0
  const WAKE_WINDOW_MS = 120000

  function clearRestart() {
    if (restartTimer) {
      clearTimeout(restartTimer)
      restartTimer = null
    }
  }

  function stopVoiceInput() {
    manualStop = true
    clearRestart()
    generation += 1
    if (recognition) {
      recognition.onresult = null
      recognition.onerror = null
      recognition.onend = null
      try {
        recognition.abort()
      } catch {
        // 已结束的实例 abort 可能抛错，忽略
      }
      recognition = null
    }
    listening.value = false
    interimText.value = ''
    handsFree.value = false
    awake.value = false
  }

  /** 旧名保留：页面卸载时与 stopVoiceInput 等价 */
  const stopListening = stopVoiceInput

  function toggleAutoRead() {
    autoRead.value = !autoRead.value
    try {
      localStorage.setItem(AUTO_READ_KEY, autoRead.value ? '1' : '0')
    } catch {
      // 隐私模式下写入失败不影响本次会话
    }
    if (!autoRead.value) {
      stopSpeak()
    }
    ElMessage.success(autoRead.value ? '已开启自动朗读' : '已关闭自动朗读')
  }

  /** 建一个识别实例；静默断开后在 onend 里按需重建 */
  function openRecognition() {
    const myGen = ++generation
    const rec = new SpeechRecognitionCtor()
    recognition = rec
    rec.lang = 'zh-CN'
    rec.interimResults = true
    rec.continuous = handsFree.value
    // 识别器会把一句话分几次吐：先说半句，再补后半句。
    // 只在「本次增量」上截唤醒词会把前半句盖掉，所以按定稿/未定稿分别累积。
    let finalized = ''
    let lastFinalIndex = -1
    rec.onresult = (event) => {
      if (myGen !== generation) return
      let interim = ''
      let isFinal = false
      for (let i = event.resultIndex; i < event.results.length; i += 1) {
        const result = event.results[i]
        const chunk = result[0].transcript
        if (result.isFinal) {
          // 同一条结果只会定稿一次，防止重复追加整句
          if (i > lastFinalIndex) {
            finalized += chunk
            lastFinalIndex = i
          }
          isFinal = true
        } else {
          interim += chunk
        }
      }
      const full = finalized + interim
      interimText.value = full
      // 只保留唤醒词之后的内容：开口前的「嗯、那个」和旁人说话不进问题；
      // 只剩唤醒词时当作唤起，不提交空句子
      const { hit, wake, rest, wakeOnly } = extractAfterWake(full)
      if (handsFree.value) {
        if (!awake.value) {
          // 未唤醒前的环境人声一律忽略
          if (!hit) return
          awake.value = true
          awakeUntil = Date.now() + WAKE_WINDOW_MS
        } else if (Date.now() > awakeUntil && !hit) {
          // 唤醒窗口过期，重新回到「等名字」状态
          awake.value = false
          return
        }
        if (hit && wakeOnly) {
          if (isFinal) {
            onWake?.(wake)
            finalized = ''
            lastFinalIndex = event.results.length - 1
            interimText.value = ''
          }
          return
        }
      } else if (hit && wakeOnly) {
        // 单次模式里只喊名字：当作唤起，不提交空问题
        if (isFinal) onWake?.(wake)
        return
      }
      const text = hit ? rest : full
      if (!text.trim()) return
      // 第二个参数告诉调用方这句话是否已经说完：语音对话据此自动发送，避免把半句话发出去
      onResult?.(text, isFinal)
      if (isFinal) {
        interimText.value = ''
        finalized = ''
        lastFinalIndex = event.results.length - 1
      }
    }
    rec.onerror = (event) => {
      const error = event?.error || ''
      if (error === 'not-allowed' || error === 'service-not-allowed') {
        ElMessage.warning('麦克风权限被拒绝，请在地址栏允许麦克风后重试')
        stopVoiceInput()
        return
      }
      // 静默/主动中断交给 onend 重连，不弹提示
      if (error === 'no-speech' || error === 'aborted') return
      listening.value = false
      ElMessage.warning(`语音识别未成功：${error || '请检查麦克风权限'}`)
    }
    rec.onend = () => {
      listening.value = false
      if (manualStop || myGen !== generation) return
      if (!handsFree.value) return
      if (restartTimer) clearTimeout(restartTimer)
      restartTimer = setTimeout(() => {
        restartTimer = null
        if (!manualStop && handsFree.value) openRecognition()
      }, 300)
    }
    listening.value = true
    try {
      rec.start()
    } catch {
      listening.value = false
    }
  }

  /**
   * 开始聆听。
   * @param {{ handsFree?: boolean }} options handsFree=true 为连续对话模式
   */
  function startVoiceInput(options = {}) {
    if (!supported) {
      ElMessage.warning('当前浏览器不支持语音识别，建议使用 Chrome 或 Edge')
      return
    }
    const free = Boolean(options?.handsFree)
    if (listening.value) {
      if (!free) {
        recognition?.stop()
        return
      }
      if (handsFree.value) {
        // 已在连续对话中，不重建实例
        return
      }
      // 从单次模式切到连续对话：先彻底关掉旧实例，避免两个识别器抢麦克风
      stopVoiceInput()
    }
    // 打断（barge-in）：用户一开口就让数字人闭嘴，不必等她说完。
    stopSpeak()
    clearRestart()
    manualStop = false
    handsFree.value = free
    // 两分钟内的连续追问不需要重新喊名字
    awake.value = free ? Date.now() < awakeUntil : true
    openRecognition()
  }

  onBeforeUnmount(() => {
    stopVoiceInput()
    stopSpeak()
  })

  return {
    supported,
    listening,
    interimText,
    handsFree,
    awake,
    autoRead,
    speaking,
    speak,
    stopSpeak,
    startVoiceInput,
    stopVoiceInput,
    toggleAutoRead
  }
}

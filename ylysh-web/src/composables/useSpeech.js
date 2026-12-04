import { onBeforeUnmount, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { simulateLipSync, stopLipSync } from './useLipSync'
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
    build(sentence) {
      const utterance = new SpeechSynthesisUtterance(sentence)
      utterance.lang = 'zh-CN'
      utterance.rate = rate
      utterance.pitch = pitch
      if (voice) utterance.voice = voice
      return utterance
    },
    // 真正出声了才动嘴：浏览器可能把这次 speak 丢掉，那时嘴不能空张一长段
    onStart(sentence) {
      simulateLipSync(sentence)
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
 */
export function useSpeech({ onResult, onWake } = {}) {
  const SpeechRecognitionCtor = window.SpeechRecognition || window.webkitSpeechRecognition
  const supported = Boolean(SpeechRecognitionCtor)
  const listening = ref(false)
  let recognition = null

  function stopListening() {
    if (recognition) {
      recognition.onresult = null
      recognition.onerror = null
      recognition.onend = null
      recognition.abort()
      recognition = null
    }
    listening.value = false
  }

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

  function startVoiceInput() {
    if (!supported) {
      ElMessage.warning('当前浏览器不支持语音识别，建议使用 Chrome 或 Edge')
      return
    }
    if (listening.value) {
      recognition?.stop()
      return
    }
    // 打断（barge-in）：用户一开口就让数字人闭嘴，不必等她说完。
    // 对应 GMTalker 在识别到首字时 cancel_all 的做法，这里用按钮触发麦克风即视为开口。
    stopSpeak()
    recognition = new SpeechRecognitionCtor()
    recognition.lang = 'zh-CN'
    recognition.interimResults = true
    recognition.continuous = false
    // 识别器会把一句话分几次吐：先说半句，再补后半句。
    // 只在「本次增量」上截唤醒词会把前半句盖掉，所以按定稿/未定稿分别累积。
    let finalized = ''
    let lastFinalIndex = -1
    recognition.onresult = (event) => {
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
      // 只保留唤醒词之后的内容：开口前的「嗯、那个」和旁人说话不进问题；
      // 只剩唤醒词时当作唤起，不提交空句子
      const { hit, wake, rest, wakeOnly } = extractAfterWake(full)
      if (hit) {
        if (wakeOnly) {
          if (isFinal) onWake?.(wake)
          return
        }
        // 第二个参数告诉调用方这句话是否已经说完：数字人陪练据此自动发送，避免把半句话发出去
        onResult?.(rest, isFinal)
        return
      }
      onResult?.(full, isFinal)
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

  onBeforeUnmount(() => {
    stopListening()
    stopSpeak()
  })

  return { supported, listening, autoRead, speaking, speak, stopSpeak, startVoiceInput, toggleAutoRead }
}

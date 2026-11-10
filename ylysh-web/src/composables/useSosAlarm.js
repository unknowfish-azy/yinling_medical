import { onBeforeUnmount, onMounted, ref, watch } from 'vue'

/** 循环警报音间隔 */
const ALARM_INTERVAL = 2400

/**
 * 呼救警报音：Web Audio 合成，无需音频文件。
 * 呼救看板与全局呼救监听共用，避免两处重复维护音频逻辑。
 *
 * @param {() => boolean} isMuted 由调用方决定当前是否静音
 */
export function useSosAlarm(isMuted = () => false) {
  const muted = ref(false)

  let audioCtx = null
  let alarmTimer = null

  function ensureAudioCtx() {
    const Ctx = window.AudioContext || window.webkitAudioContext
    if (!Ctx) return null
    if (!audioCtx) audioCtx = new Ctx()
    if (audioCtx.state === 'suspended') audioCtx.resume()
    return audioCtx
  }

  /** 三声急促警报音 */
  function playBeep() {
    if (isMuted() || muted.value) return
    const ctx = ensureAudioCtx()
    if (!ctx) return
    const start = ctx.currentTime
    ;[
      [0, 880],
      [0.22, 1174],
      [0.44, 880]
    ].forEach(([offset, freq]) => {
      const osc = ctx.createOscillator()
      const gain = ctx.createGain()
      osc.type = 'sine'
      osc.frequency.value = freq
      gain.gain.setValueAtTime(0.0001, start + offset)
      gain.gain.exponentialRampToValueAtTime(0.32, start + offset + 0.02)
      gain.gain.exponentialRampToValueAtTime(0.0001, start + offset + 0.2)
      osc.connect(gain).connect(ctx.destination)
      osc.start(start + offset)
      osc.stop(start + offset + 0.24)
    })
  }

  /** 循环响铃：用于强提醒弹窗，直到用户处理或静音 */
  function startAlarm() {
    if (alarmTimer || isMuted() || muted.value) return
    playBeep()
    alarmTimer = window.setInterval(playBeep, ALARM_INTERVAL)
  }

  function stopAlarm() {
    if (alarmTimer) {
      window.clearInterval(alarmTimer)
      alarmTimer = null
    }
  }

  watch(muted, (value) => {
    if (value) stopAlarm()
  })

  onMounted(() => {
    // 浏览器要求先有用户手势才能播放声音
    document.addEventListener('pointerdown', ensureAudioCtx, { once: true })
  })

  onBeforeUnmount(() => {
    stopAlarm()
    document.removeEventListener('pointerdown', ensureAudioCtx)
    if (audioCtx) audioCtx.close()
    audioCtx = null
  })

  return { muted, ensureAudioCtx, playBeep, startAlarm, stopAlarm }
}

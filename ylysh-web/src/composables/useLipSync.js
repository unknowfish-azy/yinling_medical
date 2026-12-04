/**
 * 音频驱动口型（数字人的「嘴跟着声音动」）。
 *
 * 借鉴 GMTalker 的做法：口型不靠「说多久就抖多久」的固定动画，而是从正在播放的
 * 音频里逐帧取出能量，映射成张嘴量；识别不到音频时（浏览器 speechSynthesis
 * 拿不到音频流），用文本音节节奏合成一条包络，保证「有声音就有嘴型」。
 *
 * 三个约束：
 * 1. 只有一份驱动：同页多处播报共用一个 AudioContext，不能各建一个（浏览器上限 6 个）；
 * 2. 失败必须降级：createMediaElementSource 可能因跨域/自动播放策略抛错，
 *    抛错就切到音节包络，嘴型照动，只是不再严格对齐音量；
 * 3. reduce-motion 下不改几何：口型固定半开，不逐帧抖动。
 */

import { readonly, ref } from 'vue'

/** 张嘴量 0..1：0 是闭口，1 是张到最大 */
const level = ref(0)
/** 展唇程度 0..1：0 是圆唇（o/u），1 是展唇（a/i），用来微调嘴的宽度 */
const wide = ref(0)
/** 是否正在驱动（调用方据此判断要不要给形象上「说话」态） */
const active = ref(false)

export const lipLevel = readonly(level)
export const lipWide = readonly(wide)
export const lipActive = readonly(active)

/* ============================ 纯函数（可单测） ============================ */

/** 时域采样点（0..255，128 为静音）→ 张嘴量。语音 RMS 集中在 0.02~0.22，超出按满张算 */
export function rmsToLevel(samples) {
  if (!samples || !samples.length) return 0
  let sum = 0
  for (let i = 0; i < samples.length; i += 1) {
    const v = (samples[i] - 128) / 128
    sum += v * v
  }
  const rms = Math.sqrt(sum / samples.length)
  const shaped = (rms - 0.012) / 0.14
  return shaped <= 0 ? 0 : shaped >= 1 ? 1 : shaped
}

/**
 * 频域采样 → 展唇程度。只靠能量分不出「啊/衣」和「哦/乌」：两者一样响，
 * 但前者 F2 高（2 kHz 附近），后者能量压在 500 Hz 以下。
 * 取两段的平均能量比，映射到 0..1；静音或全是噪声时返回 null，交给调用方沿用上次宽度。
 * @param {Uint8Array|number[]} bins getByteFrequencyData 的结果（0..255）
 * @param {number} sampleRate
 * @param {number} fftSize
 * @returns {number|null}
 */
export function spectrumToWide(bins, sampleRate = 48000, fftSize = 512) {
  if (!bins || !bins.length) return null
  const binHz = sampleRate / fftSize
  let lowSum = 0
  let lowCount = 0
  let highSum = 0
  let highCount = 0
  for (let i = 1; i < bins.length; i += 1) {
    const hz = i * binHz
    if (hz < 250 || hz > 3400) continue
    const v = bins[i] / 255
    if (hz <= 900) {
      lowSum += v
      lowCount += 1
    } else if (hz >= 1400) {
      highSum += v
      highCount += 1
    }
  }
  if (!lowCount || !highCount) return null
  const low = lowSum / lowCount
  const high = highSum / highCount
  // 两段都没什么能量：静音、纯低频嗡声，别拿噪声去猜元音
  if (low + high < 0.03) return null
  // 正常语音的高频段占比大约 0.08~0.5，映射到 0..1
  const ratio = high / (low + high)
  const shaped = (ratio - 0.1) / 0.4
  return shaped <= 0 ? 0 : shaped >= 1 ? 1 : shaped
}

/**
 * 张嘴量 → 嘴的椭圆半径（viewBox 120 宽的人脸）。
 * 宽度也随张嘴量长：只把高度拉开会得到一个「圆点」，像在惊讶而不是在说话；
 * 闭嘴时压成一条细缝，与微笑弧的收口高度对齐。
 */
export function mouthShape(lv, wd) {
  const l = lv <= 0 ? 0 : lv >= 1 ? 1 : lv
  const w = wd <= 0 ? 0 : wd >= 1 ? 1 : wd
  return {
    rx: Number((3.4 + 1 * w + 1.7 * l).toFixed(2)),
    ry: Number((0.95 + 4.3 * l).toFixed(2))
  }
}

/**
 * 逐帧平滑：张嘴快、收嘴慢。
 * 语音起音是瞬时的（慢了会「声音先到、嘴后张」），收音有混响尾巴（快了像抽搐）。
 */
export function smoothLevel(prev, target, dtMs) {
  const dt = Math.max(0, Math.min(64, dtMs))
  const attack = 1 - Math.exp(-dt / 26)
  const release = 1 - Math.exp(-dt / 95)
  const k = target > prev ? attack : release
  return prev + (target - prev) * k
}

const PAUSE = { '，': 190, ',': 190, '、': 150, '；': 190, ';': 190, '：': 170, ':': 170, '。': 320, '.': 320, '！': 320, '!': 320, '？': 320, '?': 320 }
/** 中文 TTS 大约每秒 4.6 个字，一个字就是一拍 */
const CJK_MS = 210

/**
 * 由文本排出音节表：[{ at, dur, amp }]，单位毫秒。
 * amp 由字码确定（同一句话每次播报口型一致，不会抖成随机噪音）。
 */
export function syllablePlan(text) {
  const src = String(text || '')
  const plan = []
  let t = 0
  for (let i = 0; i < src.length; i += 1) {
    const ch = src[i]
    if (/\s/.test(ch)) {
      t += 80
      continue
    }
    if (PAUSE[ch] != null) {
      t += PAUSE[ch]
      continue
    }
    // 一长串拉丁字母/数字按 2.5 个字符一拍切，避免整段英文只有一张嘴
    if (/[A-Za-z0-9]/.test(ch)) {
      let word = ''
      while (i < src.length && /[A-Za-z0-9'’-]/.test(src[i])) {
        word += src[i]
        i += 1
      }
      i -= 1
      const beats = Math.max(1, Math.round(word.length / 2.5))
      const dur = (CJK_MS * 0.8)
      for (let b = 0; b < beats; b += 1) {
        plan.push({ at: t, dur, amp: ampOf(word.charCodeAt(Math.min(b * 2, word.length - 1))) })
        t += dur
      }
      continue
    }
    plan.push({ at: t, dur: CJK_MS, amp: ampOf(ch.charCodeAt(0)) })
    t += CJK_MS
  }
  return plan
}

function ampOf(code) {
  // 0.42~0.98：留一点底噪般的振幅差，听起来才像人在说话而不是打点
  return 0.42 + ((code * 37) % 56) / 100
}

/** 在音节表上取 t 毫秒处的张嘴量；音节内部走「快起慢收」的包络 */
export function planLevelAt(plan, tMs) {
  if (!plan || !plan.length || tMs < 0) return 0
  for (let i = 0; i < plan.length; i += 1) {
    const s = plan[i]
    if (tMs < s.at) return 0
    if (tMs < s.at + s.dur) {
      const p = (tMs - s.at) / s.dur
      const shape = p < 0.28 ? p / 0.28 : 1 - (p - 0.28) / 0.72
      return Math.max(0, Math.min(1, s.amp * shape))
    }
  }
  return 0
}

/** 音节表总时长：onend 迟到时用它兜底收口 */
export function planDuration(plan) {
  if (!plan || !plan.length) return 0
  const last = plan[plan.length - 1]
  return last.at + last.dur
}

/* ============================== 运行时驱动 ============================== */

let ctx = null
let analyser = null
let timeBuf = null
let freqBuf = null
let source = null
/** 同一个 <audio> 只能建一次 MediaElementSource，按元素缓存，重播时才不会静默失效 */
const sourceCache = new WeakMap()
let rafId = 0
let lastTs = 0

let mode = 'idle' // idle | media | plan
let plan = null
let planStart = 0
let sawEnergy = false
let pendingText = ''
let startedAt = 0

let reduced = false
try {
  const mq = window.matchMedia?.('(prefers-reduced-motion: reduce)')
  reduced = Boolean(mq?.matches)
  mq?.addEventListener?.('change', (e) => {
    reduced = e.matches
    if (reduced && active.value) {
      level.value = 0.34
      wide.value = 0.4
    }
  })
} catch {
  reduced = false
}

/** 分析器与 AudioContext 建一次就复用：浏览器对同时存在的上下文数量有上限 */
function ensureGraph() {
  if (!ctx) {
    const Ctor = window.AudioContext || window.webkitAudioContext
    if (!Ctor) return null
    ctx = new Ctor()
  }
  if (!analyser) {
    analyser = ctx.createAnalyser()
    analyser.fftSize = 512
    analyser.smoothingTimeConstant = 0.55
    timeBuf = new Uint8Array(analyser.fftSize)
    freqBuf = new Uint8Array(analyser.frequencyBinCount)
    analyser.connect(ctx.destination)
  }
  return ctx
}

function startLoop() {
  if (rafId || reduced) return
  lastTs = 0
  const tick = (ts) => {
    rafId = requestAnimationFrame(tick)
    const dt = lastTs ? ts - lastTs : 16
    lastTs = ts
    let target = 0
    let wideTarget = null
    if (mode === 'media' && analyser) {
      analyser.getByteTimeDomainData(timeBuf)
      target = rmsToLevel(timeBuf)
      if (target > 0.03) sawEnergy = true
      // 自动播放策略把 AudioContext 挂在 suspended 时分析器全是静音：
      // 600ms 还没能量就别硬等，切音节包络，嘴型至少跟得上语速
      if (!sawEnergy && ts - startedAt > 600) {
        switchToPlan()
      } else if (sawEnergy && freqBuf) {
        // 有声时才分析频谱：元音「啊/衣」展唇，「哦/乌」圆唇
        analyser.getByteFrequencyData(freqBuf)
        wideTarget = spectrumToWide(freqBuf, ctx?.sampleRate || 48000, analyser.fftSize)
      }
    } else if (mode === 'plan') {
      const t = performance.now() - planStart
      target = planLevelAt(plan, t)
      if (t > planDuration(plan) + 400) target = 0
    }
    level.value = smoothLevel(level.value, target, dt)
    if (mode === 'media') {
      // 频谱这一帧不可用（静音/噪声）就退回按音量估，避免嘴宽卡在上一个元音
      const fallback = 0.32 + 0.5 * level.value
      wide.value = smoothLevel(wide.value, wideTarget == null ? fallback : wideTarget, dt * 1.6)
    } else if (mode === 'plan') {
      wide.value = smoothLevel(wide.value, 0.3 + 0.25 * Math.cos(performance.now() / 150), dt)
    } else {
      wide.value = smoothLevel(wide.value, 0, dt)
    }
  }
  rafId = requestAnimationFrame(tick)
}

function stopLoop() {
  if (rafId) cancelAnimationFrame(rafId)
  rafId = 0
  lastTs = 0
}

function switchToPlan() {
  mode = 'plan'
  plan = syllablePlan(pendingText)
  planStart = performance.now()
}

/** 只断开当前音源，分析器与上下文留着复用；下次换一段音频再接上来 */
function resetGraph() {
  try {
    source?.disconnect()
  } catch {
    /* 已断开 */
  }
  source = null
}

/** 开始驱动一段真实音频。fallbackText 用于分析器不可用时的口型兜底 */
export function startLipSync(mediaEl, fallbackText = '') {
  stopLipSync()
  pendingText = fallbackText
  sawEnergy = false
  startedAt = performance.now()
  active.value = true
  if (reduced) {
    level.value = 0.34
    wide.value = 0.4
    return
  }
  const context = ensureGraph()
  // 上下文没跑起来就别接管音频：接进一个挂起的图里，声音会整段没了，
  // 那比口型不准严重得多（宁可退回音节包络）
  if (context && mediaEl) {
    if (context.state === 'suspended') context.resume?.()
    if (context.state === 'running') {
      try {
        let node = sourceCache.get(mediaEl)
        if (!node) {
          node = context.createMediaElementSource(mediaEl)
          sourceCache.set(mediaEl, node)
        }
        node.connect(analyser)
        source = node
        mode = 'media'
        startLoop()
        return
      } catch {
        // 跨域媒体、无输出设备都会抛错，一律退回包络
        resetGraph()
      }
    }
  }
  mode = 'plan'
  plan = syllablePlan(fallbackText)
  planStart = performance.now()
  startLoop()
}

/** 没有音频流时（浏览器 speechSynthesis）按文本节奏驱动口型 */
export function simulateLipSync(text) {
  stopLipSync()
  active.value = true
  pendingText = text
  if (reduced) {
    level.value = 0.34
    wide.value = 0.4
    return
  }
  mode = 'plan'
  plan = syllablePlan(text)
  planStart = performance.now()
  startLoop()
}

/** 收口：嘴回到闭口，动画停掉 */
export function stopLipSync() {
  stopLoop()
  resetGraph()
  mode = 'idle'
  plan = null
  pendingText = ''
  active.value = false
  level.value = 0
  wide.value = 0
}

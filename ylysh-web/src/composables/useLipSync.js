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

/** 绝对静音下限：低于它一律当静音，避免电流声把嘴顶开 */
const ABS_FLOOR = 0.012
/** 连续静音多久算「真的停了」（毫秒）：短于它只是字间换气，不该闭嘴 */
const SILENCE_MS = 120

/** 张嘴量 0..1：0 是闭口，1 是张到最大 */
const level = ref(0)
/** 展唇程度 0..1：0 是圆唇（o/u），1 是展唇（a/i），用来微调嘴的宽度 */
const wide = ref(0)
/** 是否正在驱动（调用方据此判断要不要给形象上「说话」态） */
const active = ref(false)
/** 平滑前的音频 RMS（0..1），供 Face Lab 观测底噪与阈值 */
const rms = ref(0)
/** 当前是否判定为静音（连续低于动态阈值超过 SILENCE_MS） */
const silent = ref(true)
/** 当前估算的 Viseme：REST/MBP/A/I/U/O/FV/OTHER */
const viseme = ref('REST')
/** 播报会话号：每次 start/stop 自增，过期回调凭它自弃 */
const session = ref(0)
/** 播报生命周期：idle | speaking */
const speechState = ref('idle')
/** 当前动态静音门限（供 Face Lab 观测） */
const floor = ref(ABS_FLOOR)

export const lipLevel = readonly(level)
export const lipWide = readonly(wide)
export const lipActive = readonly(active)
export const lipRms = readonly(rms)
export const lipSilent = readonly(silent)
export const lipViseme = readonly(viseme)
export const lipSession = readonly(session)
export const lipState = readonly(speechState)
export const lipFloor = readonly(floor)

/** 动态门限的对外计算式：与 tick 内的判定保持一致 */
function currentFloor() {
  return Math.max(ABS_FLOOR, noiseFloor * 1.9)
}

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
 * 动态静音门限下的能量归一化：减去底噪再拉伸，避免固定阈值把环境噪声当成开口。
 * @param {number} value 原始 RMS（0..1）
 * @param {number} floor 动态底噪估计（0..1）
 * @returns {number} 0..1
 */
export function gateLevel(value, floor = 0) {
  const v = Number.isFinite(value) ? Math.max(0, value) : 0
  const f = Math.max(ABS_FLOOR, Number.isFinite(floor) ? floor * 1.9 : 0)
  if (v <= f) return 0
  const shaped = (v - f) / 0.14
  return shaped >= 1 ? 1 : shaped
}

/**
 * 频域三频段 → Viseme 近似。
 * 500 Hz 以下重：圆唇（O/U）；1.2 kHz 以上重：展唇（I）；中间占优：开口（A）。
 * 全频段都没能量返回 REST。仅用于口型形状，不作为音素识别结论。
 * @param {Uint8Array|number[]} bins
 * @param {number} sampleRate
 * @param {number} fftSize
 * @returns {{ viseme: 'REST'|'A'|'I'|'O'|'U', low: number, mid: number, high: number, energy: number }}
 */
export function estimateViseme(bins, sampleRate = 48000, fftSize = 512) {
  const empty = { viseme: 'REST', low: 0, mid: 0, high: 0, energy: 0 }
  if (!bins || !bins.length) return empty
  const binHz = sampleRate / fftSize
  let low = 0
  let lowN = 0
  let mid = 0
  let midN = 0
  let high = 0
  let highN = 0
  for (let i = 1; i < bins.length; i += 1) {
    const hz = i * binHz
    if (hz < 120 || hz > 4000) continue
    const v = bins[i] / 255
    if (hz <= 500) {
      low += v
      lowN += 1
    } else if (hz < 1200) {
      mid += v
      midN += 1
    } else {
      high += v
      highN += 1
    }
  }
  const l = lowN ? low / lowN : 0
  const m = midN ? mid / midN : 0
  const h = highN ? high / highN : 0
  const energy = l + m + h
  if (energy < 0.06) return { ...empty, low: l, mid: m, high: h, energy }
  let name = 'A'
  if (l > m * 1.35 && l > h * 1.6) name = 'U'
  else if (h > m * 1.15 && h > l * 1.1) name = 'I'
  else if (l > h * 1.5) name = 'O'
  return { viseme: name, low: l, mid: m, high: h, energy }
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
/** 中文 TTS 基准语速：rate = 1 时一个字约一拍 210ms */
const CJK_MS = 210

/**
 * 常见韵母 → 近似 Viseme。
 * 包络模式拿不到音频频谱，只能按字面猜口型形状；这是「形状近似」，不是音素识别。
 * 默认给 A（开口），避免所有字都走 OTHER 只把嘴张开 16%，看起来像在嘟囔。
 */
const PLAN_VISEMES = new Map()
function markViseme(viseme, chars) {
  for (const ch of chars) PLAN_VISEMES.set(ch, viseme)
}
markViseme('A', '啊阿哈他她它大马妈爸那拉卡沙发达塔把哪答')
markViseme('I', '一衣以已意你里西几起是时日只吃知七机其题第')
markViseme('U', '五午不无书树出住主路都图组苏读故苦护服')
markViseme('O', '我哦喔波多摸索过火说做左错国活或')

/** 单字 → 近似口型；拉丁字母按元音判定，其余按开口音兜底 */
export function planVisemeOf(char) {
  const ch = String(char || '')[0]
  if (!ch) return 'OTHER'
  if (PLAN_VISEMES.has(ch)) return PLAN_VISEMES.get(ch)
  if (/[aA]/.test(ch)) return 'A'
  if (/[iI]/.test(ch)) return 'I'
  if (/[uU]/.test(ch)) return 'U'
  if (/[oO]/.test(ch)) return 'O'
  return 'A'
}

/** rate 合法化：与 SpeechSynthesisUtterance.rate 的可选区间对齐，异常值回落到 1 */
function clampRate(rate) {
  const r = Number(rate)
  return Number.isFinite(r) && r > 0 ? Math.min(2, Math.max(0.5, r)) : 1
}

/**
 * 由文本排出音节表：[{ at, dur, amp, ci, vis }]，单位毫秒。
 * - `ci` 是该音节首字在原文中的下标，用于 onboundary 的字符级对时；
 * - `vis` 是该字的近似口型，包络模式下据此变化嘴形；
 * - `rate` 与 TTS 语速一致：rate 越小，字与停顿一起被拉长，否则老人端慢速播报
 *   会出现「声音已经说到第 8 个字、嘴还在第 5 个字」的累积性不同步。
 * @param {string} text
 * @param {{ rate?: number }} [options]
 */
export function syllablePlan(text, options = {}) {
  const src = String(text || '')
  const rate = clampRate(options.rate)
  const base = CJK_MS / rate
  const pauseScale = 1 / rate
  const plan = []
  let t = 0
  for (let i = 0; i < src.length; i += 1) {
    const ch = src[i]
    if (/\s/.test(ch)) {
      t += 80 * pauseScale
      continue
    }
    if (PAUSE[ch] != null) {
      t += PAUSE[ch] * pauseScale
      continue
    }
    // 一长串拉丁字母/数字按 2.5 个字符一拍切，避免整段英文只有一张嘴
    if (/[A-Za-z0-9]/.test(ch)) {
      const wordStart = i
      let word = ''
      while (i < src.length && /[A-Za-z0-9'’-]/.test(src[i])) {
        word += src[i]
        i += 1
      }
      i -= 1
      const beats = Math.max(1, Math.round(word.length / 2.5))
      const dur = base * 0.8
      for (let b = 0; b < beats; b += 1) {
        const offset = Math.min(b * 2, word.length - 1)
        plan.push({
          at: t,
          dur,
          amp: ampOf(word.charCodeAt(offset)),
          ci: wordStart + offset,
          vis: planVisemeOf(word[offset])
        })
        t += dur
      }
      continue
    }
    plan.push({ at: t, dur: base, amp: ampOf(ch.charCodeAt(0)), ci: i, vis: planVisemeOf(ch) })
    t += base
  }
  return plan
}

function ampOf(code) {
  // 0.42~0.98：留一点底噪般的振幅差，听起来才像人在说话而不是打点
  return 0.42 + ((code * 37) % 56) / 100
}

/**
 * 在音节表上取 t 毫秒处的口型样本：张嘴量 + 该字对应的近似口型。
 * 音节内部走「快起慢收」的包络：起音 28% 的时间张开，其余缓慢收回，
 * 与真实语音的辅音爆发—元音拖尾节奏接近。
 * @param {Array<{at:number,dur:number,amp:number,vis?:string}>} plan
 * @param {number} tMs
 * @returns {{ level: number, viseme: string }}
 */
export function planSampleAt(plan, tMs) {
  if (!plan || !plan.length || tMs < 0) return { level: 0, viseme: 'REST' }
  for (let i = 0; i < plan.length; i += 1) {
    const s = plan[i]
    if (tMs < s.at) break
    if (tMs < s.at + s.dur) {
      const p = (tMs - s.at) / s.dur
      const shape = p < 0.28 ? p / 0.28 : 1 - (p - 0.28) / 0.72
      return {
        level: Math.max(0, Math.min(1, s.amp * shape)),
        viseme: s.vis || 'A'
      }
    }
  }
  return { level: 0, viseme: 'REST' }
}

/** 在音节表上取 t 毫秒处的张嘴量（保留旧接口，内部与 planSampleAt 同源） */
export function planLevelAt(plan, tMs) {
  return planSampleAt(plan, tMs).level
}

/**
 * 字符下标 → 该字在音节表上的起始时间。
 * 用于 onboundary 对时：浏览器告诉我们「正在读第 N 个字」，
 * 由此反推包络应该走到哪个时间点，把累积漂移拉回来。
 * @param {Array<{at:number,ci?:number}>} plan
 * @param {number} charIndex
 */
export function planTimeAtChar(plan, charIndex) {
  if (!plan || !plan.length) return 0
  const idx = Number.isFinite(charIndex) ? charIndex : 0
  let time = 0
  for (let i = 0; i < plan.length; i += 1) {
    const ci = Number.isFinite(plan[i].ci) ? plan[i].ci : 0
    if (ci > idx) break
    time = plan[i].at
  }
  return time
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
/** 动态底噪估计：缓慢跟随环境噪声，静音判定不写死常数 */
let noiseFloor = 0
/** 连续静音时长（毫秒） */
let silenceMs = 0
/** 本段播报的会话号：stop 后旧 raf 回调凭它自弃 */
let mySession = 0

/** 原始 RMS（0..1），不做门限，供上层自己决定如何映射 */
export function rawRms(samples) {
  if (!samples || !samples.length) return 0
  let sum = 0
  for (let i = 0; i < samples.length; i += 1) {
    const v = (samples[i] - 128) / 128
    sum += v * v
  }
  return Math.sqrt(sum / samples.length)
}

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
  const myGen = mySession
  const tick = (ts) => {
    // 会话已切换（调用方 stop / 新一段播报）：本帧后不再续命，防止旧音频覆盖新状态
    if (myGen !== mySession) {
      rafId = 0
      return
    }
    rafId = requestAnimationFrame(tick)
    const dt = lastTs ? ts - lastTs : 16
    lastTs = ts
    let target = 0
    let wideTarget = null
    if (mode === 'media' && analyser) {
      analyser.getByteTimeDomainData(timeBuf)
      const energy = rawRms(timeBuf)
      rms.value = energy
      // 底噪跟随：低于估计就立刻压低，高于估计就极缓慢上抬，避免语音间隙抬高门限
      if (energy < noiseFloor) noiseFloor = energy
      else noiseFloor += (energy - noiseFloor) * 0.004
      if (energy > ABS_FLOOR) sawEnergy = true
      // 自动播放策略把 AudioContext 挂在 suspended 时分析器全是静音：
      // 600ms 还没能量就别硬等，切音节包络，嘴型至少跟得上语速。
      // 切过去时把包络起点回拨到「音频已播放的时长」，否则嘴会从第一个字重新开始，
      // 整段落后约 600ms（这是原先最明显的一处音画不同步）。
      if (!sawEnergy && ts - startedAt > 600) {
        switchToPlan(ts - startedAt)
      } else {
        // 静音检测：连续 SILENCE_MS 低于门限才算停，字间换气不闭嘴
        if (energy <= Math.max(ABS_FLOOR, noiseFloor * 1.9)) silenceMs += dt
        else silenceMs = 0
        floor.value = currentFloor()
        silent.value = silenceMs >= SILENCE_MS
        target = silent.value ? 0 : gateLevel(energy, noiseFloor)
        if (!silent.value && freqBuf) {
          // 有声时才分析频谱：元音「啊/衣」展唇，「哦/乌」圆唇
          analyser.getByteFrequencyData(freqBuf)
          const est = estimateViseme(freqBuf, ctx?.sampleRate || 48000, analyser.fftSize)
          viseme.value = target > 0 ? est.viseme : 'REST'
          wideTarget = spectrumToWide(freqBuf, ctx?.sampleRate || 48000, analyser.fftSize)
        } else if (silent.value) {
          viseme.value = 'REST'
        }
      }
    } else if (mode === 'plan') {
      const t = performance.now() - planStart
      const sample = planSampleAt(plan, t)
      target = t > planDuration(plan) + 400 ? 0 : sample.level
      // 包络模式没有频谱：有声就用该字对应的近似口型，没声回 REST
      viseme.value = target > 0.02 ? sample.viseme : 'REST'
      silent.value = target <= 0.02
      rms.value = target
      floor.value = ABS_FLOOR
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

/**
 * 切到音节包络。
 * @param {number} [elapsedMs] 音频已经播放的时长：包络从这里接着走，而不是从 0 重来
 */
function switchToPlan(elapsedMs = 0) {
  mode = 'plan'
  plan = syllablePlan(pendingText)
  planStart = performance.now() - Math.max(0, Number(elapsedMs) || 0)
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
export function startLipSync(mediaEl, fallbackText = '', options = {}) {
  stopLipSync()
  pendingText = fallbackText
  sawEnergy = false
  startedAt = performance.now()
  noiseFloor = 0
  silenceMs = 0
  rms.value = 0
  silent.value = false
  viseme.value = 'OTHER'
  active.value = true
  speechState.value = 'speaking'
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
  plan = syllablePlan(fallbackText, { rate: options.rate })
  // 真实音频可能已经播了一小段：按 currentTime 对齐，别从第一个字重来
  planStart = performance.now() - Math.max(0, (Number(mediaEl?.currentTime) || 0) * 1000)
  startLoop()
}

/**
 * 没有音频流时（浏览器 speechSynthesis）按文本节奏驱动口型。
 * @param {string} text 正在播报的这一句
 * @param {{ rate?: number }} [options] rate 必须与 utterance.rate 一致
 */
export function simulateLipSync(text, options = {}) {
  stopLipSync()
  active.value = true
  speechState.value = 'speaking'
  pendingText = text
  silent.value = false
  viseme.value = 'A'
  silenceMs = 0
  noiseFloor = 0
  if (reduced) {
    level.value = 0.34
    wide.value = 0.4
    return
  }
  mode = 'plan'
  plan = syllablePlan(text, { rate: options.rate })
  planStart = performance.now()
  startLoop()
}

/**
 * 计算校正后的包络起点（纯函数，便于单测）。
 * 返回值语义：null 表示不需要校正；否则是新的 planStart。
 * - 漂移 < 70ms：不修，避免边界事件抖动带出嘴部抽动；
 * - 漂移 > 2s：视为换句/异常，直接硬对齐；
 * - 其余按 60% 回拉，几拍内收敛，不产生肉眼可见跳变。
 * @param {Array<{at:number,ci?:number}>} plan
 * @param {number} planStartMs 当前包络起点（performance.now 基准）
 * @param {number} nowMs 当前时间
 * @param {number} charIndex 正在朗读的字符下标
 * @returns {number|null}
 */
export function planRealignShift(plan, planStartMs, nowMs, charIndex) {
  if (!plan || !plan.length) return null
  const target = planTimeAtChar(plan, charIndex)
  const drift = nowMs - planStartMs - target
  if (!Number.isFinite(drift)) return null
  if (Math.abs(drift) < 70) return null
  if (Math.abs(drift) > 2000) return nowMs - target
  return planStartMs + drift * 0.6
}

/**
 * 用浏览器 onboundary 的字符下标校正包络进度（音画对时的闭环）。
 * 只有当前句、当前会话、且处于包络模式时才生效。
 * @param {string} text 触发该边界事件的那一句
 * @param {number} charIndex 正在朗读的字符下标
 * @returns {boolean} 是否执行了校正
 */
export function realignLipSync(text, charIndex) {
  if (mode !== 'plan' || !plan?.length || !active.value) return false
  // 旧句子 / 已被打断的句子：pendingText 已经换掉，直接丢弃
  if (!text || text !== pendingText) return false
  if (!Number.isFinite(charIndex) || charIndex < 0) return false
  const next = planRealignShift(plan, planStart, performance.now(), charIndex)
  if (next == null) return false
  planStart = next
  return true
}

/**
 * 收口：嘴回到闭口，动画停掉。
 * 会话号自增，任何在途的旧回调都会在下一帧自弃，不会覆盖新一段播报。
 */
export function stopLipSync() {
  stopLoop()
  resetGraph()
  mode = 'idle'
  plan = null
  pendingText = ''
  active.value = false
  speechState.value = 'idle'
  level.value = 0
  wide.value = 0
  rms.value = 0
  silent.value = true
  viseme.value = 'REST'
  silenceMs = 0
  noiseFloor = 0
  floor.value = ABS_FLOOR
  mySession += 1
  session.value = mySession
}

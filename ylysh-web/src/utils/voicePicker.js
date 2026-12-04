/**
 * 浏览器朗读音色挑选。
 *
 * 同一条答复，选到「Microsoft Xiaoxiao Online (Natural)」和选到 SAPI 的「慧慧」，
 * 听感差一个时代。但浏览器给什么音色不由我们决定，能做的只有：
 * 1. 在已有音色里按「像真人」排序，别默默用系统默认那个最机械的；
 * 2. 用户手选的音色永远优先，自动挑选只兜底；
 * 3. 方言模式先按方言关键词过滤，再在候选里挑最自然的，不能为了自然丢口音。
 */

/** 明确标了自然/神经/在线音色：Edge 的 Natural、各家 Neural 都落在这里 */
const NATURAL = /natural|neural|online|premium|enhanced|super|自然|神经|超拟真/i
/** Chrome 的普通话女声走 Google 在线合成，比 Windows 本机 SAPI 自然得多 */
const GOOGLE = /google/i
/** 常见的自然中文音色名（Windows 11 / Edge 的晓晓、云希等） */
const KNOWN_GOOD = /xiaoxiao|xiaoyi|yunxi|yunyang|yunjian|xiaomo|晓晓|晓伊|云希|云扬|云健|晓墨/i
/** 老 SAPI 音色：能不用就不用，只有别无选择时才落到它们 */
const KNOWN_ROBOTIC = /huihui|kangkang|yaoyao|慧慧|康康|瑶瑶/i

let cache = []
let bound = false

function normalizeLang(lang) {
  return String(lang || '').toLowerCase().replace('_', '-')
}

function isChinese(voice) {
  return /^zh/.test(normalizeLang(voice?.lang))
}

/**
 * 取浏览器音色，并缓存第一份非空列表。
 * Chrome 首次 getVoices() 往往是空的，voiceschanged 之后才有；
 * 不缓存的话，第一次播报永远只能拿到系统默认音色。
 */
export function loadVoices() {
  if (typeof window === 'undefined' || !window.speechSynthesis?.getVoices) return []
  try {
    const list = window.speechSynthesis.getVoices() || []
    if (list.length) cache = list
    if (!bound) {
      bound = true
      window.speechSynthesis.addEventListener?.('voiceschanged', () => {
        const next = window.speechSynthesis.getVoices() || []
        if (next.length) cache = next
      })
    }
  } catch {
    // 隐私模式或老浏览器拿不到音色列表，按空处理
  }
  return cache
}

/**
 * 音色「像真人」打分，只用于排序，不做硬性排除。
 * @param {SpeechSynthesisVoice} voice
 * @param {{ lang?: string, match?: RegExp|null }} options
 * @returns {number}
 */
export function scoreVoice(voice, { lang = 'zh-CN', match = null } = {}) {
  if (!voice) return -Infinity
  const name = String(voice.name || '')
  const tag = `${voice.lang || ''} ${name}`
  let score = 0

  if (match) score += match.test(tag) ? 50 : -40
  if (NATURAL.test(tag)) score += 80
  if (GOOGLE.test(name)) score += 45
  if (KNOWN_GOOD.test(name)) score += 25
  if (KNOWN_ROBOTIC.test(name)) score -= 70
  // localService=false 一般是云端音色（Google / Edge Online），音质更好
  if (voice.localService === false) score += 12

  const voiceLang = normalizeLang(voice.lang)
  const want = normalizeLang(lang)
  if (voiceLang === want) score += 20
  else if (voiceLang.startsWith('zh') && want.startsWith('zh')) {
    score -= 10
    // 普通话场景下把港台音色往后放，但仍保留作为兜底
    if (want === 'zh-cn' && /^zh-(hk|tw|mo)/.test(voiceLang)) score -= 12
  }
  return score
}

/**
 * 挑一个当前可用的最自然音色。
 * @param {SpeechSynthesisVoice[]} voices
 * @param {{ lang?: string, match?: RegExp|null, preferredURI?: string }} options
 * @returns {SpeechSynthesisVoice|null}
 */
export function pickBestVoice(voices, { lang = 'zh-CN', match = null, preferredURI = '' } = {}) {
  const list = (voices || []).filter(Boolean)
  if (!list.length) return null
  // 用户手选的音色优先，哪怕它不是最自然的：这是「换一个像真人的」的最终解释权
  if (preferredURI) {
    const preferred = list.find((voice) => voice.voiceURI === preferredURI)
    if (preferred) return preferred
  }
  const chinese = list.filter(isChinese)
  // 方言模式先在命中关键词的音色里挑；一个都没有才退回全部中文音色
  const matched = match && chinese.length
    ? chinese.filter((voice) => match.test(`${voice.lang} ${voice.name}`))
    : []
  const pool = matched.length ? matched : (chinese.length ? chinese : list)
  return pool.reduce(
    (best, voice) => (scoreVoice(voice, { lang, match }) > scoreVoice(best, { lang, match }) ? voice : best),
    null
  )
}

/**
 * 按自然度排序（不改变原数组），给设置里的音色列表用：
 * 把像真人的排前面，用户一眼就能选到好的。
 */
export function sortVoices(voices, options = {}) {
  return [...(voices || [])].sort((a, b) => scoreVoice(b, options) - scoreVoice(a, options))
}

/**
 * 分句流水播报（首句先响）。
 *
 * 原来是一整段 300 字先合成、再播放，老人要干等两三秒才听到第一个字。
 * 这里把答复切成句子：第一句合成完就播，播的同时预取下一句，
 * 后面每句都已在缓冲里，句子之间没有停顿。
 *
 * 三条约束：
 * 1. 每一句都是独立音频，口型要跟着重新 attach（useLipSync）；
 * 2. 打断必须彻底：token 一变，在途的合成结果、预取、正在播的音频全部作废；
 * 3. 首句就没音频（云端 TTS 未开通）或浏览器拦下自动播放时返回 false，
 *    由调用方整体降级浏览器朗读；不能播了一半再切，那会变成两个音色轮流说话。
 */

import { startLipSync, stopLipSync } from './useLipSync'

/** 太短的句子单独合成一次不划算（一次往返 300~800ms），并进下一句 */
const MIN_LEN = 6
/** 单片上限：再长就按逗号再切，首响才压得住 */
const MAX_LEN = 90
/**
 * 首句上限：第一句是「等最久」的那一句，长了首响就会拖到一两秒。
 * 首句超过这个长度时优先在第一个逗号处断开，先把前半句送去合成。
 */
const FIRST_MAX = 24

/**
 * 首句再切一刀：把长首句在靠前的逗号处拆成两段，第一段短，先响。
 * 找不到合适逗号（太靠前会把「好的，」单独合成一次）就不拆，保持整句。
 */
function splitFirst(sentence) {
  if (sentence.length <= FIRST_MAX) return [sentence]
  const re = /[，,、；;]/g
  let match
  while ((match = re.exec(sentence))) {
    const cut = match.index + 1
    // 6 字以下单独合成不值得，38 字以上已经不算「短首句」了
    if (cut >= 6 && cut <= FIRST_MAX * 1.6) {
      return [sentence.slice(0, cut), sentence.slice(cut)]
    }
    if (cut > FIRST_MAX * 1.6) break
  }
  return [sentence]
}

/**
 * 把答复切成适合逐句合成的片段。
 * @param {string} text
 * @returns {string[]}
 */
export function splitSentences(text) {
  const clean = String(text == null ? '' : text)
    .replace(/```[\s\S]*?```/g, ' ')
    .replace(/[*#>`]/g, '')
    .replace(/\s+/g, ' ')
    .trim()
  if (!clean) return []

  // 按句末标点切，标点跟着前一片走（TTS 靠标点收尾，切掉会读得很硬）
  const pieces = clean.match(/[^。！？!?；;]+[。！？!?；;]*/g) || []
  const merged = []
  for (const piece of pieces) {
    const sentence = piece.trim()
    if (!sentence) continue
    if (merged.length && merged[merged.length - 1].length < MIN_LEN) {
      merged[merged.length - 1] += sentence
    } else {
      merged.push(sentence)
    }
  }

  const out = []
  for (const sentence of merged) {
    if (sentence.length <= MAX_LEN) {
      out.push(sentence)
      continue
    }
    let buffer = ''
    for (const part of sentence.split(/(?<=[，,、])/)) {
      if (buffer && buffer.length + part.length > MAX_LEN) {
        out.push(buffer.trim())
        buffer = part
      } else {
        buffer += part
      }
    }
    if (buffer.trim()) out.push(buffer.trim())
  }
  // 首句再压一刀：第一句短了，第一个字就早到，后面的句子本来就有预取
  if (out.length) {
    const head = splitFirst(out[0])
    if (head.length > 1) out.splice(0, 1, ...head)
  }
  return out.filter(Boolean)
}

/**
 * 建一条播报队列。同一个队列同一时刻只播一段文本，新文本会顶掉旧的。
 * @param {{
 *   synthesize: (text: string) => Promise<{ audioBase64?: string, mime?: string }>,
 *   onSentence?: (text: string) => void
 * }} options
 */
export function createSpeechQueue({ synthesize, onSentence } = {}) {
  let token = 0
  let current = null
  let releasePlay = null

  function makeAudio(sentence) {
    return Promise.resolve()
      .then(() => synthesize(sentence))
      .then((data) => {
        if (!data?.audioBase64) return null
        const audio = new Audio(`data:${data.mime || 'audio/mpeg'};base64,${data.audioBase64}`)
        return { audio, text: sentence }
      })
      .catch(() => null)
  }

  /**
   * 播一句，resolve 出「是否真的开始出声」。
   * 自动播放被浏览器拦下走的是 Promise rejection，不触发 onerror：
   * 不把这件事报回去，调用方会以为整段都播过了，结果一句声音都没有。
   */
  function play(item) {
    const { audio } = item
    current = audio
    // 每句重新接分析器：口型要跟这一段的声音，不是上一段的
    // fallback 包络按音频实际播放速率排，倍速播放时兜底口型也不会跑偏
    startLipSync(audio, item.text, { rate: audio.playbackRate })
    return new Promise((resolve) => {
      // 收口只能发生一次：stop() 和 onended 可能同时到，
      // 重复 resolve 会让下面的 .then 把新一句的句柄误清成 null
      let settled = false
      let started = true
      const finish = () => {
        if (settled) return
        settled = true
        audio.onended = null
        audio.onerror = null
        // 只在还归自己管的时候交还句柄，别抢走下一句的
        if (releasePlay === finish) releasePlay = null
        resolve(started)
      }
      releasePlay = finish
      audio.onended = finish
      audio.onerror = finish
      const pendingPlay = audio.play()
      if (pendingPlay && typeof pendingPlay.catch === 'function') {
        pendingPlay.catch(() => {
          started = false
          finish()
        })
      }
    }).then((started) => {
      if (current === audio) current = null
      return started
    })
  }

  async function run(text, myToken) {
    const sentences = splitSentences(text)
    if (!sentences.length) return false
    let pending = null
    let played = false
    for (let i = 0; i < sentences.length; i += 1) {
      if (myToken !== token) break
      const item = await (pending || makeAudio(sentences[i]))
      // 拿到当前句就立刻预取下一句：播放的这几秒正好用来合成
      pending = i + 1 < sentences.length ? makeAudio(sentences[i + 1]) : null
      if (myToken !== token) break
      if (!item) {
        if (!played) return false
        continue
      }
      onSentence?.(item.text)
      const started = await play(item)
      if (!started) {
        // 第一句就放不出来：整段交给浏览器朗读，别一半云端一半本地；
        // 播到一半被拦：剩下的也放不出来，收手，不再往下要合成
        return played
      }
      played = true
    }
    return played
  }

  /** 打断：在途的合成、预取、正在播的音频一起作废 */
  function stop() {
    token += 1
    if (current) {
      current.onended = null
      current.onerror = null
      current.pause?.()
      current = null
    }
    // 让还挂在 play 上的 await 立刻收口，否则打断一次 enqueue 就永远不返回
    releasePlay?.()
    releasePlay = null
    stopLipSync()
  }

  /**
   * 播一段文本。返回 true 表示用云端音色播过了；false 表示首句就没播出来
   * （无音频，或被浏览器拦下自动播放），请调用方降级。
   */
  async function enqueue(text) {
    stop()
    const myToken = token
    try {
      return await run(text, myToken)
    } finally {
      if (myToken === token) stopLipSync()
    }
  }

  return { enqueue, stop }
}

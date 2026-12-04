/**
 * 浏览器语音按句串联。
 *
 * Chrome 对单条长文本大约 15 秒就会静默截断（后面的字直接没声），
 * 而一条护理答复常常上百字。拆成句子逐条播、每条 onend 接力：
 * 既不会被截断，也能逐句对口型，句子之间还留一点换气，听起来不那么赶。
 */
export function playBrowserSpeech(parts, options = {}) {
  const { build, onStart, onAllDone, gap = 130 } = options
  const list = (parts || []).filter(Boolean)
  const synth = globalThis.speechSynthesis
  let index = 0
  let timer = 0
  let disposed = false

  function stop() {
    disposed = true
    if (timer) {
      clearTimeout(timer)
      timer = 0
    }
  }

  function next() {
    timer = 0
    if (disposed) return
    if (!synth || index >= list.length) {
      onAllDone?.()
      return
    }
    const text = list[index]
    index += 1
    const utterance = build?.(text)
    // 没造出句子（音色异常等）不能整段卡死，继续下一句
    if (!utterance) {
      next()
      return
    }
    let advanced = false
    const advance = (viaError) => {
      if (disposed || advanced) return
      advanced = true
      // onerror 多半是这句被浏览器拒绝，直接跳下一句；正常收尾留一点换气
      if (viaError) next()
      else timer = setTimeout(next, gap)
    }
    utterance.onstart = () => {
      if (!disposed) onStart?.(text)
    }
    utterance.onend = () => advance(false)
    utterance.onerror = () => advance(true)
    synth.speak(utterance)
  }

  if (!list.length) {
    onAllDone?.()
    return { stop }
  }
  next()
  return { stop }
}

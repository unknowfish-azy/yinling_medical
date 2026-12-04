/**
 * 唤醒词截断：只把「小铃」之后的内容当成问题。
 *
 * 借鉴 GMTalker 11 月那次修复（「确保只保留唤醒词及其后的内容」）：
 * 语音识别常常把开口前的环境人声、语气词一起带进来，整段送去意图识别会既慢又跑偏。
 *
 * 两条底线：
 * 1. 只认句首的唤醒词。句中出现的「小铃」是内容（「我今天问小铃的事」），不能砍；
 * 2. 喊了名字没说话（只剩唤醒词）时返回 rest 为空，由调用方决定是「唤起」还是忽略，
 *    绝不能把空字符串当问题发出去。
 */

/** 同音/近似写法：语音识别对「小铃」的转写并不稳定，漏一个就等于叫不醒 */
export const WAKE_WORDS = ['小铃', '小玲', '小灵', '小琳', '银铃', '小银', '药守']

/** 句首可被忽略的寒暄与语气词（不跨过唤醒词本身） */
const LEAD_FILLER = /^(?:嗯+|啊+|呃+|哦+|诶+|哎+|欸+|喂+|你好|您好|哈喽|在吗|那个)+/
/** 唤醒词后面常跟的停顿符 */
const TRAIL_SEP = /^[\s,，。、；;：:！!？?~～—…·]+/

function stripLead(text) {
  return text.replace(LEAD_FILLER, '').replace(TRAIL_SEP, '')
}

/**
 * @param {string} raw 识别出的原始句子
 * @param {string[]} [words] 唤醒词表；不传时用内置表（后端配置可覆盖）
 * @returns {{ hit: boolean, wake: string, rest: string, wakeOnly: boolean }}
 */
export function extractAfterWake(raw, words = WAKE_WORDS) {
  const text = String(raw == null ? '' : raw)
  const body = stripLead(text.trim())
  const list = Array.isArray(words) && words.length ? words : WAKE_WORDS
  const wake = list.find((word) => body.startsWith(word))
  if (!wake) {
    return { hit: false, wake: '', rest: text.trim(), wakeOnly: false }
  }
  const rest = body.slice(wake.length).replace(TRAIL_SEP, '').trim()
  return { hit: true, wake, rest, wakeOnly: rest.length === 0 }
}

/**
 * 便利版：返回可提交的问题文本；只剩唤醒词时返回空串。
 * @param {string} raw
 * @param {string[]} [words]
 */
export function trimWakeWord(raw, words = WAKE_WORDS) {
  return extractAfterWake(raw, words).rest
}

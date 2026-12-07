/**
 * 数字健康助手文本路由判定
 *
 * 老人端的「打卡」和「查询」之前用一条正则混在一起判断：
 * `/...|没有|没吃|忘/` 命中「没吃」就当疑问句送去查询，导致
 * 「我没吃药」这种明确的未服药反馈被绕开确认接口，最终被当成普通问答。
 *
 * 这里把两件事拆开：
 *   - 未服药反馈：陈述句里的「没吃 / 没服药 / 忘记吃 / 漏服」→ 走确认接口，
 *     由后端否定词分支生成家属预警；
 *   - 服药查询：带疑问语气的「吃药了吗 / 我没吃药吗」→ 继续问数字健康助手。
 */
const QUESTION_MARKERS = /[吗么？?]|吃(了|过)(了)?没|有没有(吃|服)|吃没吃/
// 吃/服 后面紧跟食物或固定搭配时不是用药反馈
const NOT_FOOD_OR_IDIOM = '(?!饭|菜|东西|餐|水果|点心|零食|肉|面条|粥|汤|早点|早饭|午饭|晚饭|错|坏|好|醋|亏|几口|一口|两口)'
const NEGATED_MEDICATION = new RegExp(
  `(没有|还没|忘记|没|未|忘|漏)(了)?(按时|按点)?(吃${NOT_FOOD_OR_IDIOM}|服(?!气|务|从|饰|装|软))`
)
/** 漏了一顿 / 漏了一次，和「漏吃什么」一样属于未服药反馈 */
const MISSED_DOSE = /漏(了)?[一二三四五六七八九十0-9]+顿|漏(了)?(一次|一回)/

/** 是否在询问服药情况（疑问语气优先） */
export function isMedicationQuestion(text) {
  return QUESTION_MARKERS.test(String(text || ''))
}

/** 是否在陈述「还没吃药 / 漏服 / 忘记吃」的负面反馈 */
export function isMedicationNegation(text) {
  const value = String(text || '').replace(/\s+/g, '')
  if (!value) return false
  // 「我没吃药吗」是在问，不是在反馈，交给查询分支
  if (isMedicationQuestion(value)) return false
  return NEGATED_MEDICATION.test(value) || MISSED_DOSE.test(value)
}
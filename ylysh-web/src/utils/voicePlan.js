/**
 * 语音添加用药：把一句口语解析成「用药计划草稿」。
 *
 * 三条约束：
 * 1. 只抽字段、不提交：结果回填表单，由用户核对后自己点提交，
 *    语音永远过一遍人眼，避免听错一个字就把药录进去；
 * 2. 字段可单独出现：说「时间改成晚上八点」只返回 remindTime，
 *    表单打开后可以多轮补充修改；
 * 3. 认不出药名就返回空字段，由界面提示重说，绝不猜药名。
 */
import { extractAfterWake, WAKE_WORDS } from './wakeWord'

const CN_DIGIT = {
  零: 0,
  〇: 0,
  一: 1,
  壹: 1,
  二: 2,
  两: 2,
  贰: 2,
  三: 3,
  叁: 3,
  四: 4,
  五: 5,
  六: 6,
  七: 7,
  八: 8,
  九: 9
}

/** 中文数字 / 阿拉伯数字 / 半 → 数值；无法识别返回 null */
export function cnNumber(raw) {
  const text = String(raw == null ? '' : raw).trim().replace(/分$/, '')
  if (!text) return null
  if (text === '半') return 0.5
  if (/^\d+(?:\.\d+)?$/.test(text)) return Number(text)
  let body = text
  let decimal = 0
  if (body.includes('点')) {
    const [left, right] = body.split('点')
    const frac = right === '半' ? 5 : CN_DIGIT[right]
    decimal = frac == null ? 0 : frac / 10
    body = left
  }
  if (body.includes('十')) {
    const [front, back] = body.split('十')
    const tens = front === '' ? 1 : CN_DIGIT[front]
    const ones = back === '' ? 0 : CN_DIGIT[back]
    if (tens == null || ones == null) return null
    return tens * 10 + ones + decimal
  }
  const chars = [...body]
  if (!chars.length) return null
  let value = 0
  for (const ch of chars) {
    if (CN_DIGIT[ch] == null) return null
    value = value * 10 + CN_DIGIT[ch]
  }
  return value + decimal
}

const PERIOD_BASE = {
  凌晨: 0,
  早上: 8,
  早晨: 8,
  清晨: 8,
  上午: 9,
  中午: 12,
  下午: 14,
  傍晚: 18,
  晚上: 20,
  夜里: 21
}

/** 饭前饭后与睡前是老人最常用的说法，直接映射到固定时间 */
const MEAL_TIMES = [
  [/早餐前|早饭前/, '07:30:00'],
  [/早餐后|早饭后|早饭|早餐/, '08:00:00'],
  [/午餐前|午饭前/, '11:30:00'],
  [/午餐后|午饭后|午饭|午餐/, '12:30:00'],
  [/晚餐前|晚饭前/, '17:30:00'],
  [/晚餐后|晚饭后|晚饭|晚餐/, '18:30:00'],
  [/睡前|临睡前/, '21:00:00']
]

/** 只说次数没说具体时间时，按三餐规律给出默认提醒点 */
const DEFAULT_SCHEDULES = {
  1: ['08:00:00'],
  2: ['08:00:00', '18:30:00'],
  3: ['08:00:00', '12:30:00', '18:30:00'],
  4: ['08:00:00', '12:30:00', '18:30:00', '21:00:00']
}

const CN_NUM = '[零〇一二两三四五六七八九十\\d]'

/** 频次：「一天三次」「每天两次」「一日一次」 */
function takeFrequency(text) {
  const match = text.match(new RegExp(`(?:每天|每日|一天|一日)\\s*(${CN_NUM}{1,3})\\s*次`))
  if (!match) return null
  const value = cnNumber(match[1])
  if (value == null || value < 1 || value > 6) return null
  return Math.round(value)
}

/** 疗程：「吃两周」「连续14天」「一个月的药」 */
function takeCourseDays(text) {
  const match = text.match(
    new RegExp(`(?:吃|服用|用|连续|疗程)\\s*(${CN_NUM}{1,3})\\s*(天|日|周|星期|个月|月)`)
  )
  if (!match) return null
  let value = cnNumber(match[1])
  if (value == null) return null
  if (match[2] === '周' || match[2] === '星期') value *= 7
  if (match[2] === '个月' || match[2] === '月') value *= 30
  value = Math.round(value)
  if (value < 1 || value > 365) return null
  return value
}

/** 饭前/饭后/睡前/空腹：单独留一个字段，回执里要说清楚 */
function takeMealRelation(text) {
  if (/空腹/.test(text)) return '空腹'
  if (/睡前|临睡前/.test(text)) return '睡前'
  if (/(早饭|早餐|午饭|午餐|晚饭|晚餐|饭|餐)前/.test(text)) return '饭前'
  if (/(早饭|早餐|午饭|午餐|晚饭|晚餐|饭|餐)后/.test(text)) return '饭后'
  return ''
}

/** 频次 + 首个时间 → 多个提醒时间；显式时间优先排在第一 */
function buildTimes(firstTime, frequency) {
  const count = frequency || (firstTime ? 1 : 0)
  if (!count) return []
  const defaults = DEFAULT_SCHEDULES[count] || DEFAULT_SCHEDULES[4]
  if (!firstTime) return defaults.slice(0, count)
  const rest = defaults.filter((time) => time !== firstTime)
  return [firstTime, ...rest].slice(0, count)
}

/** 称谓映射：只有一位老人时，「我妈/老爷子」才能确定是谁 */
const KINSHIP_WORDS =
  /(我妈|我妈妈|妈妈|母亲|娘|我爸|我爸爸|爸爸|父亲|爹|爷爷|奶奶|外公|外婆|姥姥|姥爷|老爷子|老太太|老人家|老人|婆婆|公公|岳母|岳父|老伴)/

function matchElderByKinship(text, elders) {
  if (!Array.isArray(elders) || elders.length !== 1) return null
  return KINSHIP_WORDS.test(String(text || '')) ? elders[0] : null
}

/** 编辑距离：用来给听不清的药名找近音候选，绝不直接回填 */
function levenshtein(a, b) {
  const left = [...String(a)]
  const right = [...String(b)]
  const dp = Array.from({ length: left.length + 1 }, () => new Array(right.length + 1).fill(0))
  for (let i = 0; i <= left.length; i += 1) dp[i][0] = i
  for (let j = 0; j <= right.length; j += 1) dp[0][j] = j
  for (let i = 1; i <= left.length; i += 1) {
    for (let j = 1; j <= right.length; j += 1) {
      dp[i][j] = Math.min(
        dp[i - 1][j] + 1,
        dp[i][j - 1] + 1,
        dp[i - 1][j - 1] + (left[i - 1] === right[j - 1] ? 0 : 1)
      )
    }
  }
  return dp[left.length][right.length]
}

function suggestDrugNames(candidate) {
  const text = String(candidate || '').trim()
  if (text.length < 2) return []
  return COMMON_DRUGS
    .map((drug) => ({ drug, distance: levenshtein(text, drug) }))
    .filter(({ drug, distance }) => distance <= Math.max(1, Math.ceil(drug.length / 3)))
    .sort((a, b) => a.distance - b.distance)
    .slice(0, 3)
    .map(({ drug }) => drug)
}

function fmtTime(hour, minute) {
  const h = ((Math.round(hour) % 24) + 24) % 24
  const m = Math.max(0, Math.min(59, Math.round(minute)))
  return `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:00`
}

/** 下午三点 → 15 点；凌晨十二点 → 0 点 */
function applyPeriod(hour, period) {
  if (!period) return hour
  if (['下午', '傍晚', '晚上', '夜里'].includes(period) && hour < 12) return hour + 12
  if (period === '中午' && hour < 11) return hour + 12
  if (period === '凌晨' && hour === 12) return 0
  return hour
}

function cut(text, match) {
  return `${text.slice(0, match.index)} ${text.slice(match.index + match[0].length)}`
}

/** 时间抽取：数字时间 → 时段+点 → 饭前饭后/睡前 → 只有时段 */
function takeTime(text) {
  const digital = text.match(/(\d{1,2})\s*[:：]\s*(\d{1,2})/)
  if (digital) {
    return { time: fmtTime(Number(digital[1]), Number(digital[2])), rest: cut(text, digital) }
  }
  const clock = text.match(
    /(凌晨|早上|早晨|清晨|上午|中午|下午|傍晚|晚上|夜里)?\s*([零〇一二两三四五六七八九十\d]{1,3})\s*[点时](半|[零〇一二两三四五六七八九十\d]{1,3}分?)?/
  )
  if (clock) {
    const hour = cnNumber(clock[2])
    const minute = clock[3] ? (clock[3] === '半' ? 30 : cnNumber(clock[3])) : 0
    if (hour != null && hour <= 24 && minute != null) {
      return { time: fmtTime(applyPeriod(hour, clock[1]), minute), rest: cut(text, clock) }
    }
  }
  for (const [re, time] of MEAL_TIMES) {
    const match = text.match(re)
    if (match) return { time, rest: cut(text, match) }
  }
  const period = text.match(/(凌晨|早上|早晨|清晨|上午|中午|下午|傍晚|晚上|夜里)/)
  if (period) {
    return { time: fmtTime(PERIOD_BASE[period[1]], 0), rest: cut(text, period) }
  }
  return null
}

/** 药名里一定不会出现的词：动作、称谓、时间量词、字段名 */
const NAME_NOISE =
  /(帮我|帮忙|请|麻烦|给|为|把|老人|爸爸|妈妈|爷爷|奶奶|外公|外婆|他|她|的|这个药|这种药|这种|这个|药品|用药|药|计划|提醒时间|提醒|时间|每天|每日|一天|一次|每次|一回|一顿|二次|三次|吃|服用|需要|要|是|改成|改为|换成|改到|调到|调整到|设置|设|以及|和)/g

/** 常见药名兜底：清洗后仍认不出时，在整句里找最长的药名 */
const COMMON_DRUGS = [
  '复方丹参滴丸',
  '单硝酸异山梨酯',
  '对乙酰氨基酚',
  '阿托伐他汀',
  '瑞舒伐他汀',
  '二甲双胍',
  '氯吡格雷',
  '氨氯地平',
  '阿司匹林',
  '美托洛尔',
  '比索洛尔',
  '辛伐他汀',
  '硝苯地平',
  '格列美脲',
  '格列齐特',
  '阿卡波糖',
  '西格列汀',
  '多奈哌齐',
  '左甲状腺素',
  '碳酸钙',
  '维生素',
  '氯化钾',
  '螺内酯',
  '呋塞米',
  '缬沙坦',
  '氯沙坦',
  '卡托普利',
  '培哚普利',
  '特拉唑嗪',
  '坦索罗辛',
  '奥美拉唑',
  '雷贝拉唑',
  '阿莫西林',
  '布洛芬',
  '华法林',
  '硝酸甘油',
  '银杏叶片',
  '胰岛素',
  '头孢'
]

/**
 * 候选词像不像药名。
 * 语音识别会把「今天天气不错」这类整句也识别成候选，不能见到词就当药名填进去，
 * 必须命中常见药名、剂型结尾或药名常见字，才允许回填。
 */
const DRUG_TAIL = /(片|胶囊|丸|颗粒|散|膏|口服液|注射液|滴丸|喷雾剂|贴|栓|糖浆|软膏|滴眼液)$/
const DRUG_CHAR =
  /(林|平|坦|嗪|唑|汀|洛尔|地平|沙坦|双胍|格雷|西林|霉素|头孢|胰岛素|维生素|钙|酸|素|韦|芬|昔布|拉唑|普利|噻嗪|他汀|肝素|蛋白|酯|脲|糖|钾|酚|灵|米|啶|喹|酮|洛)/

function looksLikeDrug(name) {
  if (!name || name.length < 2 || name.length > 12) return false
  if (COMMON_DRUGS.some((drug) => name.includes(drug))) return true
  if (DRUG_TAIL.test(name)) return true
  return DRUG_CHAR.test(name)
}

/** 清洗出「最像药名」的候选词，但先不判断像不像，供近音候选使用 */
function extractNameCandidate(text, elderName) {
  // 先摘掉老人姓名，再找动作词：
  // 「给李建国新增氯吡格雷」里的「建」会被当成动作词，把名字切成「国新增氯吡格雷」
  let base = elderName ? text.split(elderName).join(' ') : text
  const action = base.match(/(?:添加|新增|增加|加上|加|记录|录入|新建|建|开|安排)(?:一个|一条|一下|个|条|份|新的?)?/)
  if (action) {
    const after = base.slice(action.index + action[0].length)
    const before = base.slice(0, action.index)
    base = after.trim() ? after : before
  }
  base = base
    .replace(/[，。,.、；;：:！!？?~～—…·“”"'（）()【】[\]]/g, ' ')
    .replace(NAME_NOISE, ' ')
  const tokens = base
    .split(/\s+/)
    .map((token) => token.trim())
    // 「早饭后一片」里剩下的「一片」不是药名：量词单独清掉
    .map((token) => token.replace(/[零〇一二两三四五六七八九十百\d]+(毫克|mg|克|g|毫升|ml|片|粒|袋|支|盒)/gi, ''))
    .filter(Boolean)
    .filter((token) => !/^[零〇一二两三四五六七八九十百\d]+$/.test(token))
    .filter((token) => !/^(毫克|mg|克|g|毫升|ml|片|粒|袋|支|盒|次)$/i.test(token))
  if (!tokens.length) return ''
  return tokens.sort((a, b) => b.length - a.length)[0].slice(0, 128)
}

/**
 * 解析一句语音指令。
 * @param {string} raw 识别文本（可带唤醒词）
 * @param {{ wakeWords?: string[], elders?: Array<{ id: number|string, name: string }> }} [options]
 * @returns {{
 *   text: string, woke: boolean, wake: string, elderName: string,
 *   medicineName: string, dosage: string, remindTime: string,
 *   stockQuantity: number|null, unitsPerDose: number|null, fields: string[]
 * }}
 */
export function parseVoicePlan(raw, options = {}) {
  const text = String(raw == null ? '' : raw).trim()
  const result = {
    text,
    woke: false,
    wake: '',
    elderName: '',
    elderGuessed: false,
    medicineName: '',
    nameCandidates: [],
    dosage: '',
    remindTime: '',
    times: [],
    frequency: null,
    courseDays: null,
    mealRelation: '',
    stockQuantity: null,
    unitsPerDose: null,
    fields: []
  }
  if (!text) return result

  const wakeWords = Array.isArray(options.wakeWords) && options.wakeWords.length
    ? options.wakeWords
    : WAKE_WORDS
  const { hit, wake, rest } = extractAfterWake(text, wakeWords)
  result.woke = hit
  result.wake = wake || ''
  // 只喊了一声名字：当作唤醒，不解析、更不能把名字当药名
  if (hit && !rest) return result
  // 没喊唤醒词时 rest 就是整句，直接当指令解析（表单里可以连续补充）
  const body = hit && rest ? rest : text
  if (!body.trim()) return result

  let remaining = body

  // 频次、疗程、饭前饭后先从整句里取，后面再与具体时间合并
  result.frequency = takeFrequency(body)
  result.courseDays = takeCourseDays(body)
  result.mealRelation = takeMealRelation(body)

  const time = takeTime(remaining)
  if (time) {
    result.remindTime = time.time
    remaining = time.rest
  }

  const stock = remaining.match(
    /(?:库存|剩余|还剩|剩|还有|备了?|买了?)\s*(?:改成|改为|换成|调整到|调到)?\s*(半|[零〇一二两三四五六七八九十\d]{1,4})\s*(片|粒|袋|支|盒)/
  )
  if (stock) {
    const value = cnNumber(stock[1])
    if (value != null) result.stockQuantity = Math.max(0, Math.min(9999, Math.round(value)))
    remaining = cut(remaining, stock)
  }

  // 「一片半」：小数剂量，不填整数的每次用量，避免被取整成 2 片
  const andHalf = remaining.match(/([零〇一二两三四五六七八九十\d]{1,3})\s*(片|粒|袋|支)\s*半/)
  if (andHalf) {
    const value = cnNumber(andHalf[1])
    if (value != null) {
      result.dosage = `${trimNumber(value + 0.5)}${andHalf[2]}`
      result.unitsPerDose = null
    }
    remaining = cut(remaining, andHalf)
  }

  if (!result.dosage) {
    const perDose = remaining.match(
      /(?:一次|每次|一顿|一回)\s*(半|[零〇一二两三四五六七八九十\d]{1,3})\s*(片|粒|袋|支|毫升|ml|mg|毫克|克|g)/i
    )
    if (perDose) {
      const value = cnNumber(perDose[1])
      const unit = normalizeUnit(perDose[2])
      if (value != null) {
        result.dosage = `${trimNumber(value)}${unit}`
        // 半片是 0.5 片，不能四舍五入成 1 片；每次用量只接受整数
        if (/^(片|粒|袋|支)$/.test(unit) && Number.isInteger(value) && value >= 1) {
          result.unitsPerDose = Math.min(100, Math.round(value))
        }
      }
      remaining = cut(remaining, perDose)
    }
  }

  if (!result.dosage) {
    const dose = remaining.match(
      /(\d+(?:\.\d+)?|[零〇一二两三四五六七八九十]+点?[零〇一二两三四五六七八九十]?)\s*(毫克|mg|克|g|毫升|ml)/i
    )
    if (dose) {
      const value = cnNumber(dose[1])
      if (value != null) result.dosage = `${trimNumber(value)}${normalizeUnit(dose[2])}`
      remaining = cut(remaining, dose)
    }
  }

  if (Array.isArray(options.elders)) {
    const matched = options.elders.find((elder) => elder?.name && body.includes(elder.name))
    if (matched) {
      result.elderName = matched.name
    } else {
      // 称谓映射：只有一位老人时，「我妈/老爷子」才能确定是谁
      const guessed = matchElderByKinship(body, options.elders)
      if (guessed) {
        result.elderName = guessed.name
        result.elderGuessed = true
      }
    }
  }

  const candidate = extractNameCandidate(remaining, result.elderName)
  const near = suggestDrugNames(candidate)
  // 与常用药只差一两个字时先不填，交给用户从候选里确认，避免把听错的药名录进去
  const suspicious = Boolean(
    candidate
    && near.length
    && !near.includes(candidate)
    && near.some((drug) => levenshtein(candidate, drug) <= 1)
  )
  let name = suspicious ? '' : (looksLikeDrug(candidate) ? candidate : '')
  if (!name) {
    name = COMMON_DRUGS.filter((drug) => body.includes(drug)).sort((a, b) => b.length - a.length)[0] || ''
  }
  result.medicineName = name
  if (!name && candidate) result.nameCandidates = near

  // 频次 + 首个时间合成多个提醒时间；表单仍以 remindTime 作为第一个
  result.times = buildTimes(result.remindTime, result.frequency)
  if (!result.remindTime && result.times.length) result.remindTime = result.times[0]

  if (result.elderName) result.fields.push('老人')
  if (result.medicineName) result.fields.push('药品名称')
  if (result.dosage) result.fields.push('单次剂量')
  if (result.mealRelation) result.fields.push('饭前饭后')
  if (result.times.length > 1) result.fields.push('每日频次')
  if (result.remindTime) result.fields.push('提醒时间')
  if (result.courseDays) result.fields.push('疗程')
  if (result.stockQuantity != null) result.fields.push('剩余库存')
  if (result.unitsPerDose != null) result.fields.push('每次用量')

  return result
}

/** 单位别名归一：mg→毫克、ml→毫升，避免同一剂量出现两种写法 */
function normalizeUnit(unit) {
  if (/^mg$/i.test(unit)) return '毫克'
  if (/^ml$/i.test(unit)) return '毫升'
  return unit
}

function trimNumber(value) {
  return Number.isInteger(value) ? String(value) : String(Number(value.toFixed(1)))
}

/** 把草稿转成一句人能听懂的回执，用于语音播报与提示 */
export function describeDraft(draft) {
  if (!draft || !draft.fields.length) return ''
  const parts = []
  if (draft.elderName) parts.push(draft.elderName)
  if (draft.medicineName) parts.push(draft.medicineName)
  if (draft.dosage) parts.push(draft.dosage)
  if (draft.mealRelation) parts.push(draft.mealRelation)
  if (draft.times && draft.times.length > 1) {
    parts.push(`每天 ${draft.times.map((time) => time.slice(0, 5)).join('、')} 共${draft.times.length}次`)
  } else if (draft.remindTime) {
    parts.push(`每天 ${draft.remindTime.slice(0, 5)}`)
  }
  if (draft.courseDays) parts.push(`共 ${draft.courseDays} 天`)
  if (draft.stockQuantity != null) parts.push(`库存 ${draft.stockQuantity}`)
  return parts.join('，')
}

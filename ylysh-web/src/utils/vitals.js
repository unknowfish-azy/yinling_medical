/**
 * 体征录入与展示的公共规则。
 *
 * 阈值与后端 VitalRules 保持一致，但前端只用于即时提示；
 * 最终是否接受仍以接口返回为准，避免两边规则漂移时前端放行脏数据。
 */
export const VITAL_TYPES = [
  { value: 'bp', label: '血压', unit: 'mmHg', placeholder: '如 128 / 82' },
  { value: 'glucose', label: '血糖', unit: 'mmol/L', placeholder: '如 6.2' },
  { value: 'heart', label: '心率', unit: '次/分', placeholder: '如 72' },
  { value: 'weight', label: '体重', unit: 'kg', placeholder: '如 58.5' },
  { value: 'spo2', label: '血氧', unit: '%', placeholder: '如 97' }
]

export function typeMeta(type) {
  return VITAL_TYPES.find((item) => item.value === type) || VITAL_TYPES[0]
}

function pad(value) {
  return String(value).padStart(2, '0')
}

/** 默认测量时间：当前时间，格式与后端 yyyy-MM-dd HH:mm:ss 对齐 */
export function nowText(date = new Date()) {
  return [
    date.getFullYear(),
    pad(date.getMonth() + 1),
    pad(date.getDate())
  ].join('-') + ` ${pad(date.getHours())}:${pad(date.getMinutes())}:00`
}

/** datetime-local 控件使用的格式 */
export function toLocalInput(value) {
  if (!value) return nowText().slice(0, 16).replace(' ', 'T')
  return String(value).slice(0, 16).replace(' ', 'T')
}

export function emptyDraft() {
  return {
    type: 'bp',
    systolic: null,
    diastolic: null,
    value: null,
    measuredAt: nowText(),
    note: ''
  }
}

function numberOrNull(value) {
  if (value === null || value === undefined || value === '') return null
  const number = Number(value)
  return Number.isFinite(number) ? number : null
}

/** 前端即时校验：返回错误文案，通过时返回 null */
export function validateDraft(draft) {
  if (!draft) return '请填写体征'
  if (draft.type === 'bp') {
    const systolic = numberOrNull(draft.systolic)
    const diastolic = numberOrNull(draft.diastolic)
    if (systolic === null || diastolic === null) return '血压需要填写收缩压和舒张压'
    if (systolic < 60 || systolic > 260 || diastolic < 30 || diastolic > 160) {
      return '血压数值超出可记录范围，请核对后重填'
    }
    if (systolic <= diastolic) return '收缩压应高于舒张压，请核对后重填'
    return null
  }
  const value = numberOrNull(draft.value)
  if (value === null) return '请填写测量数值'
  const ranges = {
    glucose: [1, 35, '血糖'],
    heart: [30, 220, '心率'],
    weight: [20, 200, '体重'],
    spo2: [50, 100, '血氧']
  }
  const range = ranges[draft.type]
  if (range && (value < range[0] || value > range[1])) {
    return `${range[2]}数值超出可记录范围，请核对后重填`
  }
  return null
}

/** 组装提交给接口的 body */
export function buildVitalPayload(elderId, draft) {
  const payload = {
    elderId,
    type: draft.type,
    measuredAt: draft.measuredAt,
    note: draft.note || null
  }
  if (draft.type === 'bp') {
    payload.systolic = numberOrNull(draft.systolic)
    payload.diastolic = numberOrNull(draft.diastolic)
  } else {
    payload.value = numberOrNull(draft.value)
  }
  return payload
}

/** 统一的数值展示：「128/82 mmHg」「6.2 mmol/L」 */
export function formatVital(vital) {
  if (!vital) return '—'
  if (vital.type === 'bp' || vital.typeText === '血压') {
    return `${vital.systolic ?? '—'}/${vital.diastolic ?? '—'} ${vital.unit || 'mmHg'}`
  }
  return `${vital.value ?? '—'} ${vital.unit || typeMeta(vital.type).unit}`
}

/** 最近一次与上一次的差值，用于「比上次 +4」这类提示 */
export function deltaText(current, previous) {
  if (!current || !previous) return ''
  const currentValue = Number(
    current.type === 'bp' ? current.systolic : current.value
  )
  const previousValue = Number(
    previous.type === 'bp' ? previous.systolic : previous.value
  )
  if (!Number.isFinite(currentValue) || !Number.isFinite(previousValue)) return ''
  const delta = currentValue - previousValue
  if (delta === 0) return '与上次持平'
  const unit = current.type === 'bp' ? 'mmHg' : current.unit || typeMeta(current.type).unit
  return `比上次 ${delta > 0 ? '+' : ''}${Math.round(delta * 10) / 10} ${unit}`
}

/** 时间轴展示：只保留月-日 时:分 */
export function shortTime(value) {
  if (!value) return ''
  const text = String(value).replace('T', ' ')
  return text.length >= 16 ? text.slice(5, 16) : text
}

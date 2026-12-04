/**
 * 测评答题进度本地暂存。
 *
 * 为什么需要它：一轮测评是 6~12 题，中途刷新、切页、误关浏览器很常见。
 * 直接把题目和已答选项存在 localStorage，回来能接着答，不必从头再来。
 *
 * 三条边界：
 * - 只恢复「结构完整」的进度：题目、选项、页码任何一处不合法都当作没有存档，
 *   否则恢复出来会是一页点不动的空题；
 * - 存档 24 小时过期：药品主数据可能已更新，太旧的题目键判分时多半已失效；
 * - 读写失败一律静默降级：隐私模式或存储满时，测评本身仍要能继续。
 */
const STORAGE_KEY = 'ylysh.kg.quiz.session'
const VERSION = 1
const TTL_MS = 24 * 60 * 60 * 1000

function storage() {
  try {
    return typeof window === 'undefined' ? null : window.localStorage
  } catch {
    return null
  }
}

function isPlainObject(value) {
  return !!value && typeof value === 'object' && !Array.isArray(value)
}

export function saveQuizSession(session) {
  const store = storage()
  if (!store || !session) return false
  try {
    store.setItem(
      STORAGE_KEY,
      JSON.stringify({ version: VERSION, savedAt: Date.now(), ...session })
    )
    return true
  } catch {
    return false
  }
}

export function loadQuizSession(now = Date.now()) {
  const store = storage()
  if (!store) return null
  try {
    const raw = store.getItem(STORAGE_KEY)
    if (!raw) return null
    const data = JSON.parse(raw)
    if (!isPlainObject(data) || data.version !== VERSION) return null
    if (typeof data.savedAt !== 'number' || !Number.isFinite(data.savedAt)) return null
    // 过期或时间明显超前（改过系统时间）都不恢复
    if (now - data.savedAt > TTL_MS || data.savedAt > now + 60 * 1000) return null
    if (!Array.isArray(data.questions) || !data.questions.length) return null
    if (!isPlainObject(data.answers) || !isPlainObject(data.feedback)) return null
    if (!Number.isInteger(data.index) || data.index < 0 || data.index >= data.questions.length) {
      return null
    }
    if (typeof data.startedAt !== 'number' || !Number.isFinite(data.startedAt)) return null
    const questionsValid = data.questions.every(
      (question) =>
        isPlainObject(question) &&
        typeof question.key === 'string' &&
        question.key.length > 0 &&
        Array.isArray(question.options) &&
        question.options.length > 0
    )
    if (!questionsValid) return null

    return {
      mode: data.mode === 'exam' ? 'exam' : 'practice',
      size: Number.isInteger(data.size) ? data.size : data.questions.length,
      dimension: typeof data.dimension === 'string' ? data.dimension : '',
      questions: data.questions,
      answers: data.answers,
      feedback: data.feedback,
      index: data.index,
      startedAt: data.startedAt,
      excludeKeys: Array.isArray(data.excludeKeys)
        ? data.excludeKeys.filter((key) => typeof key === 'string')
        : []
    }
  } catch {
    return null
  }
}

export function clearQuizSession() {
  const store = storage()
  if (!store) return
  try {
    store.removeItem(STORAGE_KEY)
  } catch {
    // 清不掉也不影响：下次 save 会整体覆盖
  }
}

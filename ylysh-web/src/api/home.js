import request from './request'

/** 统一解包：业务失败（HTTP 200 + code=1）也要抛错，别把失败变成空白页 */
function unwrap(response, fallback) {
  const body = response?.data ?? {}
  if (body.code !== 0) {
    const error = new Error(body.message || fallback)
    error.friendlyMessage = body.message
    error.businessError = true
    throw error
  }
  return body.data ?? {}
}

// GET /api/home/overview：每日照护小结 + 首页模块提示
export async function getHomeOverview() {
  return unwrap(await request.get('/api/home/overview'), '首页概览加载失败')
}

// GET /api/kg/mistakes：错题本（按题目键现算解析）
export async function getKnowledgeMistakes() {
  return unwrap(await request.get('/api/kg/mistakes'), '错题本加载失败')
}

// GET /api/rehearsal/scenes：沟通演练场景
export async function getRehearsalScenes() {
  return unwrap(await request.get('/api/rehearsal/scenes'), '演练场景加载失败')
}

// POST /api/rehearsal/grade：话术评分
export async function gradeRehearsal(sceneId, answer) {
  return unwrap(
    await request.post('/api/rehearsal/grade', { sceneId, answer }),
    '话术评分失败'
  )
}

// ---------------- 数字人陪练 ----------------

/**
 * 和数字人（场景里的老人）进行一轮对话。
 * 返回 { reply, fallback, coach? }：reply 是老人台词，coach 是这句家属话术的评分。
 */
export async function chatWithRehearsalCoach({ sceneId, message, history }) {
  return unwrap(
    await request.post('/api/rehearsal/coach/chat', { sceneId, message, history }, { timeout: 60000 }),
    '数字人暂时没有回应，请稍后再试'
  )
}

// POST /api/kg/quiz/submit：重练交卷复用同一判分入口（答案键 + 选项，不下发标准答案）
export async function submitQuizAnswers(answers) {
  return unwrap(await request.post('/api/kg/quiz/submit', { answers }), '重练交卷失败')
}

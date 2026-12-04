import request from './request'

/**
 * 统一解析后端 Result：业务失败（HTTP 200 + code=1）也要抛错。
 * <p>
 * 之前这里直接取 `response.data.data ?? {}`，业务失败时拿到的是空对象：
 * 药品详情查不到会把详情抽屉渲染成一片空白，看着像“这味药没有任何信息”。
 */
function unwrap(response, fallback) {
  const body = response?.data ?? {}
  if (body.code !== 0) {
    const error = new Error(body.message || fallback)
    error.friendlyMessage = body.message
    // 业务失败走的是 HTTP 200，axios 拦截器不会弹提示，页面需要自己补一次
    error.businessError = true
    throw error
  }
  return body.data ?? {}
}

// GET /api/kg/graph?drugLimit=40
// 用药知识图谱：节点自带当前账号的掌握度（mastery 为 null 表示未测评）
export async function getKnowledgeGraph(drugLimit = 40) {
  const response = await request.get('/api/kg/graph', { params: { drugLimit } })
  return unwrap(response, '用药知识图谱加载失败')
}

// GET /api/kg/quiz?size=8&dimension=SPECIAL&exclude=KEY1,KEY2
// 取一轮测评题；标准答案不下发，提交后由服务端重算判分
// dimension 用于专项补弱；exclude 传上一轮题目键，题目够用时不会重复出题
export async function getKnowledgeQuiz({ size = 8, dimension = '', exclude = [] } = {}) {
  const response = await request.get('/api/kg/quiz', {
    params: { size, dimension, exclude: exclude.join(',') }
  })
  return unwrap(response, '测评题目加载失败')
}

// GET /api/kg/quiz/meta
// 测评配置：各维度可出题量、近期正确率、待重练错题数
export async function getKnowledgeQuizMeta() {
  const response = await request.get('/api/kg/quiz/meta')
  return unwrap(response, '测评配置加载失败')
}

// POST /api/kg/quiz/submit
// answers: [{ questionKey, choice }]
export async function submitKnowledgeQuiz(answers) {
  const response = await request.post('/api/kg/quiz/submit', { answers })
  return unwrap(response, '提交答案失败')
}

// GET /api/kg/portrait
// 掌握度画像：维度雷达 + 近 14 天趋势 + 薄弱药品 + 覆盖率
export async function getKnowledgePortrait() {
  const response = await request.get('/api/kg/portrait')
  return unwrap(response, '掌握度画像加载失败')
}

// GET /api/kg/drugs
// 药品知识库列表：keyword/category/level 筛选，sort 支持 mastery|name|weak|interactions
export async function getDrugLibrary(params = {}) {
  const response = await request.get('/api/kg/drugs', { params })
  return unwrap(response, '药品知识库加载失败')
}

// GET /api/kg/drugs/detail?name=阿司匹林
// 单药知识卡：基础信息 + 掌握度 + 相互作用 + 慎用提示 + 同类药
export async function getDrugDetail(name) {
  const response = await request.get('/api/kg/drugs/detail', { params: { name } })
  return unwrap(response, '药品知识卡加载失败')
}

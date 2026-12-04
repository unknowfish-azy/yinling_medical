import { reactive } from 'vue'

/**
 * 智能体对象级上下文。
 *
 * 家属在记录/病例/复诊页面打开某一条时，把它的 id 记在这里；
 * 悬浮智能体与智能体页面发问时带上它，「这条记录她说了什么」「把这条改到 8 点」
 * 才能落到用户眼前那一条，而不是按关键词猜。
 *
 * 只存一个当前对象，切换页面或关闭详情即失效，避免旧 id 串到别的页面。
 */
const state = reactive({
  type: '',
  id: null,
  label: '',
  updatedAt: 0
})

/** 对象上下文只在 30 分钟内有效，隔了很久再问不该还挂在上一条上 */
const TTL = 30 * 60 * 1000

/** 智能体工作台是总入口，从任何页面带着对象进来都应该能继续追问 */
const UNIVERSAL_PAGES = ['/agent']

const TYPE_KEY = {
  plan: 'planId',
  case: 'caseId',
  record: 'recordId',
  followup: 'followupId',
  alert: 'alertId',
  vital: 'vitalId'
}

const TYPE_LABEL = {
  plan: '用药计划',
  case: '病例档案',
  record: '服药记录',
  followup: '复诊安排',
  alert: '巡检预警',
  vital: '体征记录'
}

/** 各对象只在对应页面生效，页面不匹配时不带上，防止串页 */
const TYPE_PAGE = {
  plan: '/plan',
  case: '/cases',
  record: '/records',
  followup: '/health-track',
  alert: '/alerts',
  vital: '/health-track'
}

function alive() {
  return Boolean(state.type) && Date.now() - state.updatedAt < TTL
}

function pageMatches(page) {
  if (!page || UNIVERSAL_PAGES.includes(page)) return true
  const expected = TYPE_PAGE[state.type]
  return !expected || expected === page
}

export function setAgentObject(type, id, label = '') {
  if (!TYPE_KEY[type] || id === null || id === undefined || id === '') {
    clearAgentObject(type)
    return
  }
  state.type = type
  state.id = id
  state.label = label
  state.updatedAt = Date.now()
}

/** 关闭详情时清除；不传 type 表示无条件清空 */
export function clearAgentObject(type) {
  if (!type || state.type === type) {
    state.type = ''
    state.id = null
    state.label = ''
    state.updatedAt = 0
  }
}

/** 生成后端 pageContext 片段；过期或页面不匹配时返回空对象 */
export function agentObjectContext(page) {
  if (!alive()) {
    clearAgentObject()
    return {}
  }
  if (!pageMatches(page)) {
    return {}
  }
  return { [TYPE_KEY[state.type]]: String(state.id) }
}

/** 当前对象的可读名称，用于在工作台提示「正在针对哪一条」 */
export function agentObjectLabel(page) {
  if (!alive() || !pageMatches(page)) return ''
  return String(state.label || TYPE_LABEL[state.type] || '')
}

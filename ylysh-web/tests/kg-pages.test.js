// @vitest-environment happy-dom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

const graphPayload = {
  nodes: [
    { key: 'drug:华法林', type: 'DRUG', label: '华法林', detail: '抗凝 · 餐后 · 关键药', weight: 2, mastery: 0.3, rated: true, level: 'weak' },
    { key: 'drug:阿司匹林', type: 'DRUG', label: '阿司匹林', detail: '解热镇痛 · 餐后', weight: 2, rated: false, level: 'none' },
    { key: 'cat:抗凝', type: 'CATEGORY', label: '抗凝', detail: '药理类别', weight: 3, rated: false, level: 'none' },
    { key: 'timing:餐后', type: 'TIMING', label: '餐后', detail: '给药时机', weight: 1, rated: false, level: 'none' }
  ],
  edges: [
    { source: 'drug:华法林', target: 'cat:抗凝', relation: 'BELONGS_TO', detail: null, weight: 1 },
    { source: 'drug:华法林', target: 'timing:餐后', relation: 'TAKE_AT', detail: '餐后', weight: 1 },
    { source: 'drug:华法林', target: 'drug:阿司匹林', relation: 'INTERACTS', detail: '抗凝：出血风险叠加', weight: 3 }
  ],
  stats: { drugCount: 2, nodeCount: 4, edgeCount: 3, ratedDrugCount: 1, avgMastery: 0.3 },
  legend: [
    { level: 'none', label: '未测评' },
    { level: 'weak', label: '薄弱（<40%）' },
    { level: 'fair', label: '待巩固（40%~70%）' },
    { level: 'good', label: '已掌握（≥70%）' }
  ]
}

const portraitPayload = {
  radar: [
    { dimension: 'TIMING', label: '给药时机', attempts: 4, correct: 1, accuracy: 0.25 },
    { dimension: 'CATEGORY', label: '药物分类', attempts: 4, correct: 2, accuracy: 0.5 },
    { dimension: 'SPECIAL', label: '特殊人群', attempts: 0, correct: 0, accuracy: null },
    { dimension: 'INTERACTION', label: '相互作用', attempts: 4, correct: 2, accuracy: 0.5 }
  ],
  growth: [
    { date: '11-16', attempts: 0, correct: 0 },
    { date: '11-17', attempts: 12, correct: 5 }
  ],
  weak: [{ nodeKey: 'drug:华法林', label: '华法林', mastery: 0.3, level: 'weak', attempts: 2, correct: 1 }],
  coverage: { ratedDrugCount: 1, drugCount: 2, rate: 0.5 },
  summary: { hasData: true, answerCount: 12, correctCount: 5, accuracy: 0.417, weakestDimension: '给药时机', text: '最近 30 天答了 12 题，正确率 42%。' }
}

const libraryPayload = {
  items: [
    { name: '华法林', category: '抗凝', mealAdvice: '餐后', criticality: 'L1', mastery: 0.3, rated: true, level: 'weak', attempts: 2, correct: 1, interactionCount: 5, cautionCount: 3 },
    { name: '阿司匹林', category: '解热镇痛', mealAdvice: '餐后', criticality: 'L1', rated: false, level: 'none', attempts: 0, correct: 0, interactionCount: 2, cautionCount: 1 }
  ],
  total: 2,
  page: 1,
  size: 12,
  categories: [{ name: '抗凝', count: 1 }, { name: '解热镇痛', count: 1 }],
  summary: '共 2 味药，其中已测评 1 味'
}

const detailPayload = {
  nodeKey: 'drug:华法林',
  drug: {
    name: '华法林', category: '抗凝', dosageForm: '片剂', criticality: 'L1',
    standardDose: '2.5mg', mealAdvice: '餐后', ingredient: '华法林钠',
    aliases: '华法令', atcCode: 'B01AA03', renalNote: '肾功能不全需监测 INR',
    hepaticNote: '', elderlyNote: '老年起始 2.5mg', source: 'DrugCatalog 内置词典'
  },
  mastery: { score: 0.3, level: 'weak', attempts: 2, correct: 1, lastAnswerAt: '2026-11-17 09:00:00' },
  interactions: [{ name: '阿司匹林', type: 'DRUG', detail: '抗凝：出血风险叠加', weight: 3, severity: 'high' }],
  cautions: [{ name: '肾功能不全', type: 'CAUTION', detail: '需监测 INR', weight: 1 }],
  related: [{ name: '利伐沙班', mealAdvice: '随餐', level: 'none' }]
}

const quizPayload = {
  size: 2,
  note: '答案在提交时由服务端重算',
  questions: [
    { key: 'TIMING:华法林', dimension: 'TIMING', dimensionLabel: '给药时机', drug: '华法林', question: '「华法林」一般什么时候吃？', options: ['餐前', '餐后', '空腹', '睡前'] },
    { key: 'CATEGORY:华法林', dimension: 'CATEGORY', dimensionLabel: '药物分类', drug: '华法林', question: '「华法林」属于哪一类？', options: ['抗凝', '降压', '降糖', '抗菌'] }
  ]
}

const quizMetaPayload = {
  totalAvailable: 2,
  mistakesPending: 0,
  weakestDimension: 'TIMING',
  weakestLabel: '给药时机',
  windowDays: 30,
  dimensions: [
    { dimension: 'TIMING', label: '给药时机', available: 1, attempts: 4, correct: 1, accuracy: 0.25 },
    { dimension: 'CATEGORY', label: '药物分类', available: 1, attempts: 4, correct: 2, accuracy: 0.5 },
    { dimension: 'SPECIAL', label: '特殊人群', available: 0, attempts: 0, correct: 0, accuracy: null },
    { dimension: 'INTERACTION', label: '相互作用', available: 0, attempts: 0, correct: 0, accuracy: null }
  ]
}

vi.mock('../src/api/kg', () => ({
  getKnowledgeGraph: vi.fn(async () => graphPayload),
  getKnowledgePortrait: vi.fn(async () => portraitPayload),
  getKnowledgeQuiz: vi.fn(async () => quizPayload),
  getKnowledgeQuizMeta: vi.fn(async () => quizMetaPayload),
  submitKnowledgeQuiz: vi.fn(async () => ({
    total: 2, correct: 1, accuracy: 0.5, summary: '本次答对 1/2 题，正确率 50%',
    details: [
      { key: 'TIMING:华法林', valid: true, correct: false, choice: '餐前', answer: '餐后', explain: '华法林餐后服用' },
      { key: 'CATEGORY:华法林', valid: true, correct: true, choice: '抗凝', answer: '抗凝', explain: '抗凝药' }
    ]
  })),
  getDrugLibrary: vi.fn(async () => libraryPayload),
  getDrugDetail: vi.fn(async () => detailPayload)
}))

vi.mock('../src/utils/echarts', () => {
  const chart = {
    setOption: vi.fn(),
    on: vi.fn(),
    resize: vi.fn(),
    dispose: vi.fn(),
    dispatchAction: vi.fn()
  }
  return { default: { init: () => chart } }
})

const push = vi.fn()
const replace = vi.fn(async () => {})
// 路由 query 允许逐条用例改写：验「从 URL 还原筛选」与「筛选写回 URL」
const routeState = vi.hoisted(() => ({ query: {}, path: '/kg/drugs' }))
vi.mock('vue-router', () => ({
  useRoute: () => routeState,
  useRouter: () => ({ push, replace })
}))

import KnowledgeGraph from '../src/views/KnowledgeGraph.vue'
import DrugLibrary from '../src/views/DrugLibrary.vue'
import KnowledgeQuiz from '../src/views/KnowledgeQuiz.vue'
import * as kgApi from '../src/api/kg'

function mountView(component) {
  return mount(component, {
    global: { plugins: [ElementPlus] },
    attachTo: document.body
  })
}

beforeEach(() => {
  document.body.innerHTML = ''
  push.mockClear()
  replace.mockClear()
  routeState.query = {}
  routeState.path = '/kg/drugs'
  kgApi.getDrugLibrary.mockImplementation(async () => libraryPayload)
  kgApi.getDrugDetail.mockImplementation(async () => detailPayload)
})

describe('用药知识图谱页', () => {
  it('统计与图例渲染，搜索能定位节点并打开详情面板', async () => {
    const wrapper = mountView(KnowledgeGraph)
    await flushPromises()
    await flushPromises()

    expect(wrapper.text()).toContain('已掌握药品')
    expect(wrapper.text()).toContain('薄弱（<40%）')
    expect(wrapper.text()).toContain('最近 30 天答了 12 题')

    const input = wrapper.find('.search-box input')
    await input.trigger('focus')
    await input.setValue('华法林')
    await flushPromises()

    const items = wrapper.findAll('.search-item')
    expect(items.length).toBeGreaterThan(0)
    await items[0].trigger('click')
    await flushPromises()

    expect(wrapper.find('.node-panel').exists()).toBe(true)
    expect(wrapper.find('.node-panel').text()).toContain('华法林')
    expect(wrapper.find('.node-panel').text()).toContain('相互作用')
    expect(wrapper.find('.node-panel').text()).toContain('查看这味药的知识卡')
  })

  it('维度卡片点选后给出该维度说明', async () => {
    const wrapper = mountView(KnowledgeGraph)
    await flushPromises()
    await flushPromises()

    const chip = wrapper.findAll('.dimension-chip')[0]
    await chip.trigger('click')
    await flushPromises()

    expect(wrapper.find('.dimension-detail').text()).toContain('给药时机')
    expect(wrapper.find('.dimension-detail').text()).toContain('答了 4 题')
  })
})

describe('药品知识库页', () => {
  it('列表展示掌握度与数量，点卡片打开详情抽屉', async () => {
    const wrapper = mountView(DrugLibrary)
    await flushPromises()

    expect(wrapper.text()).toContain('共 2 味药')
    const cards = wrapper.findAll('.drug-card')
    expect(cards.length).toBe(2)
    expect(cards[0].text()).toContain('华法林')
    expect(cards[0].text()).toContain('30%')
    expect(cards[1].text()).toContain('未测评')

    await cards[0].trigger('click')
    await flushPromises()
    await flushPromises()

    const drawerText = document.body.textContent
    expect(drawerText).toContain('常用剂量')
    expect(drawerText).toContain('抗凝：出血风险叠加')
    expect(drawerText).toContain('老年起始 2.5mg')
    expect(drawerText).toContain('数据来源')
  })

  it('卡片可键盘打开，筛选项会写回 URL 并重新取数', async () => {
    const wrapper = mountView(DrugLibrary)
    await flushPromises()

    const cards = wrapper.findAll('.drug-card')
    expect(cards[0].attributes('tabindex')).toBe('0')
    expect(cards[0].attributes('role')).toBe('button')
    await cards[1].trigger('keydown.enter')
    await flushPromises()
    expect(document.body.textContent).toContain('常用剂量')

    await wrapper.findAll('.chip')[1].trigger('click')
    await flushPromises()

    expect(replace).toHaveBeenCalled()
    expect(replace.mock.calls.at(-1)[0].query).toMatchObject({ category: '抗凝' })
    expect(kgApi.getDrugLibrary).toHaveBeenLastCalledWith(
      expect.objectContaining({ category: '抗凝', page: 1 })
    )
  })

  it('URL 带筛选条件时按该条件取数，带 drug 时直接开详情', async () => {
    routeState.query = { category: '降压', keyword: '地平', drug: '华法林' }
    mountView(DrugLibrary)
    await flushPromises()

    expect(kgApi.getDrugLibrary).toHaveBeenCalledWith(
      expect.objectContaining({ category: '降压', keyword: '地平' })
    )
    expect(kgApi.getDrugDetail).toHaveBeenCalledWith('华法林')
    expect(document.body.textContent).toContain('常用剂量')
  })

  it('连续点两味药时只认最后一次，慢响应不会覆盖后点的药', async () => {
    const wrapper = mountView(DrugLibrary)
    await flushPromises()

    kgApi.getDrugDetail.mockImplementation((name) => new Promise((resolve) => {
      setTimeout(() => resolve({
        ...detailPayload,
        drug: { ...detailPayload.drug, name }
      }), name === '华法林' ? 40 : 1)
    }))

    const cards = wrapper.findAll('.drug-card')
    cards[0].trigger('click')
    cards[1].trigger('click')
    await new Promise((resolve) => setTimeout(resolve, 80))
    await flushPromises()

    expect(document.querySelector('.drawer-body h2').textContent).toContain('阿司匹林')
  })

  it('详情业务失败时给出可重试的提示，而不是空白抽屉', async () => {
    kgApi.getDrugDetail.mockImplementation(async () => {
      const error = new Error('药品主数据里没有「阿司匹林」')
      error.businessError = true
      throw error
    })

    const wrapper = mountView(DrugLibrary)
    await flushPromises()
    await wrapper.findAll('.drug-card')[1].trigger('click')
    await flushPromises()

    const state = document.querySelector('.drawer-state')
    expect(state).not.toBeNull()
    expect(state.textContent).toContain('没有「阿司匹林」')
    expect(state.textContent).toContain('重试')
    expect(document.querySelector('.drawer-body')).toBeNull()
  })

  it('筛出空结果时给清空筛选入口，清空后重新按无筛选取数', async () => {
    kgApi.getDrugLibrary.mockImplementation(async (params) => (
      params?.category ? { ...libraryPayload, items: [], total: 0, summary: '全库 2 味药里没有符合条件的' } : libraryPayload
    ))

    const wrapper = mountView(DrugLibrary)
    await flushPromises()
    await wrapper.findAll('.chip')[1].trigger('click')
    await flushPromises()

    expect(wrapper.find('.empty').text()).toContain('清空筛选')
    await wrapper.find('.empty button').trigger('click')
    await flushPromises()

    expect(kgApi.getDrugLibrary).toHaveBeenLastCalledWith(
      expect.objectContaining({ category: undefined })
    )
    expect(wrapper.findAll('.drug-card').length).toBe(2)
  })
})

describe('用药知识测评页', () => {
  it('分题作答、进度与答题卡状态同步', async () => {
    const wrapper = mountView(KnowledgeQuiz)
    await flushPromises()
    await flushPromises()

    // 现在先进入设置页，选好模式与题量后再开始
    expect(wrapper.text()).toContain('开始测评')
    expect(wrapper.text()).toContain('练习模式')
    await wrapper.find('.start-actions .el-button').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('第 1 / 2 题')
    expect(wrapper.text()).toContain('一般什么时候吃')

    const options = wrapper.findAll('.option')
    expect(options.length).toBe(4)
    await options[1].trigger('click')
    await flushPromises()

    // 练习模式选完立即判分，答题卡与解析同步出现
    expect(wrapper.findAll('.sheet-cell.done').length).toBe(1)
    expect(wrapper.text()).toContain('1/2')
    expect(wrapper.find('.feedback').exists()).toBe(true)

    await wrapper.findAll('.nav-right button')[0].trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('属于哪一类')
  })
})

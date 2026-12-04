// @vitest-environment happy-dom
/**
 * 本轮四个借鉴功能的前端锁点：
 *   1. 首页每日小结数字/文案由后端下发，前端原样展示，取不到时不影响入口；
 *   2. 错题本按题目键重练，交卷走服务端判分入口；
 *   3. 沟通演练逐场景作答 + 语音降级 + 历史记录 localStorage。
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

const briefPayload = {
  brief: {
    yesterday: '昨天应服 4 剂，已确认 3 剂，依从率 75%。',
    today: '当前风险分 37（中），未来 24 小时暂无漏服预测。',
    attention: '近期有 1 条需关注的记录。',
    text: '三段文本',
    generatedAt: '2026-11-17 23:00:00'
  },
  moduleHints: [{ path: '/alerts', reason: '近 14 天有 1 条需关注记录', priority: 3 }],
  elderCount: 1,
  assessed: false
}

const mistakesPayload = {
  items: [
    {
      key: 'TIMING:华法林', drug: '华法林', dimensionLabel: '给药时机',
      choice: '空腹', answeredAt: '2026-11-17 22:00:00', valid: true,
      question: '关于「华法林」，说明书的服用时机是？',
      options: ['不限', '空腹', '餐前', '餐后'], answer: '餐后', explain: '餐后服用'
    },
    {
      key: 'TIMING:二甲双胍', drug: '二甲双胍', dimensionLabel: '给药时机',
      choice: '餐前', answeredAt: '2026-11-16 22:00:00', valid: true,
      resolved: true, wrongTimes: 2,
      question: '关于「二甲双胍」，说明书的服用时机是？',
      options: ['不限', '空腹', '餐前', '餐后'], answer: '餐后', explain: '餐后服用'
    }
  ],
  total: 1,
  resolvedTotal: 1,
  invalidTotal: 0,
  note: '按题目键现算'
}

const scenePayload = {
  items: [{
    id: 'medication', title: '劝她按时吃药', situation: '她把药盒推开了',
    elderLine: '这药我先不吃了', tips: ['用称呼', '说成提议'],
  }],
  total: 1
}

const pushMock = vi.fn()
vi.mock('../src/router', () => ({ useRouter: () => ({ push: pushMock }) }))
vi.mock('vue-router', async () => {
  const actual = await vi.importActual('vue-router')
  return { ...actual, useRouter: () => ({ push: pushMock }) }
})
vi.mock('../src/api/home', () => ({
  getHomeOverview: vi.fn().mockResolvedValue(briefPayload),
  getKnowledgeMistakes: vi.fn().mockResolvedValue(mistakesPayload),
  getRehearsalScenes: vi.fn().mockResolvedValue(scenePayload),
  gradeRehearsal: vi.fn().mockResolvedValue({
    valid: true, score: 85, level: '很好',
    checks: [
      { label: '用了称呼', passed: true, advice: '' },
      { label: '把要求说成提议', passed: false, advice: '换成「我们一起」' }
    ],
    bannedHits: [], penalty: 0,
    sample: '妈，我们一起……', sampleWhy: '「我们一起」把要求变成提议', note: '练习参考'
  }),
  submitQuizAnswers: vi.fn().mockResolvedValue({ correct: 1, total: 1, accuracy: 1, summary: '答对 1/1' })
}))
vi.mock('../src/api/kg', () => ({
  getKnowledgePortrait: vi.fn().mockResolvedValue({
    growth: [{ date: '11-17', attempts: 2, correct: 1 }],
    summary: { hasData: true, answerCount: 2, accuracy: 0.5, weakestDimension: '给药时机' }
  })
}))
const { chartOptionMock } = vi.hoisted(() => ({ chartOptionMock: vi.fn() }))
vi.mock('../src/utils/echarts', () => ({
  default: { init: () => ({ setOption: chartOptionMock, resize: vi.fn(), dispose: vi.fn() }) }
}))
vi.mock('../src/composables/useSpeech', () => ({
  stopSpeak: vi.fn(),
  useSpeech: () => ({
    supported: false,
    listening: false,
    speaking: { value: false },
    autoRead: { value: false },
    speak: vi.fn(),
    stopSpeak: vi.fn(),
    startVoiceInput: vi.fn(),
    toggleAutoRead: vi.fn()
  })
}))

describe('首页每日小结与摸底引导', () => {
  beforeEach(() => {
    localStorage.removeItem('ylysh-home-onboarded')
    localStorage.setItem('ylysh_token', 'test-token')
    localStorage.setItem('ylysh_user', JSON.stringify({ nickname: '家属' }))
    localStorage.setItem('ylysh_elders', JSON.stringify([{ id: 1, name: '王秀兰' }]))
  })

  it('展示后端下发的小结三段与摸底引导', async () => {
    const HomeIndex = (await import('../src/views/HomeIndex.vue')).default
    const wrapper = mount(HomeIndex, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(wrapper.find('.daily-brief').exists()).toBe(true)
    expect(wrapper.text()).toContain('依从率 75%')
    expect(wrapper.text()).toContain('风险分 37')
    expect(wrapper.find('.onboard-tip').exists()).toBe(true)
    wrapper.unmount()
  })

  it('入口按提示重排，并标出建议先看', async () => {
    const HomeIndex = (await import('../src/views/HomeIndex.vue')).default
    const wrapper = mount(HomeIndex, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    const first = wrapper.find('.entry-card')
    expect(first.text()).toContain('异常预警')
    expect(first.text()).toContain('建议先看')
    wrapper.unmount()
  })

  it('摸底提示指向测评入口时能真正排到前面（提示路径必须在入口表里）', async () => {
    const { getHomeOverview } = await import('../src/api/home')
    getHomeOverview.mockResolvedValueOnce({
      ...briefPayload,
      moduleHints: [{ path: '/kg/quiz', reason: '用药知识还没摸底', priority: 1 }]
    })
    const HomeIndex = (await import('../src/views/HomeIndex.vue')).default
    const wrapper = mount(HomeIndex, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    const first = wrapper.find('.entry-card')
    expect(first.text()).toContain('用药知识测评')
    expect(first.text()).toContain('建议先看')
    wrapper.unmount()
  })

  it('后端确认已摸底后不再重复引导', async () => {
    const { getHomeOverview } = await import('../src/api/home')
    getHomeOverview.mockResolvedValueOnce({ ...briefPayload, assessed: true })
    const HomeIndex = (await import('../src/views/HomeIndex.vue')).default
    const wrapper = mount(HomeIndex, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(wrapper.find('.onboard-tip').exists()).toBe(false)
    wrapper.unmount()
  })
})

describe('错题本与重练', () => {
  it('渲染错题解析并可作答提交', async () => {
    const KnowledgeReview = (await import('../src/views/KnowledgeReview.vue')).default
    const wrapper = mount(KnowledgeReview, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(wrapper.text()).toContain('错题本')
    expect(wrapper.text()).toContain('餐后')
    expect(wrapper.text()).toContain('答错 2 次')
    const option = wrapper.find('.redo-option')
    await option.trigger('click')
    expect(wrapper.find('.redo-state').exists()).toBe(true)
    wrapper.unmount()
  })

  it('ISO 时间里的 T 要转成空格，别显示成 11-17T22:00', async () => {
    const { getKnowledgeMistakes } = await import('../src/api/home')
    getKnowledgeMistakes.mockResolvedValueOnce({
      ...mistakesPayload,
      items: [{ ...mistakesPayload.items[0], answeredAt: '2026-11-17T22:00:00' }]
    })
    const KnowledgeReview = (await import('../src/views/KnowledgeReview.vue')).default
    const wrapper = mount(KnowledgeReview, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(wrapper.find('.mistake-time').text()).toContain('11-17 22:00')
    expect(wrapper.find('.mistake-time').text()).not.toContain('T')
    wrapper.unmount()
  })

  it('成长曲线没有数据时不画空坐标轴，改为提示先去测评', async () => {
    const { getKnowledgePortrait } = await import('../src/api/kg')
    getKnowledgePortrait.mockResolvedValueOnce({
      growth: [], summary: { hasData: false, answerCount: 0, accuracy: 0 }
    })
    const KnowledgeReview = (await import('../src/views/KnowledgeReview.vue')).default
    const wrapper = mount(KnowledgeReview, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(wrapper.find('.growth-empty').exists()).toBe(true)
    expect(wrapper.text()).toContain('做完一轮测评后')
    wrapper.unmount()
  })

  it('已改正的错题单独标注，不再混进待重练', async () => {
    const KnowledgeReview = (await import('../src/views/KnowledgeReview.vue')).default
    const wrapper = mount(KnowledgeReview, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(wrapper.text()).toContain('已改正 1 题')
    const resolvedItem = wrapper.findAll('.mistake-item')
      .find((item) => item.classes().includes('resolved'))
    expect(resolvedItem).toBeTruthy()
    expect(resolvedItem.find('.redo-option').exists()).toBe(false)
    expect(resolvedItem.text()).toContain('最近一次已答对')
    // 图表容器在 v-else 分支，必须等 loading 关闭后再初始化
    expect(chartOptionMock).toHaveBeenCalled()
    wrapper.unmount()
  })
})

describe('照护沟通演练', () => {
  it('渲染场景、评分与练习记录', async () => {
    localStorage.removeItem('ylysh-rehearsal-history')
    const RehearsalPractice = (await import('../src/views/RehearsalPractice.vue')).default
    const wrapper = mount(RehearsalPractice, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(wrapper.text()).toContain('劝她按时吃药')
    expect(wrapper.find('.scene-tab').exists()).toBe(true)
    // 语音不支持时按钮不应出现，页面可降级为文字作答
    expect(wrapper.text()).not.toContain('语音说')
    wrapper.unmount()
  })

  it('场景取不到时给出重试入口，而不是渲染空白练习区', async () => {
    const { getRehearsalScenes } = await import('../src/api/home')
    getRehearsalScenes.mockResolvedValueOnce({ items: [], total: 0 })
    const RehearsalPractice = (await import('../src/views/RehearsalPractice.vue')).default
    const wrapper = mount(RehearsalPractice, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(wrapper.find('.scene-tab').exists()).toBe(false)
    expect(wrapper.text()).toContain('重新加载')
    wrapper.unmount()
  })

  it('点击历史记录能还原当时的逐条评分依据', async () => {
    localStorage.setItem('ylysh-rehearsal-history', JSON.stringify([{
      sceneId: 'medication', sceneTitle: '劝她按时吃药', answer: '妈，我们一起吃这一份',
      score: 85, level: '很好',
      checks: [{ label: '用了称呼', passed: true, advice: '' }],
      bannedHits: [], penalty: 0,
      sample: '妈，我们一起……', sampleWhy: '「我们一起」把要求变成提议',
      time: '11-18 00:00'
    }]))
    const RehearsalPractice = (await import('../src/views/RehearsalPractice.vue')).default
    const wrapper = mount(RehearsalPractice, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    // 页面默认进入数字人陪练，历史记录在单人模式里
    await wrapper.findAll('.mode-tab')[0].trigger('click')
    await flushPromises()
    await wrapper.find('.history-item').trigger('click')
    expect(wrapper.find('.sample-why').text()).toContain('把要求变成提议')
    expect(wrapper.text()).toContain('练习记录里的评分')
    localStorage.removeItem('ylysh-rehearsal-history')
    wrapper.unmount()
  })
})

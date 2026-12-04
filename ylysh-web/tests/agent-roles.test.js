// @vitest-environment happy-dom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

const rolesPayload = {
  defaultRole: 'safety',
  items: [
    { key: 'safety', label: '用药安全', desc: '任何问题都能问', quickQuestions: ['她最近用药情况怎么样？', '这些药能一起吃吗？', '今天有没有异常？'], toolCount: -1 },
    { key: 'adherence', label: '依从复盘', desc: '只看吃了没有', quickQuestions: ['她最近 7 天依从率多少？', '漏服集中在哪个时段？', '哪几味药最容易漏？'], toolCount: 7 },
    { key: 'communicate', label: '沟通话术', desc: '把事实转成能说的话', quickQuestions: ['怎么跟她说要按时吃药？', '她不愿测血压，该怎么开口？', '怎么劝她少吃盐？'], toolCount: 6 },
    { key: 'brief', label: '今日简报', desc: '一键看今天要做什么', quickQuestions: ['今天的照护简报', '今天有什么需要我处理的？', '这周比上周好还是差？'], toolCount: 4 }
  ]
}

const replyPayload = {
  reply: '今天没有异常，记得晚饭后那剂降压药。',
  provider: '本地规则引擎',
  sessionId: 's-new',
  memoryRounds: 1,
  steps: [{ title: '异常预警', status: 'ok', durationMs: 8 }],
  suggestions: ['这些异常需要现在处理吗？']
}

vi.mock('../src/api/agent', () => ({
  chatWithAgent: vi.fn(async () => replyPayload),
  getAgentRoles: vi.fn(async () => rolesPayload),
  getAgentTools: vi.fn(async () => [{ name: 'plan.list' }, { name: 'record.adherence' }]),
  getLlmStatus: vi.fn(async () => ({ configured: false })),
  testLlm: vi.fn(async () => ({ ok: true })),
  listAgentAlerts: vi.fn(async () => []),
  scanAgentAlerts: vi.fn(async () => ({ scanned: 1, created: 0 })),
  confirmAgentAlert: vi.fn(async () => ({ orderNo: 'WO1', slaMinutes: 30 })),
  dismissAgentAlert: vi.fn(async () => true),
  listProactiveDialogs: vi.fn(async () => []),
  markProactiveRead: vi.fn(async () => true),
  markProactiveReplied: vi.fn(async () => true),
  dismissProactiveDialog: vi.fn(async () => true)
}))

vi.mock('../src/utils/auth', () => ({
  getElders: () => [{ id: 1, name: '王秀兰' }],
  getToken: () => 'token'
}))

import AgentAssistant from '../src/views/AgentAssistant.vue'
import * as agentApi from '../src/api/agent'

function mountView() {
  return mount(AgentAssistant, {
    global: { plugins: [ElementPlus] },
    attachTo: document.body
  })
}

beforeEach(() => {
  document.body.innerHTML = ''
  sessionStorage.clear()
  vi.clearAllMocks()
  agentApi.chatWithAgent.mockImplementation(async () => replyPayload)
  agentApi.getAgentRoles.mockImplementation(async () => rolesPayload)
})

describe('照护决策智能体：角色分工', () => {
  it('角色条按后端清单渲染，默认选中用药安全', async () => {
    const wrapper = mountView()
    await flushPromises()

    const chips = wrapper.findAll('.role-chip')
    expect(chips.length).toBe(4)
    expect(chips[0].text()).toBe('用药安全')
    expect(chips[0].classes()).toContain('active')
    expect(wrapper.find('.role-desc').text()).toContain('任何问题都能问')
    // 工具数不再是写死的 13，而是按真实清单显示
    expect(wrapper.find('.sub').text()).toContain('2 个照护工具')
  })

  it('切换角色后快捷问题跟着换，请求带上 role', async () => {
    const wrapper = mountView()
    await flushPromises()

    await wrapper.findAll('.role-chip')[3].trigger('click')
    await flushPromises()

    expect(wrapper.findAll('.role-chip')[3].classes()).toContain('active')
    const suggestions = wrapper.findAll('.suggestion')
    expect(suggestions[0].text()).toBe('今天的照护简报')

    await suggestions[0].trigger('click')
    await flushPromises()

    expect(agentApi.chatWithAgent).toHaveBeenCalledWith(
      expect.objectContaining({ message: '今天的照护简报', role: 'brief' })
    )
  })

  it('切换角色会清掉会话记忆，避免上一个模式的口吻串进来', async () => {
    // 会话按老人隔离：当前老人的 key 形如 agent-session-id:1
    sessionStorage.setItem('agent-session-id:1', 's-old')
    const wrapper = mountView()
    await flushPromises()

    await wrapper.findAll('.role-chip')[1].trigger('click')
    await flushPromises()

    expect(sessionStorage.getItem('agent-session-id:1')).toBeNull()

    await wrapper.findAll('.suggestion')[0].trigger('click')
    await flushPromises()

    expect(agentApi.chatWithAgent).toHaveBeenCalledWith(
      expect.objectContaining({ role: 'adherence', sessionId: null })
    )
  })

  it('角色清单取不到时不影响问答', async () => {
    agentApi.getAgentRoles.mockImplementation(async () => {
      throw new Error('接口不存在')
    })
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('.role-bar').exists()).toBe(false)

    await wrapper.findAll('.suggestion')[0].trigger('click')
    await flushPromises()

    expect(agentApi.chatWithAgent).toHaveBeenCalledWith(
      expect.objectContaining({ role: 'safety' })
    )
  })
})

describe('照护决策智能体：形象', () => {
  it('头部与每条答复都挂同一张脸，头部带名字与状态', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('.header-avatar').exists()).toBe(true)
    expect(wrapper.find('.message.agent .avatar').exists()).toBe(true)
    expect(wrapper.find('.avatar-badge').text()).toContain('小铃')
    expect(wrapper.find('.header-avatar svg').attributes('aria-label')).toContain('小铃')
  })

  it('提问期间切到思考态，答复到达后回到待机', async () => {
    let resolveReply
    agentApi.chatWithAgent.mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveReply = resolve
        })
    )
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('.header-avatar').classes()).toContain('is-idle')

    await wrapper.findAll('.suggestion')[0].trigger('click')
    await flushPromises()

    expect(wrapper.find('.header-avatar').classes()).toContain('is-thinking')
    expect(wrapper.find('.avatar-badge').text()).toContain('正在核对数据')

    resolveReply(replyPayload)
    await flushPromises()

    expect(wrapper.find('.header-avatar').classes()).toContain('is-idle')
  })

  it('切换角色后形象换配色，与当前模式对得上', async () => {
    const wrapper = mountView()
    await flushPromises()

    const before = wrapper.find('.header-avatar stop').attributes('stop-color')
    await wrapper.findAll('.role-chip')[3].trigger('click')
    await flushPromises()
    const after = wrapper.find('.header-avatar stop').attributes('stop-color')

    expect(before).toBe('#5eead4')
    expect(after).toBe('#c4b5fd')
  })
})

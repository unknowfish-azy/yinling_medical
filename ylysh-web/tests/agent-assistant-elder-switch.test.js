// @vitest-environment happy-dom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

vi.mock('../src/api/agent', () => ({
  chatWithAgent: vi.fn(),
  voiceCommand: vi.fn(),
  getVoiceCatalog: vi.fn(),
  getVoiceStatus: vi.fn(),
  getAgentPersona: vi.fn(),
  getAgentRoles: vi.fn(),
  getAgentTools: vi.fn(),
  getLlmStatus: vi.fn(),
  testLlm: vi.fn(),
  recognizeAgentImage: vi.fn(),
  listAgentAlerts: vi.fn(),
  scanAgentAlerts: vi.fn(),
  confirmAgentAlert: vi.fn(),
  confirmPendingAction: vi.fn(),
  dismissAgentAlert: vi.fn(),
  listProactiveDialogs: vi.fn(),
  markProactiveRead: vi.fn(),
  markProactiveReplied: vi.fn(),
  dismissProactiveDialog: vi.fn()
}))

vi.mock('../src/api/caseDoc', () => ({ uploadCase: vi.fn() }))

vi.mock('vue-router', () => ({
  useRoute: () => ({ path: '/agent', meta: { title: '照护决策智能体' }, query: {} }),
  useRouter: () => ({ push: vi.fn(), back: vi.fn() })
}))

vi.mock('../src/utils/auth', () => ({
  getElders: () => [
    { id: 1, name: '王秀兰' },
    { id: 2, name: '李国强' }
  ]
}))

import {
  chatWithAgent,
  getAgentPersona,
  getAgentRoles,
  getAgentTools,
  getLlmStatus,
  getVoiceStatus,
  listAgentAlerts,
  listProactiveDialogs
} from '../src/api/agent'
import AgentAssistant from '../src/views/AgentAssistant.vue'

function mountView() {
  return mount(AgentAssistant, { global: { plugins: [ElementPlus] } })
}

/** 发一条快捷提问，返回这次调用里传给后端的参数 */
async function sendFirstSuggestion(wrapper) {
  await wrapper.find('.suggestion').trigger('click')
  await flushPromises()
  return chatWithAgent.mock.calls.at(-1)[0]
}

describe('智能体切换老人时的异步竞态', () => {
  beforeEach(() => {
    sessionStorage.clear()
    vi.mocked(chatWithAgent).mockReset()
    vi.mocked(getAgentPersona).mockResolvedValue({ name: '小犀', greeting: '' })
    vi.mocked(getAgentTools).mockResolvedValue([])
    vi.mocked(getAgentRoles).mockResolvedValue({ items: [], defaultRole: 'safety' })
    vi.mocked(getLlmStatus).mockResolvedValue({})
    vi.mocked(listAgentAlerts).mockResolvedValue([])
    vi.mocked(listProactiveDialogs).mockResolvedValue({ unread: [] })
    vi.mocked(getVoiceStatus).mockResolvedValue({})
  })

  it('切老人后旧答复丢弃：不写进新老人的对话，也不污染旧老人的会话 id', async () => {
    let resolveChat
    chatWithAgent.mockImplementationOnce(
      () => new Promise((resolve) => { resolveChat = resolve })
    )
    const wrapper = mountView()
    await flushPromises()

    const request = await sendFirstSuggestion(wrapper)
    expect(request.elderId).toBe(1)
    expect(request.sessionId).toBeNull()

    // 请求在途时切到第二位老人
    wrapper.findComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 2)
    await flushPromises()
    expect(request.signal.aborted).toBe(true)

    resolveChat({ reply: '王秀兰的答复不该出现在这里', sessionId: 'sess-elder-1', steps: [] })
    await flushPromises()

    expect(wrapper.text()).not.toContain('王秀兰的答复不该出现在这里')
    expect(sessionStorage.getItem('agent-session-id:1')).toBeNull()
  })

  it('不切老人时答复正常落库，会话 id 记在发起请求的那位老人名下', async () => {
    chatWithAgent.mockResolvedValueOnce({
      reply: '今天的用药已全部完成', sessionId: 'sess-elder-1', steps: [], memoryRounds: 1
    })
    const wrapper = mountView()
    await flushPromises()

    await sendFirstSuggestion(wrapper)

    expect(wrapper.text()).toContain('今天的用药已全部完成')
    expect(sessionStorage.getItem('agent-session-id:1')).toBe('sess-elder-1')
  })
})
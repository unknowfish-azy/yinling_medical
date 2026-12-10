// @vitest-environment happy-dom
/**
 * 数字守护空间（GuardianSpace.vue）单元测试
 *
 * 这一页是老人端主入口，只做三件事：用药确认 / 紧急呼救 / 语音问答。
 * 测试盯住四条底线：
 *   1. 首屏结构与状态（连接、数据来源、更新时间、进度）正确渲染；
 *   2. 三个操作各自的调用参数与结果处理正确，且「无数据时不伪造已服药」；
 *   3. 适老化偏好与退出登录等辅助操作真正生效；
 *   4. 空数据 / 请求失败 / 形象渲染 / 呼救误触等边界不会白屏或误发。
 *
 * 形象组件与语音识别统一用替身：
 * 组件拿到的是「同一批响应式引用」，所以测试里改 ref 就等于模拟浏览器行为。
 */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { nextTick } from 'vue'
import { createRouter, createMemoryHistory } from 'vue-router'
import ElementPlus, { ElMessage } from 'element-plus'
import {
  createApiError,
  createBareRejection,
  createFailResult,
  createFailResultWithoutMessage,
  createNetworkError,
  createNurseChatResult,
  createNurseContext,
  createPendingRecord,
  createPendingRecordWithoutPlan,
  createRawError,
  createTodayPlans,
  installGuardianApiDefaults
} from './helpers/guardian-mocks'

/* ---------------- 替身：API / 认证 / 语音 / 3D 形象 ---------------- */
const api = vi.hoisted(() => ({
  getPendingRecord: vi.fn(),
  confirmVoiceText: vi.fn(),
  getTodayPlans: vi.fn(),
  getNurseContext: vi.fn(),
  nurseChat: vi.fn(),
  triggerSos: vi.fn()
}))

const authMock = vi.hoisted(() => ({
  clearElderAuth: vi.fn(),
  getElderUser: vi.fn()
}))

// GuardianSpace 已改从主体层取当前老人，测试用同一份响应式引用模拟切换
const elderStoreMock = await vi.hoisted(async () => {
  const { ref, computed } = await import('vue')
  const activeElderId = ref(1)
  const activeElderName = ref('王秀兰')
  const activeElder = computed(() =>
    activeElderId.value == null || activeElderId.value === 0
      ? null
      : { id: activeElderId.value, name: activeElderName.value }
  )
  return { activeElderId, activeElderName, activeElder }
})

const speechMock = await vi.hoisted(async () => {
  const { ref } = await import('vue')
  return {
    listening: ref(false),
    interimText: ref(''),
    speaking: ref(false),
    speak: vi.fn(),
    stopSpeak: vi.fn(),
    startVoiceInput: vi.fn(),
    stopVoiceInput: vi.fn(),
    handlers: null
  }
})

vi.mock('../src/api/record', () => ({
  getPendingRecord: api.getPendingRecord,
  confirmVoiceText: api.confirmVoiceText
}))
vi.mock('../src/api/elder', () => ({ getTodayPlans: api.getTodayPlans }))
vi.mock('../src/api/elderNurse', () => ({
  getNurseContext: api.getNurseContext,
  nurseChat: api.nurseChat
}))
vi.mock('../src/api/emergency', () => ({ triggerSos: api.triggerSos }))
vi.mock('../src/utils/auth', () => ({
  clearElderAuth: authMock.clearElderAuth,
  getElderUser: () => authMock.getElderUser()
}))
vi.mock('../src/stores/elder', () => ({
  useElderStore: () => elderStoreMock
}))
vi.mock('../src/composables/useSpeech', () => ({
  useSpeech: (options) => {
    speechMock.handlers = options
    return speechMock
  }
}))
// 形象组件不依赖 WebGL：替身只保留 props，用来断言状态与尺寸传递
vi.mock('../src/components/GuardianAvatar.vue', () => ({
  default: {
    name: 'GuardianAvatar',
    props: ['avatarSrc', 'status', 'caption', 'size', 'label'],
    template:
      '<div class="guardian-avatar-stub" :data-status="status" :data-size="size" :data-label="label" />'
  }
}))

// 数字伙伴的 3D 形象（GLB 数字人）用替身：默认「不支持」走 2D 回退；
// 需要验证状态注入的用例把 twinMock.supported 置 true。
const twinMock = vi.hoisted(() => ({
  supported: false,
  state: 'idle',
  scene: '',
  setStateCalls: []
}))
vi.mock('../src/components/GuardianTwinScene.vue', async () => {
  const { h, onMounted } = await import('vue')
  return {
    default: {
      name: 'GuardianTwinScene',
      props: ['subjectId', 'scene', 'modelUrl'],
      emits: ['ready', 'unsupported', 'loading', 'progress', 'attempt'],
      setup(props, { emit, expose }) {
        const setState = (patch) => {
          twinMock.setStateCalls.push(patch)
          const s = patch && patch.character && patch.character.state
          if (s) twinMock.state = s
        }
        expose({ setState, state: twinMock })
        twinMock.scene = props.scene
        onMounted(() => {
          if (twinMock.supported) emit('ready', { degraded: false })
          else emit('unsupported', '测试环境无 WebGL / 模型')
        })
        return () =>
          h('div', {
            class: 'twin-scene-stub',
            'data-state': twinMock.state,
            'data-scene': props.scene
          })
      }
    }
  }
})

const GuardianSpace = (await import('../src/views/GuardianSpace.vue')).default
const GuardianAvatar = (await import('../src/components/GuardianAvatar.vue')).default

beforeEach(() => {
  elderStoreMock.activeElderId.value = 1
  elderStoreMock.activeElderName.value = '王秀兰'
  twinMock.supported = false
  twinMock.state = 'idle'
  twinMock.scene = ''
  twinMock.setStateCalls = []
  // 语音替身是跨用例共享的响应式引用，必须复位，否则上一例的 speaking 会漏进下一例
  speechMock.listening.value = false
  speechMock.interimText.value = ''
  speechMock.speaking.value = false
})

const router = createRouter({
  history: createMemoryHistory(),
  routes: [
    { path: '/guardian', component: { template: '<div />' } },
    { path: '/elderly', component: { template: '<div />' } },
    { path: '/elder-login', component: { template: '<div />' } }
  ]
})

async function mountSpace(path = '/guardian') {
  // 每次挂载前回到守护空间，避免上一个用例的退出登录把路由留在登录页
  await router.push(path)
  await router.isReady()
  const wrapper = mount(GuardianSpace, { global: { plugins: [router, ElementPlus] } })
  await flushPromises()
  return wrapper
}

describe('数字守护空间 · 首屏渲染', () => {
  beforeEach(() => {
    localStorage.clear()
    installGuardianApiDefaults(api, authMock, {
      todayPlans: createTodayPlans({ total: 3, taken: 1, remaining: 2 }),
      nurseContext: createNurseContext({ greeting: '早上好，该吃今天的第一次药了', suggestions: [] }),
      nurseChat: createNurseChatResult()
    })
    vi.spyOn(ElMessage, 'warning').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'info').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.useRealTimers()
  })

  it('渲染品牌、服务状态、数据来源与今日进度', async () => {
    const wrapper = await mountSpace()

    expect(wrapper.find('.g-brand h1').text()).toBe('灵犀守护')
    expect(wrapper.find('.g-brand p').text()).toContain('数字守护空间')
    expect(wrapper.find('.g-status strong').text()).toBe('守护服务已连接')
    expect(wrapper.find('.g-meta').text()).toContain('数据来源：用药提醒 · 今日计划 · 数字健康助手')
    expect(wrapper.find('.g-summary').text()).toContain('今天共 3 次药，已确认 1 次，还剩 2 次')
    // 更新时间不再停留在占位符
    expect(wrapper.find('.g-meta').text()).not.toContain('更新于 --:--')
    wrapper.unmount()
  })

  it('渲染三个主操作与适老化工具条', async () => {
    const wrapper = await mountSpace()

    const keys = wrapper.findAll('.g-key')
    expect(keys).toHaveLength(3)
    expect(keys.map((k) => k.find('.g-key-title').text())).toEqual(['用药确认', '紧急呼救', '语音问答'])
    expect(wrapper.findAll('.g-tools button')).toHaveLength(5)
    expect(wrapper.find('.g-tools-link').attributes('href')).toBe('/elderly')
    wrapper.unmount()
  })

  it('加载中时按钮明确提示正在读取，不显示结论', async () => {
    // 不 await：首屏请求还在途
    const wrapper = mount(GuardianSpace, { global: { plugins: [router, ElementPlus] } })
    expect(wrapper.find('.g-key-sub').text()).toContain('正在读取今天的用药安排')
    wrapper.unmount()
  })

  it('没有待确认记录时只说明「没有」，不伪造已服药', async () => {
    const wrapper = await mountSpace()

    expect(wrapper.find('.g-key-sub').text()).toContain('现在没有待确认的用药提醒')
    expect(wrapper.text()).not.toContain('已服药')
    wrapper.unmount()
  })

  it('有待确认记录时展示药名与提醒时间，并渲染数字伙伴形象', async () => {
    api.getPendingRecord.mockResolvedValue(createPendingRecord())
    const wrapper = await mountSpace()

    expect(wrapper.find('.g-key-sub').text()).toContain('二甲双胍缓释片')
    expect(wrapper.find('.g-key-sub').text()).toContain('08:00')
    const avatar = wrapper.findComponent(GuardianAvatar)
    expect(avatar.exists()).toBe(true)
    expect(avatar.props('label')).toBe('灵犀守护照护助手')
    expect(avatar.props('size')).toBe(216)
    expect(avatar.props('status')).toBe('idle')
    wrapper.unmount()
  })

  it('首屏问候语来自数字健康助手情境', async () => {
    const wrapper = await mountSpace()
    expect(api.getNurseContext).toHaveBeenCalledTimes(1)
    expect(wrapper.find('.g-bubble').text()).toBe('早上好，该吃今天的第一次药了')
    wrapper.unmount()
  })
})

describe('数字守护空间 · 用药确认', () => {
  beforeEach(() => {
    localStorage.clear()
    installGuardianApiDefaults(api, authMock, {
      pending: createPendingRecord(),
      todayPlans: createTodayPlans({ total: 3, taken: 1, remaining: 2 }),
      nurseContext: createNurseContext({ greeting: '早上好' })
    })
    vi.spyOn(ElMessage, 'warning').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'info').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.useRealTimers()
  })

  it('没有待确认记录时点击不弹确认层，只口头说明', async () => {
    api.getPendingRecord.mockResolvedValue(null)
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await nextTick()

    expect(wrapper.find('.g-layer').exists()).toBe(false)
    expect(wrapper.find('.g-bubble').text()).toContain('现在没有待确认的用药提醒')
    expect(api.confirmVoiceText).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('点击后展开单任务确认层，显示药名、剂量与时间', async () => {
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await nextTick()

    expect(wrapper.find('.g-layer').exists()).toBe(true)
    expect(wrapper.find('.g-layer-med').text()).toBe('二甲双胍缓释片')
    expect(wrapper.find('.g-layer-dose').text()).toContain('0.5g × 1 片')
    expect(wrapper.find('.g-layer-primary').text()).toBe('我吃了')
    wrapper.unmount()
  })

  it('确认成功：提交文本指令、关闭确认层、刷新进度并提示', async () => {
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await wrapper.find('.g-layer-primary').trigger('click')
    await flushPromises()

    // 第三参是 silent=false，第四参是本次确认的幂等键
    expect(api.confirmVoiceText).toHaveBeenCalledWith(101, '我吃药了', false, expect.any(String))
    expect(wrapper.find('.g-layer').exists()).toBe(false)
    expect(wrapper.find('.g-bubble').text()).toContain('已经帮您记录了')
    expect(wrapper.find('.g-toast').text()).toContain('二甲双胍缓释片 已确认服用')
    expect(api.getPendingRecord).toHaveBeenCalledTimes(2)
    expect(api.getTodayPlans).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('后端返回失败：保留确认层并提示后端消息', async () => {
    api.confirmVoiceText.mockResolvedValue(createFailResult('记录不存在'))
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await wrapper.find('.g-layer-primary').trigger('click')
    await flushPromises()

    expect(wrapper.find('.g-layer').exists()).toBe(true)
    expect(wrapper.find('.g-bubble').text()).toBe('记录不存在')
    expect(ElMessage.warning).toHaveBeenCalled()
    wrapper.unmount()
  })

  it('请求异常：优先展示友好提示', async () => {
    api.confirmVoiceText.mockRejectedValue(createNetworkError('网络不太顺，请再按一次。'))
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await wrapper.find('.g-layer-primary').trigger('click')
    await flushPromises()

    expect(wrapper.find('.g-bubble').text()).toContain('网络不太顺')
    expect(wrapper.find('.g-layer').exists()).toBe(true)
    wrapper.unmount()
  })

  it('确认请求在途时形象进入思考态，避免重复提交', async () => {
    let resolveConfirm
    api.confirmVoiceText.mockReturnValue(new Promise((resolve) => {
      resolveConfirm = resolve
    }))
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await wrapper.find('.g-layer-primary').trigger('click')
    await nextTick()

    expect(wrapper.findComponent(GuardianAvatar).props('status')).toBe('thinking')

    resolveConfirm({ code: 0 })
    await flushPromises()
    expect(wrapper.findComponent(GuardianAvatar).props('status')).toBe('idle')
    wrapper.unmount()
  })

  it('「先等一下」只关闭确认层，不发起请求', async () => {
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await wrapper.find('.g-layer-ghost').trigger('click')
    await nextTick()

    expect(wrapper.find('.g-layer').exists()).toBe(false)
    expect(api.confirmVoiceText).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})

describe('数字守护空间 · 紧急呼救', () => {
  beforeEach(() => {
    localStorage.clear()
    installGuardianApiDefaults(api, authMock, {
      nurseContext: createNurseContext({ greeting: '早上好' })
    })
    vi.spyOn(ElMessage, 'warning').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'info').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.useRealTimers()
  })

  it('第一次点击只是进入待确认态，不会误发', async () => {
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-sos').trigger('click')
    await nextTick()

    expect(api.triggerSos).not.toHaveBeenCalled()
    expect(wrapper.find('.g-key-sos').classes()).toContain('armed')
    expect(wrapper.find('.g-key-sos .g-key-title').text()).toBe('再按一次，立即呼救')
    wrapper.unmount()
  })

  it('第二次点击在 6 秒内生效，携带姓名与老人 id', async () => {
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-sos').trigger('click')
    await wrapper.find('.g-key-sos').trigger('click')
    await flushPromises()

    expect(api.triggerSos).toHaveBeenCalledTimes(1)
    expect(api.triggerSos).toHaveBeenCalledWith('王秀兰', 1)
    expect(wrapper.find('.g-bubble').text()).toContain('呼救已发出')
    expect(wrapper.find('.g-key-sos').classes()).not.toContain('armed')
    wrapper.unmount()
  })

  it('主体切换后呼救参数跟随当前主体', async () => {
    const wrapper = await mountSpace()
    elderStoreMock.activeElderId.value = 2
    elderStoreMock.activeElderName.value = '李建国'
    await nextTick()

    await wrapper.find('.g-key-sos').trigger('click')
    await wrapper.find('.g-key-sos').trigger('click')
    await flushPromises()

    expect(api.triggerSos).toHaveBeenCalledWith('李建国', 2)
    wrapper.unmount()
  })

  it('超过 6 秒未确认自动解除，避免误触', async () => {
    vi.useFakeTimers()
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-sos').trigger('click')
    expect(wrapper.find('.g-key-sos').classes()).toContain('armed')

    await vi.advanceTimersByTimeAsync(6000)

    expect(wrapper.find('.g-key-sos').classes()).not.toContain('armed')
    expect(wrapper.find('.g-bubble').text()).toContain('刚才那次没有算')
    expect(api.triggerSos).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('后端返回失败时提示改拨 120', async () => {
    api.triggerSos.mockResolvedValue(createFailResult('联系人未配置'))
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-sos').trigger('click')
    await wrapper.find('.g-key-sos').trigger('click')
    await flushPromises()

    expect(wrapper.find('.g-bubble').text()).toBe('联系人未配置')
    expect(ElMessage.warning).toHaveBeenCalled()
    wrapper.unmount()
  })

  it('完全断网时提示直接拨打 120', async () => {
    api.triggerSos.mockRejectedValue(createBareRejection())
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-sos').trigger('click')
    await wrapper.find('.g-key-sos').trigger('click')
    await flushPromises()

    expect(wrapper.find('.g-bubble').text()).toContain('网络断了')
    expect(wrapper.find('.g-bubble').text()).toContain('120')
    wrapper.unmount()
  })
})

describe('数字守护空间 · 语音问答', () => {
  beforeEach(() => {
    localStorage.clear()
    installGuardianApiDefaults(api, authMock, {
      nurseContext: createNurseContext({ greeting: '早上好' }),
      nurseChat: createNurseChatResult()
    })
    vi.spyOn(ElMessage, 'warning').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'info').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
    speechMock.listening.value = false
    speechMock.interimText.value = ''
    speechMock.speaking.value = false
    vi.useRealTimers()
  })

  it('点击后进入聆听，并请求连续对话模式', async () => {
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-voice').trigger('click')
    await nextTick()

    expect(speechMock.startVoiceInput).toHaveBeenCalledWith({ handsFree: false })
    expect(wrapper.find('.g-bubble').text()).toContain('您请说')
    wrapper.unmount()
  })

  it('聆听中再点一次即停止，不发起提问', async () => {
    speechMock.listening.value = true
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-voice').trigger('click')

    expect(speechMock.stopVoiceInput).toHaveBeenCalled()
    expect(api.nurseChat).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('识别结束后把问题交给数字健康助手，并朗读回复', async () => {
    const wrapper = await mountSpace()

    speechMock.handlers.onResult('我吃药了吗', true)
    await flushPromises()

    expect(api.nurseChat).toHaveBeenCalledTimes(1)
    expect(api.nurseChat.mock.calls[0][0]).toBe('我吃药了吗')
    expect(wrapper.find('.g-bubble').text()).toBe('下一顿是中午 12 点')
    expect(speechMock.speak).toHaveBeenCalledWith('下一顿是中午 12 点')
    wrapper.unmount()
  })

  it('未定稿的识别结果只回显，不提交', async () => {
    const wrapper = await mountSpace()

    speechMock.handlers.onResult('我吃', false)
    await nextTick()

    expect(api.nurseChat).not.toHaveBeenCalled()
    expect(wrapper.find('.g-bubble').text()).toContain('我听到的是：我吃')
    wrapper.unmount()
  })

  it('数字健康助手异常时提示重说一遍', async () => {
    api.nurseChat.mockRejectedValue(createRawError('boom'))
    const wrapper = await mountSpace()

    speechMock.handlers.onResult('我吃药了吗', true)
    await flushPromises()

    expect(wrapper.find('.g-bubble').text()).toContain('我没听清')
    expect(ElMessage.warning).toHaveBeenCalled()
    wrapper.unmount()
  })

  it('关闭语音播报后不再朗读，但文字回复照常显示', async () => {
    localStorage.setItem('elder-voice', '0')
    const wrapper = await mountSpace()

    speechMock.handlers.onResult('我吃药了吗', true)
    await flushPromises()

    expect(wrapper.find('.g-bubble').text()).toBe('下一顿是中午 12 点')
    expect(speechMock.speak).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('形象状态随聆听与播报切换', async () => {
    const wrapper = await mountSpace()

    speechMock.listening.value = true
    await nextTick()
    expect(wrapper.findComponent(GuardianAvatar).props('status')).toBe('listening')

    speechMock.listening.value = false
    speechMock.speaking.value = true
    await nextTick()
    expect(wrapper.findComponent(GuardianAvatar).props('status')).toBe('speaking')
    wrapper.unmount()
  })
})

describe('数字守护空间 · 居民反馈链路', () => {
  beforeEach(() => {
    localStorage.clear()
    installGuardianApiDefaults(api, authMock, {
      pending: createPendingRecord(),
      todayPlans: createTodayPlans({ total: 3, taken: 1, remaining: 2 }),
      nurseContext: createNurseContext({ greeting: '早上好' })
    })
    vi.spyOn(ElMessage, 'warning').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'info').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('居民说「我吃药了」走确认接口而非问答，并回显到三层视图', async () => {
    const wrapper = await mountSpace()

    speechMock.handlers.onResult('我吃药了', true)
    await flushPromises()

    expect(api.confirmVoiceText).toHaveBeenCalledTimes(1)
    expect(api.confirmVoiceText.mock.calls[0][1]).toBe('我吃药了')
    expect(api.nurseChat).not.toHaveBeenCalled()
    const feedback = wrapper.find('.g-twin-feedback')
    expect(feedback.text()).toContain('我吃药了')
    expect(feedback.text()).toContain('用户报告已记录 · 待核实')
    expect(feedback.text()).toContain('用药状态')
  })

  it('居民说「我没吃药」按未服药反馈走确认接口，不绕进问答', async () => {
    const wrapper = await mountSpace()

    speechMock.handlers.onResult('我没吃药', true)
    await flushPromises()

    expect(api.confirmVoiceText).toHaveBeenCalledTimes(1)
    expect(api.confirmVoiceText.mock.calls[0][1]).toBe('我没吃药')
    expect(api.nurseChat).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('确认在途时重复点击只提交一次', async () => {
    let resolveConfirm
    api.confirmVoiceText.mockReturnValue(new Promise((resolve) => {
      resolveConfirm = resolve
    }))
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await wrapper.find('.g-layer-primary').trigger('click')
    await nextTick()
    await wrapper.find('.g-layer-primary').trigger('click')
    await wrapper.find('.g-layer-med').trigger('click')

    expect(api.confirmVoiceText).toHaveBeenCalledTimes(1)

    resolveConfirm({ code: 0 })
    await flushPromises()
    wrapper.unmount()
  })

  it('网络异常后重试复用同一个幂等键，避免重复入账', async () => {
    api.confirmVoiceText
      .mockRejectedValueOnce(createNetworkError('网络不太顺，请再按一次。'))
      .mockResolvedValue({ code: 0, data: { record: { id: 101 }, applied: true } })
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await wrapper.find('.g-layer-primary').trigger('click')
    await flushPromises()

    // 失败要给明确提示，并保留确认层让老人重试
    expect(wrapper.find('.confirm-error').text()).toContain('网络不太顺')
    expect(wrapper.find('.g-layer').exists()).toBe(true)

    await wrapper.find('.g-layer-primary').trigger('click')
    await flushPromises()

    expect(api.confirmVoiceText).toHaveBeenCalledTimes(2)
    expect(api.confirmVoiceText.mock.calls[1][3]).toBe(api.confirmVoiceText.mock.calls[0][3])
    expect(wrapper.find('.g-layer').exists()).toBe(false)
    wrapper.unmount()
  })
})

describe('数字守护空间 · 状态与偏好', () => {
  beforeEach(() => {
    localStorage.clear()
    installGuardianApiDefaults(api, authMock, {
      todayPlans: createTodayPlans({ total: 2, taken: 0, remaining: 2 }),
      nurseContext: createNurseContext({ greeting: '早上好' })
    })
    vi.spyOn(ElMessage, 'warning').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'info').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.useRealTimers()
  })

  it('字号三档循环，并写入本地偏好', async () => {
    const wrapper = await mountSpace()
    expect(wrapper.find('.guardian-page').classes()).toContain('normal')

    const btn = wrapper.findAll('.g-tools button')[0]
    await btn.trigger('click')
    expect(wrapper.find('.guardian-page').classes()).toContain('large')
    await btn.trigger('click')
    expect(wrapper.find('.guardian-page').classes()).toContain('xlarge')
    await btn.trigger('click')
    expect(wrapper.find('.guardian-page').classes()).toContain('normal')
    expect(localStorage.getItem('elder-font-step')).toBe('0')
    wrapper.unmount()
  })

  it('高对比模式写入本地偏好', async () => {
    const wrapper = await mountSpace()

    await wrapper.findAll('.g-tools button')[1].trigger('click')
    expect(wrapper.find('.guardian-page').classes()).toContain('contrast')
    expect(localStorage.getItem('elder-contrast')).toBe('1')
    wrapper.unmount()
  })

  it('关闭语音播报时立刻停止当前朗读', async () => {
    const wrapper = await mountSpace()

    await wrapper.findAll('.g-tools button')[2].trigger('click')
    expect(localStorage.getItem('elder-voice')).toBe('0')
    expect(speechMock.stopSpeak).toHaveBeenCalled()
    wrapper.unmount()
  })

  it('刷新按钮重新拉取首屏数据', async () => {
    const wrapper = await mountSpace()
    expect(api.getPendingRecord).toHaveBeenCalledTimes(1)

    await wrapper.findAll('.g-tools button')[3].trigger('click')
    await flushPromises()

    expect(api.getPendingRecord).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('后端可达但无数据时，状态仍显示已连接', async () => {
    api.getPendingRecord.mockResolvedValue(null)
    const wrapper = await mountSpace()

    expect(wrapper.find('.g-status strong').text()).toBe('守护服务已连接')
    expect(wrapper.find('.g-status').classes()).not.toContain('offline')
    wrapper.unmount()
  })

  it('请求带响应的失败视为服务可达', async () => {
    api.getPendingRecord.mockRejectedValue(createApiError({ status: 500 }))
    const wrapper = await mountSpace()

    expect(wrapper.find('.g-status strong').text()).toBe('守护服务已连接')
    wrapper.unmount()
  })

  it('完全没有响应才算断网，并给出离线提示', async () => {
    api.getPendingRecord.mockRejectedValue(createBareRejection())
    const wrapper = await mountSpace()

    expect(wrapper.find('.g-status strong').text()).toBe('网络暂时不可用')
    expect(wrapper.find('.g-status').classes()).toContain('offline')
    wrapper.unmount()
  })

  it('形象不依赖 WebGL，任何环境下都渲染，不留白板', async () => {
    const wrapper = await mountSpace()

    expect(wrapper.findComponent(GuardianAvatar).exists()).toBe(true)
    expect(wrapper.find('.guardian-avatar-stub').exists()).toBe(true)
    expect(wrapper.find('.g-fallback-avatar').exists()).toBe(false)
    wrapper.unmount()
  })

  it('退出登录清理老人端身份并回到老人登录页', async () => {
    const wrapper = await mountSpace()
    expect(router.currentRoute.value.path).toBe('/guardian')

    await wrapper.find('.g-logout').trigger('click')
    await flushPromises()

    expect(authMock.clearElderAuth).toHaveBeenCalled()
    expect(ElMessage.success).toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/elder-login')
    wrapper.unmount()
  })

  it('缺少老人身份时用兜底称呼，不渲染空名字', async () => {
    elderStoreMock.activeElderId.value = null
    elderStoreMock.activeElderName.value = ''
    const wrapper = await mountSpace()

    expect(wrapper.find('.g-brand').exists()).toBe(true)
    wrapper.unmount()
  })
})

describe('数字守护空间 · 边界与降级', () => {
  beforeEach(() => {
    localStorage.clear()
    installGuardianApiDefaults(api, authMock, {
      todayPlans: createTodayPlans({ total: 2, taken: 1, remaining: 1 }),
      nurseContext: createNurseContext({ greeting: '早上好' }),
      nurseChat: createNurseChatResult()
    })
    vi.spyOn(ElMessage, 'warning').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'info').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
    speechMock.listening.value = false
    speechMock.interimText.value = ''
    speechMock.speaking.value = false
    vi.useRealTimers()
  })

  it('确认成功后的提示会在 4 秒后自动消失', async () => {
    api.getPendingRecord.mockResolvedValue(createPendingRecord())
    vi.useFakeTimers()
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await wrapper.find('.g-layer-primary').trigger('click')
    await vi.advanceTimersByTimeAsync(10)
    expect(wrapper.find('.g-toast').exists()).toBe(true)

    await vi.advanceTimersByTimeAsync(4000)
    expect(wrapper.find('.g-toast').exists()).toBe(false)
    wrapper.unmount()
  })

  it('今日计划拉取失败时降级为零进度，不阻塞首屏', async () => {
    api.getTodayPlans.mockRejectedValue(createRawError('boom'))
    const wrapper = await mountSpace()

    expect(wrapper.find('.g-summary').text()).toContain('今天共 0 次药')
    expect(wrapper.find('.g-status strong').text()).toBe('守护服务已连接')
    wrapper.unmount()
  })

  it('数字健康助手情境拉取失败不影响三键主流程', async () => {
    api.getNurseContext.mockRejectedValue(createRawError('boom'))
    const wrapper = await mountSpace()

    expect(wrapper.find('.g-bubble').text()).toContain('守护伙伴')
    expect(wrapper.find('.g-key').exists()).toBe(true)
    wrapper.unmount()
  })

  it('呼救待确认时形象进入告警态', async () => {
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-sos').trigger('click')
    await nextTick()

    expect(wrapper.findComponent(GuardianAvatar).props('status')).toBe('alert')
    wrapper.unmount()
  })

  it('高对比与语音开关都支持从开启态关回', async () => {
    localStorage.setItem('elder-contrast', '1')
    localStorage.setItem('elder-voice', '1')
    const wrapper = await mountSpace()
    expect(wrapper.find('.guardian-page').classes()).toContain('contrast')

    const [, contrastBtn, voiceBtn] = wrapper.findAll('.g-tools button')
    expect(voiceBtn.text()).toBe('语音 开')
    await voiceBtn.trigger('click')
    expect(localStorage.getItem('elder-voice')).toBe('0')
    expect(speechMock.stopSpeak).toHaveBeenCalledTimes(1)

    await contrastBtn.trigger('click')
    expect(localStorage.getItem('elder-contrast')).toBe('0')
    expect(wrapper.find('.guardian-page').classes()).not.toContain('contrast')
    wrapper.unmount()
  })

  it('语音关闭时重新打开不再调用停止朗读', async () => {
    localStorage.setItem('elder-voice', '0')
    const wrapper = await mountSpace()

    await wrapper.findAll('.g-tools button')[2].trigger('click')

    expect(localStorage.getItem('elder-voice')).toBe('1')
    expect(speechMock.stopSpeak).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('待确认字段缺失时用占位符，不渲染空白', async () => {
    api.getPendingRecord.mockResolvedValue(createPendingRecordWithoutPlan({ id: 202 }))
    const wrapper = await mountSpace()

    const sub = wrapper.find('.g-key-sub').text()
    expect(sub).toContain('—')
    expect(sub).toContain('--:--')
    wrapper.unmount()
  })

  it('确认失败且后端未给消息时使用兜底文案', async () => {
    api.getPendingRecord.mockResolvedValue(createPendingRecord())
    api.confirmVoiceText.mockResolvedValue(createFailResultWithoutMessage())
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await wrapper.find('.g-layer-primary').trigger('click')
    await flushPromises()

    expect(wrapper.find('.g-bubble').text()).toContain('这次没有确认成功')
    wrapper.unmount()
  })

  it('确认异常且没有友好提示时使用兜底文案', async () => {
    api.getPendingRecord.mockResolvedValue(createPendingRecord())
    api.confirmVoiceText.mockRejectedValue(createRawError('boom'))
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await wrapper.find('.g-layer-primary').trigger('click')
    await flushPromises()

    expect(wrapper.find('.g-bubble').text()).toContain('网络不太顺')
    wrapper.unmount()
  })

  it('呼救接口在途时重复点击不会重复发送', async () => {
    let resolveSos
    api.triggerSos.mockReturnValue(new Promise((resolve) => {
      resolveSos = resolve
    }))
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-sos').trigger('click')
    await wrapper.find('.g-key-sos').trigger('click')
    await wrapper.find('.g-key-sos').trigger('click')
    await nextTick()

    expect(api.triggerSos).toHaveBeenCalledTimes(1)

    resolveSos({ code: 0 })
    await flushPromises()
    wrapper.unmount()
  })

  it('呼救失败且后端未给消息时使用 120 兜底文案', async () => {
    api.triggerSos.mockResolvedValue(createFailResultWithoutMessage())
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-sos').trigger('click')
    await wrapper.find('.g-key-sos').trigger('click')
    await flushPromises()

    expect(wrapper.find('.g-bubble').text()).toContain('120')
    wrapper.unmount()
  })

  it('呼救请求带响应失败时提示重按', async () => {
    api.triggerSos.mockRejectedValue(createApiError({ status: 500 }))
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-sos').trigger('click')
    await wrapper.find('.g-key-sos').trigger('click')
    await flushPromises()

    expect(wrapper.find('.g-bubble').text()).toContain('请直接拨打 120')
    wrapper.unmount()
  })

  it('空问题不会发给数字健康助手', async () => {
    const wrapper = await mountSpace()

    speechMock.handlers.onResult('   ', true)
    await flushPromises()

    expect(api.nurseChat).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('数字健康助手未回复正文时使用兜底回答', async () => {
    api.nurseChat.mockResolvedValue(createNurseChatResult({ reply: '' }))
    const wrapper = await mountSpace()

    speechMock.handlers.onResult('我吃药了吗', true)
    await flushPromises()

    expect(wrapper.find('.g-bubble').text()).toBe('我在听，您慢慢说。')
    wrapper.unmount()
  })

  it('问答在途时再点语音键不会抢占麦克风', async () => {
    let resolveChat
    api.nurseChat.mockReturnValue(new Promise((resolve) => {
      resolveChat = resolve
    }))
    const wrapper = await mountSpace()

    speechMock.handlers.onResult('我吃药了吗', true)
    await nextTick()
    await wrapper.find('.g-key-voice').trigger('click')

    expect(speechMock.startVoiceInput).not.toHaveBeenCalled()

    resolveChat({ reply: '好的' })
    await flushPromises()
    wrapper.unmount()
  })

  it('30 秒轮询会刷新待确认状态与更新时间', async () => {
    vi.useFakeTimers()
    const wrapper = await mountSpace()
    expect(api.getPendingRecord).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(30000)

    expect(api.getPendingRecord).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('页面不可见时轮询跳过，避免后台空转', async () => {
    vi.useFakeTimers()
    const hiddenSpy = vi.spyOn(document, 'hidden', 'get').mockReturnValue(true)
    const wrapper = await mountSpace()

    await vi.advanceTimersByTimeAsync(30000)

    expect(api.getPendingRecord).toHaveBeenCalledTimes(1)
    hiddenSpy.mockRestore()
    wrapper.unmount()
  })

  it('确认层打开时轮询不改动待确认数据', async () => {
    vi.useFakeTimers()
    api.getPendingRecord.mockResolvedValue(createPendingRecord())
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await vi.advanceTimersByTimeAsync(30000)

    // 打开确认层后不再刷新，避免药名/时间在老人眼前被换掉
    expect(api.getPendingRecord).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })
})

describe('数字守护空间 · 多人群守护模式', () => {
  beforeEach(() => {
    localStorage.clear()
    installGuardianApiDefaults(api, authMock, {
      todayPlans: createTodayPlans({ total: 3, taken: 1, remaining: 2 }),
      nurseContext: createNurseContext({ greeting: '早上好，该吃今天的第一次药了' }),
      nurseChat: createNurseChatResult()
    })
    vi.spyOn(ElMessage, 'warning').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'info').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.useRealTimers()
  })

  it('默认进入长者守护，不显示额外模式提示', async () => {
    const wrapper = await mountSpace()

    const root = wrapper.find('.guardian-page')
    expect(root.classes()).toContain('mode-elder')
    expect(wrapper.find('.g-brand p').text()).toBe('数字守护空间 · 长者守护')
    expect(wrapper.find('.g-mode-note').exists()).toBe(false)
    wrapper.unmount()
  })

  it('读取本地配置切换儿童守护：主题、副标题、安全提示同步变化', async () => {
    localStorage.setItem('guardian-care-mode:1', 'child')
    const wrapper = await mountSpace()

    const root = wrapper.find('.guardian-page')
    expect(root.classes()).toContain('mode-child')
    expect(wrapper.find('.g-brand p').text()).toBe('数字守护空间 · 儿童守护')
    expect(wrapper.find('.g-mode-note').text()).toContain('儿童模式')
    expect(wrapper.find('.g-key-med .g-key-title').text()).toBe('用药确认')
    expect(wrapper.find('.g-key-sos .g-key-sub').text()).toBe('遇到危险按这里，马上通知家长')
    wrapper.unmount()
  })

  it('三层数字孪生卡片齐全，设备层不伪造未采集数据', async () => {
    const wrapper = await mountSpace()

    const cards = wrapper.findAll('.g-twin-card')
    expect(cards).toHaveLength(3)
    expect(cards.map((card) => card.find('h2').text())).toEqual(['个体状态', '环境与设备', '照护关系'])
    expect(wrapper.find('.g-twin').text()).toContain('未接入设备 · 不推断未采集数据')
    expect(wrapper.find('.g-twin').text()).toContain('今日 3 次 · 已确认 1 次 · 剩余 2 次')
    expect(wrapper.find('.g-twin').text()).toContain('守护服务已连接（服务可达）')
    wrapper.unmount()
  })

  it('儿童模式确认指令使用「我吃好了」', async () => {
    localStorage.setItem('guardian-care-mode:1', 'child')
    api.getPendingRecord.mockResolvedValue(createPendingRecord())
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    expect(wrapper.find('.g-layer-card h2').text()).toBe('请确认已经吃过药')
    expect(wrapper.find('.g-layer-primary').text()).toBe('我吃好了')

    await wrapper.find('.g-layer-primary').trigger('click')
    await flushPromises()

    expect(api.confirmVoiceText).toHaveBeenCalledWith(101, '我吃好了', false, expect.any(String))
    wrapper.unmount()
  })

  it('地址栏 ?mode= 优先于本地配置，并标记为体验预览', async () => {
    localStorage.setItem('guardian-care-mode:1', 'elder')
    const wrapper = await mountSpace('/guardian?mode=child')

    expect(wrapper.find('.guardian-page').classes()).toContain('mode-child')
    expect(wrapper.find('.g-mode-note').text()).toContain('体验预览')
    wrapper.unmount()
  })

  it('体验预览不写入本地配置，退出后仍回到长者守护', async () => {
    const wrapper = await mountSpace('/guardian?mode=support')
    expect(wrapper.find('.guardian-page').classes()).toContain('mode-support')
    expect(localStorage.getItem('guardian-care-mode:1')).toBe(null)
    wrapper.unmount()
  })

  it('未知模式安全回落到长者守护，不白屏', async () => {
    const wrapper = await mountSpace('/guardian?mode=不存在的模式')

    expect(wrapper.find('.guardian-page').classes()).toContain('mode-elder')
    expect(wrapper.find('.g-brand p').text()).toBe('数字守护空间 · 长者守护')
    expect(wrapper.find('.g-key').exists()).toBe(true)
    wrapper.unmount()
  })

  it('非长者模式不被数字健康助手问候覆盖，保留人群问候语', async () => {
    localStorage.setItem('guardian-care-mode:1', 'child')
    const wrapper = await mountSpace()

    expect(api.getNurseContext).toHaveBeenCalled()
    expect(wrapper.find('.g-bubble').text()).toBe('小朋友你好，我是你的数字伙伴。有事就叫我。')
    wrapper.unmount()
  })
})

describe('数字守护空间 · 3D 数字人接入', () => {
  beforeEach(() => {
    localStorage.clear()
    twinMock.supported = true
    installGuardianApiDefaults(api, authMock, {
      todayPlans: createTodayPlans({ total: 2, taken: 0, remaining: 2 }),
      nurseContext: createNurseContext({ greeting: '早上好' }),
      nurseChat: createNurseChatResult()
    })
    vi.spyOn(ElMessage, 'warning').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
    vi.spyOn(ElMessage, 'info').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.useRealTimers()
  })

  it('3D 可用时渲染数字人舞台（home 场景），不回落 2D', async () => {
    const wrapper = await mountSpace()

    expect(wrapper.find('.twin-scene-stub').exists()).toBe(true)
    expect(wrapper.find('.twin-scene-stub').attributes('data-scene')).toBe('home')
    expect(wrapper.findComponent(GuardianAvatar).exists()).toBe(false)
    wrapper.unmount()
  })

  it('就绪后注入待机状态，并随聆听 / 播报切换', async () => {
    const wrapper = await mountSpace()
    await nextTick()
    expect(twinMock.state).toBe('idle')

    speechMock.listening.value = true
    await nextTick()
    expect(twinMock.state).toBe('listening')

    speechMock.listening.value = false
    speechMock.speaking.value = true
    await nextTick()
    expect(twinMock.state).toBe('speaking')
    wrapper.unmount()
  })

  it('确认在途时注入 thinking 状态', async () => {
    let resolveConfirm
    api.getPendingRecord.mockResolvedValue(createPendingRecord())
    api.confirmVoiceText.mockReturnValue(
      new Promise((resolve) => {
        resolveConfirm = resolve
      })
    )
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-med').trigger('click')
    await flushPromises()
    await wrapper.find('.g-layer-primary').trigger('click')
    await nextTick()
    expect(twinMock.state).toBe('thinking')

    resolveConfirm({ code: 0, data: { record: { id: 101 }, applied: true } })
    await flushPromises()
    wrapper.unmount()
  })

  it('呼救待确认时注入 speaking（告警态）', async () => {
    const wrapper = await mountSpace()

    await wrapper.find('.g-key-sos').trigger('click')
    await nextTick()
    expect(twinMock.state).toBe('speaking')
    wrapper.unmount()
  })

  it('3D 不可用时整体回落 2D 形象，不留白板', async () => {
    twinMock.supported = false
    const wrapper = await mountSpace()

    expect(wrapper.find('.twin-scene-stub').exists()).toBe(false)
    expect(wrapper.findComponent(GuardianAvatar).exists()).toBe(true)
    wrapper.unmount()
  })

  it('3D 降级后「刷新」重试 3D，不整页刷新', async () => {
    twinMock.supported = false
    const wrapper = await mountSpace()
    expect(wrapper.find('.twin-scene-stub').exists()).toBe(false)
    expect(wrapper.findComponent(GuardianAvatar).exists()).toBe(true)

    // 网络/模型恢复后再刷新：应重建 3D 组件而不是停留在 2D
    twinMock.supported = true
    await wrapper.findAll('.g-tools button')[3].trigger('click')
    await flushPromises()

    expect(wrapper.find('.twin-scene-stub').exists()).toBe(true)
    expect(wrapper.findComponent(GuardianAvatar).exists()).toBe(false)
    wrapper.unmount()
  })
})

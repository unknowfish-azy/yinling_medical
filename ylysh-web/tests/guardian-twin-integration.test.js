// @vitest-environment happy-dom
/**
 * 第三阶段 · S1「/guardian 接入 3D 数字人」集成测试
 *
 * 单元测试（guardian-space.test.js / guardian-twin-*.test.js）分别盯住页面逻辑与渲染链路，
 * 本文件补齐「跨层」的一段：
 *   A. GuardianTwinScene 真实组件 ↔ useGuardianTwin 契约（就绪 / 降级 / 重试 / 场景切换 / 卸载回收）；
 *   B. GuardianSpace ↔ 真实 GuardianTwinScene 的接入链（就绪注入、状态联动、降级回落 2D）；
 *   C. 动画状态映射（STATE_CLIP）与场景配置（scene-config.json 的 home）真实模块集成。
 *
 * 说明：happy-dom 无 WebGL，无法跑真实渲染；A/B 用「契约替身」替换 useGuardianTwin，
 * 只保留真实组件与真实页面，验证的是组件与页面之间的调用契约，而不是渲染像素。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { nextTick } from 'vue'
import { createRouter, createMemoryHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import { AnimationClip, BoxGeometry, Group, Mesh, MeshStandardMaterial } from 'three'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'

/* ---------------- 契约替身：useGuardianTwin ---------------- */
const twinContract = vi.hoisted(() => ({
  initImpl: vi.fn(),
  destroy: vi.fn(),
  setState: vi.fn(),
  setScene: vi.fn(),
  setExpression: vi.fn(),
  toggleRotate: vi.fn(),
  resetView: vi.fn(),
  setFinger: vi.fn(),
  setJoint: vi.fn(),
  setHandPose: vi.fn(),
  resetJoints: vi.fn(),
  state: null
}))

vi.mock('../src/composables/useGuardianTwin', async () => {
  const { reactive } = await import('vue')
  return {
    useGuardianTwin: () => {
      const state = reactive({
        ready: false,
        loading: false,
        progress: 0,
        attempt: 0,
        degraded: false,
        error: '',
        scene: 'home',
        autoRotate: false,
        sceneConfigSource: 'default',
        character: { state: 'idle' },
        expression: 'neutral',
        tracked: 0
      })
      twinContract.state = state
      return {
        state,
        init: twinContract.initImpl,
        setState: twinContract.setState,
        setScene: twinContract.setScene,
        setExpression: twinContract.setExpression,
        toggleRotate: twinContract.toggleRotate,
        resetView: twinContract.resetView,
        setFinger: twinContract.setFinger,
        setJoint: twinContract.setJoint,
        setHandPose: twinContract.setHandPose,
        resetJoints: twinContract.resetJoints,
        destroy: twinContract.destroy
      }
    }
  }
})

/* ---------------- GuardianSpace 的外部依赖替身 ---------------- */
const api = vi.hoisted(() => ({
  getPendingRecord: vi.fn(),
  confirmVoiceText: vi.fn(),
  getTodayPlans: vi.fn(),
  getNurseContext: vi.fn(),
  nurseChat: vi.fn(),
  triggerSos: vi.fn()
}))
const authMock = vi.hoisted(() => ({ clearElderAuth: vi.fn(), getElderUser: vi.fn() }))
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
vi.mock('../src/stores/elder', () => ({ useElderStore: () => elderStoreMock }))
vi.mock('../src/composables/useSpeech', () => ({
  useSpeech: (options) => {
    speechMock.handlers = options
    return speechMock
  }
}))

const GuardianTwinScene = (await import('../src/components/GuardianTwinScene.vue')).default
const GuardianSpace = (await import('../src/views/GuardianSpace.vue')).default
const GuardianAvatar = (await import('../src/components/GuardianAvatar.vue')).default

const router = createRouter({
  history: createMemoryHistory(),
  routes: [
    { path: '/guardian', component: { template: '<div />' } },
    { path: '/elderly', component: { template: '<div />' } },
    { path: '/elder-login', component: { template: '<div />' } }
  ]
})

beforeEach(() => {
  twinContract.initImpl.mockReset()
  twinContract.initImpl.mockResolvedValue({
    clips: { Idle_Breathing: {} },
    morphs: [],
    manifest: null,
    meta: { bytes: 1, elapsedMs: 1 }
  })
  ;[
    'destroy',
    'setState',
    'setScene',
    'setExpression',
    'toggleRotate',
    'resetView',
    'setFinger',
    'setJoint',
    'setHandPose',
    'resetJoints'
  ].forEach((key) => twinContract[key].mockReset())
  twinContract.state = null
  elderStoreMock.activeElderId.value = 1
  elderStoreMock.activeElderName.value = '王秀兰'
  speechMock.listening.value = false
  speechMock.interimText.value = ''
  speechMock.speaking.value = false
})

/* ================= A. 组件 ↔ composable 契约 ================= */
describe('GuardianTwinScene ↔ useGuardianTwin 契约', () => {
  it('挂载即以容器元素与 maxAttempts=3 调 init，成功后抛出 ready 载荷', async () => {
    const wrapper = mount(GuardianTwinScene, { props: { scene: 'home' } })
    await flushPromises()

    expect(twinContract.initImpl).toHaveBeenCalledTimes(1)
    const [hostEl, options] = twinContract.initImpl.mock.calls[0]
    expect(hostEl).toBeInstanceOf(HTMLElement)
    expect(options).toMatchObject({ maxAttempts: 3 })

    const ready = wrapper.emitted('ready')
    expect(ready).toBeTruthy()
    // 组件抛出的是 clip 名列表，不是 clip 对象
    expect(ready[0][0]).toMatchObject({ clips: ['Idle_Breathing'], morphs: [], manifest: null })
    expect(ready[0][0].meta).toMatchObject({ bytes: 1 })
    expect(wrapper.emitted('loading')?.at(-1)).toEqual([false])
    expect(wrapper.find('.twin-loading').exists()).toBe(false)
    wrapper.unmount()
  })

  it('init 返回 null 时抛出 unsupported 与原因，并渲染降级占位', async () => {
    twinContract.initImpl.mockImplementation(async () => {
      twinContract.state.error = 'WebGL 初始化失败'
      twinContract.state.degraded = true
      return null
    })
    const wrapper = mount(GuardianTwinScene, { props: { scene: 'home' } })
    await flushPromises()

    expect(wrapper.emitted('unsupported')).toEqual([['WebGL 初始化失败']])
    expect(wrapper.find('.twin-fallback').exists()).toBe(true)
    wrapper.unmount()
  })

  it('降级占位的「重新加载」会再次走 init', async () => {
    twinContract.initImpl.mockImplementationOnce(async () => {
      twinContract.state.error = '第一次失败'
      twinContract.state.degraded = true
      return null
    })
    const wrapper = mount(GuardianTwinScene, { props: { scene: 'home' } })
    await flushPromises()
    expect(twinContract.initImpl).toHaveBeenCalledTimes(1)

    twinContract.initImpl.mockResolvedValueOnce({
      clips: {},
      morphs: [],
      manifest: null,
      meta: { bytes: 1, elapsedMs: 1 }
    })
    await wrapper.find('.twin-fallback .retry').trigger('click')
    await flushPromises()

    expect(twinContract.initImpl).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('scene prop 变化时同步调用 setScene', async () => {
    const wrapper = mount(GuardianTwinScene, { props: { scene: 'home' } })
    await flushPromises()

    await wrapper.setProps({ scene: 'showcase' })
    expect(twinContract.setScene).toHaveBeenCalledWith('showcase')
    wrapper.unmount()
  })

  it('暴露的 setState / setExpression 等转发给 composable，卸载时销毁', async () => {
    const wrapper = mount(GuardianTwinScene, { props: { scene: 'home' } })
    await flushPromises()

    wrapper.vm.setState({ character: { state: 'speaking' } })
    expect(twinContract.setState).toHaveBeenCalledWith({ character: { state: 'speaking' } })
    wrapper.vm.setExpression('smile')
    expect(twinContract.setExpression).toHaveBeenCalledWith('smile')

    wrapper.unmount()
    expect(twinContract.destroy).toHaveBeenCalledTimes(1)
  })
})

/* ================= B. GuardianSpace ↔ 真实 3D 组件接入链 ================= */
async function mountSpace() {
  await router.push('/guardian')
  await router.isReady()
  const wrapper = mount(GuardianSpace, { global: { plugins: [router, ElementPlus] } })
  await flushPromises()
  return wrapper
}

describe('GuardianSpace ↔ GuardianTwinScene 接入链', () => {
  it('3D 就绪后注入当前业务状态，状态变化持续同步', async () => {
    const wrapper = await mountSpace()
    await nextTick()

    // 首帧：组件 @ready 触发注入
    expect(twinContract.setState).toHaveBeenCalledWith({ character: { state: 'idle' } })

    speechMock.listening.value = true
    await nextTick()
    expect(twinContract.setState).toHaveBeenCalledWith({ character: { state: 'listening' } })

    speechMock.listening.value = false
    speechMock.speaking.value = true
    await nextTick()
    expect(twinContract.setState).toHaveBeenCalledWith({ character: { state: 'speaking' } })
    wrapper.unmount()
  })

  it('3D 不可用时整体回落 2D 形象', async () => {
    twinContract.initImpl.mockImplementation(async () => {
      twinContract.state.error = '测试环境无 WebGL'
      return null
    })
    const wrapper = await mountSpace()

    expect(wrapper.findComponent(GuardianTwinScene).exists()).toBe(false)
    expect(wrapper.findComponent(GuardianAvatar).exists()).toBe(true)
    wrapper.unmount()
  })

  it('呼救布防时注入 speaking（告警态）', async () => {
    const wrapper = await mountSpace()
    await wrapper.find('.g-key-sos').trigger('click')
    await nextTick()

    expect(twinContract.setState).toHaveBeenCalledWith({ character: { state: 'speaking' } })
    wrapper.unmount()
  })
})

/* ================= C. 动画映射 + 场景配置（真实模块） ================= */
function buildClips() {
  const names = ['Idle_Breathing', 'Listen', 'Think', 'Speak', 'Concerned', 'Nod', 'Gentle_Smile']
  const clips = {}
  names.forEach((name) => {
    clips[name] = new AnimationClip(name, 1, [])
  })
  return clips
}

describe('动画状态映射 STATE_CLIP', () => {
  it('业务状态映射到模型 clip，未知状态回落 idle', async () => {
    const { AnimationController } = await import('../src/three/guardianTwin/animationController')
    const model = new Group()
    model.add(new Mesh(new BoxGeometry(1, 1, 1), new MeshStandardMaterial()))
    const anim = new AnimationController(model, buildClips())

    expect(anim.currentState).toBe('Idle_Breathing')
    const cases = {
      idle: 'Idle_Breathing',
      listening: 'Listen',
      thinking: 'Think',
      speaking: 'Speak',
      alert: 'Concerned',
      reminding: 'Nod',
      confirmed: 'Gentle_Smile',
      concerned: 'Concerned',
      emergency: 'Concerned'
    }
    for (const [state, clip] of Object.entries(cases)) {
      anim.setState(state)
      expect(anim.currentState, state).toBe(clip)
    }
    anim.setState('不存在的状态')
    // 未登记的状态回落到 idle 键（对应 Idle_Breathing clip）
    expect(anim.currentState).toBe('idle')
  })

  it('减少动效时只切状态不播 clip，恢复动效后可重新播放', async () => {
    const { AnimationController } = await import('../src/three/guardianTwin/animationController')
    const model = new Group()
    model.add(new Mesh(new BoxGeometry(1, 1, 1), new MeshStandardMaterial()))
    const anim = new AnimationController(model, buildClips())

    anim.setReduced(true)
    anim.setState('speaking')
    expect(anim.currentState).toBe('Speak')
    expect(anim.current).toBeNull()

    anim.setReduced(false)
    anim.setState('idle')
    expect(anim.current).not.toBeNull()
    anim.setState('speaking')
    expect(anim.currentState).toBe('Speak')
    expect(anim.current).not.toBeNull()
  })
})

describe('场景配置 home 模式（真实 scene-config.json）', () => {
  const raw = JSON.parse(
    readFileSync(resolve(process.cwd(), 'public/digital-human/scene-config.json'), 'utf-8')
  )

  it('public 配置文件可通过结构校验并归一化出 home', async () => {
    const { validateSceneConfig, normalizeSceneConfig } = await import(
      '../src/three/guardianTwin/sceneConfig'
    )
    expect(validateSceneConfig(raw).ok).toBe(true)

    const config = normalizeSceneConfig(raw)
    expect(config.scenes.home).toBeTruthy()
    expect(config.scenes.home.background).toBe('#f3ece2')
    expect(config.scenes.home.lights).toHaveLength(4)
    expect(config.scenes.home.stage.map((item) => item.kind)).toEqual([
      'disc',
      'disc',
      'plant',
      'stool'
    ])
    expect(config.scenes.home.camera).toMatchObject({ distanceHeight: 2.1, maxDistance: 3.6 })
  })

  it('loadSceneConfig 用真实文件内容加载成功，404 / 非法配置降级为 null', async () => {
    const { loadSceneConfig } = await import('../src/three/guardianTwin/sceneConfig')
    const okRes = { ok: true, status: 200, json: async () => raw }
    const loaded = await loadSceneConfig('/digital-human/scene-config.json', {
      fetchImpl: async () => okRes
    })
    expect(loaded?.scenes?.home?.background).toBe('#f3ece2')

    const notFound = await loadSceneConfig('/x.json', {
      fetchImpl: async () => ({ ok: false, status: 404, json: async () => ({}) })
    })
    expect(notFound).toBeNull()

    const invalid = await loadSceneConfig('/x.json', {
      fetchImpl: async () => ({ ok: true, status: 200, json: async () => ({ version: 2 }) })
    })
    expect(invalid).toBeNull()
  })
})

describe('useGuardianTwin.setState 未初始化时不崩', () => {
  it('无动画控制器时只更新响应式状态', async () => {
    const { useGuardianTwin } = await vi.importActual('../src/composables/useGuardianTwin')
    const { defineComponent, h } = await import('vue')
    let twin = null
    const Probe = defineComponent({
      setup() {
        twin = useGuardianTwin()
        return () => h('div')
      }
    })
    const wrapper = mount(Probe)
    twin.setState({ character: { state: 'thinking' } })
    expect(twin.state.character.state).toBe('thinking')
    wrapper.unmount()
  })
})

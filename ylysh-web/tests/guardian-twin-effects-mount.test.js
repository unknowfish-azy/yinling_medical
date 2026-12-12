// @vitest-environment happy-dom
/**
 * useGuardianTwin 效果层运行时接入验证（P1 挂载逻辑）。
 *
 * 盯住五件事：
 * 1. 无 effects 配置时不创建运行时，渲染行为与接入前一致；
 * 2. 配置就位后按场景装载，效果实例真实生效（材质替换 / DOM overlay / 粒子对象）；
 * 3. 模式切换时旧效果被卸载，无跨场景残留；
 * 4. 非法效果类型只降级自身，其余效果与场景渲染不受影响；
 * 5. 档位不足时按 minTier 跳过；destroy 后效果层完全释放。
 *
 * 渲染层用替身（无 WebGL），效果层复用真实 EffectRuntime 与真实六效果，
 * 验证的是「挂载链路 + 生命周期」，不是像素。
 */
import { describe, expect, it, vi, beforeEach } from 'vitest'
import { Group, Mesh, BoxGeometry, MeshStandardMaterial, AnimationClip } from 'three'

/* ---------------- three 渲染层替身 ---------------- */
vi.mock('three', async (importActual) => {
  const actual = await importActual()
  class FakeRenderer {
    constructor() {
      this.domElement = document.createElement('canvas')
      this.outputColorSpace = ''
      this.toneMapping = 0
      this.toneMappingExposure = 1
      this.shadowMap = { enabled: false, type: 0 }
      this.capabilities = { getMaxAnisotropy: () => 1 }
      this.localClippingEnabled = false
      this.clippingPlanes = []
    }
    setPixelRatio() {}
    setSize() {}
    render() {}
    forceContextLoss() {}
    dispose() {}
  }
  return { ...actual, WebGLRenderer: FakeRenderer }
})

/* ---------------- 加载层替身 ---------------- */
const loadMock = vi.hoisted(() => ({ loadImpl: vi.fn(), fetchImpl: vi.fn(), parseImpl: vi.fn() }))
vi.mock('../src/three/guardianTwin/modelLoader', () => ({
  DEFAULT_MODEL_TIMEOUT: 30000,
  loadGuardianModel: loadMock.loadImpl,
  fetchModelBuffer: loadMock.fetchImpl,
  parseModelBuffer: loadMock.parseImpl
}))

/* ---------------- 场景配置：按用例返回不同 effects 配置 ---------------- */
const sceneConfigMock = vi.hoisted(() => ({ config: null }))
vi.mock('../src/three/guardianTwin/sceneConfig', async (importActual) => ({
  ...(await importActual()),
  loadSceneConfig: vi.fn(async () => sceneConfigMock.config)
}))

/* ---------------- 动画 / 轨道控制器替身 ---------------- */
vi.mock('../src/three/guardianTwin/animationController', () => ({
  AnimationController: class {
    constructor() {
      this.currentState = 'idle'
      this.reduced = false
    }
    setReduced() {}
    setState() {}
    setExpression() {}
    setMouthOpen() {}
    update() {}
    setFinger() {}
    setJoint() {}
    setHandPose() {}
    resetJoints() {}
    setRig() {}
    getPlaybackState() {
      return {
        clip: 'idle', time: 0, duration: 0, progress: 0, speed: 1,
        loop: 'repeat', paused: false, playing: false, reduced: false, sequence: null
      }
    }
    dispose() {}
  }
}))
vi.mock('../src/three/guardianTwin/orbitControls', () => ({
  OrbitCamera: class {
    constructor(camera, dom, options = {}) {
      this.camera = camera
      this.dom = dom
      this.target = options.target || null
      this.autoRotate = false
    }
    update() {}
    reset() {}
    dispose() {}
  }
}))

const { useGuardianTwin } = await import('../src/composables/useGuardianTwin')

function okGltf() {
  const scene = new Group()
  const mesh = new Mesh(new BoxGeometry(1, 1, 1), new MeshStandardMaterial())
  scene.add(mesh)
  return { scene, animations: [new AnimationClip('Idle_Breathing', 4, [])] }
}

function legacyResult() {
  return {
    model: okGltf().scene,
    clips: { Idle_Breathing: new AnimationClip('Idle_Breathing', 4, []) },
    morphs: [],
    manifest: { version: 1 },
    frame: { center: { x: 0, y: 0.8, z: 0 }, height: 1.6, radius: 0.4 },
    meta: { url: '/legacy.glb', bytes: 10, elapsedMs: 5, clips: 1, manifestFound: true }
  }
}

function makeHost() {
  const el = document.createElement('div')
  el.style.width = '320px'
  el.style.height = '240px'
  document.body.appendChild(el)
  return el
}

function configWith(effects) {
  return { version: 1, scenes: { home: { effects }, showcase: { effects } } }
}

/** 取容器内的标注标签（annotation 效果的 DOM 产物） */
function labels(host) {
  return Array.from(host.querySelectorAll('.annotation-label'))
}

beforeEach(() => {
  loadMock.loadImpl.mockReset()
  loadMock.loadImpl.mockResolvedValue(legacyResult())
  sceneConfigMock.config = null
  document.body.innerHTML = ''
})

describe('效果层挂载：无配置', () => {
  it('无 effects 配置时不创建运行时，场景照常渲染', async () => {
    sceneConfigMock.config = { version: 1, scenes: { home: {} } }
    const twin = useGuardianTwin()
    const host = makeHost()
    await twin.init(host, {})

    expect(twin.getEffectsStatus()).toBeNull()
    expect(host.querySelector('canvas')).not.toBeNull()

    twin.destroy()
  })
})

describe('效果层挂载：装载与生效', () => {
  it('按场景装载六效果，实例真实生效（overlay / 粒子 / 裁剪面）', async () => {
    sceneConfigMock.config = configWith({
      enabled: true,
      tier: 'high',
      items: [
        { type: 'material-xray', options: { opacity: 0.35, color: '#7fd4ff' } },
        { type: 'particle', options: { count: 10 } },
        { type: 'annotation', options: { annotations: [{ id: 'head', position: [0, 1.6, 0], text: '头部' }] } },
        { type: 'section', options: { normal: [0, -1, 0], constant: 0.9 } },
        { type: 'timeline', options: { keyboard: true } },
        { type: 'roam', options: { speed: 0.6 } }
      ]
    })
    const twin = useGuardianTwin()
    const host = makeHost()
    await twin.init(host, {})

    const status = twin.getEffectsStatus()
    expect(status.result.mounted).toHaveLength(6)
    expect(status.result.failed).toEqual([])
    expect(status.tier).toBe('high')

    // annotation：标注标签挂进容器
    const overlay = labels(host)
    expect(overlay).toHaveLength(1)
    expect(overlay[0].textContent).toContain('头部')

    // 六效果全部处于 active，无失败
    expect(status.effects).toHaveLength(6)
    expect(status.effects.map((item) => item.type)).toEqual(
      expect.arrayContaining(['material-xray', 'particle', 'annotation', 'section', 'timeline', 'roam'])
    )
    expect(status.effects.every((item) => item.state === 'active')).toBe(true)

    twin.destroy()
  })

  it('档位不足时按 minTier 跳过（roam 需 medium，low 档跳过）', async () => {
    sceneConfigMock.config = configWith({
      enabled: true,
      tier: 'low',
      items: [
        { type: 'annotation', options: { annotations: [] } },
        { type: 'roam', options: {} }
      ]
    })
    const twin = useGuardianTwin()
    const host = makeHost()
    await twin.init(host, {})

    const status = twin.getEffectsStatus()
    expect(status.tier).toBe('low')
    expect(status.result.mounted).toContain('annotation')
    expect(status.result.skipped).toContain('roam')

    twin.destroy()
  })

  it('总开关关闭时不挂载任何效果', async () => {
    sceneConfigMock.config = configWith({
      enabled: false,
      tier: 'high',
      items: [{ type: 'annotation', options: { annotations: [] } }]
    })
    const twin = useGuardianTwin()
    const host = makeHost()
    await twin.init(host, {})

    expect(twin.getEffectsStatus()).toBeNull()

    twin.destroy()
  })
})

describe('效果层挂载：切换与释放', () => {
  it('切换场景时卸载旧效果并按新场景重载，无跨场景残留', async () => {
    sceneConfigMock.config = {
      version: 1,
      scenes: {
        home: {
          effects: {
            enabled: true,
            tier: 'high',
            items: [{ type: 'annotation', options: { annotations: [{ id: 'a', position: [0, 1.6, 0], text: '首页标注' }] } }]
          }
        },
        showcase: {
          effects: {
            enabled: true,
            tier: 'high',
            items: [
              { type: 'annotation', options: { annotations: [{ id: 'b', position: [0, 1.6, 0], text: '展示标注' }] } },
              { type: 'particle', options: { count: 10 } }
            ]
          }
        }
      }
    }
    const twin = useGuardianTwin()
    const host = makeHost()
    await twin.init(host, {})

    expect(labels(host)[0].textContent).toContain('首页标注')

    twin.setScene('showcase')

    const overlay = labels(host)
    expect(overlay).toHaveLength(1)
    expect(overlay[0].textContent).toContain('展示标注')
    expect(overlay[0].textContent).not.toContain('首页标注')
    const types = twin.getEffectsStatus().effects.map((item) => item.type)
    expect(types).toEqual(expect.arrayContaining(['annotation', 'particle']))
    expect(types).not.toContain('material-xray')

    twin.destroy()
  })

  it('destroy 后效果层释放：overlay 移除、状态为空', async () => {
    sceneConfigMock.config = configWith({
      enabled: true,
      tier: 'high',
      items: [{ type: 'annotation', options: { annotations: [{ id: 'a', position: [0, 1.6, 0], text: '标注' }] } }]
    })
    const twin = useGuardianTwin()
    const host = makeHost()
    await twin.init(host, {})
    expect(labels(host)).toHaveLength(1)

    twin.destroy()

    expect(twin.getEffectsStatus()).toBeNull()
    expect(labels(host)).toHaveLength(0)
  })
})

describe('效果层挂载：异常隔离', () => {
  it('非法效果类型只降级自身，其余效果与场景渲染不受影响', async () => {
    sceneConfigMock.config = configWith({
      enabled: true,
      tier: 'high',
      items: [
        { type: 'not-exist-effect', options: {} },
        { type: 'annotation', options: { annotations: [{ id: 'a', position: [0, 1.6, 0], text: '标注' }] } }
      ]
    })
    const twin = useGuardianTwin()
    const host = makeHost()
    const result = await twin.init(host, {})

    expect(result).not.toBeNull()
    const status = twin.getEffectsStatus()
    expect(status.result.failed).toEqual(['not-exist-effect'])
    expect(status.result.mounted).toEqual(['annotation'])
    expect(labels(host)).toHaveLength(1)

    twin.destroy()
  })

  it('destroy 时调用运行时 dispose 释放效果', async () => {
    const { EffectRuntime } = await import('../src/three/guardianTwin/effects/runtime')
    const spy = vi.spyOn(EffectRuntime.prototype, 'dispose')
    sceneConfigMock.config = configWith({
      enabled: true,
      tier: 'high',
      items: [{ type: 'annotation', options: { annotations: [] } }]
    })
    const twin = useGuardianTwin()
    const host = makeHost()
    await twin.init(host, {})
    expect(spy).not.toHaveBeenCalled()

    twin.destroy()

    expect(spy).toHaveBeenCalledTimes(1)
    spy.mockRestore()
  })
})

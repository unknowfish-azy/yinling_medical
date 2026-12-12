// @vitest-environment happy-dom
/**
 * useGuardianTwin 外壳轨接入验证。
 *
 * 盯住三件事：
 * 1. 默认关闭：不传开关时仍走既有 loadGuardianModel，外壳轨零调用；
 * 2. 开启后走 LoaderExtension，进度经事件映射，输出结构与既有轨一致；
 * 3. 灰度规则：URL 参数 / 白名单 / 百分比命中才启用，未命中保持关闭。
 *
 * 渲染层用替身（无 WebGL），加载层复用真实 loader 外壳与真实 modelLoader mock，
 * 验证的是「轨道选择 + 事件接线 + 生命周期」，不是像素。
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
      // 阴影与各向异性能力：真实 WebGLRenderer 一定有，替身按最小可用面补齐
      this.shadowMap = { enabled: false, type: 0 }
      this.capabilities = { getMaxAnisotropy: () => 1 }
    }
    setPixelRatio() {}
    setSize() {}
    render() {}
    forceContextLoss() {}
    dispose() {}
  }
  return { ...actual, WebGLRenderer: FakeRenderer }
})

/* ---------------- 加载层替身（既有轨与外壳轨共用） ---------------- */
const loadMock = vi.hoisted(() => ({
  loadImpl: vi.fn(),
  fetchImpl: vi.fn(),
  parseImpl: vi.fn(),
  fetchImplOpt: vi.fn()
}))
vi.mock('../src/three/guardianTwin/modelLoader', () => ({
  DEFAULT_MODEL_TIMEOUT: 30000,
  loadGuardianModel: loadMock.loadImpl,
  fetchModelBuffer: loadMock.fetchImpl,
  parseModelBuffer: loadMock.parseImpl
}))

/* ---------------- 场景配置 / 动画 / 轨道控制器替身 ---------------- */
vi.mock('../src/three/guardianTwin/sceneConfig', async (importActual) => ({
  ...(await importActual()),
  loadSceneConfig: vi.fn(async () => null)
}))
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
        clip: 'idle',
        time: 0,
        duration: 0,
        progress: 0,
        speed: 1,
        loop: 'repeat',
        paused: false,
        playing: false,
        reduced: false,
        sequence: null
      }
    }
    dispose() {}
  }
}))
vi.mock('../src/three/guardianTwin/orbitControls', () => ({
  OrbitCamera: class {
    constructor() {
      this.camera = null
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
  scene.add(new Mesh(new BoxGeometry(1, 1, 1), new MeshStandardMaterial()))
  return { scene, animations: [new AnimationClip('Idle_Breathing', 4, [])] }
}

function bufferResponse(buffer) {
  const bytes = new Uint8Array(buffer)
  let sent = false
  return {
    ok: true,
    status: 200,
    headers: { get: () => String(bytes.byteLength) },
    body: {
      getReader: () => ({
        read: async () => (sent ? { done: true, value: undefined } : ((sent = true), { done: false, value: bytes }))
      })
    },
    arrayBuffer: async () => buffer
  }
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

beforeEach(() => {
  loadMock.loadImpl.mockReset()
  loadMock.fetchImpl.mockReset()
  loadMock.parseImpl.mockReset()
  loadMock.fetchImplOpt.mockReset()
  loadMock.loadImpl.mockResolvedValue(legacyResult())
  loadMock.parseImpl.mockImplementation(async () => okGltf())
})

describe('轨道选择：默认关闭', () => {
  it('不传开关时走既有 loadGuardianModel，外壳轨不触发下载', async () => {
    const twin = useGuardianTwin()
    const host = makeHost()
    const result = await twin.init(host, {})

    expect(loadMock.loadImpl).toHaveBeenCalledTimes(1)
    expect(loadMock.fetchImpl).not.toHaveBeenCalled()
    expect(result.meta.manifestFound).toBe(true)
    expect(twin.state.ready).toBe(true)
    twin.destroy()
    host.remove()
  })
})

describe('轨道选择：显式开启外壳轨', () => {
  it('useLoaderExtension=true 时走 LoaderExtension，进度到 100，结构对齐既有轨', async () => {
    const buffer = new Uint8Array(8).buffer
    loadMock.fetchImpl.mockImplementation(async () => bufferResponse(buffer))

    const twin = useGuardianTwin()
    const host = makeHost()
    const result = await twin.init(host, {
      useLoaderExtension: true,
      fetchImpl: loadMock.fetchImplOpt
    })

    expect(loadMock.loadImpl).not.toHaveBeenCalled()
    expect(loadMock.fetchImpl).toHaveBeenCalledTimes(1)
    expect(result.model).toBeTruthy()
    expect(result.clips).toHaveProperty('Idle_Breathing')
    expect(result.frame.height).toBeGreaterThan(0)
    expect(twin.state.progress).toBe(100)
    expect(twin.state.ready).toBe(true)
    twin.destroy()
    host.remove()
  })

  it('重试复用外壳轨实例：解析失败后第二次成功，且不重复初始化扩展', async () => {
    const buffer = new Uint8Array(8).buffer
    loadMock.fetchImpl.mockImplementation(async () => bufferResponse(buffer))
    loadMock.parseImpl
      .mockRejectedValueOnce(Object.assign(new Error('解析失败'), { code: 'TWIN_PARSE_FAILED' }))
      .mockImplementation(async () => okGltf())

    const twin = useGuardianTwin()
    const host = makeHost()
    const result = await twin.init(host, {
      useLoaderExtension: true,
      maxAttempts: 3,
      fetchImpl: loadMock.fetchImplOpt
    })

    expect(result).toBeTruthy()
    expect(twin.state.attempt).toBe(2)
    expect(loadMock.fetchImpl).toHaveBeenCalledTimes(2)
    twin.destroy()
    host.remove()
  })

  it('卸载后不再残留监听与实例', async () => {
    const buffer = new Uint8Array(8).buffer
    loadMock.fetchImpl.mockImplementation(async () => bufferResponse(buffer))

    const twin = useGuardianTwin()
    const host = makeHost()
    await twin.init(host, { useLoaderExtension: true })
    twin.destroy()
    twin.destroy()

    // destroy 幂等，且再次 init 会重建外壳轨实例（不复用已 dispose 的旧实例）
    const again = await twin.init(host, { useLoaderExtension: true })
    expect(again).toBeTruthy()
    expect(loadMock.fetchImpl).toHaveBeenCalledTimes(2)
    twin.destroy()
    host.remove()
  })
})

describe('灰度规则', () => {
  it('URL 参数命中即启用外壳轨', async () => {
    const buffer = new Uint8Array(8).buffer
    loadMock.fetchImpl.mockImplementation(async () => bufferResponse(buffer))

    const twin = useGuardianTwin()
    const host = makeHost()
    await twin.init(host, {
      rollout: { enabled: true },
      query: '?twinLoader=1'
    })

    expect(loadMock.fetchImpl).toHaveBeenCalledTimes(1)
    expect(loadMock.loadImpl).not.toHaveBeenCalled()
    twin.destroy()
    host.remove()
  })

  it('白名单命中即启用，未命中保持关闭', async () => {
    const buffer = new Uint8Array(8).buffer
    loadMock.fetchImpl.mockImplementation(async () => bufferResponse(buffer))

    const inList = useGuardianTwin()
    const hostA = makeHost()
    await inList.init(hostA, {
      rollout: { enabled: true, whitelist: ['elder-1'] },
      subjectId: 'elder-1'
    })
    expect(loadMock.fetchImpl).toHaveBeenCalledTimes(1)
    inList.destroy()
    hostA.remove()

    loadMock.fetchImpl.mockClear()
    const outList = useGuardianTwin()
    const hostB = makeHost()
    await outList.init(hostB, {
      rollout: { enabled: true, whitelist: ['elder-1'] },
      subjectId: 'elder-2',
      query: ''
    })
    expect(loadMock.fetchImpl).not.toHaveBeenCalled()
    expect(loadMock.loadImpl).toHaveBeenCalledTimes(1)
    outList.destroy()
    hostB.remove()
  })

  it('总开关关闭时任何规则都不生效', async () => {
    const twin = useGuardianTwin()
    const host = makeHost()
    await twin.init(host, {
      rollout: { enabled: false, percentage: 100 },
      subjectId: 'elder-1',
      query: '?twinLoader=1'
    })

    expect(loadMock.fetchImpl).not.toHaveBeenCalled()
    expect(loadMock.loadImpl).toHaveBeenCalledTimes(1)
    twin.destroy()
    host.remove()
  })
})

describe('监控采集完整性', () => {
  it('rollout 成功指标字段完整', async () => {
    // fetchModelBuffer 真实契约返回 ArrayBuffer；此处对齐，保证 bytes 可统计
    const buffer = new Uint8Array(8).buffer
    loadMock.fetchImpl.mockImplementation(async () => buffer)
    const reporter = vi.fn()
    window.__twinDiag = reporter
    const twin = useGuardianTwin()
    const host = makeHost()
    try {
      await twin.init(host, { useLoaderExtension: true, fetchImpl: loadMock.fetchImplOpt })
    } finally {
      delete window.__twinDiag
    }
    const metrics = reporter.mock.calls.map((c) => c[0]).filter((p) => p.phase === 'rollout')
    expect(metrics.length).toBeGreaterThan(0)
    const okMetric = metrics.find((p) => p.detail?.ok)
    expect(okMetric.detail).toMatchObject({
      track: 'loader',
      reason: 'force',
      ok: true,
      elapsedMs: expect.any(Number),
      bytes: expect.any(Number),
      format: expect.any(String),
      attempt: expect.any(Number)
    })
    twin.destroy()
    host.remove()
  })

  it('严重错误码触发 error 级 rollout 告警', async () => {
    const buffer = new Uint8Array(8).buffer
    loadMock.fetchImpl.mockImplementation(async () => bufferResponse(buffer))
    loadMock.parseImpl.mockRejectedValue(Object.assign(new Error('boom'), { code: 'TWIN_TIMEOUT' }))
    const reporter = vi.fn()
    window.__twinDiag = reporter
    const twin = useGuardianTwin()
    const host = makeHost()
    try {
      const result = await twin.init(host, {
        useLoaderExtension: true,
        maxAttempts: 1,
        fetchImpl: loadMock.fetchImplOpt
      })
      expect(result).toBeNull()
    } finally {
      delete window.__twinDiag
    }
    const alerts = reporter.mock.calls
      .map((c) => c[0])
      .filter((p) => p.phase === 'rollout' && p.level === 'error')
    expect(alerts.length).toBeGreaterThan(0)
    expect(alerts[0].detail).toMatchObject({ rule: 'severeCode', level: 'error' })
    twin.destroy()
    host.remove()
  })
})

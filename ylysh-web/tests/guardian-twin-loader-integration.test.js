/**
 * modelLoader 扩展外壳 · 接入集成验证。
 *
 * 覆盖完整流程：文件读取（下载）→ 格式探测 → 解析 → 预处理 → 结构化输出。
 * 通过 mock GLTFLoader 与 fetch，验证外壳与既有 modelLoader 函数的复用关系，
 * 不依赖网络、不依赖 Blender。
 */
import { describe, expect, it, vi, beforeEach } from 'vitest'
import { Group, Mesh, BoxGeometry, MeshStandardMaterial, AnimationClip } from 'three'

const parseImpl = vi.fn()
vi.mock('three/examples/jsm/loaders/GLTFLoader.js', () => ({
  GLTFLoader: class {
    parse(data, path, onLoad, onError) {
      return parseImpl(data, path, onLoad, onError)
    }
  }
}))

const { createLoaderExtension, LOADER_EVENTS } = await import('../src/three/guardianTwin/loader/index.js')
const { ResourceManager } = await import('../src/three/guardianTwin/resourceManager.js')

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

function okGltf() {
  const scene = new Group()
  scene.add(new Mesh(new BoxGeometry(1, 1, 1), new MeshStandardMaterial()))
  return { scene, animations: [new AnimationClip('Idle_Breathing', 4, [])] }
}

describe('接入集成：完整加载流程', () => {
  // 注意：不要写成箭头直接返回 parseImpl.mockReset()，其返回值是 spy 本身，
  // 会被 Vitest 当作 beforeEach 清理钩子，在测试结束后以 0 参数调用。
  beforeEach(() => {
    parseImpl.mockReset()
  })

  it('下载 → 探测 → 解析 → 预处理，输出对齐既有结构', async () => {
    const buffer = new Uint8Array([1, 2, 3, 4]).buffer
    const fetchImpl = vi.fn(async () => bufferResponse(buffer))
    parseImpl.mockImplementation((_d, _p, onLoad) => onLoad(okGltf()))

    const ext = createLoaderExtension({ url: '/models/guardian/guardian.glb', fetchImpl })
    await ext.init()
    const result = await ext.loadModel()

    expect(fetchImpl).toHaveBeenCalledTimes(1)
    expect(parseImpl).toHaveBeenCalledTimes(1)
    expect(result.model).toBeTruthy()
    expect(result.clips).toHaveProperty('Idle_Breathing')
    expect(result.morphs).toEqual([])
    expect(result.frame.height).toBeGreaterThan(0)
    expect(result.meta).toMatchObject({ format: 'glb', bytes: 4, clips: 1, manifestFound: false })
    await ext.dispose()
  })

  it('下载进度通过事件总线外发', async () => {
    const buffer = new Uint8Array(8).buffer
    const chunk = new Uint8Array(8)
    let sent = false
    const fetchImpl = vi.fn(async () => ({
      ok: true,
      status: 200,
      headers: { get: () => '8' },
      body: {
        getReader: () => ({
          read: async () => (sent ? { done: true, value: undefined } : ((sent = true), { done: false, value: chunk }))
        })
      },
      arrayBuffer: async () => buffer
    }))
    parseImpl.mockImplementation((_d, _p, onLoad) => onLoad(okGltf()))

    const ext = createLoaderExtension({ url: '/x.glb', fetchImpl })
    const progress = []
    ext.bus.on(LOADER_EVENTS.PROGRESS, (p) => progress.push(p))
    await ext.init()
    await ext.loadModel()

    expect(progress.length).toBeGreaterThan(0)
    expect(progress.at(-1)).toMatchObject({ ratio: 1 })
    await ext.dispose()
  })

  it('无可渲染网格判为损坏资产', async () => {
    const buffer = new Uint8Array(4).buffer
    const fetchImpl = vi.fn(async () => bufferResponse(buffer))
    parseImpl.mockImplementation((_d, _p, onLoad) => onLoad({ scene: new Group(), animations: [] }))

    const ext = createLoaderExtension({ url: '/x.glb', fetchImpl })
    await ext.init()
    await expect(ext.loadModel()).rejects.toMatchObject({ code: 'TWIN_MODEL_EMPTY' })
    await ext.dispose()
  })

  it('解析超时透传既有错误码', async () => {
    const buffer = new Uint8Array(4).buffer
    const fetchImpl = vi.fn(async () => bufferResponse(buffer))
    parseImpl.mockImplementation(() => {
      /* 永不回调，模拟外部资源挂起 */
    })

    const ext = createLoaderExtension({ url: '/x.glb', fetchImpl, config: { parseTimeout: 20 } })
    await ext.init()
    await expect(ext.loadModel()).rejects.toMatchObject({ code: 'TWIN_PARSE_TIMEOUT' })
    await ext.dispose()
  })

  it('空地址直接失败', async () => {
    const ext = createLoaderExtension()
    await ext.init()
    await expect(ext.loadModel('')).rejects.toMatchObject({ code: 'TWIN_URL_EMPTY' })
    await ext.dispose()
  })

  it('模型树登记到 ResourceManager，卸载可整树释放', async () => {
    const buffer = new Uint8Array(4).buffer
    const fetchImpl = vi.fn(async () => bufferResponse(buffer))
    parseImpl.mockImplementation((_d, _p, onLoad) => onLoad(okGltf()))

    const ext = createLoaderExtension({ url: '/x.glb', fetchImpl })
    const mgr = new ResourceManager()
    await ext.init()
    const result = await ext.loadModel()
    expect(mgr.size).toBe(0)
    mgr.trackObject(result.model)
    expect(mgr.size).toBeGreaterThan(0)
    await ext.dispose()
    mgr.dispose()
  })

  it('VRM 解析器为占位：当前按 GLB 兜底加载，不中断', async () => {
    const buffer = new Uint8Array(4).buffer
    const fetchImpl = vi.fn(async () => bufferResponse(buffer))
    parseImpl.mockImplementation((_d, _p, onLoad) => onLoad(okGltf()))

    const ext = createLoaderExtension({ url: '/x.vrm', fetchImpl })
    await ext.init()
    const result = await ext.loadModel()
    expect(result.meta.format).toBe('glb')
    await ext.dispose()
  })
})

describe('事件派发：FORMAT_DETECTED / ERROR', () => {
  it('命中与 GLB 兜底都上报一次格式判定', async () => {
    const buffer = new Uint8Array(4).buffer
    const fetchImpl = vi.fn(async () => bufferResponse(buffer))
    parseImpl.mockImplementation((_d, _p, onLoad) => onLoad(okGltf()))

    const ext = createLoaderExtension({ url: '/x.glb', fetchImpl })
    const formats = []
    ext.bus.on(LOADER_EVENTS.FORMAT_DETECTED, (p) => formats.push(p.format))
    await ext.init()
    await ext.loadModel()

    expect(formats).toEqual(['glb'])
    await ext.dispose()
  })

  it('失败时上报错误码后原样抛出，不改变既有错误语义', async () => {
    const buffer = new Uint8Array(4).buffer
    const fetchImpl = vi.fn(async () => bufferResponse(buffer))
    parseImpl.mockImplementation((_d, _p, onLoad) => onLoad({ scene: new Group(), animations: [] }))

    const ext = createLoaderExtension({ url: '/x.glb', fetchImpl })
    const errors = []
    ext.bus.on(LOADER_EVENTS.ERROR, (p) => errors.push(p))
    await ext.init()

    await expect(ext.loadModel()).rejects.toMatchObject({ code: 'TWIN_MODEL_EMPTY' })
    expect(errors).toEqual([{ code: 'TWIN_MODEL_EMPTY', message: expect.any(String) }])
    await ext.dispose()
  })
})

describe('兼容性：与既有 modelLoader 的关系', () => {
  it('复用既有 fetchModelBuffer / parseModelBuffer，不产生第二套口径', async () => {
    const legacy = await import('../src/three/guardianTwin/modelLoader.js')
    expect(typeof legacy.fetchModelBuffer).toBe('function')
    expect(typeof legacy.parseModelBuffer).toBe('function')
    // 外壳默认超时应与既有常量一致
    const { defaultLoaderConfig } = await import('../src/three/guardianTwin/loader/index.js')
    expect(defaultLoaderConfig.downloadTimeout).toBe(legacy.DEFAULT_MODEL_TIMEOUT)
    expect(defaultLoaderConfig.parseTimeout).toBe(legacy.DEFAULT_MODEL_TIMEOUT)
  })
})

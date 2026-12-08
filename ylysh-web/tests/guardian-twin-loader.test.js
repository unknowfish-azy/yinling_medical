/**
 * 数字伙伴加载链路异常场景回归。
 *
 * 覆盖：资源路径、网络、超时、解析、结构校验、重试降级、资源释放。
 * 这些用例对应线上真实故障：404、弱网挂起、模型损坏、显存泄漏。
 */
import { describe, expect, it, vi, beforeEach } from 'vitest'
import { Group, Mesh, BoxGeometry, MeshStandardMaterial, AnimationClip } from 'three'

// 解析器用真实 three 场景对象替代，保证 Box3/遍历逻辑与线上一致
const parseImpl = vi.fn()
vi.mock('three/examples/jsm/loaders/GLTFLoader.js', () => ({
  GLTFLoader: class {
    parse(data, path, onLoad, onError) {
      return parseImpl(data, path, onLoad, onError)
    }
  }
}))

const { loadGuardianModel, fetchModelBuffer, parseModelBuffer, DEFAULT_MODEL_TIMEOUT } = await import(
  '../src/three/guardianTwin/modelLoader'
)
const { ResourceManager } = await import('../src/three/guardianTwin/resourceManager')

function jsonResponse(url, body, status = 200) {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: () => null },
    json: async () => body,
    arrayBuffer: async () => new TextEncoder().encode(JSON.stringify(body)).buffer
  }
}

function streamResponse(chunks, total) {
  const reader = {
    read: vi.fn(async () => {
      const next = chunks.shift()
      return next ? { done: false, value: next } : { done: true, value: undefined }
    })
  }
  return {
    ok: true,
    status: 200,
    headers: { get: (name) => (name === 'content-length' ? String(total) : null) },
    body: { getReader: () => reader },
    arrayBuffer: async () => new ArrayBuffer(0)
  }
}

function chunk(bytes) {
  return new Uint8Array(bytes)
}

/** 返回一次性吐完的流式响应，模拟真实的 GLB 下载 */
function bufferResponse(buffer, status = 200) {
  const bytes = new Uint8Array(buffer)
  let sent = false
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: (name) => (name === 'content-length' ? String(bytes.byteLength) : null) },
    body: {
      getReader: () => ({
        read: async () => (sent ? { done: true } : ((sent = true), { done: false, value: bytes }))
      })
    },
    arrayBuffer: async () => buffer
  }
}

describe('fetchModelBuffer', () => {
  beforeEach(() => parseImpl.mockReset())

  it('空地址直接失败', async () => {
    await expect(fetchModelBuffer('')).rejects.toMatchObject({ code: 'TWIN_URL_EMPTY' })
  })

  it('HTTP 404 判为资源路径错误', async () => {
    const fetchImpl = vi.fn(async () => jsonResponse('/x.glb', {}, 404))
    await expect(fetchModelBuffer('/digital-human/x.glb', { fetchImpl })).rejects.toMatchObject({
      code: 'TWIN_HTTP_STATUS',
      status: 404
    })
  })

  it('网络异常带原始错误', async () => {
    const fetchImpl = vi.fn(async () => {
      throw new Error('connection reset')
    })
    await expect(fetchModelBuffer('/x.glb', { fetchImpl })).rejects.toMatchObject({
      code: 'TWIN_NETWORK'
    })
  })

  it('弱网超时判为 TWIN_TIMEOUT，不无限等待', async () => {
    const fetchImpl = vi.fn((_url, { signal }) =>
      new Promise((_resolve, reject) => {
        signal.addEventListener('abort', () => reject(new Error('aborted')))
      })
    )
    const started = Date.now()
    await expect(
      fetchModelBuffer('/x.glb', { fetchImpl, timeout: 30 })
    ).rejects.toMatchObject({ code: 'TWIN_TIMEOUT' })
    expect(Date.now() - started).toBeLessThan(2000)
  })

  it('分块下载回报字节进度，最终拼装完整', async () => {
    const parts = [chunk(10), chunk(20), chunk(30)]
    const fetchImpl = vi.fn(async () => streamResponse(parts, 60))
    const progress = []
    const buffer = await fetchModelBuffer('/x.glb', {
      fetchImpl,
      onProgress: (value) => progress.push(value)
    })
    expect(buffer.byteLength).toBe(60)
    expect(progress.at(-1)).toMatchObject({ loaded: 60, total: 60, ratio: 1 })
    expect(progress[0]).toMatchObject({ loaded: 10, ratio: 10 / 60 })
  })

  it('无流式 body 时直接 arrayBuffer，进度补齐到 100%', async () => {
    const fetchImpl = vi.fn(async () => jsonResponse('/x.glb', {}))
    const progress = []
    await fetchModelBuffer('/x.glb', { fetchImpl, onProgress: (v) => progress.push(v) })
    expect(progress.at(-1).ratio).toBe(1)
  })
})

describe('parseModelBuffer', () => {
  it('空文件直接失败', async () => {
    await expect(parseModelBuffer(null, '/x.glb')).rejects.toMatchObject({ code: 'TWIN_EMPTY_FILE' })
  })

  it('解析器报错转成 TWIN_PARSE_FAILED', async () => {
    parseImpl.mockImplementation((_data, _path, _onLoad, onError) => onError(new Error('bad magic')))
    await expect(parseModelBuffer(new ArrayBuffer(8), '/x.glb')).rejects.toMatchObject({
      code: 'TWIN_PARSE_FAILED'
    })
  })

  it('解析超时转成 TWIN_PARSE_TIMEOUT', async () => {
    parseImpl.mockImplementation(() => {
      /* 永不回调，模拟外部资源挂起 */
    })
    await expect(parseModelBuffer(new ArrayBuffer(8), '/x.glb', 20)).rejects.toMatchObject({
      code: 'TWIN_PARSE_TIMEOUT'
    })
  })
})

describe('loadGuardianModel', () => {
  function okGltf(withMesh = true) {
    const scene = new Group()
    if (withMesh) {
      scene.add(new Mesh(new BoxGeometry(1, 1, 1), new MeshStandardMaterial()))
    }
    return { scene, animations: [new AnimationClip('idle', 1, [])] }
  }

  it('正常路径返回取景参数与 meta', async () => {
    const buffer = new Uint8Array([1, 2, 3, 4]).buffer
    const fetchImpl = vi.fn(async (url) => {
      if (url.endsWith('.json')) return jsonResponse(url, {}, 404)
      return bufferResponse(buffer)
    })
    parseImpl.mockImplementation((_data, _path, onLoad) => onLoad(okGltf()))
    const mgr = new ResourceManager()
    const result = await loadGuardianModel('/digital-human/guardian.glb', mgr, { fetchImpl })

    expect(result.model).toBeTruthy()
    expect(result.clips).toHaveProperty('idle')
    expect(result.frame.height).toBeGreaterThan(0)
    expect(result.meta.bytes).toBe(4)
    expect(result.meta.manifestFound).toBe(false)
    // 模型树已登记，卸载时可整树释放
    expect(mgr.size).toBeGreaterThan(0)
  })

  it('解析成功但没有可渲染网格，判为损坏资产', async () => {
    const fetchImpl = vi.fn(async () => bufferResponse(new Uint8Array([1]).buffer))
    parseImpl.mockImplementation((_data, _path, onLoad) => onLoad(okGltf(false)))
    await expect(loadGuardianModel('/x.glb', new ResourceManager(), { fetchImpl })).rejects.toMatchObject({
      code: 'TWIN_MODEL_EMPTY'
    })
  })

  it('manifest 缺失不阻断加载', async () => {
    const fetchImpl = vi.fn(async (url) =>
      url.endsWith('.json') ? jsonResponse(url, {}, 404) : jsonResponse(url, {}, 200)
    )
    parseImpl.mockImplementation((_data, _path, onLoad) => onLoad(okGltf()))
    const result = await loadGuardianModel('/x.glb', new ResourceManager(), { fetchImpl })
    expect(result.manifest).toBeNull()
  })

  it('默认超时为 30s 量级', () => {
    expect(DEFAULT_MODEL_TIMEOUT).toBe(30000)
  })
})

describe('ResourceManager', () => {
  it('trackObject 登记整树并在 dispose 时全部释放', () => {
    const mgr = new ResourceManager()
    const geometry = { dispose: vi.fn() }
    const texture = { dispose: vi.fn(), isTexture: true }
    const material = { dispose: vi.fn(), map: texture }
    const mesh = {
      geometry,
      material,
      traverse(cb) {
        cb(this)
      }
    }
    mgr.trackObject(mesh)
    expect(mgr.size).toBe(3)
    mgr.dispose()
    expect(geometry.dispose).toHaveBeenCalled()
    expect(material.dispose).toHaveBeenCalled()
    expect(texture.dispose).toHaveBeenCalled()
    expect(mgr.size).toBe(0)
  })
})

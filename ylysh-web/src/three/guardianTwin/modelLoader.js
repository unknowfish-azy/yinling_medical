import { Box3, Vector3 } from 'three'
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js'
import { twinError, twinLog } from './twinLogger'

/** 默认加载超时（毫秒）。弱网下宁可降级，也不让页面无限等待 */
export const DEFAULT_MODEL_TIMEOUT = 30000

/** manifest 探测超时，缺失很常见，没必要等满 */
const MANIFEST_TIMEOUT = 5000

/**
 * 角色资产加载。
 *
 * 链路：fetch（可 abort / 带进度）→ GLTFLoader.parse → 结构校验 → 登记释放。
 * 任何一步失败都抛错，由 useGuardianTwin 统一降级并重试。
 *
 * manifest（guardian-manifest.json）是可选的：记录了动画/表情索引与模型版本，
 * 用于验收时对齐「模型版本 ↔ 状态映射」。当前资产尚未配套 manifest，
 * 缺失时按 GLB 自带的 clip 与形态键推导，不阻断加载。
 */
export async function loadGuardianModel(url, mgr, options = {}) {
  const timeout = normalizeTimeout(options.timeout, DEFAULT_MODEL_TIMEOUT)
  const onProgress = typeof options.onProgress === 'function' ? options.onProgress : null
  const fetchImpl = options.fetchImpl || fetch
  const started = Date.now()

  const buffer = await fetchModelBuffer(url, { timeout, fetchImpl, onProgress, signal: options.signal })
  const gltf = await parseModelBuffer(buffer, url, timeout, options.signal)

  const model = gltf.scene
  // 结构校验：解析成功但没有任何可渲染网格，等同于损坏资产，直接判失败
  assertRenderable(model, url)

  const clips = {}
  ;(gltf.animations || []).forEach((clip) => {
    clips[clip.name] = clip
  })

  // 形态键名按 mesh 收集，避免依赖单一 mesh 命名
  const morphs = {}
  model.traverse((item) => {
    const dict = item.morphTargetDictionary
    if (!dict) return
    Object.keys(dict).forEach((name) => {
      morphs[name] = true
    })
  })

  // 骨骼 / 贴图元信息：换模型后用来快速确认骨架与贴图是否还在
  const rigInfo = { skinnedMeshes: 0, bones: 0, textures: 0 }
  model.traverse((item) => {
    if (item.isSkinnedMesh) {
      rigInfo.skinnedMeshes += 1
      rigInfo.bones = Math.max(rigInfo.bones, item.skeleton?.bones?.length || 0)
    }
    const list = Array.isArray(item.material) ? item.material : item.material ? [item.material] : []
    list.forEach((material) => {
      if (material?.map) rigInfo.textures += 1
    })
  })

  model.updateMatrixWorld(true)
  const box = new Box3().setFromObject(model)
  const center = box.getCenter(new Vector3())
  const size = box.getSize(new Vector3())

  // 模型几何体/材质/贴图统一登记，重试或卸载时整树释放，避免移动端显存堆积
  mgr?.trackObject?.(model)

  const manifest = await loadManifest(url, { timeout: MANIFEST_TIMEOUT, fetchImpl, signal: options.signal })

  twinLog('model', `加载完成 ${formatBytes(buffer.byteLength)} / ${Date.now() - started}ms`, {
    url,
    clips: Object.keys(clips),
    morphs: Object.keys(morphs),
    rig: rigInfo
  })

  return {
    model,
    clips,
    morphs: Object.keys(morphs),
    manifest,
    // 自动取景参数：相机距离按身高推算，建模时角色脚底应落在 y=0
    frame: {
      center,
      height: size.y || 1.65,
      radius: Math.max(size.x, size.z) * 0.5 || 0.4
    },
    meta: {
      url,
      bytes: buffer.byteLength,
      elapsedMs: Date.now() - started,
      clips: Object.keys(clips).length,
      rig: rigInfo,
      manifestFound: Boolean(manifest)
    }
  }
}

/** 下载 GLB，带超时、取消与字节进度 */
export async function fetchModelBuffer(url, options = {}) {
  const { timeout = DEFAULT_MODEL_TIMEOUT, fetchImpl = fetch, onProgress, signal } = options
  if (!url) throw Object.assign(new Error('模型地址为空'), { code: 'TWIN_URL_EMPTY' })

  const controller = new AbortController()
  const onOuterAbort = () => controller.abort()
  signal?.addEventListener?.('abort', onOuterAbort, { once: true })
  const timer = setTimeout(() => controller.abort(), timeout)

  try {
    const res = await fetchImpl(url, { signal: controller.signal, headers: { Accept: 'model/gltf-binary' } })
    if (!res.ok) {
      throw Object.assign(new Error(`模型请求失败 HTTP ${res.status}`), {
        code: 'TWIN_HTTP_STATUS',
        status: res.status
      })
    }
    const total = Number(res.headers?.get?.('content-length') || 0)
    const body = res.body
    if (!body?.getReader) {
      const buffer = await res.arrayBuffer()
      onProgress?.({ loaded: buffer.byteLength, total: total || buffer.byteLength, ratio: 1 })
      return buffer
    }

    const reader = body.getReader()
    const chunks = []
    let loaded = 0
    for (;;) {
      const { done, value } = await reader.read()
      if (done) break
      chunks.push(value)
      loaded += value.byteLength
      onProgress?.({ loaded, total, ratio: total ? loaded / total : 0 })
    }
    const merged = new Uint8Array(loaded)
    let offset = 0
    chunks.forEach((chunk) => {
      merged.set(chunk, offset)
      offset += chunk.byteLength
    })
    onProgress?.({ loaded, total: total || loaded, ratio: 1 })
    return merged.buffer
  } catch (error) {
    if (controller.signal.aborted) {
      throw Object.assign(new Error(`模型下载超时（${timeout}ms）`), { code: 'TWIN_TIMEOUT' })
    }
    // 已判定的业务错误（如 HTTP 状态码）原样抛出，不二次包装
    if (error?.code) throw error
    throw Object.assign(new Error(`模型下载失败：${error?.message || error}`), {
      code: 'TWIN_NETWORK',
      cause: error
    })
  } finally {
    clearTimeout(timer)
    signal?.removeEventListener?.('abort', onOuterAbort)
  }
}

/** 解析 GLB 二进制，解析失败/超时都抛错 */
export async function parseModelBuffer(buffer, url, timeout = DEFAULT_MODEL_TIMEOUT, signal) {
  if (!buffer || !buffer.byteLength) {
    throw Object.assign(new Error('模型文件为空'), { code: 'TWIN_EMPTY_FILE' })
  }
  const loader = new GLTFLoader()
  const baseUrl = baseUrlOf(url)

  return new Promise((resolve, reject) => {
    let settled = false
    const timer = setTimeout(() => {
      if (settled) return
      settled = true
      reject(Object.assign(new Error(`模型解析超时（${timeout}ms）`), { code: 'TWIN_PARSE_TIMEOUT' }))
    }, timeout)
    const onAbort = () => {
      if (settled) return
      settled = true
      clearTimeout(timer)
      reject(Object.assign(new Error('模型解析已取消'), { code: 'TWIN_ABORTED' }))
    }
    signal?.addEventListener?.('abort', onAbort, { once: true })

    try {
      loader.parse(
        buffer,
        baseUrl,
        (gltf) => {
          if (settled) return
          settled = true
          clearTimeout(timer)
          resolve(gltf)
        },
        (error) => {
          if (settled) return
          settled = true
          clearTimeout(timer)
          const err = new Error(`模型解析失败：${error?.message || error || '未知错误'}`)
          err.code = 'TWIN_PARSE_FAILED'
          err.cause = error
          reject(err)
        }
      )
    } catch (error) {
      if (settled) return
      settled = true
      clearTimeout(timer)
      reject(Object.assign(new Error(`模型解析异常：${error?.message || error}`), {
        code: 'TWIN_PARSE_FAILED',
        cause: error
      }))
    }
  })
}

/** 可渲染性校验：没有 mesh 或没有任何顶点，视为损坏资产 */
function assertRenderable(model, url) {
  let meshCount = 0
  let vertexCount = 0
  model.traverse((item) => {
    if (!item.isMesh) return
    meshCount += 1
    const position = item.geometry?.attributes?.position
    if (position?.count) vertexCount += position.count
  })
  if (!meshCount || !vertexCount) {
    twinError('model', '模型无可渲染网格', { url, meshCount, vertexCount })
    throw Object.assign(new Error('模型文件损坏：没有可渲染的网格'), { code: 'TWIN_MODEL_EMPTY' })
  }
}

async function loadManifest(modelUrl, options = {}) {
  const index = modelUrl.lastIndexOf('/')
  const manifestUrl = `${index >= 0 ? modelUrl.slice(0, index + 1) : ''}guardian-manifest.json`
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), options.timeout || MANIFEST_TIMEOUT)
  options.signal?.addEventListener?.('abort', () => controller.abort(), { once: true })
  try {
    const res = await (options.fetchImpl || fetch)(manifestUrl, { signal: controller.signal })
    if (!res.ok) return null
    return await res.json()
  } catch {
    // manifest 只是验收辅助，缺失/超时都不阻断模型加载
    return null
  } finally {
    clearTimeout(timer)
  }
}

function baseUrlOf(url) {
  const index = url.lastIndexOf('/')
  return index >= 0 ? url.slice(0, index + 1) : ''
}

function normalizeTimeout(value, fallback) {
  const numeric = Number(value)
  return Number.isFinite(numeric) && numeric > 0 ? numeric : fallback
}

function formatBytes(bytes) {
  if (!bytes) return '0B'
  if (bytes < 1024) return `${bytes}B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)}KB`
  return `${(bytes / 1024 / 1024).toFixed(1)}MB`
}

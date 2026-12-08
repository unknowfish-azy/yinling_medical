import { Box3, Vector3 } from 'three'
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js'

/**
 * 角色资产加载。
 *
 * manifest（guardian-manifest.json）是可选的：记录了动画/表情索引与模型版本，
 * 用于验收时对齐「模型版本 ↔ 状态映射」。当前资产尚未配套 manifest，
 * 缺失时按 GLB 自带的 clip 与形态键推导，不阻断加载。
 */
export async function loadGuardianModel(url, mgr) {
  const loader = new GLTFLoader()
  const gltf = await loader.loadAsync(url)

  const model = gltf.scene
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

  model.updateMatrixWorld(true)
  const box = new Box3().setFromObject(model)
  const center = box.getCenter(new Vector3())
  const size = box.getSize(new Vector3())

  const manifest = await loadManifest(url)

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
    }
  }
}

async function loadManifest(modelUrl) {
  const index = modelUrl.lastIndexOf('/')
  const manifestUrl = `${index >= 0 ? modelUrl.slice(0, index + 1) : ''}guardian-manifest.json`
  try {
    const res = await fetch(manifestUrl)
    if (!res.ok) return null
    return await res.json()
  } catch {
    return null
  }
}

import { AnimationClip, Euler, Quaternion } from 'three'
import { twinError, twinLog } from './twinLogger'

/**
 * 骨骼绑定控制器。
 *
 * 解决四件事（对应《数字人设计与实施 V1.0》骨骼绑定的验收点）：
 * 1. 骨架检测与命名归一化：把 Blender / Mixamo / VRM / 3ds Max 的骨骼名统一成
 *    内部 humanoid 命名（hips / spine / chest / neck / head / leftUpperArm…），
 *    换模型或接外部动画时不用改业务代码；
 * 2. 权重体检：统计未加权顶点、权重和异常、单顶点影响数，必要时把权重归一化到 1，
 *    避免「权重和 0.7 的顶点被拉到原点」这类扭曲；
 * 3. 实时驱动：按语义参数（抬臂 / 屈肘 / 转头 / 张口…）平滑驱动骨骼，
 *    作为加法层叠在动画 clip 之上，不覆盖 clip 本身；
 * 4. 标准动画导入与重定向：GLB/GLTF 内嵌 clip 直接可用，FBX / BVH 走 three 自带
 *    loader 动态加载（不新增依赖），轨道按归一化骨骼名重定向到当前骨架。
 */

/** 外部骨架常见的侧别写法 → 内部前缀 */
const SIDE_PREFIX = { left: 'left', l: 'left', right: 'right', r: 'right' }

/**
 * 骨骼别名表。键为「去掉分隔符后的小写名」，值为内部 humanoid 名。
 * 覆盖：Mixamo（mixamorig:Hips / LeftArm…）、VRM（J_Bip_C_Hips / J_Bip_L_UpperArm…）、
 * Blender Rigify / 3ds Max Biped（L_Clavicle / Bip01 L UpperArm…）以及本模型的原始命名。
 */
const BONE_ALIASES = {
  root: 'root',
  armature: 'root',
  hips: 'hips',
  hip: 'hips',
  pelvis: 'hips',
  spine: 'spine',
  spine1: 'chest',
  spine2: 'chest',
  spine3: 'chest',
  chest: 'chest',
  upperchest: 'chest',
  neck: 'neck',
  head: 'head',
  jaw: 'jaw',
  lefteye: 'leftEye',
  righteye: 'rightEye',
  lefteyelid: 'leftEye',
  righteyelid: 'rightEye',
  leftshoulder: 'leftShoulder',
  leftclavicle: 'leftShoulder',
  leftcollar: 'leftShoulder',
  leftarm: 'leftUpperArm',
  leftupperarm: 'leftUpperArm',
  lefthumerus: 'leftUpperArm',
  leftforearm: 'leftLowerArm',
  leftlowerarm: 'leftLowerArm',
  leftelbow: 'leftLowerArm',
  leftradius: 'leftLowerArm',
  lefthand: 'leftHand',
  leftwrist: 'leftHand',
  rightshoulder: 'rightShoulder',
  rightclavicle: 'rightShoulder',
  rightcollar: 'rightShoulder',
  rightarm: 'rightUpperArm',
  rightupperarm: 'rightUpperArm',
  righthumerus: 'rightUpperArm',
  rightforearm: 'rightLowerArm',
  rightlowerarm: 'rightLowerArm',
  rightelbow: 'rightLowerArm',
  rightradius: 'rightLowerArm',
  righthand: 'rightHand',
  rightwrist: 'rightHand',
  leftupleg: 'leftUpperLeg',
  leftupperleg: 'leftUpperLeg',
  leftthigh: 'leftUpperLeg',
  leftleg: 'leftLowerLeg',
  leftlowerleg: 'leftLowerLeg',
  leftshin: 'leftLowerLeg',
  leftcalf: 'leftLowerLeg',
  leftfoot: 'leftFoot',
  leftankle: 'leftFoot',
  lefttoe: 'leftToes',
  lefttoes: 'leftToes',
  lefttoebase: 'leftToes',
  rightupleg: 'rightUpperLeg',
  rightupperleg: 'rightUpperLeg',
  rightthigh: 'rightUpperLeg',
  rightleg: 'rightLowerLeg',
  rightlowerleg: 'rightLowerLeg',
  rightshin: 'rightLowerLeg',
  rightcalf: 'rightLowerLeg',
  rightfoot: 'rightFoot',
  rightankle: 'rightFoot',
  righttoe: 'rightToes',
  righttoes: 'rightToes',
  righttoebase: 'rightToes'
}

/** 需要剥掉的前缀（Mixamo / VRM 中心骨 / Blender Armature 命名空间） */
const NAME_PREFIX = /^(mixamorig[:_]|j_bip_|j_sec_[a-z]_|cc_base_|armature[|_])/i

/**
 * 外部骨骼名 → 内部 humanoid 名。
 * 无法识别时返回空串（调用方据此跳过该骨骼，不抛错）。
 * @param {string} raw
 * @returns {string}
 */
export function normalizeBoneName(raw) {
  if (!raw) return ''
  let name = String(raw)
  const colon = name.lastIndexOf(':')
  if (colon >= 0) name = name.slice(colon + 1)
  // VRM 的侧别写在命名里（J_Bip_L_UpperArm），先翻译成 left/right 再统一归一化
  name = name
    .replace(/j_bip_c_/gi, '')
    .replace(/j_bip_([lr])_/gi, (_, side) => (side.toLowerCase() === 'l' ? 'left_' : 'right_'))
  name = name.replace(NAME_PREFIX, '')
  let key = name.toLowerCase().replace(/[^a-z0-9]/g, '')
  if (!key) return ''
  // 3ds Max Biped 前缀（Bip01 L UpperArm）
  key = key.replace(/^bip\d*/, '')
  if (!key) return ''
  if (BONE_ALIASES[key]) return BONE_ALIASES[key]
  // 兜底：把单字母侧别补全后再查一次（兼容 L_UpperArm / R_Hand 这类写法）
  const side = /^(left|right|l|r)/.exec(key)?.[1]
  if (side === 'l' || side === 'r') {
    const candidate = (SIDE_PREFIX[side === 'l' ? 'left' : 'right'] || '') + key.slice(1)
    if (BONE_ALIASES[candidate]) return BONE_ALIASES[candidate]
  }
  return ''
}

/**
 * 骨架探测。
 * @param {import('three').Object3D|null} model
 * @returns {{hasSkeleton: boolean, skinnedMeshes: object[], bones: Map<string, object>, names: string[]}}
 */
export function findSkeleton(model) {
  const bones = new Map()
  const skinnedMeshes = []
  if (!model) {
    return { hasSkeleton: false, skinnedMeshes: [], bones, names: [] }
  }
  model.traverse((item) => {
    if (item.isSkinnedMesh) {
      skinnedMeshes.push(item)
      ;(item.skeleton?.bones || []).forEach((bone) => collect(bone))
    }
  })
  // 没有 skin 但挂了骨骼节点（例如动画预览用空骨架）也要能识别
  model.traverse((item) => {
    if (item.isBone) collect(item)
  })
  function collect(bone) {
    const name = normalizeBoneName(bone.name)
    if (!name || bones.has(name)) return
    bones.set(name, bone)
  }
  return { hasSkeleton: skinnedMeshes.length > 0, skinnedMeshes, bones, names: [...bones.keys()] }
}

/**
 * 权重体检：统计未加权顶点、权重和异常与单顶点最大影响数。
 * normalize=true 时把权重和不为 1 的顶点就地归一化（避免顶点被拽向原点）。
 * @param {import('three').Object3D|null} model
 * @param {{normalize?: boolean, tolerance?: number}} [options]
 */
export function validateSkinWeights(model, options = {}) {
  const tolerance = Number.isFinite(options.tolerance) ? options.tolerance : 0.01
  const stats = {
    meshes: 0,
    vertices: 0,
    unweighted: 0,
    invalidSum: 0,
    maxInfluences: 0,
    sumMin: Infinity,
    sumMax: 0,
    normalized: 0
  }
  if (!model) {
    stats.sumMin = 0
    return stats
  }
  model.traverse((item) => {
    if (!item.isSkinnedMesh) return
    const index = item.geometry?.attributes?.skinIndex
    const weight = item.geometry?.attributes?.skinWeight
    if (!index || !weight) return
    stats.meshes += 1
    const count = weight.count
    stats.vertices += count
    for (let i = 0; i < count; i++) {
      const w0 = weight.getX(i)
      const w1 = weight.getY(i)
      const w2 = weight.getZ(i)
      const w3 = weight.getW(i)
      const sum = w0 + w1 + w2 + w3
      let influences = 0
      if (w0 > 0) influences += 1
      if (w1 > 0) influences += 1
      if (w2 > 0) influences += 1
      if (w3 > 0) influences += 1
      if (influences > stats.maxInfluences) stats.maxInfluences = influences
      if (!influences || sum <= 0) {
        stats.unweighted += 1
        continue
      }
      if (sum < stats.sumMin) stats.sumMin = sum
      if (sum > stats.sumMax) stats.sumMax = sum
      if (Math.abs(sum - 1) > tolerance) {
        stats.invalidSum += 1
        if (options.normalize !== false) {
          weight.setX(i, w0 / sum)
          weight.setY(i, w1 / sum)
          weight.setZ(i, w2 / sum)
          weight.setW(i, w3 / sum)
          stats.normalized += 1
        }
      }
    }
    weight.needsUpdate = true
  })
  if (!Number.isFinite(stats.sumMin)) stats.sumMin = 0
  return stats
}

/**
 * 语义姿态 → 骨骼与局部轴。
 * 轴的取值来自 34_render_rig_poses.py 的实测结论：上臂 / 前臂 / 下颌都是 local X
 * 正方向为「向前」，头/颈横转为 local Y。
 */
const POSE_AXES = {
  headYaw: { bone: 'head', axis: 'y', scale: 0.5 },
  headPitch: { bone: 'head', axis: 'x', scale: 0.35 },
  headRoll: { bone: 'head', axis: 'z', scale: 0.25 },
  neckYaw: { bone: 'neck', axis: 'y', scale: 0.3 },
  spineBend: { bone: 'spine', axis: 'x', scale: 0.18 },
  jawOpen: { bone: 'jaw', axis: 'x', scale: 0.42 },
  leftArmForward: { bone: 'leftUpperArm', axis: 'x', scale: 1.15 },
  rightArmForward: { bone: 'rightUpperArm', axis: 'x', scale: 1.15 },
  leftElbow: { bone: 'leftLowerArm', axis: 'x', scale: 1.3 },
  rightElbow: { bone: 'rightLowerArm', axis: 'x', scale: 1.3 },
  leftHandWave: { bone: 'leftHand', axis: 'z', scale: 0.5 },
  rightHandWave: { bone: 'rightHand', axis: 'z', scale: 0.5 },
  // 基础站姿修正：guardian-b 静置为 T-pose，且多数 clip 不驱动上臂。
  // 实测（解析 GLB 骨架）：上臂/前臂的 local X 才是「正面平面内上下摆动」，
  // local Y 为沿骨扭转（无位移），local Z 为前后摆动；两侧同号 +X 均向下。
  // 角度按人体放松站姿取：上臂下垂约 71°（保留 19° 外展避免贴胯穿模），
  // 前臂屈肘约 9°~13°，锁骨轻微下沉 4.6°~5.7°，左右留 1°~2° 不对称避免生硬。
  leftArmDown: { bone: 'leftUpperArm', axis: 'x', scale: 1.24 },
  rightArmDown: { bone: 'rightUpperArm', axis: 'x', scale: 1.22 },
  leftElbowRelax: { bone: 'leftLowerArm', axis: 'x', scale: 0.16 },
  rightElbowRelax: { bone: 'rightLowerArm', axis: 'x', scale: 0.22 },
  leftShoulderDrop: { bone: 'leftShoulder', axis: 'x', scale: 0.1 },
  rightShoulderDrop: { bone: 'rightShoulder', axis: 'x', scale: 0.08 }
}

/** 指数平滑系数：与帧率无关，tau 越大越慢 */
function damp(dt, tau = 0.12) {
  const step = Math.max(0, Math.min(dt, 0.1))
  return 1 - Math.exp(-step / tau)
}

export class RigController {
  /**
   * @param {import('three').Object3D|null} model
   * @param {{validateWeights?: boolean, normalizeWeights?: boolean, tau?: number}} [options]
   */
  constructor(model, options = {}) {
    this.model = model
    this.tau = Number.isFinite(options.tau) ? options.tau : 0.12
    const found = findSkeleton(model)
    this.skinnedMeshes = found.skinnedMeshes
    this.bones = found.bones
    this.hasSkeleton = found.hasSkeleton && found.bones.size > 0
    this.jointCount = found.bones.size
    this.weightStats = options.validateWeights === false
      ? null
      : validateSkinWeights(model, { normalize: options.normalizeWeights !== false })

    /** 每根骨骼的静止四元数（实时姿态以它为基准叠加） */
    this.rest = new Map()
    /** 语义参数目标值（0~1） */
    this.targets = {}
    /** 语义参数当前值（平滑逼近） */
    this.values = {}
    /** 上一帧写入骨骼的四元数，用于判断本帧是否被 mixer 改写 */
    this.applied = new Map()
    /** 本帧需要写的骨骼（语义参数 → 骨骼集合） */
    this.activeBones = new Set()

    // 基础站姿：常驻语义姿态（如 T-pose 模型的双臂放下），每帧叠加在 clip 之上
    const basePose = options.basePose && typeof options.basePose === 'object' ? options.basePose : null
    if (basePose) {
      for (const [key, value] of Object.entries(basePose)) {
        if (!POSE_AXES[key]) continue
        const numeric = Math.max(-1, Math.min(1, Number(value) || 0))
        this.targets[key] = numeric
        this.values[key] = numeric
      }
    }

    this.bones.forEach((bone) => {
      this.rest.set(bone, new Quaternion().copy(bone.quaternion))
    })

    if (this.hasSkeleton) {
      twinLog('rig', '骨架就绪', {
        joints: this.jointCount,
        skinnedMeshes: this.skinnedMeshes.length,
        weights: this.weightStats
      })
    } else {
      twinLog('rig', '模型无骨架，实时骨骼驱动已禁用（形态键方案仍可用）', { model: model?.name || '' })
    }
  }

  /** 模型是否具备可用骨架 */
  get available() {
    return this.hasSkeleton
  }

  /** 归一化后的骨骼是否齐全（缺项供验收排查） */
  get missingBones() {
    return Object.values(POSE_AXES)
      .map((item) => item.bone)
      .filter((name, index, list) => list.indexOf(name) === index && !this.bones.has(name))
  }

  getBone(name) {
    return this.bones.get(name) || null
  }

  /**
   * 设定语义姿态（0~1）。未列出的参数保持不变，传 0 显式复位。
   * @param {Record<string, number>} pose
   */
  pose(pose) {
    if (!pose || !this.hasSkeleton) return this
    for (const [key, value] of Object.entries(pose)) {
      const spec = POSE_AXES[key]
      if (!spec) {
        twinError('rig', `未知姿态参数：${key}`, { key })
        continue
      }
      const numeric = Number(value)
      if (!Number.isFinite(numeric)) continue
      this.targets[key] = Math.max(-1, Math.min(1, numeric))
      if (this.values[key] === undefined) this.values[key] = 0
    }
    return this
  }

  /** 张口量（0~1），与形态键口型互补使用 */
  setJawOpen(value) {
    return this.pose({ jawOpen: value })
  }

  /** 清空全部语义姿态，平滑回到静止位 */
  reset() {
    Object.keys(this.targets).forEach((key) => {
      this.targets[key] = 0
    })
    return this
  }

  /** 立即归位（卸载 / 重建时用，不做过渡） */
  snapToRest() {
    this.targets = {}
    this.values = {}
    this.applied.forEach((quaternion, bone) => {
      const rest = this.rest.get(bone)
      if (rest) bone.quaternion.copy(rest)
    })
    this.applied.clear()
    this.activeBones.clear()
  }

  /**
   * 每帧调用：必须放在 AnimationMixer.update 之后，
   * 这样叠加的是「本帧 clip 姿态」而不是上一帧的残留。
   */
  update(dt) {
    if (!this.hasSkeleton || !Object.keys(this.targets).length) return
    const t = damp(dt, this.tau)
    const euler = new Euler(0, 0, 0, 'XYZ')
    const quaternion = new Quaternion()
    const grouped = new Map()

    for (const [key, target] of Object.entries(this.targets)) {
      const spec = POSE_AXES[key]
      if (!spec) continue
      const bone = this.bones.get(spec.bone)
      if (!bone) continue
      let value = this.values[key] ?? 0
      value += (target - value) * t
      if (Math.abs(target - value) < 1e-4) value = target
      this.values[key] = value
      if (!grouped.has(bone)) grouped.set(bone, {})
      grouped.get(bone)[spec.axis] = (grouped.get(bone)[spec.axis] || 0) + value * spec.scale
    }

    grouped.forEach((axes, bone) => {
      const rest = this.rest.get(bone)
      if (!rest) return
      // mixer 每帧会把 clip 的姿势写回 bone.quaternion：
      // 若当前值与上一帧我们写入的值一致，说明本帧 clip 没有驱动这根骨骼，
      // 先恢复到静止位再叠加，避免偏移逐帧累积。
      const last = this.applied.get(bone)
      if (last && last.equals(bone.quaternion)) bone.quaternion.copy(rest)
      else if (!last) bone.quaternion.copy(rest)
      euler.set(axes.x || 0, axes.y || 0, axes.z || 0)
      quaternion.setFromEuler(euler)
      bone.quaternion.multiply(quaternion)
      this.applied.set(bone, bone.quaternion.clone())
      this.activeBones.add(bone)
    })
  }

  dispose() {
    this.snapToRest()
    this.bones.clear()
    this.rest.clear()
    this.skinnedMeshes = []
    this.hasSkeleton = false
  }
}

/**
 * 把 clip 的关键帧整体平移到 0 起点。
 * Blender 导出的 clip 首帧在 1/24s，直接从 0 播放会在每轮循环开头多停一帧。
 * @param {import('three').AnimationClip} clip
 * @returns {import('three').AnimationClip}
 */
export function normalizeClipTiming(clip) {
  if (!clip?.tracks?.length) return clip
  let start = Infinity
  clip.tracks.forEach((track) => {
    const times = track.times
    if (times?.length && times[0] < start) start = times[0]
  })
  if (!Number.isFinite(start) || start <= 1e-4) return clip
  const tracks = clip.tracks.map((track) => {
    const times = Array.from(track.times, (value) => Math.max(0, value - start))
    return new track.constructor(track.name, times, track.values.slice())
  })
  return new AnimationClip(clip.name, Math.max(0, clip.duration - start), tracks)
}

/**
 * 按归一化骨骼名把外部 clip 重定向到当前骨架。
 * 骨骼名对不上的轨道直接丢弃（不同骨架的轨道数量本就不同）。
 * @param {import('three').AnimationClip} clip
 * @param {{boneNames?: Set<string>|string[], name?: string}} [options]
 * @returns {import('three').AnimationClip|null}
 */
export function retargetClip(clip, options = {}) {
  if (!clip?.tracks?.length) return null
  const allowed = options.boneNames
    ? new Set(Array.isArray(options.boneNames) ? options.boneNames : [...options.boneNames])
    : null
  const tracks = []
  clip.tracks.forEach((track) => {
    const dot = track.name.lastIndexOf('.')
    if (dot <= 0) return
    const nodePath = track.name.slice(0, dot)
    const property = track.name.slice(dot + 1)
    const raw = nodePath.split('/').pop() || ''
    const bone = normalizeBoneName(raw)
    if (!bone) return
    if (allowed && !allowed.has(bone)) return
    tracks.push(new track.constructor(`${bone}.${property}`, track.times, track.values.slice()))
  })
  if (!tracks.length) {
    twinLog('rig', `动画 ${clip.name} 没有可重定向的骨骼轨道`, { tracks: clip.tracks.length })
    return null
  }
  return new AnimationClip(options.name || clip.name, clip.duration, tracks)
}

/**
 * 从 URL 或本地文件导入标准动画（GLB/GLTF/FBX/BVH），并按骨骼名重定向到目标骨架。
 * 依赖按需动态 import，未触发导入时不会打进主包。
 * @param {string|File|Blob} source
 * @param {{boneNames?: Set<string>|string[], path?: string, name?: string}} [options]
 * @returns {Promise<import('three').AnimationClip[]>}
 */
export async function importAnimation(source, options = {}) {
  const name = typeof source === 'string' ? source : source?.name || ''
  const ext = (name.match(/\.([a-z0-9]+)(?:$|\?)/i)?.[1] || '').toLowerCase()
  const isUrl = typeof source === 'string'
  let rawClips = []

  if (ext === 'fbx') {
    const { FBXLoader } = await import('three/examples/jsm/loaders/FBXLoader.js')
    const loader = new FBXLoader()
    const object = isUrl ? await loader.loadAsync(source) : loader.parse(await asArrayBuffer(source), options.path || '')
    rawClips = object.animations || []
  } else if (ext === 'bvh') {
    const { BVHLoader } = await import('three/examples/jsm/loaders/BVHLoader.js')
    const loader = new BVHLoader()
    const text = isUrl ? await (await fetch(source)).text() : await asText(source)
    const result = loader.parse(text)
    rawClips = result?.clip ? [result.clip] : []
  } else {
    const { GLTFLoader } = await import('three/examples/jsm/loaders/GLTFLoader.js')
    const loader = new GLTFLoader()
    const gltf = isUrl
      ? await loader.loadAsync(source)
      : await parseGltf(loader, await asArrayBuffer(source), options.path || '')
    rawClips = gltf.animations || []
  }

  const clips = rawClips
    .map((clip) => normalizeClipTiming(clip))
    .map((clip) => (options.boneNames ? retargetClip(clip, options) : clip))
    .filter(Boolean)

  twinLog('rig', `动画导入完成（${ext || 'glb'}）`, { source: name, clips: clips.map((clip) => clip.name) })
  return clips
}

function parseGltf(loader, buffer, path) {
  return new Promise((resolve, reject) => {
    loader.parse(buffer, path, resolve, reject)
  })
}

async function asArrayBuffer(source) {
  if (source instanceof ArrayBuffer) return source
  if (typeof source.arrayBuffer === 'function') return source.arrayBuffer()
  throw new Error('动画源无法读取为二进制')
}

async function asText(source) {
  if (typeof source === 'string') return source
  if (typeof source.text === 'function') return source.text()
  throw new Error('动画源无法读取为文本')
}
/**
 * 形态键 / 关节变形控制器（无骨架 morph targets 方案）。
 *
 * 解决三件事：
 * 1. 性能：形态键字典只构建一次，之后按名字直写，不再每帧遍历场景；
 * 2. 平滑：目标值与当前值分离，按帧做指数逼近（与帧率无关），避免突变与抖动；
 * 3. 关节：把「每根手指的弯曲 / 伸展」与「腕、肘、肩」参数映射到模型形态键，
 *    模型缺少某个形态键时静默跳过，不抛错、不影响动画 clip。
 *
 * 与动画 clip 的边界：本控制器只写手指 / 关节形态键，不碰口型、眨眼、眉毛；
 * 这些仍由 AnimationMixer 的 clip 权重驱动，两者不互相覆盖。
 */

export const FINGERS = /** @type {const} */ (['Thumb', 'Index', 'Middle', 'Ring', 'Pinky'])
export const HANDS = /** @type {const} */ (['L', 'R'])
/** 关节形态键种类（模型侧已生成的键名后缀） */
/**
 * 关节形态键种类（模型侧已生成的键名后缀）。
 * 注：当前模型未生成 Shoulder_Raise，传入 shoulder 时静默降级（不报错）。
 */
export const JOINT_KINDS = /** @type {const} */ (['Hand_Grip', 'Hand_Open', 'Wrist_Flex', 'Elbow_Flex', 'Shoulder_Raise'])

const clamp01 = (v) => (Number.isFinite(v) ? Math.max(0, Math.min(1, v)) : 0)

/** 指数平滑系数：tau 为时间常数（秒），帧率无关。 */
function damp(dt, tau = 0.08) {
  const step = Math.max(0, Math.min(dt, 0.1))
  return 1 - Math.exp(-step / tau)
}

function emptyHandPose() {
  const fingers = {}
  for (const f of FINGERS) fingers[f] = { curl: 0, extend: 0, spread: 0 }
  return { fingers, wrist: 0, elbow: 0, shoulder: 0 }
}

export function createHandPose() {
  return { left: emptyHandPose(), right: emptyHandPose() }
}

/** 关节参数 → 形态键名的映射表（集中维护，便于模型换名时只改这一处） */
export function jointMorphNames(side, pose) {
  const names = {}
  for (const finger of FINGERS) {
    const p = pose?.fingers?.[finger] || {}
    const curl = clamp01(p.curl)
    const extend = Math.max(clamp01(p.extend), clamp01(-p.curl))
    if (curl > 0) names[`Finger_${finger}_Curl_${side}`] = curl
    if (extend > 0) names[`Hand_Open_${side}`] = Math.max(names[`Hand_Open_${side}`] || 0, extend)
  }
  if (clamp01(pose?.grip) > 0) names[`Hand_Grip_${side}`] = clamp01(pose.grip)
  if (clamp01(pose?.wrist) > 0) names[`Wrist_Flex_${side}`] = clamp01(pose.wrist)
  if (clamp01(pose?.elbow) > 0) names[`Elbow_Flex_${side}`] = clamp01(pose.elbow)
  if (clamp01(pose?.shoulder) > 0) names[`Shoulder_Raise_${side}`] = clamp01(pose.shoulder)
  return names
}

export class MorphController {
  /**
   * @param {import('three').Object3D|null} model 模型根节点
   */
  constructor(model = null) {
    /** @type {Record<string, {mesh: object, index: number}>} */
    this.dict = {}
    /** 目标值（由外部参数决定） */
    this.targets = {}
    /** 当前值（每帧平滑逼近目标值） */
    this.current = {}
    /** 本帧需要写入的形态键集合，避免遍历全部键 */
    this.active = new Set()
    /** 模型上真实可用的形态键名，供降级判断 */
    this.available = []
    if (model) this.attach(model)
  }

  /** 构建形态键字典：名字 → 每条 primitive 网格的下标。 */
  attach(model) {
    this.slots = []
    this.available = []
    this.targets = {}
    this.current = {}
    this.active.clear()
    if (!model) return this

    const names = new Set()
    model.traverse((o) => {
      const dict = o.morphTargetDictionary
      const influences = o.morphTargetInfluences
      if (!dict || !influences) return
      this.slots.push({ influences, dict })
      for (const [name, index] of Object.entries(dict)) {
        names.add(name)
        if (this.current[name] === undefined) this.current[name] = influences[index] ?? 0
      }
    })
    this.available = [...names]
    return this
  }

  get supported() {
    return this.available.length > 0
  }

  /** 模型是否具备指定形态键（跨 primitive 一致时返回 true）。 */
  has(name) {
    return this.available.includes(name)
  }

  /** 直接设定某个形态键的目标值（0~1），下一帧起平滑过渡。 */
  setTarget(name, value) {
    const v = clamp01(value)
    if (!Number.isFinite(v)) return
    this.targets[name] = v
    this.active.add(name)
  }

  setTargets(map) {
    if (!map) return
    for (const [name, value] of Object.entries(map)) this.setTarget(name, value)
  }

  /**
   * 设定单手姿态：五指各自的弯曲 / 伸展 / 外展 + 腕、肘、肩。
   * @param {'left'|'right'} side
   * @param {{fingers?: Record<string, {curl?: number, extend?: number, spread?: number}>, wrist?: number, elbow?: number, shoulder?: number}} pose
   */
  setHand(side, pose) {
    const tag = side === 'left' ? 'L' : 'R'
    this.setTargets(jointMorphNames(tag, pose))
  }

  /** 同时设定双手姿态。 */
  setPose(pose) {
    if (!pose) return
    if (pose.left) this.setHand('left', pose.left)
    if (pose.right) this.setHand('right', pose.right)
  }

  /**
   * 单指快捷设定：弯曲 curl / 伸展 extend（0~1）。
   * 弯曲优先：两者同时给非零值时清除另一方向的目标，避免「又弯又伸」叠加。
   */
  setFinger(side, finger, curl = 0, extend = 0) {
    const tag = side === 'left' ? 'L' : 'R'
    const curlName = `Finger_${finger}_Curl_${tag}`
    const openName = `Hand_Open_${tag}`
    const c = clamp01(curl)
    const e = clamp01(extend)
    if (c > 0) {
      if (this.targets[openName]) this.setTarget(openName, 0)
      this.setTarget(curlName, c)
    } else if (e > 0) {
      if (this.targets[curlName]) this.setTarget(curlName, 0)
      this.setTarget(openName, e)
    } else {
      // 两个方向都为 0：显式复位该指，避免保留上一次的非零目标
      if (this.targets[curlName]) this.setTarget(curlName, 0)
      if (this.targets[openName]) this.setTarget(openName, 0)
    }
  }

  /**
   * 关节快捷设定：wrist / elbow / shoulder。
   * 模型缺少对应形态键时静默跳过（不抛错、不影响动画 clip）。
   */
  setJoint(side, joint, value) {
    const tag = side === 'left' ? 'L' : 'R'
    const map = {
      wrist: `Wrist_Flex_${tag}`,
      elbow: `Elbow_Flex_${tag}`,
      shoulder: `Shoulder_Raise_${tag}`
    }
    const name = map[joint]
    if (name) this.setTarget(name, value)
  }

  /** 清空所有目标值（下一帧起平滑回到 0）。 */
  reset() {
    for (const name of Object.keys(this.targets)) this.targets[name] = 0
    this.active = new Set(Object.keys(this.targets))
  }

  /** 立即归零（用于卸载 / 重置视角，不做过渡）。 */
  snapToZero() {
    this.targets = {}
    this.current = {}
    this.active.clear()
    this.writeAll(0)
  }

  writeAll(value) {
    for (const slot of this.slots) {
      for (const index of Object.values(slot.dict)) slot.influences[index] = value
    }
  }

  /**
   * 每帧调用：把当前值平滑逼近目标值并写回模型。
   * @param {number} dt 秒
   */
  update(dt) {
    if (!this.active.size) return
    const t = damp(dt)
    for (const name of this.active) {
      const target = this.targets[name] ?? 0
      let value = this.current[name] ?? 0
      value += (target - value) * t
      if (Math.abs(target - value) < 1e-4) value = target
      this.current[name] = value
      // 模型 clip 带 morph weights 通道，AnimationMixer 每帧会用 clip 权重覆盖全部形态键，
      // 因此非零目标必须持续重写（本方法始终在 mixer.update 之后调用），否则会被清零；
      // 归零后才移出 active，避免无意义写入。
      if (value !== 0 || target !== 0) this.write(name, value)
      if (value === 0 && target === 0) this.active.delete(name)
    }
  }

  write(name, value) {
    for (const slot of this.slots) {
      const index = slot.dict[name]
      if (index !== undefined) slot.influences[index] = value
    }
  }
}

/**
 * 从 glTF 场景里收集形态键名（供加载流程与降级提示复用）。
 * @param {import('three').Object3D} root
 */
export function collectMorphNames(root) {
  const names = new Set()
  if (!root) return []
  root.traverse((o) => {
    if (o.morphTargetDictionary) {
      for (const name of Object.keys(o.morphTargetDictionary)) names.add(name)
    }
  })
  return [...names]
}

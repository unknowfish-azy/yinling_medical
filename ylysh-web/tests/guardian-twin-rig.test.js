// @vitest-environment happy-dom
/**
 * 骨骼绑定与实时驱动测试。
 *
 * 盯住五条底线：
 *   1. 外部骨骼名（Mixamo / VRM / 3ds Max）能归一化到内部 humanoid 命名；
 *   2. 骨架探测能识别 skin 与骨骼节点；
 *   3. 权重体检能发现未加权 / 权重和异常，并把异常权重归一化到 1；
 *   4. 语义姿态能驱动骨骼，复位后回到静止位，且不逐帧累积；
 *   5. 标准动画 clip 能按骨骼名重定向，时间轴能归零。
 */
import { describe, it, expect } from 'vitest'
import {
  AnimationClip,
  Bone,
  BoxGeometry,
  Float32BufferAttribute,
  Group,
  MeshStandardMaterial,
  QuaternionKeyframeTrack,
  Skeleton,
  SkinnedMesh,
  Uint16BufferAttribute,
  VectorKeyframeTrack
} from 'three'
import {
  RigController,
  findSkeleton,
  normalizeBoneName,
  normalizeClipTiming,
  retargetClip,
  validateSkinWeights
} from '../src/three/guardianTwin/rigController'

/** 构造一个带 skin 属性的网格，用真实 SkinnedMesh / Skeleton 走通探测路径 */
function buildSkinned(names) {
  const geometry = new BoxGeometry(1, 1, 1)
  const count = geometry.attributes.position.count
  const index = []
  const weight = []
  for (let i = 0; i < count; i++) {
    index.push(0, 0, 0, 0)
    weight.push(1, 0, 0, 0)
  }
  geometry.setAttribute('skinIndex', new Uint16BufferAttribute(index, 4))
  geometry.setAttribute('skinWeight', new Float32BufferAttribute(weight, 4))
  const bones = names.map((name) => {
    const bone = new Bone()
    bone.name = name
    return bone
  })
  const skeleton = new Skeleton(bones)
  const mesh = new SkinnedMesh(geometry, new MeshStandardMaterial())
  mesh.name = 'DH_ElderFemale'
  mesh.bind(skeleton)
  return { mesh, bones, geometry }
}

describe('骨骼名归一化', () => {
  it('Mixamo / VRM / 3ds Max / 内部命名都能映射到 humanoid 名', () => {
    const cases = {
      'mixamorig:Hips': 'hips',
      'mixamorig:LeftArm': 'leftUpperArm',
      'mixamorig:LeftForeArm': 'leftLowerArm',
      'mixamorig:RightUpLeg': 'rightUpperLeg',
      'J_Bip_C_Hips': 'hips',
      'J_Bip_L_UpperArm': 'leftUpperArm',
      'J_Bip_R_Foot': 'rightFoot',
      'Bip01 L UpperArm': 'leftUpperArm',
      'L_Clavicle': 'leftShoulder',
      leftUpperArm: 'leftUpperArm',
      head: 'head'
    }
    for (const [raw, expected] of Object.entries(cases)) {
      expect(normalizeBoneName(raw), raw).toBe(expected)
    }
    // 无法识别的名字返回空串，调用方据此跳过，不抛错
    expect(normalizeBoneName('Bone_042')).toBe('')
    expect(normalizeBoneName('')).toBe('')
  })
})

describe('骨架探测与权重体检', () => {
  it('识别 skinned mesh 与骨骼，并统计权重分布', () => {
    const { mesh } = buildSkinned(['Hips', 'Spine', 'LeftUpperArm'])
    const model = new Group()
    model.add(mesh)

    const found = findSkeleton(model)
    expect(found.hasSkeleton).toBe(true)
    expect(found.skinnedMeshes).toHaveLength(1)
    expect(found.names).toEqual(expect.arrayContaining(['hips', 'spine', 'leftUpperArm']))

    const stats = validateSkinWeights(model, { normalize: false })
    expect(stats.vertices).toBe(mesh.geometry.attributes.position.count)
    expect(stats.unweighted).toBe(0)
    expect(stats.invalidSum).toBe(0)
    expect(stats.maxInfluences).toBe(1)
    expect(stats.sumMin).toBeCloseTo(1, 5)
  })

  it('权重和不为 1 时计为异常，并在 normalize 后修正为 1', () => {
    const { mesh, geometry } = buildSkinned(['Hips'])
    const weight = geometry.attributes.skinWeight
    weight.setXYZW(1, 0.5, 0.3, 0, 0)
    weight.needsUpdate = true
    const model = new Group()
    model.add(mesh)

    const stats = validateSkinWeights(model, { normalize: true })
    expect(stats.invalidSum).toBe(1)
    expect(stats.normalized).toBe(1)
    expect(weight.getX(1) + weight.getY(1) + weight.getZ(1) + weight.getW(1)).toBeCloseTo(1, 5)
    expect(weight.getX(1)).toBeCloseTo(0.625, 5)
    expect(stats.maxInfluences).toBe(2)
  })

  it('权重全为 0 的顶点计为未加权', () => {
    const { mesh, geometry } = buildSkinned(['Hips'])
    geometry.attributes.skinWeight.setXYZW(2, 0, 0, 0, 0)
    const model = new Group()
    model.add(mesh)
    expect(validateSkinWeights(model, { normalize: false }).unweighted).toBe(1)
  })
})

describe('RigController 实时驱动', () => {
  function buildRig() {
    const { mesh, bones } = buildSkinned(['leftUpperArm', 'leftLowerArm', 'head', 'jaw'])
    const model = new Group()
    model.add(mesh)
    const rig = new RigController(model)
    return { rig, model, bones }
  }

  it('语义姿态驱动对应骨骼，复位后回到静止位', () => {
    const { rig } = buildRig()
    const arm = rig.getBone('leftUpperArm')
    const rest = arm.quaternion.clone()

    expect(rig.available).toBe(true)
    expect(rig.jointCount).toBe(4)

    rig.pose({ leftArmForward: 1 })
    rig.update(0.1)
    expect(arm.quaternion.angleTo(rest)).toBeGreaterThan(0.2)
    // 没有姿态参数的骨骼不受影响
    expect(rig.getBone('head').quaternion.angleTo(rest)).toBeCloseTo(0, 5)

    rig.reset()
    for (let i = 0; i < 40; i++) rig.update(0.1)
    expect(arm.quaternion.angleTo(rest)).toBeLessThan(0.02)
  })

  it('basePose 常驻姿态把 T-pose 双臂放下，且逐帧不累积', () => {
    const { mesh } = buildSkinned(['leftUpperArm', 'rightUpperArm'])
    const model = new Group()
    model.add(mesh)
    const rig = new RigController(model, {
      basePose: { leftArmDown: 1, rightArmDown: 1 }
    })
    const left = rig.getBone('leftUpperArm')
    const right = rig.getBone('rightUpperArm')
    const restLeft = left.quaternion.clone()
    const restRight = right.quaternion.clone()

    rig.update(0.1)
    const firstLeft = left.quaternion.angleTo(restLeft)
    const firstRight = right.quaternion.angleTo(restRight)
    expect(firstLeft).toBeGreaterThan(0.5)
    expect(firstRight).toBeGreaterThan(0.5)

    // 连续多帧应稳定在同一姿态，不叠加偏移
    for (let i = 0; i < 5; i++) rig.update(0.1)
    expect(left.quaternion.angleTo(restLeft)).toBeCloseTo(firstLeft, 3)
    expect(right.quaternion.angleTo(restRight)).toBeCloseTo(firstRight, 3)
  })

  it('多次叠加不会累积偏移（每帧先回静止位再叠加）', () => {
    const { rig } = buildRig()
    const arm = rig.getBone('leftUpperArm')
    const rest = arm.quaternion.clone()

    rig.pose({ leftArmForward: 1 })
    for (let i = 0; i < 60; i++) rig.update(0.05)
    const first = arm.quaternion.angleTo(rest)

    for (let i = 0; i < 60; i++) rig.update(0.05)
    expect(arm.quaternion.angleTo(rest)).toBeCloseTo(first, 3)
  })

  it('setJawOpen 作用于下颌骨骼，未知参数被忽略', () => {
    const { rig } = buildRig()
    const jaw = rig.getBone('jaw')
    const rest = jaw.quaternion.clone()

    rig.setJawOpen(1)
    for (let i = 0; i < 30; i++) rig.update(0.1)
    expect(jaw.quaternion.angleTo(rest)).toBeGreaterThan(0.05)

    rig.pose({ notAThing: 1 })
    expect(rig.targets.notAThing).toBeUndefined()
  })

  it('无骨架模型降级为不可用，不抛错', () => {
    const rig = new RigController(new Group())
    expect(rig.available).toBe(false)
    expect(rig.pose({ headYaw: 1 })).toBe(rig)
    expect(() => rig.update(0.016)).not.toThrow()
    expect(rig.getBone('head')).toBeNull()
  })
})

describe('标准动画导入与重定向', () => {
  it('按归一化骨骼名重定向轨道，未知骨骼直接丢弃', () => {
    const clip = new AnimationClip('wave', 2, [
      new QuaternionKeyframeTrack('mixamorig:LeftArm.quaternion', [0, 2], [0, 0, 0, 1, 0, 0, 0, 1]),
      new QuaternionKeyframeTrack('Armature/J_Bip_R_UpperArm.quaternion', [0, 2], [0, 0, 0, 1, 0, 0, 0, 1]),
      new QuaternionKeyframeTrack('Bone_Unknown.quaternion', [0, 2], [0, 0, 0, 1, 0, 0, 0, 1])
    ])

    const out = retargetClip(clip, { boneNames: ['leftUpperArm', 'rightUpperArm'] })
    expect(out.name).toBe('wave')
    expect(out.tracks.map((track) => track.name)).toEqual([
      'leftUpperArm.quaternion',
      'rightUpperArm.quaternion'
    ])

    // 目标骨架完全没有对应骨骼时返回 null，由调用方跳过
    expect(retargetClip(clip, { boneNames: ['head'] })).toBeNull()
  })

  it('时间轴归零：首帧在 1/24s 的 clip 平移到 0 起点', () => {
    const clip = new AnimationClip('idle', 2, [
      new VectorKeyframeTrack('a.position', [0.0417, 1.0417], new Float32Array(6))
    ])
    const out = normalizeClipTiming(clip)
    expect(out.tracks[0].times[0]).toBeCloseTo(0, 5)
    expect(out.duration).toBeCloseTo(1.9583, 3)
    // 已经归零的 clip 原样返回，避免重复拷贝
    expect(normalizeClipTiming(out)).toBe(out)
  })
})
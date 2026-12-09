/**
 * 无骨架形态键（morph targets）手指 / 关节控制层回归。
 *
 * 覆盖：
 * 1. 形态键字典构建与 available 收集（多 primitive）；
 * 2. 单指弯曲 / 伸展参数映射，以及两者互斥（不叠加）；
 * 3. 关节（腕 / 肘 / 肩）映射，模型缺键时静默降级；
 * 4. 目标值 → 当前值的指数平滑收敛（帧率无关、无跳变）；
 * 5. reset / snapToZero 语义；
 * 6. AnimationController 的手指 / 关节 API 委托。
 */
import { describe, expect, it, vi } from 'vitest'
import { BoxGeometry, Group, Mesh, MeshStandardMaterial } from 'three'
import {
  MorphController,
  collectMorphNames,
  createHandPose,
  jointMorphNames,
  FINGERS
} from '../src/three/guardianTwin/morphController'
import { AnimationController } from '../src/three/guardianTwin/animationController'

/** 造一个带形态键的网格：名字 → 下标，权重数组与模型导出生效后的结构一致 */
function morphMesh(names) {
  const mesh = new Mesh(new BoxGeometry(1, 1, 1), new MeshStandardMaterial())
  mesh.morphTargetDictionary = {}
  mesh.morphTargetInfluences = names.map(() => 0)
  names.forEach((name, index) => {
    mesh.morphTargetDictionary[name] = index
  })
  return mesh
}

/** 模型侧真实存在的关节 / 手指形态键（与 09_add_joint_morphs.py 生成结果一致） */
function modelNames() {
  const names = []
  for (const side of ['L', 'R']) {
    for (const finger of FINGERS) names.push(`Finger_${finger}_Curl_${side}`)
    names.push(`Hand_Grip_${side}`, `Hand_Open_${side}`, `Wrist_Flex_${side}`, `Elbow_Flex_${side}`)
  }
  return names
}

describe('MorphController.attach', () => {
  it('收集全部形态键名并登记每条 primitive 的写入槽', () => {
    const model = new Group()
    model.add(morphMesh(['Finger_Index_Curl_L', 'Hand_Open_L']))
    model.add(morphMesh(['Finger_Index_Curl_L', 'Hand_Open_L']))
    const ctl = new MorphController(model)
    expect(ctl.available).toHaveLength(2)
    expect(ctl.slots).toHaveLength(2)
    expect(ctl.supported).toBe(true)
    expect(ctl.has('Hand_Open_L')).toBe(true)
    expect(ctl.has('Nope')).toBe(false)
  })

  it('空模型不报错，supported 为 false', () => {
    const ctl = new MorphController(null)
    expect(ctl.supported).toBe(false)
    expect(ctl.available).toEqual([])
    expect(() => ctl.update(1 / 60)).not.toThrow()
  })
})

describe('jointMorphNames 映射', () => {
  it('五指弯曲各自映射到独立形态键', () => {
    const names = jointMorphNames('L', {
      fingers: {
        Index: { curl: 0.8 },
        Middle: { curl: 0.5 }
      }
    })
    expect(names).toMatchObject({ Finger_Index_Curl_L: 0.8, Finger_Middle_Curl_L: 0.5 })
    expect(names.Finger_Thumb_Curl_L).toBeUndefined()
  })

  it('伸展映射到整手 Hand_Open，并与负 curl 等价', () => {
    expect(jointMorphNames('R', { fingers: { Thumb: { extend: 0.6 } } })).toMatchObject({
      Hand_Open_R: 0.6
    })
    expect(jointMorphNames('R', { fingers: { Thumb: { curl: -0.4 } } })).toMatchObject({
      Hand_Open_R: 0.4
    })
  })

  it('腕 / 肘 / 握拳 / 肩各自映射', () => {
    const names = jointMorphNames('L', { wrist: 0.3, elbow: 0.7, grip: 0.9, shoulder: 0.2 })
    expect(names).toMatchObject({
      Wrist_Flex_L: 0.3,
      Elbow_Flex_L: 0.7,
      Hand_Grip_L: 0.9,
      Shoulder_Raise_L: 0.2
    })
  })

  it('数值越界被夹到 0~1', () => {
    const names = jointMorphNames('L', { fingers: { Index: { curl: 2 } }, wrist: -1 })
    expect(names.Finger_Index_Curl_L).toBe(1)
    expect(names.Wrist_Flex_L).toBeUndefined()
  })
})

describe('MorphController 手指控制', () => {
  it('setFinger 写入对应手指的弯曲目标', () => {
    const ctl = new MorphController(new Group())
    ctl.attach(new Group())
    ctl.slots = [{ influences: [0], dict: { Finger_Index_Curl_L: 0 } }]
    ctl.setFinger('left', 'Index', 0.75)
    expect(ctl.targets.Finger_Index_Curl_L).toBe(0.75)
  })

  it('弯曲与伸展互斥：后设的方向会清零另一方向', () => {
    const ctl = new MorphController(new Group())
    ctl.slots = [{ influences: [0, 0], dict: { Finger_Index_Curl_L: 0, Hand_Open_L: 1 } }]
    ctl.setFinger('left', 'Index', 0.8)
    expect(ctl.targets.Finger_Index_Curl_L).toBe(0.8)

    ctl.setFinger('left', 'Index', 0, 0.6)
    expect(ctl.targets.Finger_Index_Curl_L).toBe(0)
    expect(ctl.targets.Hand_Open_L).toBe(0.6)
  })

  it('两个方向都为 0 时显式复位，不残留旧目标', () => {
    const ctl = new MorphController(new Group())
    ctl.slots = [{ influences: [0], dict: { Finger_Index_Curl_L: 0 } }]
    ctl.setFinger('left', 'Index', 1)
    expect(ctl.targets.Finger_Index_Curl_L).toBe(1)

    ctl.setFinger('left', 'Index', 0)
    expect(ctl.targets.Finger_Index_Curl_L).toBe(0)
    for (let i = 0; i < 200; i++) ctl.update(1 / 60)
    expect(ctl.current.Finger_Index_Curl_L).toBe(0)
    expect(ctl.active.size).toBe(0)
  })

  it('setHand / setPose 支持整手姿态', () => {
    const ctl = new MorphController(new Group())
    ctl.setHand('right', { fingers: { Pinky: { curl: 1 } }, elbow: 0.4 })
    expect(ctl.targets.Finger_Pinky_Curl_R).toBe(1)
    expect(ctl.targets.Elbow_Flex_R).toBe(0.4)

    const pose = createHandPose()
    pose.left.fingers.Thumb = { curl: 0.5, extend: 0, spread: 0 }
    ctl.setPose(pose)
    expect(ctl.targets.Finger_Thumb_Curl_L).toBe(0.5)
  })

  it('模型缺少 Shoulder_Raise 时 setJoint 静默跳过，不抛错', () => {
    const ctl = new MorphController(new Group())
    ctl.attach(new Group())
    expect(() => ctl.setJoint('left', 'shoulder', 0.5)).not.toThrow()
    expect(ctl.active.has('Shoulder_Raise_L')).toBe(true)
    expect(() => ctl.update(1 / 60)).not.toThrow()
  })
})

describe('MorphController 平滑与生命周期', () => {
  it('目标值按指数平滑逼近，单调且最终收敛', () => {
    const ctl = new MorphController(new Group())
    ctl.slots = [{ influences: [0], dict: { Finger_Index_Curl_L: 0 } }]
    ctl.setFinger('left', 'Index', 1)

    let last = -1
    for (let i = 0; i < 120; i++) {
      ctl.update(1 / 60)
      const value = ctl.current.Finger_Index_Curl_L
      // 平滑逼近单调不减（收敛到目标后保持不变）
      expect(value).toBeGreaterThanOrEqual(last)
      last = value
    }
    expect(last).toBeGreaterThan(0.99)
    expect(ctl.current.Finger_Index_Curl_L).toBe(1)
    // 非零目标必须持续重写（模型 clip 的 weights 通道每帧覆盖形态键），因此仍留在 active
    expect(ctl.active.size).toBe(1)
  })

  it('把权重真正写到模型网格', () => {
    const mesh = morphMesh(['Finger_Index_Curl_L'])
    const model = new Group()
    model.add(mesh)
    const ctl = new MorphController(model)
    ctl.setFinger('left', 'Index', 1)
    for (let i = 0; i < 200; i++) ctl.update(1 / 60)
    expect(mesh.morphTargetInfluences[0]).toBeCloseTo(1, 3)
  })

  it('reset 清空目标并平滑回零', () => {
    const ctl = new MorphController(new Group())
    ctl.slots = [{ influences: [0], dict: { Finger_Index_Curl_L: 0 } }]
    ctl.setFinger('left', 'Index', 1)
    ctl.update(1 / 60)
    ctl.reset()
    expect(ctl.targets.Finger_Index_Curl_L).toBe(0)
    for (let i = 0; i < 200; i++) ctl.update(1 / 60)
    expect(ctl.current.Finger_Index_Curl_L).toBe(0)
    // 归零后才移出 active
    expect(ctl.active.size).toBe(0)
  })

  it('snapToZero 立即把全部权重写 0', () => {
    const mesh = morphMesh(['Finger_Index_Curl_L', 'Hand_Open_L'])
    mesh.morphTargetInfluences[0] = 0.9
    const model = new Group()
    model.add(mesh)
    const ctl = new MorphController(model)
    ctl.snapToZero()
    expect(mesh.morphTargetInfluences).toEqual([0, 0])
    expect(ctl.active.size).toBe(0)
  })
})

describe('collectMorphNames', () => {
  it('跨 primitive 去重收集', () => {
    const model = new Group()
    model.add(morphMesh(['A', 'B']))
    model.add(morphMesh(['B', 'C']))
    expect(collectMorphNames(model).sort()).toEqual(['A', 'B', 'C'])
  })
})

describe('AnimationController 手指 / 关节 API', () => {
  it('setFinger / setJoint / setHandPose / resetJoints 委托给 MorphController', () => {
    const model = new Group()
    model.add(morphMesh(modelNames()))
    const anim = new AnimationController(model, {})
    const spyFinger = vi.spyOn(anim.morph, 'setFinger')
    const spyJoint = vi.spyOn(anim.morph, 'setJoint')
    const spyPose = vi.spyOn(anim.morph, 'setPose')
    const spyReset = vi.spyOn(anim.morph, 'reset')

    anim.setFinger('left', 'Index', 0.6)
    anim.setJoint('right', 'elbow', 0.4)
    anim.setHandPose(createHandPose())
    anim.resetJoints()

    expect(spyFinger).toHaveBeenCalledWith('left', 'Index', 0.6, 0)
    expect(spyJoint).toHaveBeenCalledWith('right', 'elbow', 0.4)
    expect(spyPose).toHaveBeenCalled()
    expect(spyReset).toHaveBeenCalled()
  })

  it('update 同时推进 clip 与形态键平滑', () => {
    const model = new Group()
    model.add(morphMesh(['Finger_Index_Curl_L']))
    const anim = new AnimationController(model, {})
    anim.setFinger('left', 'Index', 1)
    for (let i = 0; i < 200; i++) anim.update(1 / 60)
    expect(model.children[0].morphTargetInfluences[0]).toBeCloseTo(1, 3)
  })

  it('dispose 把形态键归零，不残留权重', () => {
    const mesh = morphMesh(['Finger_Index_Curl_L'])
    mesh.morphTargetInfluences[0] = 0.8
    const model = new Group()
    model.add(mesh)
    const anim = new AnimationController(model, {})
    anim.dispose()
    expect(mesh.morphTargetInfluences[0]).toBe(0)
  })
})

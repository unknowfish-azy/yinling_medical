// @vitest-environment happy-dom
import { describe, expect, it } from 'vitest'
import {
  FaceController,
  FACE_MORPHS,
  MOUTH_GROUP,
  MOUTH_LIMITS,
  EXPRESSIONS
} from '../src/three/guardianTwin/faceController'

/**
 * 造一个假模型：一条 primitive 网格 + 12 个面部形态键。
 * setClip 用来模拟 AnimationMixer 每帧重写 clip 烘焙的权重。
 */
function makeModel(names = FACE_MORPHS) {
  const influences = new Array(names.length).fill(0)
  const dict = Object.fromEntries(names.map((name, index) => [name, index]))
  const mesh = { morphTargetDictionary: dict, morphTargetInfluences: influences }
  const model = { traverse: (cb) => cb(mesh) }
  return {
    model,
    influences,
    dict,
    /** 模拟 clip：每帧写回烘焙值（只写该 clip 真正含有的通道） */
    setClip(map) {
      for (const [name, value] of Object.entries(map)) {
        if (dict[name] !== undefined) influences[dict[name]] = value
      }
    },
    get(name) {
      return influences[dict[name]]
    }
  }
}

/** 跑若干帧，dt 默认 16ms */
function run(face, frames = 120, dt = 1 / 60, beforeFrame) {
  for (let i = 0; i < frames; i += 1) {
    beforeFrame?.(i)
    face.update(dt)
  }
}

// guardian-b 的 Speak clip 实测烘焙值（见 FACE_ASSET_AUDIT.md §4）
const SPEAK_CLIP = {
  Mouth_Open: 0.231,
  Mouth_Wide: 0.375,
  Mouth_O: 0.753,
  Jaw_Open: 0.346,
  Mouth_Close: 0.159
}

describe('FaceController：口型隔离与残留消除', () => {
  it('未播报时，即使 Speak clip 把 Mouth_O 顶到满值，嘴也必须回到自然闭合', () => {
    const fake = makeModel()
    const face = new FaceController(fake.model, { autoBlink: false })

    // 连续 3 秒模拟 Speak clip 每帧重写嘴部权重，但状态不是 speaking
    run(face, 180, 1 / 60, () => fake.setClip(SPEAK_CLIP))

    for (const name of MOUTH_GROUP) {
      expect(fake.get(name)).toBeCloseTo(0, 3)
    }
  })

  it('播报时嘴部通道受上限约束，不会出现 Mouth_O 满值', () => {
    const fake = makeModel()
    const face = new FaceController(fake.model, { autoBlink: false })
    face.setSpeaking(true)
    face.setViseme('O', 1)

    run(face, 120, 1 / 60, () => fake.setClip(SPEAK_CLIP))

    expect(fake.get('Mouth_O')).toBeLessThanOrEqual(MOUTH_LIMITS.Mouth_O + 1e-3)
    expect(fake.get('Mouth_O')).toBeGreaterThan(0.2)
    expect(fake.get('Jaw_Open')).toBeLessThanOrEqual(MOUTH_LIMITS.Jaw_Open + 1e-3)
    expect(fake.get('Mouth_Wide')).toBeLessThanOrEqual(MOUTH_LIMITS.Mouth_Wide + 1e-3)
  })

  it('播报结束后口型平滑归零，clip 的 O 型不复活', () => {
    const fake = makeModel()
    const face = new FaceController(fake.model, { autoBlink: false })
    face.setSpeaking(true)
    face.setViseme('O', 1)
    run(face, 60, 1 / 60, () => fake.setClip(SPEAK_CLIP))
    expect(fake.get('Mouth_O')).toBeGreaterThan(0.2)

    face.setSpeaking(false)
    run(face, 120, 1 / 60, () => fake.setClip(SPEAK_CLIP))

    for (const name of MOUTH_GROUP) expect(fake.get(name)).toBeCloseTo(0, 3)
  })

  it('静音（visemeWeight=0）时张嘴量归零，不停在上一帧', () => {
    const fake = makeModel()
    const face = new FaceController(fake.model, { autoBlink: false })
    face.setSpeaking(true)
    face.setViseme('A', 1)
    run(face, 60)
    expect(fake.get('Mouth_Open')).toBeGreaterThan(0.2)

    face.setViseme('A', 0)
    run(face, 120)
    expect(fake.get('Mouth_Open')).toBeCloseTo(0, 3)
  })

  it('surprise 表情不得强制抬下颌，也不得把嘴撑成 O 型', () => {
    const fake = makeModel()
    const face = new FaceController(fake.model, { autoBlink: false })
    face.setExpression('surprise')
    run(face, 120)

    expect(fake.get('Jaw_Open')).toBeCloseTo(0, 3)
    expect(fake.get('Mouth_O')).toBeCloseTo(0, 3)
    expect(fake.get('Brow_Raise_L')).toBeGreaterThan(0.3)
  })

  it('表情切换会清除上一个表情，不残留', () => {
    const fake = makeModel()
    const face = new FaceController(fake.model, { autoBlink: false })
    face.setExpression('happy')
    run(face, 90)
    expect(fake.get('Smile')).toBeGreaterThan(0.5)

    face.setExpression('neutral')
    run(face, 120)
    expect(fake.get('Smile')).toBeCloseTo(0, 2)
    expect(fake.get('Brow_Raise_L')).toBeCloseTo(0, 2)
  })

  it('clip 未驱动的通道不会因读回自身写入而累积漂移', () => {
    const fake = makeModel()
    const face = new FaceController(fake.model, { autoBlink: false })
    face.setExpression('concerned')
    // Idle_Breathing 不含 weights 通道：influences 不会被 clip 重写
    run(face, 600)

    const expected = EXPRESSIONS.concerned.Brow_Frown
    expect(fake.get('Brow_Frown')).toBeCloseTo(expected, 2)
    expect(fake.get('Brow_Frown')).toBeLessThan(1)
  })

  it('重置立即归零，用于卸载 / 上下文丢失', () => {
    const fake = makeModel()
    const face = new FaceController(fake.model, { autoBlink: false })
    face.setSpeaking(true)
    face.setViseme('O', 1)
    face.setExpression('smile')
    run(face, 60)

    face.resetFace(true)
    for (const name of FACE_MORPHS) expect(fake.get(name)).toBe(0)
  })

  it('缺失 Blink_R 时不报错，眨眼走 Blink_Both', () => {
    const fake = makeModel()
    const face = new FaceController(fake.model, { autoBlink: false })
    expect(face.has('Blink_R')).toBe(false)
    expect(face.has('Blink_Both')).toBe(true)
    face.setBlink(1)
    run(face, 30)
    expect(fake.get('Blink_Both')).toBeGreaterThan(0.8)
  })

  it('自动眨眼会周期性闭上又睁开，且权重不越界', () => {
    const fake = makeModel()
    const face = new FaceController(fake.model, { autoBlink: true })
    let peak = 0
    run(face, 900, 1 / 60, () => {
      peak = Math.max(peak, fake.get('Blink_Both'))
    })
    expect(peak).toBeGreaterThan(0.9)
    // 跑完之后应已睁开
    expect(fake.get('Blink_Both')).toBeLessThan(0.2)
  })

  it('getState 暴露可用键、缺失键与最终权重', () => {
    const face = new FaceController(makeModel().model, { autoBlink: false })
    face.setExpression('smile')
    run(face, 60)
    const state = face.getState()
    expect(state.available).toHaveLength(FACE_MORPHS.length)
    expect(state.missing).toContain('Blink_R')
    expect(state.expression).toBe('smile')
    expect(state.weights.Smile).toBeGreaterThan(0.4)
  })
})
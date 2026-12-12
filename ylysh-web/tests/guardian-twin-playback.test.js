// @vitest-environment happy-dom
/**
 * 动画播放控制测试。
 *
 * 覆盖：播放 / 暂停 / 恢复 / 进度跳转 / 速度 / 循环模式 / 平滑过渡 /
 * 多动作序列衔接，以及 reduced-motion 下不播放 clip 的既有约束。
 */
import { describe, it, expect } from 'vitest'
import {
  AnimationClip,
  BoxGeometry,
  Group,
  LoopPingPong,
  Mesh,
  MeshStandardMaterial
} from 'three'
import { AnimationController } from '../src/three/guardianTwin/animationController'

function buildModel() {
  const model = new Group()
  model.add(new Mesh(new BoxGeometry(1, 1, 1), new MeshStandardMaterial()))
  return model
}

/** clip 时长即测试里的时间基准；空轨道不影响 action 的计时与结束事件 */
function buildClips() {
  const durations = { Idle_Breathing: 4, Greet: 2, Nod: 1, Listen: 3, Speak: 2.5 }
  const clips = {}
  Object.entries(durations).forEach(([name, duration]) => {
    clips[name] = new AnimationClip(name, duration, [])
  })
  return clips
}

describe('AnimationController 播放控制', () => {
  it('play 指定 clip 并返回播放状态，未登记的 clip 返回 false', () => {
    const anim = new AnimationController(buildModel(), buildClips())

    expect(anim.play('Greet')).toBe(true)
    expect(anim.currentName).toBe('Greet')
    const state = anim.getPlaybackState()
    expect(state.clip).toBe('Greet')
    expect(state.duration).toBeCloseTo(2, 5)
    expect(state.playing).toBe(true)
    expect(state.paused).toBe(false)

    expect(anim.play('Not_Exist')).toBe(false)
  })

  it('暂停后时间不再推进，恢复后继续', () => {
    const anim = new AnimationController(buildModel(), buildClips())
    anim.play('Listen')
    anim.update(0.5)
    const before = anim.current.time
    expect(before).toBeGreaterThan(0.1)

    anim.pause()
    anim.update(0.5)
    expect(anim.current.time).toBeCloseTo(before, 5)
    expect(anim.getPlaybackState().paused).toBe(true)
    expect(anim.getPlaybackState().playing).toBe(false)

    anim.resume()
    anim.update(0.2)
    expect(anim.current.time).toBeGreaterThan(before)
    expect(anim.toggle()).toBe(true)
  })

  it('seek 支持秒与比例，并夹在 clip 时长内', () => {
    const anim = new AnimationController(buildModel(), buildClips())
    anim.play('Idle_Breathing')

    expect(anim.seek(3)).toBeCloseTo(3, 5)
    expect(anim.getPlaybackState().progress).toBeCloseTo(0.75, 5)

    anim.seekRatio(0.25)
    expect(anim.current.time).toBeCloseTo(1, 5)

    expect(anim.seek(99)).toBeCloseTo(4, 5)
    expect(anim.seek(-1)).toBe(0)
  })

  it('速度作用于 mixer.timeScale，并夹在 0.1~3 倍', () => {
    const anim = new AnimationController(buildModel(), buildClips())
    anim.play('Speak')

    expect(anim.setSpeed(2)).toBe(2)
    expect(anim.mixer.timeScale).toBe(2)
    expect(anim.getPlaybackState().speed).toBe(2)

    expect(anim.setSpeed(99)).toBe(3)
    expect(anim.setSpeed(0)).toBeCloseTo(0.1, 5)
    expect(anim.setSpeed('abc')).toBeCloseTo(0.1, 5)
  })

  it('循环模式切换会落到 action 上，非法值保持原样', () => {
    const anim = new AnimationController(buildModel(), buildClips())
    anim.play('Nod')

    expect(anim.setLoopMode('pingpong')).toBe('pingpong')
    expect(anim.current.loop).toBe(LoopPingPong)
    expect(anim.getPlaybackState().loop).toBe('pingpong')

    expect(anim.setLoopMode('once')).toBe('once')
    expect(anim.setLoopMode('repeat')).toBe('repeat')
    expect(anim.setLoopMode('nope')).toBe('repeat')
  })

  it('crossFadeTo 切换到另一段动作', () => {
    const anim = new AnimationController(buildModel(), buildClips())
    anim.play('Greet')
    const first = anim.current

    expect(anim.crossFadeTo('Nod', 0.5)).toBe(true)
    expect(anim.currentName).toBe('Nod')
    expect(anim.current).not.toBe(first)
    // 过渡期间两段动作同时有权重（不是硬切）
    anim.update(0.25)
    expect(first.getEffectiveWeight()).toBeLessThan(1)
    expect(anim.current.getEffectiveWeight()).toBeGreaterThan(0)
  })

  it('多动作序列：当前段落结束后自动衔接下一段，全部结束回调一次', () => {
    const anim = new AnimationController(buildModel(), buildClips())
    let ended = 0
    anim.playSequence(['Greet', 'Nod', 'Listen'], { onEnd: () => (ended += 1) })

    expect(anim.currentName).toBe('Greet')
    expect(anim.getPlaybackState().sequence).toMatchObject({ index: 0, total: 3 })

    anim.handleFinished({ action: anim.current })
    expect(anim.currentName).toBe('Nod')
    anim.handleFinished({ action: anim.current })
    expect(anim.currentName).toBe('Listen')
    anim.handleFinished({ action: anim.current })
    expect(ended).toBe(1)
    expect(anim.getPlaybackState().sequence).toBeNull()
  })

  it('序列 loop 时回到第一段继续播放', () => {
    const anim = new AnimationController(buildModel(), buildClips())
    anim.playSequence(['Greet', 'Nod'], { loop: true })

    anim.handleFinished({ action: anim.current })
    expect(anim.currentName).toBe('Nod')
    anim.handleFinished({ action: anim.current })
    expect(anim.currentName).toBe('Greet')
    expect(anim.getPlaybackState().sequence).toMatchObject({ loop: true })
  })

  it('减少动效时不真正播放，但状态仍可读', () => {
    const anim = new AnimationController(buildModel(), buildClips())
    anim.setReduced(true)

    expect(anim.play('Greet')).toBe(false)
    expect(anim.current).toBeNull()
    expect(anim.getPlaybackState().clip).toBe('Greet')
    expect(anim.pause()).toBe(false)
  })

  it('状态机映射保持既有语义（播放控制不改写 STATE_CLIP）', () => {
    const anim = new AnimationController(buildModel(), buildClips())
    anim.play('Greet')
    anim.setState('speaking')
    expect(anim.currentState).toBe('Speak')
    expect(anim.currentName).toBe('Speak')
    // 序列中临时切成 once 不应污染全局默认循环模式
    anim.playSequence(['Greet'])
    expect(anim.loopMode).toBe('repeat')
  })
})
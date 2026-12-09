import { AnimationMixer, LoopRepeat } from 'three'

/**
 * 动画状态机：twinState.character.state → 模型 clip。
 *
 * 约定：
 * 1. 状态只映射到「循环姿态层」，结束后由调用方切回 idle，避免动作叠动作；
 * 2. 切换统一走 crossFade，禁止姿势跳变（V1.0 §4）；
 * 3. 模型自带 9 段 clip（Idle_Breathing/Blink/Listen/Think/Speak/Greet/
 *    Gentle_Smile/Concerned/Nod），语义状态回落到最接近的一段，不额外造空动作。
 */
import { MorphController } from './morphController.js'

const STATE_CLIP = {
  idle: 'Idle_Breathing',
  listening: 'Listen',
  thinking: 'Think',
  speaking: 'Speak',
  alert: 'Concerned',
  reminding: 'Nod',
  confirmed: 'Gentle_Smile',
  concerned: 'Concerned',
  emergency: 'Concerned'
}

/** 表情 → 形态键权重（模型无对应形态键时自动跳过） */
const EXPRESSION_MORPH = {
  neutral: {},
  smile: { Smile: 1 },
  happy: { Smile: 1, Brow_Raise_L: 0.35, Brow_Raise_R: 0.35 },
  concerned: { Brow_Frown: 0.7 },
  alert: { Brow_Raise_L: 0.5, Brow_Raise_R: 0.5 }
}

export class AnimationController {
  constructor(model, clips) {
    this.model = model
    this.mixer = new AnimationMixer(model)
    this.actions = {}
    Object.entries(clips || {}).forEach(([name, clip]) => {
      const action = this.mixer.clipAction(clip)
      action.setLoop(LoopRepeat, Infinity)
      this.actions[name] = action
    })
    this.current = null
    this.currentState = null
    this.expression = 'neutral'
    this.mouthOpen = 0
    this.reduced = false

    this.morphTargets = {}
    model.traverse((item) => {
      const dict = item.morphTargetDictionary
      if (!dict || !item.morphTargetInfluences) return
      Object.entries(dict).forEach(([name, index]) => {
        this.morphTargets[name] = { item, index }
      })
    })
    /** 关节 / 手指形态键控制器（无骨架方案，与 clip 权重互不覆盖） */
    this.morph = new MorphController(model)

    this.setState('idle')
  }

  setReduced(reduced) {
    this.reduced = reduced
    if (reduced) {
      this.current?.stop()
      this.current = null
      this.currentState = null
    } else if (this.currentState) {
      this.setState(this.currentState)
    }
  }

  /** 切状态；reduced-motion 下只保留表情形态键，不播 clip */
  setState(state) {
    const clip = STATE_CLIP[state] || 'idle'
    if (this.currentState === clip) return
    this.currentState = clip

    if (this.reduced) {
      this.current?.stop()
      this.current = null
      return
    }
    const next = this.actions[clip]
    if (!next) return
    if (this.current && this.current !== next) this.current.fadeOut(0.3).stop()
    next.reset().fadeIn(0.3).play()
    this.current = next
  }

  setExpression(name) {
    this.expression = EXPRESSION_MORPH[name] ? name : 'neutral'
    this.applyExpression()
  }

  /** 口型张嘴量（0~1），speaking 时由 useLipSync 驱动 */
  setMouthOpen(value) {
    this.mouthOpen = Math.min(1, Math.max(0, Number(value) || 0))
    this.setMorph('Mouth_Open', this.mouthOpen)
  }

  setBlink(value) {
    this.setMorph('Blink_Both', Math.min(1, Math.max(0, Number(value) || 0)))
  }

  setMorph(name, value) {
    const target = this.morphTargets[name]
    if (!target) return
    target.item.morphTargetInfluences[target.index] = value
  }

  /**
   * 单指独立控制：弯曲 curl / 伸展 extend（0~1），平滑过渡。
   * @param {'left'|'right'} side
   * @param {'Thumb'|'Index'|'Middle'|'Ring'|'Pinky'} finger
   */
  setFinger(side, finger, curl = 0, extend = 0) {
    this.morph.setFinger(side, finger, curl, extend)
  }

  /** 关节控制：wrist / elbow / shoulder（0~1）。 */
  setJoint(side, joint, value) {
    this.morph.setJoint(side, joint, value)
  }

  /** 双手整体姿态（结构与 `createHandPose()` 一致）。 */
  setHandPose(pose) {
    this.morph.setPose(pose)
  }

  /** 清空全部关节 / 手指目标值，平滑回到中立位。 */
  resetJoints() {
    this.morph.reset()
  }

  applyExpression() {
    Object.keys(EXPRESSION_MORPH).forEach((name) => {
      Object.entries(EXPRESSION_MORPH[name]).forEach(([morph, weight]) => {
        if (name === this.expression) this.setMorph(morph, weight)
        else if (morph !== 'Mouth_Open') this.setMorph(morph, 0)
      })
    })
    // 口型优先级最高，避免被表情权重覆盖
    this.setMorph('Mouth_Open', this.mouthOpen)
  }

  update(dt) {
    this.mixer.update(dt)
    // 关节 / 手指形态键平滑逼近目标值（放在 clip 之后，避免与口型/表情权重互相覆盖）
    this.morph.update(dt)
  }

  dispose() {
    this.mixer?.stopAllAction()
    this.mixer?.uncacheRoot?.(this.model)
    this.morph?.snapToZero()
    this.actions = {}
    this.current = null
    this.morphTargets = {}
  }
}

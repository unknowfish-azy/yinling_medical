import { AnimationMixer, LoopOnce, LoopPingPong, LoopRepeat } from 'three'
import { FaceController, EXPRESSIONS } from './faceController.js'

/**
 * 动画状态机 + 播放控制器：twinState.character.state → 模型 clip。
 *
 * 约定：
 * 1. 状态只映射到「循环姿态层」，结束后由调用方切回 idle，避免动作叠动作；
 * 2. 切换统一走 crossFade，禁止姿势跳变（V1.0 §4）；
 * 3. 模型自带 10 段骨骼 clip（Idle_Breathing/Blink/Listen/Think/Speak/Greet/
 *    Gentle_Smile/Concerned/Nod/Remind），语义状态回落到最接近的一段，不额外造空动作。
 *
 * 播放控制层（与状态机共存，互不破坏）：
 * - play / pause / resume / seek / setSpeed / setLoopMode / crossFadeTo；
 * - playSequence：多段动作按顺序衔接，单段结束（clip 播完）自动淡入下一段；
 * - getPlaybackState：供控制条读取进度、速度、循环模式与暂停态。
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

/**
 * 表情 → 形态键权重已迁移到 faceController.js 的 EXPRESSIONS。
 * 原因：guardian-b 的 Speak clip 自带 Mouth_O/Jaw_Open/Mouth_Wide 烘焙权重，
 * 必须由单一写入方在 mixer.update 之后统一合成，否则口型与表情必然互相覆盖。
 * 保留此导出仅为兼容旧引用点。
 */
export { EXPRESSIONS as EXPRESSION_MORPH }

/** 循环模式 → three 的 Loop* 常量 */
const LOOP_MODES = {
  repeat: { loop: LoopRepeat, repetitions: Infinity, clamp: false },
  once: { loop: LoopOnce, repetitions: 1, clamp: false },
  clamp: { loop: LoopOnce, repetitions: 1, clamp: true },
  pingpong: { loop: LoopPingPong, repetitions: Infinity, clamp: false }
}

export const LOOP_MODE_NAMES = Object.keys(LOOP_MODES)

export class AnimationController {
  constructor(model, clips) {
    this.model = model
    this.clips = clips || {}
    this.mixer = new AnimationMixer(model)
    this.actions = {}
    Object.entries(this.clips).forEach(([name, clip]) => {
      const action = this.mixer.clipAction(clip)
      action.setLoop(LoopRepeat, Infinity)
      this.actions[name] = action
    })
    this.current = null
    this.currentState = null
    /** 显式播放的 clip 名（控制条显示用；currentState 仍是状态机的键） */
    this.currentName = ''
    this.expression = 'neutral'
    this.mouthOpen = 0
    this.reduced = false
    /** 播放速度（1 为原速），直接作用于 mixer.timeScale */
    this.speed = 1
    this.loopMode = 'repeat'
    /** 当前动作实际使用的循环模式（序列里会临时切成 once，与全局默认分开记） */
    this.activeLoop = 'repeat'
    this.paused = false
    /** 动作序列：[{ clip, fade }] */
    this.sequence = []
    this.sequenceIndex = -1
    this.sequenceLoop = false
    /** 序列播完回调（由组合层挂回 idle） */
    this.onSequenceEnd = null
    /** 骨骼实时驱动控制器（可选，见 rigController.js） */
    this.rig = null

    this.handleFinished = this.handleFinished.bind(this)
    this.mixer.addEventListener('finished', this.handleFinished)

    /**
     * 面部唯一写入入口：表情 / 口型 / 眨眼 / 眉部全部经它合成。
     * 必须在 mixer.update 之后调用 update，才能覆盖 clip 烘焙的嘴部权重。
     */
    this.face = new FaceController(model, { reduced: this.reduced })
    /** 关节 / 手指形态键控制器（无骨架方案，与 clip 权重互不覆盖） */
    this.morph = new MorphController(model)

    this.setState('idle')
  }

  /* ---------------- 状态机（保持既有语义） ---------------- */

  setReduced(reduced) {
    this.reduced = reduced
    this.face?.setReduced(reduced)
    if (reduced) {
      this.current?.stop()
      this.current = null
      this.currentState = null
      this.sequence = []
      this.sequenceIndex = -1
    } else if (this.currentState) {
      this.setState(this.currentState)
    }
  }

  /** 切状态；reduced-motion 下只保留表情形态键，不播 clip */
  setState(state) {
    const clip = STATE_CLIP[state] || 'idle'
    // 离开 speaking 时必须立刻交出嘴部控制权，否则口型目标会留在上一个状态
    if (state !== 'speaking') this.face?.setSpeaking(false)
    if (this.currentState === clip) return
    this.currentState = clip

    if (this.reduced) {
      this.current?.stop()
      this.current = null
      return
    }
    const next = this.actions[clip]
    if (!next) return
    // 只淡出、不立刻 stop：留下权重过渡，避免姿势跳变（stop 会取消 fadeOut）
    if (this.current && this.current !== next) this.current.fadeOut(0.3)
    next.reset().fadeIn(0.3).play()
    this.current = next
    this.currentName = clip
    this.paused = false
    this.activeLoop = this.loopMode
    this.applyLoop(next, this.loopMode)
  }

  /* ---------------- 播放控制 ---------------- */

  /** 可用 clip 名 */
  getClipNames() {
    return Object.keys(this.actions)
  }

  hasClip(name) {
    return Boolean(this.actions[name])
  }

  /** clip 元信息（控制条展示时长） */
  getClipMeta() {
    return Object.keys(this.actions).map((name) => ({
      name,
      duration: this.actions[name].getClip()?.duration || 0
    }))
  }

  /**
   * 播放指定 clip。
   * @param {string} name
   * @param {{fadeIn?: number, loop?: string}} [options]
   * @returns {boolean} 是否真正开始播放（clip 不存在或减少动效时返回 false）
   */
  play(name, options = {}) {
    const next = this.actions[name]
    if (!next) return false
    const fadeIn = Number.isFinite(options.fadeIn) ? options.fadeIn : 0.3
    // 单次传入的循环模式只作用于这一段（序列播完要回到全局默认，不能污染默认值）
    const mode = options.loop && LOOP_MODES[options.loop] ? options.loop : this.loopMode
    this.activeLoop = mode
    this.currentName = name
    this.applyLoop(next, mode)
    if (this.reduced) {
      this.currentState = name
      return false
    }
    if (this.current && this.current !== next) this.current.fadeOut(fadeIn)
    next.reset().fadeIn(fadeIn).play()
    this.current = next
    this.paused = false
    this.currentState = name
    return true
  }

  /** 暂停：冻结在当前进度（形态键 / 骨骼平滑仍继续，避免表情卡在半截） */
  pause() {
    if (!this.current) return false
    this.paused = true
    this.current.paused = true
    return true
  }

  resume() {
    if (!this.current) return false
    this.paused = false
    this.current.paused = false
    return true
  }

  toggle() {
    return this.paused ? this.resume() : this.pause()
  }

  /** 停止并清空当前动作（保持当前姿势，不做过渡） */
  stop() {
    this.current?.stop()
    this.current = null
    this.currentName = ''
    this.paused = false
    this.sequence = []
    this.sequenceIndex = -1
  }

  /**
   * 跳转到指定时间（秒）。暂停态下同样立即生效。
   * @param {number} seconds
   */
  seek(seconds) {
    const action = this.current
    if (!action) return false
    const duration = action.getClip()?.duration || 0
    const time = Math.max(0, Math.min(Number(seconds) || 0, duration))
    action.time = time
    // 暂停时 update 不再推进 mixer，这里手动刷新一帧保证画面同步
    this.mixer.update(0)
    return time
  }

  /** 按比例跳转（0~1） */
  seekRatio(ratio) {
    const action = this.current
    if (!action) return false
    const duration = action.getClip()?.duration || 0
    return this.seek(Math.max(0, Math.min(1, Number(ratio) || 0)) * duration)
  }

  /** 播放速度（0.1~3 倍），作用于整个 mixer */
  setSpeed(value) {
    const numeric = Number(value)
    if (!Number.isFinite(numeric)) return this.speed
    this.speed = Math.max(0.1, Math.min(3, numeric))
    this.mixer.timeScale = this.speed
    return this.speed
  }

  /** 循环模式：repeat / once / clamp / pingpong */
  setLoopMode(mode) {
    if (!LOOP_MODES[mode]) return this.loopMode
    this.loopMode = mode
    this.activeLoop = mode
    if (this.current) this.applyLoop(this.current, mode)
    return this.loopMode
  }

  getLoopMode() {
    return this.loopMode
  }

  /**
   * 平滑过渡到另一段动作（play 的语义化别名，双端同时淡入淡出）。
   * @param {string} name
   * @param {number} [duration] 过渡时长（秒）
   */
  crossFadeTo(name, duration = 0.35) {
    return this.play(name, { fadeIn: duration })
  }

  /**
   * 多段动作顺序播放；每段播完自动淡入下一段，实现平滑衔接。
   * @param {Array<string|{clip: string, fade?: number}>} list
   * @param {{loop?: boolean, fadeIn?: number, onEnd?: Function}} [options]
   */
  playSequence(list, options = {}) {
    const items = (Array.isArray(list) ? list : [])
      .map((item) => (typeof item === 'string' ? { clip: item } : item))
      .filter((item) => item && this.actions[item.clip])
    if (!items.length) return false
    this.sequence = items
    this.sequenceIndex = 0
    this.sequenceLoop = options.loop === true
    this.onSequenceEnd = typeof options.onEnd === 'function' ? options.onEnd : null
    // 序列内每段按「播一次」处理，否则永远等不到结束事件
    return this.play(items[0].clip, { fadeIn: options.fadeIn ?? 0.25, loop: 'clamp' })
  }

  /** 序列播完 / 单段动作结束：推进到下一段 */
  handleFinished(event) {
    if (!this.sequence.length) return
    if (event?.action !== this.current) return
    const next = this.sequenceIndex + 1
    if (next < this.sequence.length) {
      this.sequenceIndex = next
      const item = this.sequence[next]
      this.play(item.clip, { fadeIn: item.fade ?? 0.25, loop: 'clamp' })
      return
    }
    if (this.sequenceLoop) {
      this.sequenceIndex = 0
      const item = this.sequence[0]
      this.play(item.clip, { fadeIn: item.fade ?? 0.25, loop: 'clamp' })
      return
    }
    this.sequence = []
    this.sequenceIndex = -1
    const done = this.onSequenceEnd
    this.onSequenceEnd = null
    done?.()
  }

  /** 播放状态快照（控制条 / 验收日志用） */
  getPlaybackState() {
    const action = this.current
    const duration = action?.getClip()?.duration || 0
    const time = action ? action.time : 0
    return {
      clip: this.currentName || this.currentState || '',
      time,
      duration,
      progress: duration > 0 ? Math.min(1, Math.max(0, time / duration)) : 0,
      speed: this.speed,
      loop: this.activeLoop,
      paused: this.paused,
      playing: Boolean(action) && !this.paused,
      reduced: this.reduced,
      sequence:
        this.sequence.length > 0
          ? { index: this.sequenceIndex, total: this.sequence.length, loop: this.sequenceLoop }
          : null
    }
  }

  /** 挂接骨骼实时驱动控制器（rigController.js） */
  setRig(rig) {
    this.rig = rig || null
    return this
  }

  /* ---------------- 表情 / 面部（统一委托 FaceController） ---------------- */

  /**
   * 切换表情。表情只影响嘴角与眉部，不会抬下颌或强制张口。
   * @param {keyof typeof EXPRESSIONS|string} name
   */
  setExpression(name) {
    this.expression = EXPRESSIONS[name] ? name : 'neutral'
    this.face?.setExpression(this.expression)
  }

  /**
   * 口型驱动入口：由 useLipSync 的 viseme + 音量强度调用。
   * speaking=true 时嘴部通道归口型独占，可覆盖 Speak clip 烘焙的 O 型；
   * speaking=false 时嘴部回落到自然闭合。
   * @param {string} viseme REST/MBP/A/I/U/O/FV/OTHER
   * @param {number} level 0~1 张嘴强度
   * @param {boolean} [speaking]
   */
  setLipSync(viseme, level, speaking = true) {
    if (!this.face) return
    this.face.setSpeaking(speaking)
    if (!speaking) return
    this.mouthOpen = Math.min(1, Math.max(0, Number(level) || 0))
    this.face.setViseme(viseme, this.mouthOpen)
  }

  /** 交还嘴部控制权（TTS 结束 / 打断 / 卸载时调用） */
  clearLipSync() {
    this.mouthOpen = 0
    this.face?.setSpeaking(false)
  }

  /** 兼容旧接口：只有张嘴量时按 OTHER 口型表达 */
  setMouthOpen(value) {
    this.setLipSync('OTHER', value, Number(value) > 0.001)
  }

  /** 手动眨眼（0~1） */
  setBlink(value) {
    this.face?.setBlink(value)
  }

  /** 自动眨眼开关（Face Lab 手动调试用） */
  setAutoBlink(value) {
    this.face?.setAutoBlink(value)
  }

  /** 面部状态快照（Face Lab / 验收读取） */
  getFaceState() {
    return this.face ? this.face.getState() : null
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

  /* ---------------- 内部 ---------------- */

  applyLoop(action, mode) {
    const preset = LOOP_MODES[mode] || LOOP_MODES.repeat
    action.setLoop(preset.loop, preset.repetitions)
    action.clampWhenFinished = preset.clamp
  }

  update(dt) {
    if (!this.paused) this.mixer.update(dt)
    // 面部合成必须在 mixer 之后：clip 每帧会重写面部形态键，
    // 只有在其后统一覆盖，口型才能盖住 Speak clip 烘焙的 O 型张口。
    this.face?.update(dt)
    // 关节 / 手指形态键平滑逼近目标值（放在 clip 之后，避免与口型/表情权重互相覆盖）
    this.morph.update(dt)
    // 骨骼实时驱动必须在 mixer 之后叠加，否则会被本帧 clip 姿势覆盖
    this.rig?.update(dt)
  }

  dispose() {
    this.mixer?.removeEventListener?.('finished', this.handleFinished)
    this.mixer?.stopAllAction()
    this.mixer?.uncacheRoot?.(this.model)
    // 先立即归零面部，再做资源回收，避免卸载瞬间停在张嘴/眨眼中间帧
    this.face?.resetFace(true)
    this.face?.dispose()
    this.morph?.snapToZero()
    this.rig?.snapToRest?.()
    this.actions = {}
    this.clips = {}
    this.sequence = []
    this.current = null
    this.currentName = ''
  }
}
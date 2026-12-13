/**
 * 面部动画统一控制器（FaceController）。
 *
 * 存在的唯一理由：模型上 12 个面部 Morph Target 只能有一个写入方。
 * 改造前 AnimationMixer（clip weights）、表情映射、口型驱动三处各写各的，
 * 而 guardian-b 的 Speak clip 自带 Mouth_O 均值 0.753、Jaw_Open 0.346、
 * Mouth_Wide 0.375 的烘焙权重，结果就是「播报时嘴一直张成 O 型」。
 *
 * 本模块的职责：
 * 1. 每帧在 mixer.update 之后读取「clip 提供的基线权重」，再按优先级合成并写回，
 *    因此播报期间可以覆盖 clip 烘焙的张嘴权重（口型隔离）；
 * 2. 嘴部通道由本模块独占，非播报状态一律回落到自然闭合，杜绝残留；
 * 3. 所有写入都经过限幅与指数平滑，不存在跳变；
 * 4. 读取基线时扣掉自己上一帧的写入量，避免「读到自己写回去的值」形成累积漂移。
 *
 * 与 morphController 的边界：morphController 管手指 / 腕肘肩；本模块管脸。
 */

/** 模型实际存在的 12 个面部形态键（来自 FACE_ASSET_AUDIT.md 实测） */
export const FACE_MORPHS = /** @type {const} */ ([
  'Mouth_Open',
  'Mouth_Wide',
  'Mouth_O',
  'Mouth_Close',
  'Jaw_Open',
  'Smile',
  'Cheek_Raise',
  'Blink_Both',
  'Blink_L',
  'Brow_Raise_L',
  'Brow_Raise_R',
  'Brow_Frown'
])

/** 嘴部通道：播报期间被口型独占，其余状态强制回落到 0（自然闭嘴） */
export const MOUTH_GROUP = /** @type {const} */ ([
  'Mouth_Open',
  'Mouth_Wide',
  'Mouth_O',
  'Mouth_Close',
  'Jaw_Open'
])

/**
 * 嘴部通道上限（第一轮调参起点，见任务书 §3.2）。
 * 限幅是为了不让任一路径把嘴推到夸张位置。
 */
export const MOUTH_LIMITS = {
  Mouth_Open: 0.4,
  Mouth_Wide: 0.2,
  Mouth_O: 0.25,
  Mouth_Close: 0.3,
  Jaw_Open: 0.35
}

/**
 * 表情预设。键名全部取自实测形态键，未列出的键由合成阶段归零。
 * 原则：表情只轻微影响嘴角 / 眉部，**不允许**作为抬高下颌或强制张口的来源。
 */
export const EXPRESSIONS = {
  neutral: {},
  resting: {},
  smile: { Smile: 0.55, Cheek_Raise: 0.2 },
  smileTeeth: { Smile: 0.72, Cheek_Raise: 0.3, Mouth_Wide: 0.18 },
  wink: { Blink_L: 0.9, Smile: 0.35 },
  blink: { Blink_Both: 1 },
  surprise: { Brow_Raise_L: 0.55, Brow_Raise_R: 0.55, Mouth_O: 0.18 },
  sadness: { Brow_Frown: 0.55, Brow_Raise_L: 0.15, Brow_Raise_R: 0.15 },
  frown: { Brow_Frown: 0.6 },
  happy: { Smile: 0.7, Cheek_Raise: 0.25, Brow_Raise_L: 0.18, Brow_Raise_R: 0.18 },
  concerned: { Brow_Frown: 0.45, Brow_Raise_L: 0.1 },
  alert: { Brow_Raise_L: 0.35, Brow_Raise_R: 0.35 }
}

/** 表情名列表（含兜底 neutral） */
export const EXPRESSION_NAMES = Object.keys(EXPRESSIONS)

/**
 * Viseme → 嘴部通道权重。
 * 模型没有音素级形态键（见审计报告 MISSING），7 种口型只能用 5 个嘴部通道组合表达，
 * 因此这里描述的是「可达到的近似口型」，不宣称音素级精度。
 */
export const VISEMES = {
  REST: {},
  MBP: { Mouth_Close: 0.45 },
  A: { Mouth_Open: 0.3, Jaw_Open: 0.22, Mouth_Wide: 0.12 },
  I: { Mouth_Open: 0.12, Mouth_Wide: 0.2, Mouth_Close: 0 },
  U: { Mouth_O: 0.22, Mouth_Open: 0.08 },
  O: { Mouth_O: 0.25, Mouth_Open: 0.12, Jaw_Open: 0.1 },
  FV: { Mouth_Close: 0.25, Mouth_Open: 0.06 },
  OTHER: { Mouth_Open: 0.16 }
}

export const VISEME_NAMES = Object.keys(VISEMES)

/** 平滑时间常数（秒）：张嘴快、闭嘴慢，表情最慢 */
const TAU = {
  mouthAttack: 0.045,
  mouthRelease: 0.13,
  expression: 0.12,
  blink: 0.03
}

/** 自动眨眼节奏（毫秒）：区间随机，闭眼时长固定，避免机械感 */
const BLINK_INTERVAL = { min: 2800, max: 6200, close: 110, hold: 40, open: 150 }

const clamp01 = (v) => (Number.isFinite(v) ? Math.max(0, Math.min(1, v)) : 0)

/** 指数平滑系数，按 dt 计算，与帧率无关 */
function damp(dt, tau) {
  const step = Math.max(0, Math.min(dt, 0.1))
  return 1 - Math.exp(-step / tau)
}

export class FaceController {
  /**
   * @param {import('three').Object3D|null} model 模型根节点
   * @param {{ autoBlink?: boolean, reduced?: boolean }} [options]
   */
  constructor(model = null, options = {}) {
    /** 当前表情名 */
    this.expression = 'neutral'
    /** 当前口型名与强度 */
    this.viseme = 'REST'
    this.visemeWeight = 0
    /** 是否处于语音播报中（决定嘴部通道归谁） */
    this.speaking = false
    /** 手动眨眼权重 */
    this.blink = 0
    /** 当前实际写入值（平滑后），对外诊断用 */
    this.weights = {}
    /** 上一帧写入值，用于扣除自身贡献、还原 clip 基线 */
    this.lastWritten = {}
    /** 可用形态键（实测） */
    this.available = []
    /** 每个 slot 是一条 primitive 网格的 influences 数组 */
    this.slots = []
    this.autoBlink = options.autoBlink !== false
    this.reduced = options.reduced === true
    this._blinkPhase = 'idle'
    this._blinkT = 0
    this._nextBlinkAt = 0
    this._rng = Math.random
    /**
     * 手动嘴部权重覆盖（仅 Face Lab 使用）：
     * null 表示不覆盖；对象存在时嘴部通道直接取给定值，便于逐个通道验收。
     */
    this.manual = null
    /** 已执行的合成帧数：Face Lab 用来确认渲染循环是否真的在跑 */
    this.frames = 0
    if (model) this.attach(model)
  }

  /* ============================ 挂载 / 释放 ============================ */

  attach(model) {
    this.slots = []
    this.weights = {}
    this.lastWritten = {}
    const names = new Set()
    if (model) {
      model.traverse((o) => {
        const dict = o.morphTargetDictionary
        const influences = o.morphTargetInfluences
        if (!dict || !influences) return
        // 只收集面部形态键，避免把手指关节键也纳入面部合成
        const face = {}
        let hit = false
        for (const name of FACE_MORPHS) {
          if (dict[name] !== undefined) {
            face[name] = dict[name]
            names.add(name)
            hit = true
          }
        }
        if (hit) this.slots.push({ influences, dict: face })
      })
    }
    this.available = FACE_MORPHS.filter((name) => names.has(name))
    for (const name of FACE_MORPHS) {
      this.weights[name] = 0
      this.lastWritten[name] = 0
    }
    this._scheduleNextBlink(0)
    return this
  }

  get supported() {
    return this.available.length > 0
  }

  /** 模型是否具备某形态键 */
  has(name) {
    return this.available.includes(name)
  }

  /** 缺失能力清单（供 Face Lab 显示） */
  get missing() {
    const expect = {
      Blink_R: false,
      Mouth_Smile: false,
      Viseme_AA: false,
      Jaw_Thrust: false
    }
    return Object.keys(expect)
  }

  dispose() {
    this.slots = []
    this.weights = {}
    this.lastWritten = {}
    this.available = []
    this.speaking = false
    this.viseme = 'REST'
    this.visemeWeight = 0
    this.expression = 'neutral'
    this.blink = 0
  }

  /* ============================ 外部指令 ============================ */

  /**
   * 切换表情。未知名字一律按 neutral 处理，避免残留上一个怪表情。
   * @param {string} name
   */
  setExpression(name) {
    this.expression = EXPRESSIONS[name] ? name : 'neutral'
  }

  /**
   * 设定口型。weight 为当前张嘴强度（0~1），口型内部权重会再乘以它。
   * @param {string} name REST/MBP/A/I/U/O/FV/OTHER
   * @param {number} weight
   */
  setViseme(name, weight = 1) {
    this.viseme = VISEMES[name] ? name : 'OTHER'
    this.visemeWeight = clamp01(weight)
  }

  /**
   * 语音生命周期开关。关闭时立即清空口型（下一帧起平滑闭嘴），
   * 这是「播报结束后自然闭嘴」与「旧音频回调不覆盖新状态」的落点。
   * @param {boolean} value
   */
  setSpeaking(value) {
    const next = Boolean(value)
    if (!next && this.speaking) {
      this.viseme = 'REST'
      this.visemeWeight = 0
    }
    this.speaking = next
  }

  /** 手动眨眼（0~1）；与 clip 的 Blink 取较大值 */
  setBlink(value) {
    this.blink = clamp01(value)
  }

  /** 自动眨眼开关（Face Lab 手动调试时关掉，避免被自动节奏覆盖） */
  setAutoBlink(value) {
    this.autoBlink = Boolean(value)
    if (!this.autoBlink) {
      this._blinkPhase = 'idle'
      this.blink = 0
    } else {
      this._scheduleNextBlink(this._blinkT)
    }
  }

  /** 兼容旧接口：只给张嘴量时按 OTHER 口型播报 */
  setMouthOpen(value) {
    const v = clamp01(value)
    this.setSpeaking(v > 0.001)
    if (v > 0.001) this.setViseme('OTHER', v)
  }

  /**
   * 手动设定嘴部通道（Face Lab 专用）。传 null 取消覆盖，交回口型合成。
   * @param {Record<string, number>|null} map
   */
  setManualWeights(map) {
    if (!map) {
      this.manual = null
      return
    }
    const next = {}
    for (const name of MOUTH_GROUP) {
      if (map[name] !== undefined) next[name] = clamp01(map[name])
    }
    this.manual = next
  }

  /** 減少动效：固定半开、不自动眨眼，避免逐帧抖动 */
  setReduced(reduced) {
    this.reduced = Boolean(reduced)
    if (this.reduced) {
      this.blink = 0
      this._blinkPhase = 'idle'
    }
  }

  /**
   * 复位：口型归零、表情回 neutral、眨眼回正。
   * @param {boolean} [immediate] true 时立即写 0（卸载 / 上下文丢失），否则平滑过渡
   */
  resetFace(immediate = false) {
    this.expression = 'neutral'
    this.viseme = 'REST'
    this.visemeWeight = 0
    this.speaking = false
    this.blink = 0
    this.manual = null
    this._blinkPhase = 'idle'
    this._blinkT = 0
    this._scheduleNextBlink(0)
    if (immediate) {
      for (const name of FACE_MORPHS) {
        this.weights[name] = 0
        this.lastWritten[name] = 0
        this._write(name, 0)
      }
    }
  }

  /* ============================ 每帧合成 ============================ */

  /**
   * 每帧调用，必须在 mixer.update 之后。
   * @param {number} dt 秒
   */
  update(dt) {
    if (!this.slots.length) return
    this.frames += 1
    this._tickBlink(dt)
    const expr = EXPRESSIONS[this.expression] || {}
    const vis = this.speaking ? VISEMES[this.viseme] || {} : {}

    for (const name of FACE_MORPHS) {
      // clip 基线：当前值扣掉上一帧自己写入的量，避免读回自身形成漂移
      const base = this._readBase(name)
      const target = this._compose(name, base, expr, vis)
      const current = this.weights[name] ?? 0
      const tau = this._tauOf(name, target, current)
      let next = current + (target - current) * damp(dt, tau)
      if (Math.abs(target - next) < 1e-4) next = target
      this.weights[name] = next
      this._write(name, next)
    }
  }

  _compose(name, base, expr, vis) {
    // 1) 嘴部通道：由口型独占；非播报一律 0（自然闭嘴，不容许 clip 残留 O 型）
    if (MOUTH_GROUP.includes(name)) {
      // Face Lab 手动覆盖优先，便于逐通道验收
      if (this.manual && this.manual[name] !== undefined) {
        return Math.min(MOUTH_LIMITS[name] ?? 1, this.manual[name])
      }
      if (!this.speaking) return 0
      const w = vis[name] !== undefined ? vis[name] : 0
      return Math.min(MOUTH_LIMITS[name] ?? 1, w * this.visemeWeight)
    }
    // 2) 眨眼：自主眨眼与 clip 眨眼取较大者
    if (name === 'Blink_Both' || name === 'Blink_L') {
      return clamp01(Math.max(this.blink, base))
    }
    // 3) 眉部：表情为主，保留 clip 的细微动势（衰减后叠加）
    if (name.startsWith('Brow_')) {
      const own = expr[name] ?? 0
      return clamp01(own + base * 0.7)
    }
    // 4) 微笑 / 颊部：表情为主，clip 贡献减半，避免 Gentle_Smile 叠成夸张笑
    const own = expr[name] ?? 0
    return clamp01(own + base * 0.45)
  }

  _tauOf(name, target, current) {
    if (name === 'Blink_Both' || name === 'Blink_L') return TAU.blink
    if (MOUTH_GROUP.includes(name)) {
      return target > current ? TAU.mouthAttack : TAU.mouthRelease
    }
    return TAU.expression
  }

  /** 读取 clip 提供的基线权重（跨 slot 取最大值） */
  _readBase(name) {
    const written = this.lastWritten[name] ?? 0
    let max = 0
    for (const slot of this.slots) {
      const index = slot.dict[name]
      if (index === undefined) continue
      const raw = (slot.influences[index] ?? 0) - written
      if (raw > max) max = raw
    }
    return clamp01(max)
  }

  _write(name, value) {
    this.lastWritten[name] = value
    for (const slot of this.slots) {
      const index = slot.dict[name]
      if (index !== undefined) slot.influences[index] = value
    }
  }

  /* ============================ 自动眨眼 ============================ */

  _scheduleNextBlink(now) {
    const { min, max } = BLINK_INTERVAL
    this._nextBlinkAt = now + min + this._rng() * (max - min)
  }

  _tickBlink(dt) {
    if (!this.autoBlink || this.reduced) {
      if (this._blinkPhase !== 'idle') {
        this._blinkPhase = 'idle'
        this.blink = 0
      }
      return
    }
    // 单调累计时钟：不依赖 performance.now，测试里按固定 dt 推进即可复现
    this._blinkT += dt * 1000
    if (this._blinkPhase === 'idle') {
      if (this._blinkT >= this._nextBlinkAt) {
        this._blinkPhase = 'closing'
        this._blinkStart = this._blinkT
      }
      return
    }
    const elapsed = this._blinkT - this._blinkStart
    if (this._blinkPhase === 'closing') {
      this.blink = clamp01(elapsed / BLINK_INTERVAL.close)
      if (elapsed >= BLINK_INTERVAL.close) {
        this._blinkPhase = 'holding'
        this._blinkStart = this._blinkT
      }
      return
    }
    if (this._blinkPhase === 'holding') {
      this.blink = 1
      if (elapsed >= BLINK_INTERVAL.hold) {
        this._blinkPhase = 'opening'
        this._blinkStart = this._blinkT
      }
      return
    }
    // opening
    this.blink = clamp01(1 - elapsed / BLINK_INTERVAL.open)
    if (elapsed >= BLINK_INTERVAL.open) {
      this._blinkPhase = 'idle'
      this.blink = 0
      this._scheduleNextBlink(this._blinkT)
    }
  }

  /* ============================ 诊断 ============================ */

  /** 供 Face Lab / 验收读取的快照 */
  getState() {
    return {
      frames: this.frames,
      slots: this.slots.length,
      expression: this.expression,
      viseme: this.viseme,
      visemeWeight: Number(this.visemeWeight.toFixed(3)),
      speaking: this.speaking,
      blink: Number(this.blink.toFixed(3)),
      autoBlink: this.autoBlink && !this.reduced,
      available: [...this.available],
      missing: this.missing,
      weights: Object.fromEntries(
        FACE_MORPHS.map((name) => [name, Number((this.weights[name] || 0).toFixed(3))])
      )
    }
  }
}
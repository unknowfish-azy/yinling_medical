import { twinError, twinLog } from '../twinLogger'
import { EffectRegistry } from './registry'
import { DataChannel } from './dataChannel'
import { installDefaultEffects } from './defaults'

/**
 * 运行时：把「配置层 → 装配层 → 效果层 → 数据层」串成一帧循环。
 *
 * 五层对应关系：
 * | 层 | 本文件中的落点 |
 * | --- | --- |
 * | 配置层 | `load(scene.effects)` → `normalizeEffectsConfig`（在 registry 内） |
 * | 装配层 | `this.registry`（EffectRegistry） |
 * | 效果层 | 注册表内的效果实例（scalar-field …） |
 * | 数据层 | `this.channel`（DataChannel：offline / realtime） |
 * | 运行时 | `update(dt)`：推进时钟 → 取数 → 派发 → 更新效果 |
 *
 * 边界约定：dt 非有限或为负按 0 处理；speed 为 0 时只刷新画面不推进；
 * 离线序列播放到末尾自动暂停，不循环（循环由页面显式 seek(0) 决定）。
 */

export class EffectRuntime {
  /**
   * @param {{
   *   tier?: 'auto'|'low'|'medium'|'high',
   *   env?: object,
   *   context?: object,
   *   maxEffects?: number,
   *   dataMode?: 'offline'|'realtime',
   *   key?: string
   * }} [options]
   */
  constructor(options = {}) {
    this.registry = new EffectRegistry({
      tier: options.tier || 'auto',
      env: options.env || {},
      context: options.context || {},
      maxEffects: options.maxEffects
    })
    installDefaultEffects(this.registry)
    this.channel = new DataChannel({ mode: options.dataMode || 'realtime', key: options.key })
    this.clock = 0
    this.playing = false
    this.speed = 1
    this.result = { mounted: [], skipped: [], failed: [] }
  }

  /** 当前档位 */
  get tier() {
    return this.registry.tier
  }

  /**
   * 配置层入口：挂载 `scenes[mode].effects`。
   * @param {Record<string, any>|null} effectsConfig
   */
  load(effectsConfig) {
    this.result = this.registry.mountAll(effectsConfig)
    twinLog('effects', '效果装载完成', this.result)
    return this.result
  }

  /**
   * 数据层入口（离线）：载入预计算序列并把时钟复位到起点。
   * @param {Array<{ t: number, value?: number }>} frames
   */
  loadFrames(frames) {
    this.channel.setMode('offline')
    const count = this.channel.loadFrames(frames)
    this.clock = this.channel.start
    this.playing = false
    return count
  }

  /**
   * 数据层入口（实时）：推入一条样本，接受后立即派发给效果。
   * @param {number|object} payload
   * @param {number} [ts]
   * @returns {boolean} 是否被接受
   */
  pushData(payload, ts) {
    this.channel.setMode('realtime')
    const accepted = this.channel.push(payload, ts)
    if (accepted) this.registry.setData({ value: this.channel.value })
    return accepted
  }

  /** 开始回放（仅离线序列有效） */
  play() {
    if (this.channel.mode !== 'offline' || !this.channel.ready) {
      twinError('effects', '无可回放的离线序列，play 已忽略', { mode: this.channel.mode })
      return false
    }
    if (this.clock >= this.channel.end && this.channel.end > this.channel.start) this.clock = this.channel.start
    this.playing = true
    return true
  }

  /** 暂停回放 */
  pause() {
    this.playing = false
    return this.playing
  }

  /**
   * 定点到某一时刻：夹到序列范围，并立即把该时刻的数值派发给效果。
   * @param {number} t
   * @returns {{ t: number, value: number }|null}
   */
  seek(t) {
    const numeric = Number(t)
    if (!Number.isFinite(numeric)) {
      twinError('effects', 'seek 时间非法，已忽略', { t })
      return null
    }
    const clamped = Math.min(Math.max(numeric, this.channel.start), this.channel.end)
    this.clock = clamped
    const sample = this.channel.seek(clamped)
    if (sample) this.registry.setData({ value: sample.value })
    return sample
  }

  /** 当前回放时刻（秒）。时序交互效果的统一读取入口 */
  getTime() {
    return this.clock
  }

  /**
   * 定点到某一时刻（秒），语义同 {@link seek}，供时序交互效果调用。
   * @param {number} t
   */
  setTime(t) {
    return this.seek(t)
  }

  /**
   * 设置回放倍速：0 表示暂停推进，负数视为非法并保持原值。
   * @param {number} speed
   */
  setSpeed(speed) {
    const numeric = Number(speed)
    if (!Number.isFinite(numeric) || numeric < 0) {
      twinError('effects', '倍速非法，保持原值', { speed })
      return this.speed
    }
    this.speed = numeric
    return this.speed
  }

  /**
   * 运行时每帧调用。
   * @param {number} dt 秒
   * @returns {object} 状态快照
   */
  update(dt) {
    const step = Number.isFinite(dt) && dt > 0 ? dt : 0
    if (this.playing && this.speed > 0 && this.channel.mode === 'offline') {
      const next = this.clock + step * this.speed
      const end = this.channel.end
      this.clock = end > this.channel.start ? Math.min(end, next) : this.clock
      if (this.channel.end > this.channel.start && this.clock >= this.channel.end) this.playing = false
    }
    if (this.channel.mode === 'offline') {
      const sample = this.channel.seek(this.clock)
      if (sample) this.registry.setData({ value: sample.value })
    }
    this.registry.update(step)
    return this.status()
  }

  /** 状态快照：供诊断面板与埋点使用 */
  status() {
    return {
      tier: this.registry.tier,
      clock: this.clock,
      playing: this.playing,
      speed: this.speed,
      channel: {
        mode: this.channel.mode,
        value: this.channel.value,
        lastTs: this.channel.lastTs,
        frames: this.channel.frames.length,
        start: this.channel.start,
        end: this.channel.end,
        duration: this.channel.duration
      },
      result: this.result,
      effects: this.registry.status()
    }
  }

  /** 释放：效果逆序销毁，数据通道清空 */
  dispose() {
    this.registry.dispose()
    this.channel.reset()
    this.clock = 0
    this.playing = false
    this.speed = 1
    this.result = { mounted: [], skipped: [], failed: [] }
  }
}
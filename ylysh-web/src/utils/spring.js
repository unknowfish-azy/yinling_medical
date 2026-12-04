/**
 * 轻量 Spring 动画系统（Web Animations API）
 * ----------------------------------------------------------------------------
 * CSS cubic-bezier 无法表达 iOS 的过冲与回弹，这里用阻尼弹簧模型采样关键帧，
 * 再交给 WAAPI 播放。优点是：可中断、可继承速度、能用 transform/opacity 走合成层。
 */
export const SPRING_PRESETS = {
  snappy: { stiffness: 420, damping: 32, mass: 1 },
  bouncy: { stiffness: 360, damping: 18, mass: 1 },
  gentle: { stiffness: 220, damping: 26, mass: 1 }
}

/**
 * 模拟一维阻尼弹簧，返回从 from 到 to 的采样值（单位：秒）。
 * 当位移与速度都足够小，或超过 2 秒时停止，避免无限循环。
 */
export function simulateSpring({
  from = 0,
  to = 1,
  stiffness = SPRING_PRESETS.snappy.stiffness,
  damping = SPRING_PRESETS.snappy.damping,
  mass = SPRING_PRESETS.snappy.mass,
  velocity = 0,
  dt = 1 / 120,
  maxDuration = 2
} = {}) {
  let x = from
  let v = velocity
  let time = 0
  const values = [x]
  while (time < maxDuration) {
    const acceleration = (-stiffness * (x - to) - damping * v) / mass
    v += acceleration * dt
    x += v * dt
    time += dt
    values.push(x)
    if (Math.abs(x - to) < 0.001 && Math.abs(v) < 0.01) break
  }
  return values
}

/** 把弹簧采样重采样成固定帧数，方便映射为 WAAPI 关键帧 */
export function springFrames(from, to, preset = 'snappy', steps = 36) {
  const config = SPRING_PRESETS[preset] || SPRING_PRESETS.snappy
  const samples = simulateSpring({ from, to, ...config })
  const frames = []
  for (let index = 0; index < steps; index += 1) {
    const position = (index / (steps - 1)) * (samples.length - 1)
    const left = Math.floor(position)
    const right = Math.min(samples.length - 1, left + 1)
    const weight = position - left
    frames.push(samples[left] * (1 - weight) + samples[right] * weight)
  }
  return frames
}

/**
 * 用弹簧关键帧驱动任意 CSS 属性。
 * buildFrame 接收当前弹簧值，返回一帧需要写入的属性对象。
 */
export function animateSpring(
  element,
  from,
  to,
  { preset = 'snappy', duration = 560, fill = 'both', buildFrame } = {}
) {
  if (!element || typeof element.animate !== 'function') return null
  const values = springFrames(from, to, preset)
  const frames = values.map((value, index) => ({
    offset: index / (values.length - 1),
    ...buildFrame(value, index / (values.length - 1))
  }))
  return element.animate(frames, { duration, easing: 'linear', fill })
}

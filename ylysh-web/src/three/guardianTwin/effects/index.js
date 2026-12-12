/**
 * 效果层入口。
 *
 * 五层架构对应关系：配置（config）→ 装配（registry）→ 效果（scalarField 等）
 * → 数据（dataChannel）→ 运行时（runtime）。
 *
 * 最小接入（场景初始化、拿到 scene / camera / renderer 之后）：
 *
 * ```js
 * import { EffectRuntime } from './effects'
 *
 * const runtime = new EffectRuntime({ context: { scene, camera, renderer, root } })
 * runtime.load(sceneConfig.scenes.home.effects)
 * runtime.pushData({ value: 36.5 })      // 实时数据
 * // 或 runtime.loadFrames(frames); runtime.play()   // 离线序列回放
 * runtime.update(dt)                     // 每帧调用
 * ```
 */

export { EffectRegistry, EFFECT_STATES } from './registry'
export { DEVICE_TIERS, QUALITY_BUDGETS, budgetOf, collectEnv, detectDeviceTier, resolveTier, tierRank } from './quality'
export {
  DEFAULT_EFFECTS_CONFIG,
  EFFECT_STAGES,
  normalizeEffectsConfig,
  validateEffectsConfig
} from './config'
export { COLOR_RAMPS, DEFAULT_RAMP, clamp01, createScalarFieldEffect, hexToRgb, interpolateHex, normalizeValue, rampColor, rgbToHex } from './scalarField'
export { MATERIAL_XRAY_TYPE, DEFAULT_MATERIAL_XRAY_OPTIONS, createMaterialXrayEffect, MaterialXrayEffect } from './materialXray'
export { PARTICLE_TYPE, PARTICLE_TIER_COUNTS, createParticleEffect, ParticleEffect } from './particle'
export { ANNOTATION_TYPE, createAnnotationEffect, AnnotationEffect } from './annotation'
export { SECTION_TYPE, createSectionEffect, SectionEffect } from './section'
export { TIMELINE_TYPE, createTimelineEffect, TimelineEffect } from './timeline'
export { ROAM_TYPE, createRoamEffect, RoamEffect } from './roam'
export { DATA_MODES, DEFAULT_DATA_KEY, DataChannel, interpolateFrames, readSample } from './dataChannel'
export { EffectRuntime } from './runtime'
export { installDefaultEffects } from './defaults'
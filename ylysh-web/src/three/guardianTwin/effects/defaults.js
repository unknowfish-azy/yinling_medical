import { createScalarFieldEffect } from './scalarField'
import { createMaterialXrayEffect } from './materialXray'
import { createParticleEffect } from './particle'
import { createAnnotationEffect } from './annotation'
import { createSectionEffect } from './section'
import { createTimelineEffect } from './timeline'
import { createRoamEffect } from './roam'

/**
 * 内置效果登记。
 *
 * 单独成文件的原因：`index.js` 需要再导出注册表与运行时，
 * 运行时又要调用本函数；拆开后避免 index ↔ runtime 的循环依赖。
 */

/**
 * 登记内置效果。新增效果时在此追加一行，主流程与渲染器均不需要改动。
 * @param {import('./registry').EffectRegistry} registry
 */
export function installDefaultEffects(registry) {
  registry.register({
    type: 'scalar-field',
    stage: 'data',
    minTier: 'low',
    create: (_context, options) => createScalarFieldEffect(options)
  })
  // P1：技术示意材质（material 域）
  registry.register({
    type: 'material-xray',
    stage: 'material',
    minTier: 'low',
    create: (context, options) => createMaterialXrayEffect(context, options)
  })
  // P1：粒子特效（motion 域），数量按档位设上限
  registry.register({
    type: 'particle',
    stage: 'motion',
    minTier: 'low',
    create: (context, options) => createParticleEffect(context, options)
  })
  // P1：HTML 标注层（annotation 域）
  registry.register({
    type: 'annotation',
    stage: 'annotation',
    minTier: 'low',
    create: (context, options) => createAnnotationEffect(context, options)
  })
  // P1：单平面剖切（render 域）
  registry.register({
    type: 'section',
    stage: 'render',
    minTier: 'low',
    create: (context, options) => createSectionEffect(context, options)
  })
  // P1：统一时序回放抽象（interaction 域）
  registry.register({
    type: 'timeline',
    stage: 'interaction',
    minTier: 'low',
    create: (context, options) => createTimelineEffect(context, options)
  })
  // P1：键盘自由漫游（interaction 域），碰撞盒约束建议 medium 档
  registry.register({
    type: 'roam',
    stage: 'interaction',
    minTier: 'medium',
    create: (context, options) => createRoamEffect(context, options)
  })
  return registry
}
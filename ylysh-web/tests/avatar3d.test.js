// @vitest-environment happy-dom
import { describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { mount } from '@vue/test-utils'
import Avatar3D from '../src/components/Avatar3D.vue'
import { buildAvatar, poseAvatar } from '../src/three/agentAvatar3d'

/**
 * 3D 只负责「能画就画、画不了立刻让位」。
 * happy-dom 没有 WebGL，正好等同于老平板/关闭硬件加速的浏览器，
 * 这里验证降级路径不会白屏、也不会抛出去把陪练页带崩。
 */
describe('立体形象（实验档）', () => {
  it('拿不到 WebGL 时标记失败并通知父级换回 2D', async () => {
    const wrapper = mount(Avatar3D, { props: { size: 150 } })
    // failed 是挂载后置位的，等一次渲染再断言
    await nextTick()

    expect(wrapper.classes()).toContain('is-failed')
    expect(wrapper.emitted('unsupported')).toBeTruthy()
  })

  it('画布尺寸跟随 size 参数，不被父容器撑开', () => {
    const wrapper = mount(Avatar3D, { props: { size: 150 } })

    expect(wrapper.attributes('style')).toContain('width: 150px')
    expect(wrapper.attributes('style')).toContain('height: 150px')
  })

  it('默认状态是待机，不因为缺 WebGL 影响无障碍标签之外的渲染', () => {
    const wrapper = mount(Avatar3D)

    expect(wrapper.find('.avatar3d-stage').exists()).toBe(true)
  })
})

/**
 * 造型与表情是纯数据操作，不碰渲染器，所以能直接断言。
 * 这三条锁的是「口型/眨眼/抬眉的语义」——改造型时很容易把某一项改坏而看不出来，
 * 因为 WebGL 那边没法在 happy-dom 里截图。
 */
describe('形象表情（纯逻辑）', () => {
  it('不发声时嘴必须闭着，发声时口腔真的撑开', () => {
    const model = buildAvatar('communicate')

    poseAvatar(model, { speak: false, level: 1, wide: 0.6 })
    const closed = model.mouth.cavity.scale.y

    poseAvatar(model, { speak: true, level: 0, wide: 0 })
    expect(model.mouth.cavity.scale.y).toBeGreaterThan(closed)
  })

  it('说话时上下唇分开，不说话时叠上（闭嘴不能露出后面的口腔）', () => {
    const model = buildAvatar('communicate')

    poseAvatar(model, { speak: false })
    const closed = Math.abs(model.mouth.lowerLip.position.y - model.mouth.upperLip.position.y)

    poseAvatar(model, { speak: true, level: 1 })
    const open = Math.abs(model.mouth.lowerLip.position.y - model.mouth.upperLip.position.y)

    expect(open).toBeGreaterThan(closed)
  })

  it('眨眼把眼睛压扁，睁眼回到原高', () => {
    const model = buildAvatar('communicate')

    poseAvatar(model, { blink: 1 })
    expect(model.eyes[0].group.scale.y).toBeLessThan(0.2)

    poseAvatar(model, { blink: 0 })
    expect(model.eyes[0].group.scale.y).toBeCloseTo(1, 5)
  })

  it('抬眉只动纵向位置，不动左右', () => {
    const model = buildAvatar('communicate')
    const { x } = model.brows[0].position

    poseAvatar(model, { browLift: 0.02 })
    expect(model.brows[0].position.y).toBeGreaterThan(model.browY)
    expect(model.brows[0].position.x).toBe(x)
  })

  it('没有模型时也不抛错（降级路径会先于造型失败）', () => {
    expect(() => poseAvatar(null, { speak: true })).not.toThrow()
  })
})

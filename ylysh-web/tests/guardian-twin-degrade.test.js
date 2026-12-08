// @vitest-environment happy-dom
/**
 * 加载失败的端到端降级：无 WebGL 环境下，场景容器必须给出占位与重试，
 * 且不能白屏、不能抛出未捕获异常。
 */
import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { nextTick } from 'vue'
import GuardianTwinScene from '../src/components/GuardianTwinScene.vue'

describe('GuardianTwinScene 降级', () => {
  it('WebGL 不可用时降级为占位，并提供重新加载', async () => {
    const wrapper = mount(GuardianTwinScene, { props: { scene: 'home' } })
    // init 内部含 3 次重试与退避，等它跑完
    await new Promise((resolve) => setTimeout(resolve, 2600))
    await nextTick()

    expect(wrapper.emitted('unsupported')).toBeTruthy()
    expect(wrapper.emitted('loading')?.at(-1)).toEqual([false])
    expect(wrapper.find('.twin-fallback').exists()).toBe(true)
    expect(wrapper.find('.twin-fallback').text()).toContain('重新加载')
    expect(wrapper.find('canvas').exists()).toBe(false)
    wrapper.unmount()
  })

  it('加载期间展示进度，不白屏', async () => {
    const wrapper = mount(GuardianTwinScene, { props: { scene: 'home' } })
    await nextTick()
    expect(wrapper.find('.twin-loading').exists()).toBe(true)
    expect(wrapper.find('.twin-loading').text()).toContain('正在加载')
    // 等降级完成后卸载，避免遗留定时器
    await new Promise((resolve) => setTimeout(resolve, 2600))
    await nextTick()
    wrapper.unmount()
  })
})

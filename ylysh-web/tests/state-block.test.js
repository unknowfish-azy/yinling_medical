// @vitest-environment happy-dom
/**
 * StateBlock 状态组件单元测试
 */
import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import StateBlock from '../src/components/StateBlock.vue'

describe('StateBlock · 状态展示', () => {
  it('默认渲染空态并暴露可读状态', () => {
    const wrapper = mount(StateBlock)
    expect(wrapper.classes()).toContain('is-empty')
    expect(wrapper.attributes('role')).toBe('status')
    expect(wrapper.attributes('aria-live')).toBe('polite')
    expect(wrapper.text()).toContain('暂无内容')
  })

  it('加载态与错误态使用正确的无障碍语义', () => {
    const loading = mount(StateBlock, { props: { type: 'loading' } })
    expect(loading.text()).toContain('正在加载…')
    expect(loading.attributes('role')).toBe('status')

    const error = mount(StateBlock, { props: { type: 'error' } })
    expect(error.text()).toContain('加载失败')
    expect(error.attributes('role')).toBe('alert')
    expect(error.attributes('aria-live')).toBe('assertive')
  })

  it('允许覆盖标题与说明，并支持紧凑布局', () => {
    const wrapper = mount(StateBlock, {
      props: {
        type: 'empty',
        title: '未接入设备',
        description: '不推断未采集数据',
        compact: true
      }
    })
    expect(wrapper.classes()).toContain('is-compact')
    expect(wrapper.text()).toContain('未接入设备')
    expect(wrapper.text()).toContain('不推断未采集数据')
  })

  it('支持在状态块内放入操作按钮', () => {
    const wrapper = mount(StateBlock, {
      props: { type: 'error' },
      slots: { default: '<button class="retry">重试</button>' }
    })
    expect(wrapper.find('.state-actions .retry').exists()).toBe(true)
  })
})

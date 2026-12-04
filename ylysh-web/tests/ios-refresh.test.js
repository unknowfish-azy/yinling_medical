// @vitest-environment happy-dom
/**
 * iOS 下拉刷新桥接测试
 * 手势在外壳统一监听，页面通过事件订阅刷新；这里锁住事件名、回调触发与卸载清理。
 */
import { describe, expect, it, vi } from 'vitest'
import { defineComponent } from 'vue'
import { mount } from '@vue/test-utils'
import { IOS_REFRESH_EVENT, triggerIosRefresh, useIosRefresh } from '../src/composables/useIosRefresh'

function mountConsumer(handler) {
  const Child = defineComponent({
    setup() {
      useIosRefresh(handler)
      return () => null
    }
  })
  return mount(Child)
}

describe('useIosRefresh', () => {
  it('收到 ios:pull-refresh 时执行页面刷新回调', () => {
    const handler = vi.fn()
    const wrapper = mountConsumer(handler)
    triggerIosRefresh()
    expect(handler).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('卸载后不再触发，避免离开列表页还刷新旧页面', () => {
    const handler = vi.fn()
    const wrapper = mountConsumer(handler)
    wrapper.unmount()
    triggerIosRefresh()
    expect(handler).not.toHaveBeenCalled()
  })

  it('事件名保持稳定，供外壳与页面共同依赖', () => {
    expect(IOS_REFRESH_EVENT).toBe('ios:pull-refresh')
  })

  it('传入非函数时直接报错，避免静默失效', () => {
    expect(() => useIosRefresh()).toThrow(TypeError)
  })
})

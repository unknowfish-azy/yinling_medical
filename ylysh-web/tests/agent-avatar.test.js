// @vitest-environment happy-dom
import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import AgentAvatar from '../src/components/AgentAvatar.vue'

describe('智能体形象「小铃」', () => {
  it('思考时头顶挂三点，无障碍标签说明当前状态', () => {
    const wrapper = mount(AgentAvatar, { props: { state: 'thinking', size: 62 } })

    expect(wrapper.classes()).toContain('is-thinking')
    expect(wrapper.find('.av-dots').exists()).toBe(true)
    expect(wrapper.find('svg').attributes('aria-label')).toBe('小铃，正在核对数据')
  })

  it('朗读时微笑换成会张合的口型', () => {
    const wrapper = mount(AgentAvatar, { props: { state: 'speaking' } })

    expect(wrapper.find('.av-mouth').exists()).toBe(false)
    expect(wrapper.find('.av-mouth-talk').exists()).toBe(true)
  })

  it('聆听时耳侧出现音波，空闲时没有任何额外装饰', () => {
    const listening = mount(AgentAvatar, { props: { state: 'listening' } })
    expect(listening.find('.av-wave').exists()).toBe(true)

    const idle = mount(AgentAvatar, { props: { state: 'idle' } })
    expect(idle.find('.av-wave').exists()).toBe(false)
    expect(idle.find('.av-dots').exists()).toBe(false)
  })

  it('特写与立绘是同一个人的两个视野，不是两张脸', () => {
    const portrait = mount(AgentAvatar)
    const full = mount(AgentAvatar, { props: { variant: 'full', size: 176 } })

    expect(portrait.find('svg').attributes('viewBox')).toBe('22 12 76 76')
    expect(full.find('svg').attributes('viewBox')).toBe('0 0 120 210')
    // 眼睛、发带两边都在，只是裁切范围不同
    expect(portrait.findAll('.av-eye').length).toBe(2)
    expect(full.findAll('.av-eye').length).toBe(2)
    expect(portrait.find('.av-ribbon').exists()).toBe(true)
    expect(full.find('.av-ribbon').exists()).toBe(true)
  })

  it('立绘按 120:210 算宽度，不会被拉扁', () => {
    const full = mount(AgentAvatar, { props: { variant: 'full', size: 210 } })

    expect(full.find('svg').attributes('width')).toBe('120')
    expect(full.find('svg').attributes('height')).toBe('210')
    expect(full.classes()).toContain('is-full')
  })

  it('特写底下垫圆形背景，立绘才画脚底影子', () => {
    const portrait = mount(AgentAvatar)
    const full = mount(AgentAvatar, { props: { variant: 'full' } })

    expect(portrait.find('circle').exists()).toBe(true)
    expect(portrait.find('.av-shadow').exists()).toBe(false)
    expect(full.find('.av-shadow').exists()).toBe(true)
  })

  it('未知角色回退到默认的用药安全配色，不渲染成空白', () => {
    const wrapper = mount(AgentAvatar, { props: { role: 'banana' } })

    expect(wrapper.findAll('stop')[0].attributes('stop-color')).toBe('#5eead4')
  })

  it('每个形象有自己的渐变 id，同页多实例不会互相覆盖', () => {
    const first = mount(AgentAvatar)
    const second = mount(AgentAvatar)

    const idA = first.find('circle').attributes('fill')
    const idB = second.find('circle').attributes('fill')
    expect(idA).not.toBe(idB)
  })

  it('气泡头像走静态档：一屏十几张脸不该一起呼吸', () => {
    const wrapper = mount(AgentAvatar, { props: { size: 34, motion: false } })

    expect(wrapper.classes()).toContain('is-static')
    expect(mount(AgentAvatar).classes()).not.toContain('is-static')
  })

  it('情绪联动：开心换成弯眼大笑，提醒换成睁眼小圆口，未知情绪回中性', () => {
    const happy = mount(AgentAvatar, { props: { mood: 'happy' } })
    expect(happy.classes()).toContain('is-mood-happy')
    expect(happy.find('.av-mouth-happy').exists()).toBe(true)
    expect(happy.find('svg').attributes('aria-label')).toBe('小铃，在线待机，开心')

    const alert = mount(AgentAvatar, { props: { mood: 'alert' } })
    expect(alert.classes()).toContain('is-mood-alert')
    expect(alert.find('.av-mouth-alert').exists()).toBe(true)

    const neutral = mount(AgentAvatar, { props: { mood: 'thinking' } })
    expect(neutral.classes()).toContain('is-mood-neutral')
    expect(neutral.find('.av-mouth-happy').exists()).toBe(false)
    expect(neutral.find('.av-mouth-alert').exists()).toBe(false)
  })

  it('朗读优先于情绪：提醒模式下说话仍用会张合的口型', () => {
    const wrapper = mount(AgentAvatar, { props: { state: 'speaking', mood: 'alert' } })

    expect(wrapper.find('.av-mouth-talk').exists()).toBe(true)
    expect(wrapper.find('.av-mouth-alert').exists()).toBe(false)
  })
})

// @vitest-environment happy-dom
/**
 * 外壳（App.vue）挂载测试
 *
 * 这一层改的是全局布局与路由过渡，出事就是「整站白屏」，
 * 所以单独锁住四件事：
 *   1. 图标栏、分组抽屉、进度条能渲染出来；
 *   2. 分组图标与页面清单一致（改菜单时不会被漏掉）；
 *   3. 切换路由后标题跟着变 —— 说明 router-view 真的换页了，没有被过渡卡住；
 *   4. 右侧上下文栏只在需要的页面出现。
 *
 * 这里不加载真实页面：router 用内存路由替身，API 全部打桩，
 * 目的是只测外壳，不把业务请求搅进来。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { nextTick } from 'vue'
import ElementPlus from 'element-plus'

vi.mock('../src/router', async () => {
  const { createRouter, createMemoryHistory } = await import('vue-router')
  const blank = (text) => ({ template: `<div class="page">${text}</div>` })
  return {
    default: createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', redirect: '/home' },
        { path: '/home', component: blank('home'), meta: { title: '照护智能入口', hideContext: true } },
        { path: '/dashboard', component: blank('dash'), meta: { title: '用药健康看板' } },
        { path: '/plan', component: blank('plan'), meta: { title: '用药计划管理' } },
        { path: '/login', component: blank('login'), meta: { title: '登录', standalone: true } }
      ]
    })
  }
})

vi.mock('../src/composables/useEventStream', () => ({ useEventStream: () => {} }))

vi.mock('../src/api/emergency', () => ({ getEmergencyList: vi.fn().mockResolvedValue([]) }))
vi.mock('../src/api/plan', () => ({ getPlanList: vi.fn().mockResolvedValue([]) }))
vi.mock('../src/api/record', () => ({ getRecordList: vi.fn().mockResolvedValue({ stats: {} }) }))
vi.mock('../src/api/family', () => ({
  getPendingCount: vi.fn().mockResolvedValue(0),
  getFamilyContext: vi.fn().mockResolvedValue({
    plans: [],
    sosCount: 0,
    severeCount: 0,
    pendingCount: 0
  })
}))
vi.mock('../src/api/notify', () => ({
  getNotifyInbox: vi.fn().mockResolvedValue([]),
  getUnreadNotifyCount: vi.fn().mockResolvedValue(0),
  ackNotify: vi.fn().mockResolvedValue({}),
  ackAllNotify: vi.fn().mockResolvedValue({})
}))
vi.mock('../src/components/CareContextPanel.vue', () => ({ default: { template: '<div class="ctx-stub" />' } }))
vi.mock('../src/components/CommandPalette.vue', () => ({ default: { template: '<div class="palette-stub" />' } }))
vi.mock('../src/components/SosAlertWatcher.vue', () => ({ default: { template: '<div />' } }))
vi.mock('../src/components/DemoGuide.vue', () => ({ default: { template: '<div />' } }))
vi.mock('../src/components/EntryTransition.vue', () => ({ default: { template: '<div />' } }))
vi.mock('../src/components/AiRobot.vue', () => ({ default: { template: '<div />' } }))

const router = (await import('../src/router')).default
const App = (await import('../src/App.vue')).default

describe('家属端外壳', () => {
  beforeEach(async () => {
    localStorage.setItem('ylysh_token', 'test-token')
    localStorage.setItem('ylysh_user', JSON.stringify({ username: 'wang', nickname: '家属' }))
    localStorage.setItem('ylysh_elders', JSON.stringify([{ id: 1, name: '王秀兰' }]))
    localStorage.removeItem('ylysh-ctx-collapsed')
    localStorage.removeItem('ylysh-active-elder')
    await router.push('/home')
    await router.isReady()
  })

  function mountShell() {
    return mount(App, { global: { plugins: [router, ElementPlus] } })
  }

  it('渲染图标栏、顶部进度条与主内容区', () => {
    const wrapper = mountShell()
    expect(wrapper.find('.sidebar').exists()).toBe(true)
    expect(wrapper.findAll('.rail-item')).toHaveLength(6)
    expect(wrapper.find('.route-progress').exists()).toBe(true)
    expect(wrapper.find('.main').exists()).toBe(true)
    wrapper.unmount()
  })

  it('点开分组后展示该组页面清单，活动光块随抽屜出现', async () => {
    const wrapper = mountShell()
    const railItems = wrapper.findAll('.rail-item')
    await railItems[0].trigger('click')
    await nextTick()
    expect(wrapper.find('.menu-flyout').exists()).toBe(true)
    expect(wrapper.findAll('.side-menu .el-menu-item')).toHaveLength(8)
    expect(wrapper.find('.menu-glow').exists()).toBe(true)

    await railItems[2].trigger('click')
    await nextTick()
    expect(wrapper.findAll('.side-menu .el-menu-item')).toHaveLength(8)
    wrapper.unmount()
  })

  it('被守护者空间独立成组，入口不与成人管理混排', async () => {
    const wrapper = mountShell()
    const railItems = wrapper.findAll('.rail-item')
    await railItems[5].trigger('click')
    await nextTick()
    const items = wrapper.findAll('.side-menu .el-menu-item')
    expect(items).toHaveLength(1)
    expect(items[0].text()).toContain('数字守护空间入口')
    wrapper.unmount()
  })

  it('切换路由后顶栏标题跟随，说明 router-view 正常换页', async () => {
    const wrapper = mountShell()
    expect(wrapper.find('.topbar-title').text()).toBe('照护智能入口')

    await router.push('/plan')
    await nextTick()
    await nextTick()

    expect(wrapper.find('.topbar-title').text()).toBe('用药计划管理')
    // 换页后主内容区同步换掉
    expect(wrapper.find('.main').text()).toContain('plan')
    // 普通功能页带右侧上下文栏，首页不带
    expect(wrapper.find('.context-panel').exists()).toBe(true)
    wrapper.unmount()
  })

  it('独立页（standalone）不套家属端外壳', async () => {
    await router.push('/login')
    await nextTick()
    const wrapper = mountShell()
    expect(wrapper.find('.sidebar').exists()).toBe(false)
    wrapper.unmount()
  })

  it('右侧上下文栏可折叠，并留下展开拉手', async () => {
    await router.push('/plan')
    await nextTick()
    const wrapper = mountShell()
    await nextTick()

    expect(wrapper.find('.context-panel').exists()).toBe(true)
    await wrapper.find('.context-toggle').trigger('click')
    await nextTick()

    expect(wrapper.find('.context-panel').exists()).toBe(false)
    expect(wrapper.find('.context-handle').exists()).toBe(true)
    expect(localStorage.getItem('ylysh-ctx-collapsed')).toBe('1')
    wrapper.unmount()
  })

  it('顶栏显示当前照看老人，切换后名字跟随', async () => {
    localStorage.setItem('ylysh_elders', JSON.stringify([
      { id: 1, name: '王秀兰' },
      { id: 2, name: '李建国' }
    ]))
    const wrapper = mountShell()
    await nextTick()

    expect(wrapper.find('.elder-tag').text()).toContain('王秀兰')

    const { useElderStore } = await import('../src/stores/elder')
    useElderStore().setActiveElder(2)
    await nextTick()
    expect(wrapper.find('.elder-tag').text()).toContain('李建国')
    wrapper.unmount()
  })
})

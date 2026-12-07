// @vitest-environment happy-dom
/**
 * 守护模式配置页（GuardianModeSettings.vue）单元测试
 *
 * 家属在这里为当前照护对象选择人群模式。测试盯住：
 *   1. 四种模式卡片完整渲染，默认选中长者守护；
 *   2. 选择后按老人 id 写入本地配置，并给出提示；
 *   3. 预览链接带上模式参数，能进入 /guardian 的体验预览；
 *   4. 没有绑定老人时只提示、不写入，避免把配置写到 guest 上。
 */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createMemoryHistory } from 'vue-router'

const storeMock = await vi.hoisted(async () => {
  const { ref } = await import('vue')
  return {
    activeElder: ref({ id: 1, name: '王秀兰' }),
    activeElderId: ref(1),
    ensureEldersLoaded: vi.fn()
  }
})

const messageMock = vi.hoisted(() => ({
  warning: vi.fn(),
  success: vi.fn()
}))

const requestMock = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn()
}))

vi.mock('../src/stores/elder', () => ({
  useElderStore: () => storeMock
}))
vi.mock('../src/api/request', () => ({ default: requestMock }))
vi.mock('element-plus', () => ({ ElMessage: messageMock }))

const GuardianModeSettings = (await import('../src/views/GuardianModeSettings.vue')).default

const router = createRouter({
  history: createMemoryHistory(),
  routes: [
    { path: '/guardian-modes', component: { template: '<div />' } },
    { path: '/guardian', component: { template: '<div />' } }
  ]
})

async function mountSettings() {
  await router.push('/guardian-modes')
  await router.isReady()
  const wrapper = mount(GuardianModeSettings, { global: { plugins: [router] } })
  await flushPromises()
  return wrapper
}

describe('守护模式配置 · 渲染与选择', () => {
  beforeEach(() => {
    localStorage.clear()
    storeMock.activeElder.value = { id: 1, name: '王秀兰' }
    storeMock.activeElderId.value = 1
    storeMock.ensureEldersLoaded.mockClear()
    messageMock.warning.mockClear()
    messageMock.success.mockClear()
    requestMock.get.mockResolvedValue({ data: { code: 0, data: {} } })
    requestMock.post.mockResolvedValue({ data: { code: 0 } })
  })

  afterEach(() => {
    vi.clearAllMocks()
  })

  it('渲染四种模式，默认选中长者守护，并显示当前守护对象', async () => {
    const wrapper = await mountSettings()

    const cards = wrapper.findAll('.ms-card')
    expect(cards).toHaveLength(4)
    expect(cards.map((card) => card.find('.ms-card-title').text())).toEqual([
      '长者守护',
      '儿童守护',
      '青少年守护',
      '特殊支持守护'
    ])
    expect(wrapper.find('.ms-card.mode-elder').classes()).toContain('active')
    expect(wrapper.find('.ms-elder').text()).toContain('王秀兰')
    expect(storeMock.ensureEldersLoaded).toHaveBeenCalled()
    wrapper.unmount()
  })

  it('切换儿童守护后按老人 id 写入本地配置并提示', async () => {
    const wrapper = await mountSettings()

    await wrapper.find('.ms-card.mode-child').trigger('click')

    expect(localStorage.getItem('guardian-care-mode:1')).toBe('child')
    expect(wrapper.find('.ms-card.mode-child').classes()).toContain('active')
    expect(wrapper.find('.ms-card.mode-elder').classes()).not.toContain('active')
    expect(messageMock.success).toHaveBeenCalledWith(expect.stringContaining('儿童守护'))
    wrapper.unmount()
  })

  it('切换模式后预览链接带上对应的 mode 参数', async () => {
    const wrapper = await mountSettings()

    expect(wrapper.find('.ms-preview').attributes('href')).toBe('/guardian?mode=elder')

    await wrapper.find('.ms-card.mode-child').trigger('click')
    await flushPromises()

    expect(wrapper.find('.ms-preview').attributes('href')).toBe('/guardian?mode=child')
    wrapper.unmount()
  })

  it('读取已保存的模式作为默认选中项', async () => {
    localStorage.setItem('guardian-care-mode:1', 'support')
    const wrapper = await mountSettings()

    expect(wrapper.find('.ms-card.mode-support').classes()).toContain('active')
    expect(wrapper.find('.ms-detail h2').text()).toContain('特殊支持守护')
    wrapper.unmount()
  })
})

describe('守护模式配置 · 未绑定老人', () => {
  beforeEach(() => {
    localStorage.clear()
    storeMock.activeElder.value = null
    storeMock.activeElderId.value = null
    storeMock.ensureEldersLoaded.mockClear()
    messageMock.warning.mockClear()
    messageMock.success.mockClear()
    requestMock.get.mockResolvedValue({ data: { code: 0, data: {} } })
    requestMock.post.mockResolvedValue({ data: { code: 0 } })
  })

  afterEach(() => {
    vi.clearAllMocks()
  })

  it('没有当前老人时提示且不写入任何配置', async () => {
    const wrapper = await mountSettings()

    expect(wrapper.find('.ms-elder').text()).toContain('尚未选择老人')

    await wrapper.find('.ms-card.mode-child').trigger('click')

    expect(messageMock.warning).toHaveBeenCalled()
    expect(messageMock.success).not.toHaveBeenCalled()
    expect(localStorage.getItem('guardian-care-mode:1')).toBe(null)
    expect(localStorage.getItem('guardian-care-mode:guest')).toBe(null)
    wrapper.unmount()
  })
})
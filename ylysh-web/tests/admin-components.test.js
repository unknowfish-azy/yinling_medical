// @vitest-environment happy-dom
/**
 * 管理端基础组件：
 * - 移动卡片要能用键盘打开详情（Enter / 空格），不能只有鼠标可点；
 * - 规则运营面板拆出来后仍能自取数据、渲染移动卡片并打开只读详情；
 * - 弹窗壳统一带 admin-dialog，窄屏宽度由全局样式接管。
 */
import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import AdminMobileCard from '../src/components/admin/AdminMobileCard.vue'
import AdminDialog from '../src/components/admin/AdminDialog.vue'

const rules = [
  {
    id: 1,
    name: '心率异常',
    eventType: 'heart_rate',
    expression: '#value > 120',
    level: 'warning',
    action: 'alert',
    hitCount: 12,
    enabled: 1
  }
]

const flags = [
  {
    id: 2,
    flagKey: 'visit_family_confirm',
    name: '家属确认走访',
    description: '灰度期间家属可代确认',
    communities: '朝阳社区',
    rolloutPercent: 50,
    enabled: 1
  }
]

const aiCost = {
  total: 12.5,
  prices: [{ scene: 'llm', name: '大模型', unitPrice: 0.02 }],
  rows: [{ community: '朝阳社区', sis: 1, ocr: 2, llm: 3, sms: 4, cost: 12.5 }]
}

vi.mock('../src/api/adminExt', () => ({
  getRuleCenter: vi.fn().mockResolvedValue(rules),
  getFeatureFlags: vi.fn().mockResolvedValue(flags),
  getAiCost: vi.fn().mockResolvedValue(aiCost),
  getRuleVersions: vi.fn().mockResolvedValue([]),
  publishRuleVersion: vi.fn().mockResolvedValue({}),
  rollbackRule: vi.fn().mockResolvedValue({}),
  saveFeatureFlag: vi.fn().mockResolvedValue({}),
  testRule: vi.fn().mockResolvedValue({ matched: true, value: 130 }),
  toggleFeatureFlag: vi.fn().mockResolvedValue({}),
  toggleRule: vi.fn().mockResolvedValue({})
}))

const AdminRuleOpsPanel = (await import('../src/components/admin/AdminRuleOpsPanel.vue')).default

afterEach(() => {
  document.body.innerHTML = ''
})

describe('AdminMobileCard', () => {
  it('可点击卡片挂 button 语义，回车与空格都能打开详情', async () => {
    const wrapper = mount(AdminMobileCard, {
      props: { clickable: true },
      slots: { default: '<p>内容</p>' }
    })
    expect(wrapper.attributes('role')).toBe('button')
    expect(wrapper.attributes('tabindex')).toBe('0')

    await wrapper.trigger('keydown', { key: 'Enter' })
    await wrapper.trigger('keydown', { key: ' ' })
    expect(wrapper.emitted('click')).toHaveLength(2)
  })

  it('普通卡片不抢键盘焦点，回车不触发', async () => {
    const wrapper = mount(AdminMobileCard, { props: { clickable: false } })
    expect(wrapper.attributes('role')).toBeUndefined()
    expect(wrapper.attributes('tabindex')).toBeUndefined()
    await wrapper.trigger('keydown', { key: 'Enter' })
    expect(wrapper.emitted('click')).toBeUndefined()
  })

  it('风险与停用状态落到既有样式类上', () => {
    const wrapper = mount(AdminMobileCard, { props: { clickable: true, risk: true, off: true } })
    expect(wrapper.classes()).toContain('admin-mobile-card')
    expect(wrapper.classes()).toContain('is-clickable')
    expect(wrapper.classes()).toContain('risk')
    expect(wrapper.classes()).toContain('off')
  })
})

describe('AdminRuleOpsPanel', () => {
  it('窄屏渲染卡片流，并展示规则、灰度与成本合计', async () => {
    const wrapper = mount(AdminRuleOpsPanel, {
      props: { narrow: true },
      global: { plugins: [ElementPlus] }
    })
    await flushPromises()

    const cards = wrapper.findAll('.admin-mobile-card')
    expect(cards.length).toBe(3)
    expect(wrapper.text()).toContain('心率异常')
    expect(wrapper.text()).toContain('家属确认走访')
    expect(wrapper.text()).toContain('¥12.50')
    expect(wrapper.findAll('.admin-mobile-empty').length).toBe(0)
  })

  it('点开规则卡片先看只读详情，不直接启停', async () => {
    const wrapper = mount(AdminRuleOpsPanel, {
      props: { narrow: true },
      global: { plugins: [ElementPlus] },
      attachTo: document.body
    })
    await flushPromises()

    await wrapper.findAll('.admin-mobile-card')[0].trigger('click')
    await flushPromises()

    expect(document.body.textContent).toContain('告警规则 · 心率异常')
    expect(document.body.textContent).toContain('条件表达式：#value > 120')
  })

  it('窄屏下规则表换成卡片后不再渲染桌面表格', async () => {
    const wrapper = mount(AdminRuleOpsPanel, {
      props: { narrow: true },
      global: { plugins: [ElementPlus] }
    })
    await flushPromises()
    expect(wrapper.find('.el-table').exists()).toBe(false)
  })
})

describe('AdminDialog', () => {
  it('统一套 admin-dialog 外壳，并透出标题与页脚插槽', async () => {
    const wrapper = mount(AdminDialog, {
      props: { modelValue: true, title: '规则详情', width: '520px' },
      slots: { default: '<p>正文</p>', footer: '<button>关闭</button>' },
      global: { plugins: [ElementPlus] },
      attachTo: document.body
    })
    await flushPromises()

    const dialog = wrapper.findComponent({ name: 'ElDialog' })
    expect(dialog.props('title')).toBe('规则详情')
    expect(dialog.props('width')).toBe('520px')
    expect(document.body.textContent).toContain('正文')
    expect(document.body.textContent).toContain('关闭')
    const shell = document.body.querySelector('.admin-dialog')
    expect(shell).toBeTruthy()
  })

  it('关闭时向上同步 v-model', async () => {
    const wrapper = mount(AdminDialog, {
      props: { modelValue: true, title: '详情' },
      global: { plugins: [ElementPlus] }
    })
    wrapper.findComponent({ name: 'ElDialog' }).vm.$emit('update:modelValue', false)
    expect(wrapper.emitted('update:modelValue')).toEqual([[false]])
  })
})

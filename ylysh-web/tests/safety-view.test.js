// @vitest-environment happy-dom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

const activePlans = [
  {
    planId: 1, medicineName: '阿仑膦酸钠', dosage: '70mg', remindTime: '08:00',
    ingredient: '阿仑膦酸钠', criticality: 'L1', criticalityText: 'L1 关键', mealAdvice: '空腹'
  },
  {
    planId: 2, medicineName: '碳酸钙', dosage: '1 片', remindTime: '09:00',
    ingredient: '碳酸钙', criticality: 'L2', criticalityText: 'L2 常规', mealAdvice: '餐后'
  }
]

const conflict = {
  level: 'medium',
  levelText: '需谨慎',
  category: '吸收下降',
  pair: '碳酸钙 + 阿仑膦酸钠',
  effect: '阿仑膦酸钠与钙片同服会相互影响吸收，降低骨质疏松治疗效果。',
  advice: '两者错开至少 2 小时服用；阿仑膦酸钠晨起空腹用足量温水送服。',
  gapHours: 2,
  shiftSuggestion: '两者需间隔至少 2 小时：「碳酸钙」当前提醒 09:00，建议移到 10:00 之后。',
  sourceRemindTime: '08:00',
  existingRemindTime: '09:00'
}

const stats = { planCount: 2, drugCount: 2, conflictCount: 1, highCount: 0, criticalCount: 1, ruleCount: 12 }

vi.mock('../src/api/plan', () => ({ getSafetyView: vi.fn() }))
vi.mock('../src/utils/auth', () => ({ getElders: () => [{ id: 1, name: '王秀兰' }] }))

import { getSafetyView } from '../src/api/plan'
import MedicationSafety from '../src/views/MedicationSafety.vue'

const push = vi.fn()

function mountView() {
  return mount(MedicationSafety, {
    global: {
      plugins: [ElementPlus],
      mocks: { $router: { push } }
    }
  })
}

describe('在服用药安全页', () => {
  beforeEach(() => {
    vi.mocked(getSafetyView).mockReset()
  })

  it('展示在服清单与冲突的错开建议', async () => {
    vi.mocked(getSafetyView).mockResolvedValue({
      elderId: 1, checkedAt: '2026-11-17T12:30:00', activePlans, conflicts: [conflict], stats, hasHighRisk: false
    })

    const wrapper = mountView()
    await flushPromises()
    const text = wrapper.text()

    expect(getSafetyView).toHaveBeenCalledWith('1')
    expect(text).toContain('阿仑膦酸钠')
    expect(text).toContain('碳酸钙')
    expect(text).toContain('吸收下降')
    expect(text).toContain('建议移到 10:00 之后')
    // L1 关键药单独计数，避免「有药在吃」被当成没事
    expect(text).toContain('L1 关键药')
  })

  it('没有冲突时不能说成安全', async () => {
    vi.mocked(getSafetyView).mockResolvedValue({
      elderId: 1, checkedAt: '2026-11-17T12:30:00', activePlans, conflicts: [],
      stats: { ...stats, conflictCount: 0 }, hasHighRisk: false
    })

    const wrapper = mountView()
    await flushPromises()
    const text = wrapper.text()

    expect(text).toContain('这不等于可以随意同服')
    expect(text).not.toContain('可以安全同服')
  })

  it('没有在服计划时提示去维护计划', async () => {
    vi.mocked(getSafetyView).mockResolvedValue({
      elderId: 1, checkedAt: '2026-11-17T12:30:00', activePlans: [], conflicts: [],
      stats: { planCount: 0, drugCount: 0, conflictCount: 0, highCount: 0, criticalCount: 0, ruleCount: 12 },
      hasHighRisk: false
    })

    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.text()).toContain('还没有启用中的用药计划')
  })
})

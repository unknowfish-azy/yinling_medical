// @vitest-environment happy-dom
/**
 * 管理端「区域驾驶舱」挂载测试。
 *
 * 这一页最容易读错的两处都与「没有数据」有关：
 * 1. 没有在办工单时超时率不是 0%——写 0% 会让这个片区看起来零超时；
 * 2. 「需关注」只数极高会被中高扎堆的社区读成 0 人，必须与上方 KPI 同口径。
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

const cockpitPayload = {
  windowDays: 14,
  generatedAt: '2026-11-18 16:00:00',
  riskCacheSeconds: 12,
  overview: {
    elders: 42,
    highRisk: 0,
    mediumRisk: 5,
    lowRisk: 37,
    avgScore: 18.4,
    adherence: 86.5,
    adherenceAvailable: true,
    confirmed: 120,
    known: 139,
    due: 145,
    missed: 19,
    pendingRecords: 6,
    openOrders: 0,
    overdueOrders: 0,
    // overdueRate 缺省：一单在办都没有，超时率无从判断
    devices: 30,
    onlineDevices: 27,
    deviceOnlineRate: 90
  },
  riskBands: [
    { label: '极高', count: 0, ratio: 0 },
    { label: '高', count: 0, ratio: 0 },
    { label: '中', count: 5, ratio: 11.9 },
    { label: '低', count: 37, ratio: 88.1 }
  ],
  communities: [
    {
      community: '朝阳社区',
      elders: 42,
      staff: 3,
      adminStaff: 1,
      highRisk: 0,
      mediumRisk: 5,
      lowRisk: 37,
      avgScore: 18.4,
      adherence: 86.5,
      openOrders: 0,
      overdueOrders: 0,
      devices: 30,
      onlineDevices: 27,
      deviceOnlineRate: 90
    }
  ],
  notes: []
}

const getAdminCockpit = vi.fn().mockResolvedValue(cockpitPayload)

vi.mock('../src/api/admin', () => ({
  getAdminOverview: vi.fn().mockResolvedValue({}),
  getAdminStaff: vi.fn().mockResolvedValue([]),
  getAdminAudit: vi.fn().mockResolvedValue({ items: [], total: 0 }),
  getAdminTrend: vi.fn().mockResolvedValue([]),
  getAdminCommunities: vi.fn().mockResolvedValue([]),
  getAdminSystem: vi.fn().mockResolvedValue({}),
  getAdminCockpit,
  getAdminCockpitCommunity: vi.fn().mockResolvedValue({}),
  getAdminEffect: vi.fn().mockResolvedValue({}),
  getAdminQuality: vi.fn().mockResolvedValue({}),
  getAdminQualityTrend: vi.fn().mockResolvedValue({}),
  getAdminResourcePlan: vi.fn().mockResolvedValue({})
}))

vi.mock('vue-router', () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }))

const AdminConsole = (await import('../src/views/AdminConsole.vue')).default

async function openCockpitSection() {
  const wrapper = mount(AdminConsole, { global: { plugins: [ElementPlus] } })
  await flushPromises()
  const navItem = wrapper.findAll('.nav-item').find((item) => item.text().includes('区域驾驶舱'))
  expect(navItem, '侧边菜单里应当有「区域驾驶舱」').toBeTruthy()
  await navItem.trigger('click')
  await flushPromises()
  return wrapper
}

describe('管理端区域驾驶舱', () => {
  beforeEach(() => {
    getAdminCockpit.mockClear()
  })

  it('点开驾驶舱就按默认 14 天窗口拉一次数据', async () => {
    await openCockpitSection()
    expect(getAdminCockpit).toHaveBeenCalledWith(14)
  })

  it('没有在办工单时超时率说「当前无在办工单」，不说 0%', async () => {
    const wrapper = await openCockpitSection()
    const text = wrapper.text()
    expect(text).toContain('当前无在办工单')
    expect(text).not.toContain('超时率 0%')
  })

  it('社区的「需关注」按极高 + 中高计数，与上方 KPI 同口径', async () => {
    const wrapper = await openCockpitSection()
    const cell = wrapper.find('.community-table span[title="极高 0 人 · 中高 5 人"]')
    expect(cell.exists(), '社区行应给出极高中高的拆分提示').toBe(true)
    // 只有中高、没有极高：这一行不能显示成 0
    expect(cell.text()).toBe('5')
    expect(wrapper.text()).toContain('极高 0 · 中高 5')
  })

  it('依从率缺省时显示「暂无数据」而不是 0%', async () => {
    getAdminCockpit.mockResolvedValueOnce({
      ...cockpitPayload,
      overview: { ...cockpitPayload.overview, adherence: null, adherenceAvailable: false }
    })
    const wrapper = await openCockpitSection()
    expect(wrapper.text()).toContain('暂无数据')
  })
})

// @vitest-environment happy-dom
/**
 * 管理端「资源配置」页挂载测试。
 *
 * 这一页的价值全在数字能不能对上：编制、需配、缺口、负荷率，
 * 任何一个字段名写错，页面就会静默显示 0 人 —— 管理员据此去申请编制，
 * 错的是真金白银。所以这里把后端返回的结构整份喂进去，验证渲染结果。
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

const planPayload = {
  windowDays: 30,
  params: { minutesPerVisit: 40, minutesPerOrder: 20, maxEldersPerStaff: 120 },
  summary: {
    communities: 2,
    elders: 300,
    staff: 2,
    requiredStaff: 4,
    gap: 2,
    // 缺口与可调剂富余分开给：净值为 0 也可能有人手不足，不能让两个数互相抵消
    shortage: 2,
    spare: 2,
    understaffed: 1,
    balanced: 0,
    surplus: 1,
    unassignedElders: 5,
    unassignedCommunities: 1,
    eldersPerStaff: 150,
    maxLoadRate: 159.4,
    minLoadRate: 6.3,
    loadSpread: 153.1
  },
  communities: [
    {
      community: '朝阳社区',
      elders: 300,
      critical: 30,
      high: 60,
      medium: 120,
      low: 90,
      staff: 2,
      orders: 200,
      openOrders: 30,
      overdueOrders: 2,
      visitsPerMonth: 405,
      visitMinutes: 16200,
      orderMinutes: 4000,
      needMinutes: 20200,
      needHours: 336.7,
      requiredStaff: 4,
      gap: 2,
      loadRate: 159.4,
      loadRateAfterOne: 106.3,
      bottleneck: '以走访为主',
      verdict: '缺编 2 人',
      tone: 'high',
      reason: '在册 300 位老人（极高 30 / 高 60），月需走访 405 次、工单约 200 单',
      advice: '建议增配 2 人，编配到位后负荷率从 159% 降到约 80%。缺口主要在走访，优先补网格员而不是坐班岗',
      eldersPerStaff: 150,
      smallSample: false
    },
    {
      community: '幸福社区',
      elders: 12,
      critical: 0,
      high: 0,
      medium: 12,
      low: 0,
      staff: 3,
      orders: 0,
      openOrders: 0,
      overdueOrders: 0,
      visitsPerMonth: 12,
      visitMinutes: 480,
      orderMinutes: 0,
      needMinutes: 480,
      needHours: 8,
      requiredStaff: 1,
      gap: -2,
      loadRate: 2.5,
      loadRateAfterOne: 1.9,
      bottleneck: '以走访为主',
      verdict: '富余 2 人',
      tone: 'idle',
      reason: '在册 12 位老人，月需走访 12 次',
      advice: '编制富余 2 人，可支援缺口社区或承接新增片区',
      eldersPerStaff: 4,
      smallSample: true
    },
    {
      // 档案没填社区的那一堆：不是片区，不计入社区数、不参与借调，但要看得见
      community: '未分配社区',
      elders: 5,
      critical: 1,
      high: 1,
      medium: 2,
      low: 1,
      staff: 0,
      orders: 0,
      openOrders: 0,
      overdueOrders: 0,
      visitsPerMonth: 8,
      visitMinutes: 320,
      orderMinutes: 0,
      needMinutes: 320,
      needHours: 5.3,
      requiredStaff: 1,
      gap: 1,
      bottleneck: '以走访为主',
      verdict: '待补社区归属',
      tone: 'medium',
      reason: '这 5 位老人档案里没有所属社区，暂时无法归到任何一个服务片区。',
      advice: '老人档案缺「所属社区」字段，这 5 位老人既没有走访责任人也进不了调配测算；先在档案里补齐社区归属',
      smallSample: true,
      unassigned: true
    }
  ],
  transfers: [{ from: '幸福社区', to: '朝阳社区', count: 2, note: '幸福社区富余 2 人、朝阳社区缺 2 人，借调 2 人后两边都接近匹配' }],
  advices: [{ level: 'high', title: '朝阳社区缺 2 人', detail: '建议增配 2 人，编配到位后负荷率从 159% 降到约 80%' }],
  notes: ['月有效工时按 22 个工作日 × 8 小时 × 0.6 计', '走访频次：极高 4 次/月、高 2 次/月']
}

const getAdminResourcePlan = vi.fn().mockResolvedValue(planPayload)

vi.mock('../src/api/admin', () => ({
  getAdminOverview: vi.fn().mockResolvedValue({}),
  getAdminStaff: vi.fn().mockResolvedValue([]),
  getAdminAudit: vi.fn().mockResolvedValue({ items: [], total: 0 }),
  getAdminTrend: vi.fn().mockResolvedValue([]),
  getAdminCommunities: vi.fn().mockResolvedValue([]),
  getAdminSystem: vi.fn().mockResolvedValue({}),
  getAdminCockpit: vi.fn().mockResolvedValue({}),
  getAdminCockpitCommunity: vi.fn().mockResolvedValue({}),
  getAdminEffect: vi.fn().mockResolvedValue({}),
  getAdminQuality: vi.fn().mockResolvedValue({}),
  getAdminResourcePlan
}))

vi.mock('vue-router', () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }))

const AdminConsole = (await import('../src/views/AdminConsole.vue')).default

async function openResourceSection() {
  const wrapper = mount(AdminConsole, { global: { plugins: [ElementPlus] } })
  await flushPromises()
  const navItem = wrapper.findAll('.nav-item').find((item) => item.text().includes('资源配置'))
  expect(navItem, '侧边菜单里应当有「资源配置」').toBeTruthy()
  await navItem.trigger('click')
  await flushPromises()
  return wrapper
}

describe('管理端资源配置', () => {
  beforeEach(() => {
    getAdminResourcePlan.mockClear()
  })

  it('点开资源配置就按默认 30 天窗口拉一次测算', async () => {
    await openResourceSection()
    expect(getAdminResourcePlan).toHaveBeenCalledWith(30)
  })

  it('KPI 区展示编制、需配、缺口与负荷率', async () => {
    const wrapper = await openResourceSection()
    const text = wrapper.text()
    expect(text).toContain('在岗社区人力')
    expect(text).toContain('测算需配')
    // 缺口与可调剂富余分开显示：净值 0 也可能有人手不足
    expect(text).toContain('缺口合计 2 人')
    expect(text).toContain('可调剂富余 2 人')
    expect(text).toContain('159.4')
    expect(text).toContain('待增编社区')
    // 档案缺社区的人数要挂在工具条上，否则这批老人在测算里彻底隐身
    expect(text).toContain('5 位老人未标注社区')
  })

  it('社区表按状态渲染，缺编与富余各自成行', async () => {
    const wrapper = await openResourceSection()
    const text = wrapper.text()
    expect(text).toContain('朝阳社区')
    expect(text).toContain('缺编 2 人')
    expect(text).toContain('富余 2 人')
    expect(text).toContain('以走访为主')
    // 规模太小的社区要标出来，避免拿 12 位老人的测算去要编制
    expect(text).toContain('规模小')
    // 未分配社区要单列并标「待补档案」，不能混成一个真实片区
    expect(text).toContain('待补档案')
    expect(text).toContain('待补社区归属')
  })

  it('跨社区调配与结论都来自后端，不在前端重算', async () => {
    const wrapper = await openResourceSection()
    const text = wrapper.text()
    expect(text).toContain('幸福社区 → 朝阳社区 · 2 人')
    expect(text).toContain('朝阳社区缺 2 人')
    expect(text).toContain('月有效工时按 22 个工作日')
  })

  it('负向：后端返回空对象时不炸，显示 0 而不是 NaN', async () => {
    getAdminResourcePlan.mockResolvedValueOnce({})
    const wrapper = await openResourceSection()
    const text = wrapper.text()
    expect(text).not.toContain('NaN')
    expect(text).toContain('暂无可执行的跨社区调配')
  })
})

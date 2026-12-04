// @vitest-environment happy-dom
/**
 * 管理端「质量治理」页挂载测试。
 *
 * 这一页最容易骗人的是"没有数据"被当成"没有问题"：
 * 没有工单时超时率不是 0%，上期压下来的单子不该因为不在窗口里就消失。
 * 所以断言集中在两处：缺省值必须显示成「—」，结转单必须单独列出来。
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

const qualityPayload = {
  windowDays: 30,
  generatedAt: '2026-11-18 15:00:00',
  summary: {
    orders: 40,
    finished: 30,
    openOrders: 10,
    overdue: 6,
    openOverdue: 4,
    lateFinished: 2,
    // 超时后被自动重派、正在重新计时：算违约，不算"此刻超时"
    redispatched: 3,
    // 没有任何工单时后端返回 null，前端要显示「—」而不是 0%
    overdueRate: null,
    escalated: 1,
    avgFirstResponseMin: 12.5
  },
  carriedOver: { open: 3, overdue: 2, oldestDays: 45 },
  byCommunity: [],
  bySource: [],
  byRisk: [],
  responseBands: [],
  staffLoad: [],
  confirm: { pending: 5, confirmed: 3, disputed: 1, base: 9, rate: 33.3, available: true },
  visit: { required: 10, done: 6, rate: 60 },
  suggestions: [
    {
      level: 'high',
      title: '3 张单子是上期结转的',
      detail: '这些单在所选窗口之前创建、至今仍未结案，最长已挂 45 天',
      source: 'carriedOver'
    }
  ]
}

const getAdminQuality = vi.fn().mockResolvedValue(qualityPayload)

/**
 * 趋势：最近一批还没结案，结案率 50%，必须标成"不可比"。
 * 这是这一页最容易被读错的地方——本周超时率 0%，如果直接拿来和 40% 比，
 * 就会得出"整改大获成功"的结论，其实只是单子还没到期。
 */
const trendPayload = {
  weeks: 12,
  generatedAt: '2026-11-18 15:00:00',
  buckets: [
    {
      label: '10-22~10-28',
      start: '2026-10-22',
      end: '2026-10-28',
      orders: 10,
      finished: 10,
      openOrders: 0,
      overdue: 4,
      lateFinished: 4,
      overdueRate: 40,
      settledRatio: 1,
      avgFirstResponseMin: 6,
      avgHandleHours: 12,
      visitRate: 80,
      comparable: true
    },
    {
      label: '11-12~11-18（本周）',
      start: '2026-11-12',
      end: '2026-11-18',
      orders: 6,
      finished: 3,
      openOrders: 3,
      overdue: 0,
      lateFinished: 0,
      overdueRate: 0,
      settledRatio: 0.5,
      avgFirstResponseMin: 8,
      avgHandleHours: 5,
      visitRate: null,
      comparable: false
    }
  ],
  verdict: {
    level: 'improving',
    text: '最近一周（10-22~10-28）超时率 10.0%，比之前 2 周的均值 40.0% 下降 30.0 个百分点，整改有效。',
    overdueRateDelta: -30,
    baselineOverdueRate: 40,
    baselineWeeks: 2,
    recentLabel: '10-22~10-28',
    baselineLabel: '前 2 周均值',
    settledRatio: 1,
    openOrders: 0
  }
}

const getAdminQualityTrend = vi.fn().mockResolvedValue(trendPayload)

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
  getAdminQuality,
  getAdminQualityTrend,
  getAdminResourcePlan: vi.fn().mockResolvedValue({})
}))

vi.mock('vue-router', () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }))

const AdminConsole = (await import('../src/views/AdminConsole.vue')).default

async function openQualitySection() {
  const wrapper = mount(AdminConsole, { global: { plugins: [ElementPlus] } })
  await flushPromises()
  const navItem = wrapper.findAll('.nav-item').find((item) => item.text().includes('质量治理'))
  expect(navItem, '侧边菜单里应当有「质量治理」').toBeTruthy()
  await navItem.trigger('click')
  await flushPromises()
  return wrapper
}

describe('管理端质量治理', () => {
  beforeEach(() => {
    getAdminQuality.mockClear()
  })

  it('点开质量治理就按默认 30 天窗口拉一次数据', async () => {
    await openQualitySection()
    expect(getAdminQuality).toHaveBeenCalledWith(30)
  })

  it('超时率缺省时显示「—」，不能显示成 0%', async () => {
    const wrapper = await openQualitySection()
    const text = wrapper.text()
    expect(text).toContain('超时率 —')
    expect(text).not.toContain('超时率 0%')
  })

  it('平均首响没有样本时显示「—」，不报「0 分钟」的满分表现', async () => {
    getAdminQuality.mockResolvedValueOnce({
      ...qualityPayload,
      summary: { ...qualityPayload.summary, avgFirstResponseMin: null }
    })
    const wrapper = await openQualitySection()
    const text = wrapper.text()
    expect(text).toContain('本期还没有工单被接单')
    expect(text).not.toContain('0分钟')
  })

  it('此刻超时与已重派分开，避免和社区端的临期数对不上', async () => {
    const wrapper = await openQualitySection()
    const text = wrapper.text()
    expect(text).toContain('此刻超时 4')
    expect(text).toContain('已重派 3')
  })

  it('上期结转单独列出，含超时数与最长挂账天数', async () => {
    const wrapper = await openQualitySection()
    const text = wrapper.text()
    expect(text).toContain('上期结转')
    expect(text).toContain('3')
    expect(text).toContain('已超时 2')
    expect(text).toContain('最长已挂 45 天')
  })

  it('后端给的整改建议照原样渲染，不在前端另编', async () => {
    const wrapper = await openQualitySection()
    expect(wrapper.text()).toContain('3 张单子是上期结转的')
  })

  it('趋势结论照原样展示，并说明对比的是哪几周的均值', async () => {
    const wrapper = await openQualitySection()
    const text = wrapper.text()
    expect(getAdminQualityTrend).toHaveBeenCalledWith(12)
    expect(text).toContain('整改有没有用')
    expect(text).toContain('比之前 2 周的均值 40.0% 下降 30.0 个百分点')
  })

  it('未结案的批次标成「在办 N」并画灰条，不能和已结案的批次比高低', async () => {
    const wrapper = await openQualitySection()
    const rows = wrapper.findAll('.trend-list li')
    expect(rows.length).toBe(2)
    // 最后一行是本周：6 单只结了 3 单
    expect(rows[1].text()).toContain('在办 3')
    expect(rows[1].find('.trend-bar i').classes()).toContain('is-pending')
    expect(rows[1].find('.trend-tag').classes()).toContain('is-pending')
    // 已结案那行不该被打上"不可比"的标记
    expect(rows[0].find('.trend-bar i').classes()).not.toContain('is-pending')
  })

  it('趋势接口没返回时给出「暂无趋势数据」，不留一块空白', async () => {
    getAdminQualityTrend.mockResolvedValueOnce({})
    const wrapper = await openQualitySection()
    expect(wrapper.text()).toContain('暂无趋势数据')
  })
})

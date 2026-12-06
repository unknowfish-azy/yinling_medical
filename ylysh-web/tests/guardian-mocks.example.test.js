// @vitest-environment happy-dom
import { describe, it, expect, vi } from 'vitest'
import {
  createApiError,
  createConfirmResult,
  createMany,
  createElderBundle,
  createNetworkError,
  createNurseChatResult,
  createNurseContext,
  createPaged,
  createPendingRecord,
  createTimeoutError,
  createTodayPlanItem,
  createTodayPlans,
  installGuardianApiDefaults
} from './helpers/guardian-mocks'

const api = vi.hoisted(() => ({
  getPendingRecord: vi.fn(),
  getTodayPlans: vi.fn(),
  getNurseContext: vi.fn(),
  nurseChat: vi.fn(),
  confirmVoiceText: vi.fn(),
  triggerSos: vi.fn()
}))
const authMock = vi.hoisted(() => ({ getElderUser: vi.fn(), clearElderAuth: vi.fn() }))

describe('guardian-mocks 示例', () => {
  it('一键装配默认值', async () => {
    installGuardianApiDefaults(api, authMock, { pending: createPendingRecord() })
    await expect(api.getPendingRecord()).resolves.toMatchObject({ id: 101 })
  })

  it('批量与分页', () => {
    const items = createMany(createTodayPlanItem, 25, (index) => ({ planId: 1000 + index }))
    const page = createPaged(items.slice(10, 20), { page: 2, size: 10, total: 25 })
    expect(page.records).toHaveLength(10)
    expect(page.total).toBe(25)
  })

  it('关联数据 id 一致', () => {
    const bundle = createElderBundle()
    expect(bundle.pending.elderId).toBe(bundle.user.id)
    expect(bundle.todayPlans.items[0].recordId).toBe(bundle.pending.id)
  })

  it('复杂场景：空回复走兜底', () => {
    const chat = createNurseChatResult({ reply: '' })
    expect(chat.reply || '我在听，您慢慢说。').toBe('我在听，您慢慢说。')
  })

  it('今日计划聚合计数', () => {
    const plans = createTodayPlans({ items: [createTodayPlanItem({ state: 'taken' })] })
    expect(plans.taken).toBe(1)
    expect(plans.remaining).toBe(0)
  })

  // 工厂是同步纯函数，异步时序由 vi.fn() 承载
  it('异步 Mock：延迟返回（先加载态后内容）', async () => {
    api.getNurseContext.mockImplementation(async () => {
      await new Promise((resolve) => setTimeout(resolve, 0))
      return createNurseContext({ greeting: '中午好' })
    })

    await expect(api.getNurseContext()).resolves.toMatchObject({ greeting: '中午好' })
  })

  it('异步 Mock：超时走超时文案', async () => {
    api.nurseChat.mockRejectedValueOnce(createTimeoutError())

    await expect(api.nurseChat()).rejects.toMatchObject({ code: 'ECONNABORTED' })
  })

  it('异步 Mock：断网无 response', async () => {
    api.getPendingRecord.mockRejectedValueOnce(createNetworkError())

    await expect(api.getPendingRecord()).rejects.not.toHaveProperty('response')
  })

  it('异步 Mock：一次性序列（成功 → 500）', async () => {
    api.confirmVoiceText
      .mockResolvedValueOnce(createConfirmResult())
      .mockRejectedValueOnce(createApiError({ status: 500 }))

    await expect(api.confirmVoiceText()).resolves.toMatchObject({ code: 0 })
    await expect(api.confirmVoiceText()).rejects.toMatchObject({ response: { status: 500 } })
  })
})

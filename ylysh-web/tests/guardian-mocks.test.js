/**
 * guardian-mocks.js 单元测试
 *
 * 目标：覆盖模块全部公共导出（工厂 + 通用工具 + 一键装配）的正常流程、
 * 参数校验、边界与极端输入、异常类型与错误信息、并发调用与结构正确性，
 * 行/分支/函数覆盖率 100%。
 * 结构统一为 Given-When-Then。
 */
import { describe, it, expect, vi } from 'vitest'
import {
  PLAN_STATE_TEXT,
  createSuccessResult,
  createFailResult,
  createFailResultWithoutMessage,
  createElderUser,
  createPendingRecord,
  createPendingRecordWithoutPlan,
  createTodayPlanItem,
  createTodayPlans,
  createTodayPlansWithAllStates,
  createNurseSuggestion,
  createNurseContext,
  createNurseAction,
  createNurseChatResult,
  createConfirmResult,
  createSosResult,
  createApiError,
  createNetworkError,
  createTimeoutError,
  createBareRejection,
  createRawError,
  createMany,
  defineFactory,
  createPaged,
  createTreeNode,
  createTree,
  createElderBundle,
  installGuardianApiDefaults
} from './helpers/guardian-mocks'

/* ---------------- 常量 ---------------- */

describe('PLAN_STATE_TEXT', () => {
  it('Given 常量 When 读取 Then 与后端 stateText 文案一致', () => {
    // Then
    expect(PLAN_STATE_TEXT).toEqual({
      taken: '已吃',
      missed: '已漏服',
      attention: '需关注',
      pending: '待确认',
      upcoming: '待吃'
    })
  })
})

/* ---------------- 响应包装 ---------------- */

describe('createSuccessResult', () => {
  it('Given 不传参 When 调用 Then 返回 code=0 且 data 为 null', () => {
    // When
    const result = createSuccessResult()
    // Then
    expect(result).toEqual({ code: 0, message: 'success', data: null })
  })

  it('Given 传入数据 When 调用 Then data 原样返回', () => {
    // Given
    const payload = { id: 1 }
    // When
    const result = createSuccessResult(payload)
    // Then
    expect(result).toEqual({ code: 0, message: 'success', data: payload })
    expect(result.data).toBe(payload)
  })

  it('Given 传入 0 When 调用 Then 保留 0 不被默认值替换', () => {
    // When
    const result = createSuccessResult(0)
    // Then
    expect(result.data).toBe(0)
  })
})

describe('createFailResult', () => {
  it('Given 不传参 When 调用 Then 使用默认 message 与 data', () => {
    // When
    const result = createFailResult()
    // Then
    expect(result).toEqual({ code: 1, message: '操作失败', data: null })
  })

  it('Given 只传 message When 调用 Then data 取默认 null', () => {
    // When
    const result = createFailResult('记录不存在')
    // Then
    expect(result).toEqual({ code: 1, message: '记录不存在', data: null })
  })

  it('Given 同时传 message 与 data When 调用 Then 两者都生效', () => {
    // When
    const result = createFailResult('记录不存在', { id: 101 })
    // Then
    expect(result).toEqual({ code: 1, message: '记录不存在', data: { id: 101 } })
  })
})

describe('createFailResultWithoutMessage', () => {
  it('Given 无参 When 调用 Then 只有 code 与 data', () => {
    // When
    const result = createFailResultWithoutMessage()
    // Then
    expect(result).toEqual({ code: 1, data: null })
    expect('message' in result).toBe(false)
  })
})

/* ---------------- 登录身份 ---------------- */

describe('createElderUser', () => {
  it('Given 不传参 When 调用 Then 返回默认老人身份', () => {
    // When
    const user = createElderUser()
    // Then
    expect(user).toEqual({ id: 1, name: '王秀兰', nickname: '王秀兰', phone: '13800008000' })
  })

  it('Given 覆盖 name When 调用 Then 只改该字段', () => {
    // When
    const user = createElderUser({ name: '李建国' })
    // Then
    expect(user.name).toBe('李建国')
    expect(user.id).toBe(1)
    expect(user.nickname).toBe('王秀兰')
  })
})

/* ---------------- 待确认记录 ---------------- */

describe('createPendingRecord', () => {
  it('Given 不传参 When 调用 Then 返回后端 pending 结构默认值', () => {
    // When
    const record = createPendingRecord()
    // Then
    expect(record).toEqual({
      id: 101,
      elderId: 1,
      planId: 201,
      time: '08:00',
      status: 0,
      medicineName: '二甲双胍缓释片',
      dosage: '0.5g × 1 片',
      remindTime: '08:00'
    })
  })

  it('Given 覆盖单个字段 When 调用 Then 只改该字段', () => {
    // When
    const record = createPendingRecord({ id: 202, status: 3 })
    // Then
    expect(record.id).toBe(202)
    expect(record.status).toBe(3)
    expect(record.medicineName).toBe('二甲双胍缓释片')
  })

  it('Given 覆盖为 null When 调用 Then 保留 null', () => {
    // When
    const record = createPendingRecord({ remindTime: null })
    // Then
    expect(record.remindTime).toBeNull()
  })
})

describe('createPendingRecordWithoutPlan', () => {
  it('Given 不传参 When 调用 Then 计划相关字段缺失', () => {
    // When
    const record = createPendingRecordWithoutPlan()
    // Then
    expect(record.planId).toBeNull()
    expect(record.medicineName).toBe('')
    expect(record.dosage).toBeNull()
    expect(record.remindTime).toBeNull()
    expect(record.id).toBe(101)
  })

  it('Given 覆盖 id When 调用 Then 覆盖优先生效', () => {
    // When
    const record = createPendingRecordWithoutPlan({ id: 202 })
    // Then
    expect(record.id).toBe(202)
    expect(record.planId).toBeNull()
  })
})

/* ---------------- 今日计划 ---------------- */

describe('createTodayPlanItem', () => {
  it('Given 不传参 When 调用 Then state=pending 且 stateText 自动推导', () => {
    // When
    const item = createTodayPlanItem()
    // Then
    expect(item.state).toBe('pending')
    expect(item.stateText).toBe('待确认')
    expect(item.recordId).toBeNull()
  })

  it('Given 五种状态 When 分别调用 Then stateText 与常量一致', () => {
    // When / Then
    for (const state of Object.keys(PLAN_STATE_TEXT)) {
      const item = createTodayPlanItem({ state })
      expect(item.stateText).toBe(PLAN_STATE_TEXT[state])
    }
  })

  it('Given state=null When 调用 Then 回退到 pending', () => {
    // When
    const item = createTodayPlanItem({ state: null })
    // Then
    expect(item.state).toBe('pending')
    expect(item.stateText).toBe('待确认')
  })

  it('Given 未知 state When 调用 Then stateText 兜底为 待吃', () => {
    // When
    const item = createTodayPlanItem({ state: 'unknown' })
    // Then
    expect(item.state).toBe('unknown')
    expect(item.stateText).toBe('待吃')
  })

  it('Given 显式覆盖 stateText When 调用 Then 覆盖值生效', () => {
    // When
    const item = createTodayPlanItem({ state: 'taken', stateText: '自定义' })
    // Then
    expect(item.stateText).toBe('自定义')
  })
})

describe('createTodayPlans', () => {
  it('Given 不传参 When 调用 Then 空列表且计数为 0', () => {
    // When
    const plans = createTodayPlans()
    // Then
    expect(plans.items).toEqual([])
    expect(plans.total).toBe(0)
    expect(plans.taken).toBe(0)
    expect(plans.remaining).toBe(0)
    expect(plans.date).toMatch(/^\d{4}-\d{2}-\d{2}$/)
  })

  it('Given 混合状态 items When 调用 Then taken/remaining 正确推导', () => {
    // Given
    const items = [
      createTodayPlanItem({ state: 'taken' }),
      createTodayPlanItem({ planId: 2, state: 'missed' }),
      createTodayPlanItem({ planId: 3, state: 'taken' })
    ]
    // When
    const plans = createTodayPlans({ items })
    // Then
    expect(plans.total).toBe(3)
    expect(plans.taken).toBe(2)
    expect(plans.remaining).toBe(1)
  })

  it('Given items 含 null When 调用 Then 不计入 taken 且不抛错', () => {
    // Given
    const items = [null, { state: 'taken' }, undefined]
    // When
    const plans = createTodayPlans({ items })
    // Then
    expect(plans.total).toBe(3)
    expect(plans.taken).toBe(1)
    expect(plans.remaining).toBe(2)
  })

  it('Given 显式覆盖 total When 调用 Then 覆盖值生效', () => {
    // When
    const plans = createTodayPlans({ items: [], total: 99, taken: 9, remaining: 90 })
    // Then
    expect(plans.total).toBe(99)
    expect(plans.taken).toBe(9)
    expect(plans.remaining).toBe(90)
  })

  it('Given items 为 null When 调用 Then 抛 TypeError', () => {
    // When / Then
    expect(() => createTodayPlans({ items: null })).toThrow(TypeError)
  })
})

describe('createTodayPlansWithAllStates', () => {
  it('Given 调用 When 返回 Then 五种状态各一条且计数正确', () => {
    // When
    const plans = createTodayPlansWithAllStates()
    // Then
    expect(plans.items).toHaveLength(5)
    expect(plans.items.map((item) => item.state)).toEqual([
      'taken', 'missed', 'attention', 'pending', 'upcoming'
    ])
    expect(plans.total).toBe(5)
    expect(plans.taken).toBe(1)
    expect(plans.remaining).toBe(4)
  })
})

/* ---------------- 数字健康助手 ---------------- */

describe('createNurseSuggestion', () => {
  it('Given 不传参 When 调用 Then 返回默认快捷指令', () => {
    // When
    const suggestion = createNurseSuggestion()
    // Then
    expect(suggestion).toEqual({ label: '我吃药了吗', text: '我吃药了吗' })
  })

  it('Given 覆盖 When 调用 Then 生效', () => {
    // When
    const suggestion = createNurseSuggestion({ label: '下一顿什么时候' })
    // Then
    expect(suggestion.label).toBe('下一顿什么时候')
    expect(suggestion.text).toBe('我吃药了吗')
  })
})

describe('createNurseContext', () => {
  it('Given 不传参 When 调用 Then 返回完整情境默认值', () => {
    // When
    const context = createNurseContext()
    // Then
    expect(context.elderId).toBe(1)
    expect(context.nickname).toBe('王秀兰')
    expect(context.greeting).toBe('早上好，该吃今天的第一次药了')
    expect(context.today).toEqual({ total: 3, taken: 1, pending: 1, remaining: 2 })
    expect(context.nextDose).toBeNull()
    expect(context.overdue).toBeNull()
    expect(context.streakDays).toBe(5)
    expect(context.streakText).toBe('已连续 5 天按时服药')
    expect(context.unreadMessages).toBe(0)
    expect(context.mood).toBe('idle')
    expect(context.suggestions).toHaveLength(4)
  })

  it('Given 只覆盖 today 部分字段 When 调用 Then today 合并且其余默认', () => {
    // When
    const context = createNurseContext({ today: { taken: 2 } })
    // Then
    expect(context.today).toEqual({ total: 3, taken: 2, pending: 1, remaining: 2 })
    expect(context.greeting).toBe('早上好，该吃今天的第一次药了')
  })

  it('Given 覆盖顶层字段 When 调用 Then 生效', () => {
    // When
    const context = createNurseContext({ greeting: '早上好', nickname: '李建国' })
    // Then
    expect(context.greeting).toBe('早上好')
    expect(context.nickname).toBe('李建国')
  })

  it('Given today 为 null When 调用 Then 使用默认 today', () => {
    // When
    const context = createNurseContext({ today: null })
    // Then
    expect(context.today).toEqual({ total: 3, taken: 1, pending: 1, remaining: 2 })
  })
})

describe('createNurseAction', () => {
  it('Given 不传参 When 调用 Then 返回默认动作', () => {
    // When
    const action = createNurseAction()
    // Then
    expect(action).toEqual({ type: 'emergency', text: '已呼叫家属与社区' })
  })

  it('Given 覆盖 When 调用 Then 生效', () => {
    // When
    const action = createNurseAction({ type: 'remind', text: '已提醒' })
    // Then
    expect(action.type).toBe('remind')
    expect(action.text).toBe('已提醒')
  })
})

describe('createNurseChatResult', () => {
  it('Given 不传参 When 调用 Then 返回默认对话结果', () => {
    // When
    const chat = createNurseChatResult()
    // Then
    expect(chat.intent).toBe('MEDICINE')
    expect(chat.reply).toBe('下一顿是中午 12 点')
    expect(chat.escalateLevel).toBe('none')
    expect(chat.source).toBe('rule')
    expect(chat.actions).toEqual([])
    expect(chat.suggestions).toHaveLength(2)
    expect(chat.interactionId).toBeNull()
  })

  it('Given actions 为 null When 调用 Then 回退为空数组', () => {
    // When
    const chat = createNurseChatResult({ actions: null })
    // Then
    expect(chat.actions).toEqual([])
  })

  it('Given actions 为数组 When 调用 Then 整体替换', () => {
    // Given
    const actions = [createNurseAction()]
    // When
    const chat = createNurseChatResult({ actions })
    // Then
    expect(chat.actions).toEqual(actions)
  })

  it('Given suggestions 为 null When 调用 Then 使用默认建议', () => {
    // When
    const chat = createNurseChatResult({ suggestions: null })
    // Then
    expect(chat.suggestions).toHaveLength(2)
  })

  it('Given suggestions 为数组 When 调用 Then 整体替换', () => {
    // Given
    const suggestions = [createNurseSuggestion({ label: '自定义' })]
    // When
    const chat = createNurseChatResult({ suggestions })
    // Then
    expect(chat.suggestions).toEqual(suggestions)
  })

  it('Given 覆盖顶层字段 When 调用 Then 生效', () => {
    // When
    const chat = createNurseChatResult({ reply: '', escalateLevel: 'high' })
    // Then
    expect(chat.reply).toBe('')
    expect(chat.escalateLevel).toBe('high')
  })
})

/* ---------------- 确认 / 呼救结果 ---------------- */

describe('createConfirmResult', () => {
  it('Given 不传参 When 调用 Then 返回成功确认结构', () => {
    // When
    const result = createConfirmResult()
    // Then
    expect(result.code).toBe(0)
    expect(result.message).toBe('success')
    expect(result.data).toEqual({
      voiceRecordId: 101,
      asrText: '我吃药了',
      status: 3,
      moderationResult: 0,
      evidenceType: 'voice',
      idempotent: false
    })
  })

  it('Given 覆盖 data 部分字段 When 调用 Then 合并保留其余字段', () => {
    // When
    const result = createConfirmResult({ data: { idempotent: true } })
    // Then
    expect(result.data.idempotent).toBe(true)
    expect(result.data.voiceRecordId).toBe(101)
    expect(result.data.status).toBe(3)
  })

  it('Given 覆盖顶层字段 When 调用 Then 生效', () => {
    // When
    const result = createConfirmResult({ code: 1, message: '失败' })
    // Then
    expect(result.code).toBe(1)
    expect(result.message).toBe('失败')
  })

  it('Given data 为 null When 调用 Then 使用默认 data', () => {
    // When
    const result = createConfirmResult({ data: null })
    // Then
    expect(result.data.voiceRecordId).toBe(101)
  })
})

describe('createSosResult', () => {
  it('Given 不传参 When 调用 Then data 为默认事件 id', () => {
    // When
    const result = createSosResult()
    // Then
    expect(result).toEqual({ code: 0, message: 'success', data: 9001 })
  })

  it('Given data=null When 调用 Then 回退默认事件 id', () => {
    // When
    const result = createSosResult({ data: null })
    // Then
    expect(result.data).toBe(9001)
  })

  it('Given data=0 When 调用 Then 保留 0', () => {
    // When
    const result = createSosResult({ data: 0 })
    // Then
    expect(result.data).toBe(0)
  })

  it('Given 自定义事件 id When 调用 Then 生效', () => {
    // When
    const result = createSosResult({ data: 7, message: '已通知' })
    // Then
    expect(result.data).toBe(7)
    expect(result.message).toBe('已通知')
  })
})

/* ---------------- 异常场景 ---------------- */

describe('createApiError', () => {
  it('Given 不传参 When 调用 Then 使用默认值', () => {
    // When
    const error = createApiError()
    // Then
    expect(error).toBeInstanceOf(Error)
    expect(error.response).toEqual({ status: 500, data: { code: 500, message: '服务暂时不可用，请稍后重试' } })
    expect(error.friendlyMessage).toBe('服务暂时不可用，请稍后重试')
  })

  it('Given 自定义 status 与 message When 调用 Then 生效', () => {
    // When
    const error = createApiError({ status: 400, message: '参数错误' })
    // Then
    expect(error.response.status).toBe(400)
    expect(error.response.data.code).toBe(400)
    expect(error.response.data.message).toBe('参数错误')
    expect(error.friendlyMessage).toBe('参数错误')
  })

  it('Given 显式 friendlyMessage When 调用 Then 优先使用它', () => {
    // When
    const error = createApiError({ message: '原始错误', friendlyMessage: '网络不太顺' })
    // Then
    expect(error.message).toBe('原始错误')
    expect(error.friendlyMessage).toBe('网络不太顺')
  })

  it('Given friendlyMessage=null When 调用 Then 回退 message', () => {
    // When
    const error = createApiError({ message: '原始错误', friendlyMessage: null })
    // Then
    expect(error.friendlyMessage).toBe('原始错误')
  })
})

describe('createNetworkError', () => {
  it('Given 不传参 When 调用 Then 使用默认文案且无 response', () => {
    // When
    const error = createNetworkError()
    // Then
    expect(error).toBeInstanceOf(Error)
    expect(error.message).toBe('无法连接服务器，请确认后端服务已启动')
    expect(error.friendlyMessage).toBe('无法连接服务器，请确认后端服务已启动')
    expect('response' in error).toBe(false)
  })

  it('Given 自定义文案 When 调用 Then 生效', () => {
    // When
    const error = createNetworkError('自定义断网文案')
    // Then
    expect(error.message).toBe('自定义断网文案')
  })
})

describe('createTimeoutError', () => {
  it('Given 调用 When 返回 Then code 与 friendlyMessage 正确', () => {
    // When
    const error = createTimeoutError()
    // Then
    expect(error).toBeInstanceOf(Error)
    expect(error.code).toBe('ECONNABORTED')
    expect(error.friendlyMessage).toBe('请求超时，请稍后重试')
  })
})

describe('createBareRejection', () => {
  it('Given 调用 When 返回 Then 为空对象', () => {
    // When
    const rejection = createBareRejection()
    // Then
    expect(rejection).toEqual({})
  })
})

describe('createRawError', () => {
  it('Given 不传参 When 调用 Then 使用默认 message 且无 friendlyMessage', () => {
    // When
    const error = createRawError()
    // Then
    expect(error).toBeInstanceOf(Error)
    expect(error.message).toBe('boom')
    expect(error.friendlyMessage).toBeUndefined()
  })

  it('Given 自定义 message When 调用 Then 生效', () => {
    // When
    const error = createRawError('自定义异常')
    // Then
    expect(error.message).toBe('自定义异常')
    expect(error.friendlyMessage).toBeUndefined()
  })
})

/* ---------------- 通用构造工具 ---------------- */

describe('createMany', () => {
  it('Given 不传 overrides When 调用 Then 每条使用默认参数', () => {
    // When
    const list = createMany(createTodayPlanItem, 3)
    // Then
    expect(list).toHaveLength(3)
    expect(list[0]).toEqual(createTodayPlanItem())
  })

  it('Given overrides 为对象 When 调用 Then 每条共用同一覆盖', () => {
    // When
    const list = createMany(createTodayPlanItem, 3, { state: 'taken' })
    // Then
    expect(list.every((item) => item.state === 'taken')).toBe(true)
  })

  it('Given overrides 为函数 When 调用 Then 按 index 动态生成', () => {
    // When
    const list = createMany(createTodayPlanItem, 3, (index) => ({ planId: 300 + index }))
    // Then
    expect(list.map((item) => item.planId)).toEqual([300, 301, 302])
  })

  it('Given count=0 When 调用 Then 返回空数组', () => {
    // When
    const list = createMany(createTodayPlanItem, 0)
    // Then
    expect(list).toEqual([])
  })

  it('Given 工厂需要第二参数 index When 调用 Then 透传 index', () => {
    // Given
    const factory = vi.fn((overrides = {}, index = 0) => ({ ...overrides, index }))
    // When
    const list = createMany(factory, 3, {})
    // Then
    expect(list.map((item) => item.index)).toEqual([0, 1, 2])
    expect(factory).toHaveBeenCalledTimes(3)
  })

  it('Given 工厂为 null When 调用 Then 抛 TypeError', () => {
    // When / Then
    expect(() => createMany(null, 2)).toThrow(TypeError)
  })
})

describe('defineFactory', () => {
  it('Given 无规则 When 调用 Then 等价于基础工厂', () => {
    // Given
    const factory = defineFactory(createTodayPlanItem)
    // When
    const item = factory()
    // Then
    expect(item).toEqual(createTodayPlanItem())
  })

  it('Given 固定值规则 When 调用 Then 覆盖基础字段', () => {
    // Given
    const factory = defineFactory(createTodayPlanItem, { remark: '按规则生成' })
    // When
    const item = factory({ state: 'taken' })
    // Then
    expect(item.remark).toBe('按规则生成')
    expect(item.state).toBe('taken')
  })

  it('Given 函数规则 When 调用 Then 收到 index/data/overrides', () => {
    // Given
    const factory = defineFactory(createTodayPlanItem, {
      planId: (index, data, overrides) => 400 + index + (data?.planId ?? 0) - 201
    })
    // When
    const item = factory({ planId: 201 }, 2)
    // Then
    expect(item.planId).toBe(402)
  })

  it('Given 不传 index When 调用 Then 默认 index=0', () => {
    // Given
    const factory = defineFactory(createTodayPlanItem, { planId: (index) => 500 + index })
    // When
    const item = factory()
    // Then
    expect(item.planId).toBe(500)
  })

  it('Given 基础工厂为 null When 调用 Then 抛 TypeError', () => {
    // Given
    const factory = defineFactory(null)
    // When / Then
    expect(() => factory()).toThrow(TypeError)
  })
})

describe('createPaged', () => {
  it('Given 不传参 When 调用 Then 返回默认分页', () => {
    // When
    const page = createPaged()
    // Then
    expect(page).toEqual({ page: 1, size: 10, records: [], total: 0 })
  })

  it('Given 传入 items 与 total When 调用 Then 原样返回', () => {
    // Given
    const items = [createTodayPlanItem()]
    // When
    const page = createPaged(items, { page: 2, size: 10, total: 25 })
    // Then
    expect(page).toEqual({ page: 2, size: 10, records: items, total: 25 })
  })

  it('Given 不传 total When 调用 Then 取 items.length', () => {
    // When
    const page = createPaged([1, 2, 3])
    // Then
    expect(page.total).toBe(3)
  })

  it('Given total=0 When 调用 Then 保留 0', () => {
    // When
    const page = createPaged([], { total: 0 })
    // Then
    expect(page.total).toBe(0)
  })

  it('Given page 非法 When 调用 Then 夹紧到 1', () => {
    // When / Then
    expect(createPaged([], { page: 0 }).page).toBe(1)
    expect(createPaged([], { page: -5 }).page).toBe(1)
    expect(createPaged([], { page: null }).page).toBe(1)
    expect(createPaged([], { page: 'abc' }).page).toBe(1)
    expect(createPaged([], { page: undefined }).page).toBe(1)
  })

  it('Given page 为字符串或小数 When 调用 Then 取整', () => {
    // When / Then
    expect(createPaged([], { page: '2' }).page).toBe(2)
    expect(createPaged([], { page: 2.9 }).page).toBe(2)
  })

  it('Given size 非法或超范围 When 调用 Then 夹紧到 1..50', () => {
    // When / Then
    expect(createPaged([], { size: 999 }).size).toBe(50)
    expect(createPaged([], { size: 0 }).size).toBe(10)
    expect(createPaged([], { size: -5 }).size).toBe(1)
    expect(createPaged([], { size: undefined }).size).toBe(10)
    expect(createPaged([], { size: '20' }).size).toBe(20)
  })

  it('Given 只传第一参数 When 调用 Then 第二参数默认值生效', () => {
    // When
    const page = createPaged([1, 2])
    // Then
    expect(page.page).toBe(1)
    expect(page.size).toBe(10)
  })
})

describe('createTreeNode', () => {
  it('Given 不传参 When 调用 Then 返回默认节点', () => {
    // When
    const node = createTreeNode()
    // Then
    expect(node).toEqual({ id: 1, label: '节点', children: [] })
  })

  it('Given children=null When 调用 Then 回退空数组', () => {
    // When
    const node = createTreeNode({ children: null })
    // Then
    expect(node.children).toEqual([])
  })

  it('Given 自定义 children When 调用 Then 原样返回', () => {
    // Given
    const children = [{ id: 2, label: '子', children: [] }]
    // When
    const node = createTreeNode({ id: 1, label: '父', children })
    // Then
    expect(node.children).toBe(children)
  })

  it('Given 覆盖 id/label When 调用 Then 生效', () => {
    // When
    const node = createTreeNode({ id: 9, label: '根' })
    // Then
    expect(node.id).toBe(9)
    expect(node.label).toBe('根')
  })
})

describe('createTree', () => {
  it('Given 不传参 When 调用 Then 返回空数组', () => {
    // When
    const tree = createTree()
    // Then
    expect(tree).toEqual([])
  })

  it('Given 单层定义 When 调用 Then 生成节点', () => {
    // When
    const tree = createTree([{ id: 1, label: '根' }])
    // Then
    expect(tree).toEqual([{ id: 1, label: '根', children: [] }])
  })

  it('Given 嵌套定义 When 调用 Then 递归生成并补 children', () => {
    // Given
    const defs = [
      {
        id: 1,
        label: '根',
        children: [
          { id: 11, label: '子', children: [{ id: 111, label: '孙' }] }
        ]
      }
    ]
    // When
    const tree = createTree(defs)
    // Then
    expect(tree[0].children[0].children[0].id).toBe(111)
    expect(tree[0].children[0].children[0].children).toEqual([])
  })

  it('Given children=null When 调用 Then 视为叶子', () => {
    // When
    const tree = createTree([{ id: 1, label: '根', children: null }])
    // Then
    expect(tree[0].children).toEqual([])
  })

  it('Given children=[] When 调用 Then 视为叶子', () => {
    // When
    const tree = createTree([{ id: 1, label: '根', children: [] }])
    // Then
    expect(tree[0].children).toEqual([])
  })

  it('Given 节点为 null When 调用 Then 抛 TypeError', () => {
    // When / Then
    expect(() => createTree([null])).toThrow(TypeError)
  })
})

/* ---------------- 关联数据 ---------------- */

describe('createElderBundle', () => {
  it('Given 不传参 When 调用 Then 返回四件套且 id 咬合', () => {
    // When
    const bundle = createElderBundle()
    // Then
    expect(Object.keys(bundle).sort()).toEqual(['nurseContext', 'pending', 'todayPlans', 'user'])
    expect(bundle.user.id).toBe(1)
    expect(bundle.pending.elderId).toBe(bundle.user.id)
    expect(bundle.pending.planId).toBe(201)
    expect(bundle.todayPlans.items[0].planId).toBe(bundle.pending.planId)
    expect(bundle.todayPlans.items[0].recordId).toBe(bundle.pending.id)
    expect(bundle.todayPlans.total).toBe(1)
    expect(bundle.nurseContext.elderId).toBe(bundle.user.id)
    expect(bundle.nurseContext.nickname).toBe(bundle.user.name)
    expect(bundle.nurseContext.today).toEqual({ total: 1, taken: 0, pending: 1, remaining: 1 })
  })

  it('Given 覆盖 user When 调用 Then 关联数据跟随 user', () => {
    // When
    const bundle = createElderBundle({ user: { id: 7, name: '李建国' } })
    // Then
    expect(bundle.pending.elderId).toBe(7)
    expect(bundle.nurseContext.elderId).toBe(7)
    expect(bundle.nurseContext.nickname).toBe('李建国')
  })

  it('Given 覆盖 pending When 调用 Then 合并 elderId 与自定义字段', () => {
    // When
    const bundle = createElderBundle({ pending: { id: 888, planId: 999 } })
    // Then
    expect(bundle.pending.id).toBe(888)
    expect(bundle.pending.planId).toBe(999)
    expect(bundle.pending.elderId).toBe(bundle.user.id)
    expect(bundle.todayPlans.items[0].recordId).toBe(888)
    expect(bundle.todayPlans.items[0].planId).toBe(999)
  })

  it('Given 覆盖 items When 调用 Then 使用自定义 items 并正确计数', () => {
    // Given
    const items = [
      createTodayPlanItem({ state: 'taken' }),
      createTodayPlanItem({ planId: 2, state: 'pending' })
    ]
    // When
    const bundle = createElderBundle({ items })
    // Then
    expect(bundle.todayPlans.items).toEqual(items)
    expect(bundle.todayPlans.taken).toBe(1)
    expect(bundle.nurseContext.today.pending).toBe(1)
    expect(bundle.nurseContext.today.taken).toBe(1)
  })

  it('Given items 含 null When 调用 Then 不抛错且 pending 计数正确', () => {
    // When
    const bundle = createElderBundle({ items: [null, { state: 'pending' }] })
    // Then
    expect(bundle.nurseContext.today.pending).toBe(1)
  })

  it('Given 覆盖 todayPlans When 调用 Then 生效', () => {
    // When
    const bundle = createElderBundle({ todayPlans: { total: 9, taken: 8, remaining: 1 } })
    // Then
    expect(bundle.todayPlans.total).toBe(9)
    expect(bundle.nurseContext.today.total).toBe(9)
  })

  it('Given 覆盖 nurseContext When 调用 Then 生效', () => {
    // When
    const bundle = createElderBundle({ nurseContext: { greeting: '晚上好' } })
    // Then
    expect(bundle.nurseContext.greeting).toBe('晚上好')
    expect(bundle.nurseContext.elderId).toBe(bundle.user.id)
  })
})

/* ---------------- 一键装配 ---------------- */

describe('installGuardianApiDefaults', () => {
  function makeApi() {
    return {
      getPendingRecord: vi.fn(),
      getTodayPlans: vi.fn(),
      getNurseContext: vi.fn(),
      nurseChat: vi.fn(),
      confirmVoiceText: vi.fn(),
      triggerSos: vi.fn()
    }
  }

  it('Given 不传 overrides When 调用 Then 铺默认值', async () => {
    // Given
    const api = makeApi()
    const authMock = { getElderUser: vi.fn() }
    // When
    installGuardianApiDefaults(api, authMock)
    // Then
    await expect(api.getPendingRecord()).resolves.toBeNull()
    await expect(api.getTodayPlans()).resolves.toEqual(createTodayPlans())
    await expect(api.getNurseContext()).resolves.toEqual(createNurseContext())
    await expect(api.nurseChat()).resolves.toEqual(createNurseChatResult())
    await expect(api.confirmVoiceText()).resolves.toEqual(createConfirmResult())
    await expect(api.triggerSos()).resolves.toEqual(createSosResult())
    expect(authMock.getElderUser()).toEqual(createElderUser())
  })

  it('Given 部分覆盖 When 调用 Then 覆盖项生效、其余默认', async () => {
    // Given
    const api = makeApi()
    const authMock = { getElderUser: vi.fn() }
    // When
    installGuardianApiDefaults(api, authMock, {
      pending: createPendingRecord({ id: 202 }),
      user: createElderUser({ name: '李建国' })
    })
    // Then
    await expect(api.getPendingRecord()).resolves.toMatchObject({ id: 202 })
    await expect(api.getTodayPlans()).resolves.toEqual(createTodayPlans())
    expect(authMock.getElderUser().name).toBe('李建国')
  })

  it('Given 全部覆盖 When 调用 Then 全部生效', async () => {
    // Given
    const api = makeApi()
    const authMock = { getElderUser: vi.fn() }
    const pending = createPendingRecord()
    const todayPlans = createTodayPlans({ total: 3 })
    const nurseContext = createNurseContext()
    const nurseChat = createNurseChatResult()
    const confirm = createConfirmResult()
    const sos = createSosResult()
    const user = createElderUser()
    // When
    installGuardianApiDefaults(api, authMock, {
      pending, todayPlans, nurseContext, nurseChat, confirm, sos, user
    })
    // Then
    await expect(api.getPendingRecord()).resolves.toBe(pending)
    await expect(api.getTodayPlans()).resolves.toBe(todayPlans)
    await expect(api.getNurseContext()).resolves.toBe(nurseContext)
    await expect(api.nurseChat()).resolves.toBe(nurseChat)
    await expect(api.confirmVoiceText()).resolves.toBe(confirm)
    await expect(api.triggerSos()).resolves.toBe(sos)
    expect(authMock.getElderUser()).toBe(user)
  })

  it('Given 传入 bundle When 调用 Then 键可直接装配', async () => {
    // Given
    const api = makeApi()
    const authMock = { getElderUser: vi.fn() }
    const bundle = createElderBundle()
    // When
    installGuardianApiDefaults(api, authMock, bundle)
    // Then
    await expect(api.getPendingRecord()).resolves.toBe(bundle.pending)
    await expect(api.getTodayPlans()).resolves.toBe(bundle.todayPlans)
    await expect(api.getNurseContext()).resolves.toBe(bundle.nurseContext)
    expect(authMock.getElderUser()).toBe(bundle.user)
  })

  it('Given api 为 null When 调用 Then 抛 TypeError', () => {
    // Given
    const authMock = { getElderUser: vi.fn() }
    // When / Then
    expect(() => installGuardianApiDefaults(null, authMock)).toThrow(TypeError)
  })

  it('Given authMock 为 null When 调用 Then 抛 TypeError', () => {
    // Given
    const api = makeApi()
    // When / Then
    expect(() => installGuardianApiDefaults(api, null)).toThrow(TypeError)
  })
})

/* ---------------- 模块级行为 ---------------- */

describe('guardian-mocks 模块', () => {
  it('Given 两次调用同一工厂 When 比较 Then 返回不同引用', () => {
    // When
    const a = createTodayPlanItem()
    const b = createTodayPlanItem()
    // Then
    expect(a).not.toBe(b)
    expect(a).toEqual(b)
  })

  it('Given 修改返回值 When 再次调用 Then 不影响默认值', () => {
    // Given
    const first = createTodayPlanItem()
    first.medicineName = '被改掉'
    // When
    const second = createTodayPlanItem()
    // Then
    expect(second.medicineName).toBe('二甲双胍缓释片')
  })

  it('Given 多次调用 installGuardianApiDefaults When 重复装配 Then 后一次覆盖前一次', async () => {
    // Given
    const api = {
      getPendingRecord: vi.fn(),
      getTodayPlans: vi.fn(),
      getNurseContext: vi.fn(),
      nurseChat: vi.fn(),
      confirmVoiceText: vi.fn(),
      triggerSos: vi.fn()
    }
    const authMock = { getElderUser: vi.fn() }
    // When
    installGuardianApiDefaults(api, authMock, { pending: createPendingRecord({ id: 1 }) })
    installGuardianApiDefaults(api, authMock, { pending: createPendingRecord({ id: 2 }) })
    // Then
    await expect(api.getPendingRecord()).resolves.toMatchObject({ id: 2 })
  })
})

/* ---------------- 参数校验与非法输入 ---------------- */

describe('参数校验与非法输入', () => {
  it('Given overrides=null 且工厂不读取嵌套字段 When 调用 Then 等价于默认值', () => {
    // When
    const user = createElderUser(null)
    // Then
    expect(user).toEqual(createElderUser())
  })

  it('Given overrides=null 且工厂读取嵌套字段 When 调用 Then 抛 TypeError', () => {
    // When / Then
    expect(() => createTodayPlanItem(null)).toThrow(TypeError)
  })

  it("Given overrides 为字符串 When 调用 Then 默认字段完好且 state 归一化", () => {
    // Given
    const item = createTodayPlanItem('x')
    // When / Then
    expect(item.planId).toBe(201)
    expect(item.state).toBe('pending')
    expect(item.stateText).toBe('待确认')
  })

  it("Given state='' When 调用 Then 未知状态回退文案 '待吃'", () => {
    // When
    const item = createTodayPlanItem({ state: '' })
    // Then
    expect(item.state).toBe('')
    expect(item.stateText).toBe('待吃')
  })

  it('Given today=null When 调用 Then 保留 today 默认值', () => {
    // When
    const context = createNurseContext({ today: null })
    // Then
    expect(context.today).toEqual({ total: 3, taken: 1, pending: 1, remaining: 2 })
  })

  it('Given actions=null 与 suggestions=null When 调用 Then 分别取空数组与默认建议', () => {
    // When
    const chat = createNurseChatResult({ actions: null, suggestions: null })
    // Then
    expect(chat.actions).toEqual([])
    expect(chat.suggestions).toHaveLength(2)
  })

  it('Given confirm data=null When 调用 Then 回退默认 data', () => {
    // When
    const result = createConfirmResult({ data: null })
    // Then
    expect(result.data).toMatchObject({ voiceRecordId: 101, status: 3 })
  })

  it('Given sos data=null When 调用 Then 回退 9001', () => {
    // When / Then
    expect(createSosResult({ data: null }).data).toBe(9001)
  })

  it('Given sos data=0 When 调用 Then 保留 0（?? 只判空）', () => {
    // When / Then
    expect(createSosResult({ data: 0 }).data).toBe(0)
  })

  it("Given friendlyMessage='' When 调用 Then 保留空串", () => {
    // When
    const error = createApiError({ message: '原始错误', friendlyMessage: '' })
    // Then
    expect(error.friendlyMessage).toBe('')
  })

  it('Given items=[null] When 调用 Then 计数不抛错', () => {
    // When
    const plans = createTodayPlans({ items: [null] })
    // Then
    expect(plans.total).toBe(1)
    expect(plans.taken).toBe(0)
    expect(plans.remaining).toBe(1)
  })

  it('Given count 为负数/小数/字符串/undefined When 调用 Then 按 ToLength 语义截断', () => {
    // When / Then
    expect(createMany(createTodayPlanItem, -1)).toEqual([])
    expect(createMany(createTodayPlanItem, 2.9)).toHaveLength(2)
    expect(createMany(createTodayPlanItem, '3')).toHaveLength(3)
    expect(createMany(createTodayPlanItem, undefined)).toHaveLength(0)
  })

  it('Given page/size 为 Infinity 或 NaN When 调用 Then 极端值行为确定', () => {
    // When / Then
    expect(createPaged([], { page: Infinity }).page).toBe(Infinity)
    expect(createPaged([], { size: Infinity }).size).toBe(50)
    expect(createPaged([], { page: NaN, size: NaN })).toEqual({ page: 1, size: 10, records: [], total: 0 })
  })

  it('Given children 为非数组对象 When 调用 Then 原样返回', () => {
    // Given
    const children = {}
    // When
    const node = createTreeNode({ children })
    // Then
    expect(node.children).toBe(children)
  })

  it('Given definitions=null When 调用 Then 抛 TypeError', () => {
    // When / Then
    expect(() => createTree(null)).toThrow(TypeError)
  })

  it('Given 未识别的 overrides 键 When 调用 Then 被忽略且只返回四件套', () => {
    // When
    const bundle = createElderBundle({ foo: 1 })
    // Then
    expect(Object.keys(bundle).sort()).toEqual(['nurseContext', 'pending', 'todayPlans', 'user'])
  })

  it('Given id=0 When 调用 Then 保留 0', () => {
    // When / Then
    expect(createPendingRecord({ id: 0 }).id).toBe(0)
  })

  it('Given message=undefined 且 data 有值 When 调用 Then 使用默认 message', () => {
    // When
    const result = createFailResult(undefined, { a: 1 })
    // Then
    expect(result).toEqual({ code: 1, message: '操作失败', data: { a: 1 } })
  })
})

/* ---------------- 异常类型与信息 ---------------- */

describe('异常类型与信息', () => {
  function capture(fn) {
    try {
      fn()
    } catch (error) {
      return error
    }
    return null
  }

  it('Given items=null When 统计 Then 抛 TypeError 且信息含 length', () => {
    // When
    const error = capture(() => createTodayPlans({ items: null }))
    // Then
    expect(error).toBeInstanceOf(TypeError)
    expect(error.name).toBe('TypeError')
    expect(error.message).toMatch(/length/)
  })

  it('Given factory=null When 批量生成 Then 抛 TypeError 且信息含 not a function', () => {
    // When
    const error = capture(() => createMany(null, 2))
    // Then
    expect(error).toBeInstanceOf(TypeError)
    expect(error.message).toMatch(/not a function/)
  })

  it('Given baseFactory=null When 调用派生工厂 Then 抛 TypeError 且信息含 not a function', () => {
    // When
    const error = capture(() => defineFactory(null)())
    // Then
    expect(error).toBeInstanceOf(TypeError)
    expect(error.message).toMatch(/not a function/)
  })

  it('Given 节点为 null When 生成树 Then 抛 TypeError 且信息含 children', () => {
    // When
    const error = capture(() => createTree([null]))
    // Then
    expect(error).toBeInstanceOf(TypeError)
    expect(error.message).toMatch(/children/)
  })

  it('Given definitions=null When 生成树 Then 抛 TypeError 且信息含 map', () => {
    // When
    const error = capture(() => createTree(null))
    // Then
    expect(error).toBeInstanceOf(TypeError)
    expect(error.message).toMatch(/map/)
  })

  it('Given api=null When 装配 Then 抛 TypeError 且信息含 getPendingRecord', () => {
    // When
    const error = capture(() => installGuardianApiDefaults(null, { getElderUser: vi.fn() }))
    // Then
    expect(error).toBeInstanceOf(TypeError)
    expect(error.message).toMatch(/getPendingRecord/)
  })

  it('Given authMock=null 且 api 为 vi.fn 当装配 Then 抛 TypeError 且信息含 getElderUser', () => {
    // Given
    const api = { getPendingRecord: vi.fn(), getTodayPlans: vi.fn(), getNurseContext: vi.fn(), nurseChat: vi.fn(), confirmVoiceText: vi.fn(), triggerSos: vi.fn() }
    // When
    const error = capture(() => installGuardianApiDefaults(api, null))
    // Then
    expect(error).toBeInstanceOf(TypeError)
    expect(error.message).toMatch(/getElderUser/)
  })

  it('Given api 缺少方法 When 装配 Then 抛 TypeError 且信息含 mockResolvedValue', () => {
    // When
    const error = capture(() => installGuardianApiDefaults({}, { getElderUser: vi.fn() }))
    // Then
    expect(error).toBeInstanceOf(TypeError)
    expect(error.message).toMatch(/mockResolvedValue/)
  })

  it('Given authMock 缺少 getElderUser 当装配 Then 抛 TypeError 且信息含 mockReturnValue', () => {
    // Given
    const api = { getPendingRecord: vi.fn(), getTodayPlans: vi.fn(), getNurseContext: vi.fn(), nurseChat: vi.fn(), confirmVoiceText: vi.fn(), triggerSos: vi.fn() }
    // When
    const error = capture(() => installGuardianApiDefaults(api, {}))
    // Then
    expect(error).toBeInstanceOf(TypeError)
    expect(error.message).toMatch(/mockReturnValue/)
  })

  it('Given 上一次调用抛错 When 再次正常调用 Then 模块状态未被污染', () => {
    // Given
    capture(() => createTodayPlans({ items: null }))
    // When
    const plans = createTodayPlans({ items: [createTodayPlanItem({ state: 'taken' })] })
    // Then
    expect(plans.taken).toBe(1)
  })
})

/* ---------------- 并发调用 ---------------- */

describe('并发调用', () => {
  it('Given 并发调用同一工厂 50 次 When 完成 Then 结果一致且引用各自独立', async () => {
    // When
    const list = await Promise.all(Array.from({ length: 50 }, () => Promise.resolve().then(() => createTodayPlanItem())))
    // Then
    expect(list).toHaveLength(50)
    expect(list.every((item) => item.planId === 201)).toBe(true)
    expect(new Set(list).size).toBe(50)
  })

  it('Given 并发生成 500 条 When 完成 Then 序号连续且不串数据', async () => {
    // When
    const list = await Promise.all(
      Array.from({ length: 500 }, (_, index) => Promise.resolve().then(() => createTodayPlanItem({ planId: 1000 + index })))
    )
    // Then
    expect(list.map((item) => item.planId)).toEqual(Array.from({ length: 500 }, (_, index) => 1000 + index))
  })

  it('Given 并发修改不同返回值 When 读取其他返回值 Then 互不影响', async () => {
    // Given
    const [a, b] = await Promise.all([Promise.resolve().then(() => createTodayPlanItem()), Promise.resolve().then(() => createTodayPlanItem())])
    // When
    a.medicineName = '被改掉'
    // Then
    expect(b.medicineName).toBe('二甲双胍缓释片')
  })

  it('Given 并发装配两个独立 api When 读取 Then 各自拿到自己的数据', async () => {
    // Given
    const makeApi = () => ({ getPendingRecord: vi.fn(), getTodayPlans: vi.fn(), getNurseContext: vi.fn(), nurseChat: vi.fn(), confirmVoiceText: vi.fn(), triggerSos: vi.fn() })
    const apiA = makeApi()
    const apiB = makeApi()
    // When
    await Promise.all([
      Promise.resolve().then(() => installGuardianApiDefaults(apiA, { getElderUser: vi.fn() }, { pending: createPendingRecord({ id: 1 }) })),
      Promise.resolve().then(() => installGuardianApiDefaults(apiB, { getElderUser: vi.fn() }, { pending: createPendingRecord({ id: 2 }) }))
    ])
    // Then
    await expect(apiA.getPendingRecord()).resolves.toMatchObject({ id: 1 })
    await expect(apiB.getPendingRecord()).resolves.toMatchObject({ id: 2 })
  })

  it('Given 并发重复装配同一 api When 读取 Then 最后一次生效', async () => {
    // Given
    const api = { getPendingRecord: vi.fn(), getTodayPlans: vi.fn(), getNurseContext: vi.fn(), nurseChat: vi.fn(), confirmVoiceText: vi.fn(), triggerSos: vi.fn() }
    const authMock = { getElderUser: vi.fn() }
    // When
    await Promise.all([
      Promise.resolve().then(() => installGuardianApiDefaults(api, authMock, { pending: createPendingRecord({ id: 1 }) })),
      Promise.resolve().then(() => installGuardianApiDefaults(api, authMock, { pending: createPendingRecord({ id: 2 }) }))
    ])
    // Then
    await expect(api.getPendingRecord()).resolves.toMatchObject({ id: 2 })
  })

  it('Given 并发读取 6 个接口 When 完成 Then 全部返回默认成功值', async () => {
    // Given
    const api = { getPendingRecord: vi.fn(), getTodayPlans: vi.fn(), getNurseContext: vi.fn(), nurseChat: vi.fn(), confirmVoiceText: vi.fn(), triggerSos: vi.fn() }
    installGuardianApiDefaults(api, { getElderUser: vi.fn() })
    // When
    const [pending, todayPlans, context, chat, confirm, sos] = await Promise.all([
      api.getPendingRecord(),
      api.getTodayPlans(),
      api.getNurseContext(),
      api.nurseChat(),
      api.confirmVoiceText(),
      api.triggerSos()
    ])
    // Then
    expect(pending).toBeNull()
    expect(todayPlans).toEqual(createTodayPlans())
    expect(context).toEqual(createNurseContext())
    expect(chat).toEqual(createNurseChatResult())
    expect(confirm).toEqual(createConfirmResult())
    expect(sos).toEqual(createSosResult())
  })

  it('Given 并发执行批量与树形生成 When 完成 Then 结构正确', async () => {
    // When
    const [items, tree] = await Promise.all([
      Promise.resolve().then(() => createMany(createTodayPlanItem, 20, (index) => ({ planId: index }))),
      Promise.resolve().then(() => createTree([{ id: 1, label: '根', children: [{ id: 2, label: '子' }] }]))
    ])
    // Then
    expect(items).toHaveLength(20)
    expect(items[19].planId).toBe(19)
    expect(tree[0].children[0].id).toBe(2)
  })
})

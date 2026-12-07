/**
 * 数字守护空间（GuardianSpace.vue）测试用 Mock 数据工厂
 *
 * 只做数据，不引用 vitest、不产生副作用，任何测试文件都能直接 import。
 * 每个工厂的默认值都按后端真实返回结构构造，来源如下：
 *   - GET  /api/record/pending      → RecordController.pending()
 *   - GET  /api/elder/today-plans   → ElderFamilyController.todayPlans()
 *   - GET  /api/elder/nurse/context → ElderNurseService.context()
 *   - POST /api/elder/nurse/chat    → ElderNurseService.chat() / reply()
 *   - POST /api/voice/confirm-text  → VoiceRecordController.applyConfirm()
 *   - POST /api/emergency/sos       → EmergencyController.sos()
 *   - 统一响应包装                 → common/Result.java（code=0 成功，code=1 失败）
 *
 * 需要边界值或异常场景时传 overrides 覆盖单个字段即可，避免在测试里复制整份字面量。
 * 另有一组与业务无关的通用构造工具：批量 createMany、自定义规则 defineFactory、
 * 分页 createPaged、树 createTreeNode/createTree、关联数据 createElderBundle。
 */

/** 今日计划状态 → 文案，与 ElderFamilyController.stateText() 保持一致 */
export const PLAN_STATE_TEXT = {
  taken: '已吃',
  missed: '已漏服',
  attention: '需关注',
  pending: '待确认',
  upcoming: '待吃'
}

const merge = (base, ...sources) => Object.assign({}, base, ...sources)

/* ---------------- 通用响应包装（common/Result） ---------------- */

/** Result.ok(data)：code=0，message=success */
export function createSuccessResult(data = null) {
  return { code: 0, message: 'success', data }
}

/** Result.fail(message)：code=1，data=null */
export function createFailResult(message = '操作失败', data = null) {
  return { code: 1, message, data }
}

/** 后端只给 code、不给 message 的失败：前端必须走自己的兜底文案 */
export function createFailResultWithoutMessage() {
  return { code: 1, data: null }
}

/* ---------------- 登录身份 ---------------- */

/** 老人端登录身份（utils/auth.getElderUser 的返回） */
export function createElderUser(overrides = {}) {
  return merge({ id: 1, name: '王秀兰', nickname: '王秀兰', phone: '13800008000' }, overrides)
}

/* ---------------- 待确认记录（GET /api/record/pending） ---------------- */

/**
 * 最近一条待确认语音记录。
 * 后端在无记录时返回 null，因此「没有待确认」用 null 表达，不要造一条空记录。
 */
export function createPendingRecord(overrides = {}) {
  return merge({
    id: 101,
    elderId: 1,
    planId: 201,
    time: '08:00',
    status: 0, // VoiceRecord.STATUS_PENDING
    medicineName: '二甲双胍缓释片',
    dosage: '0.5g × 1 片',
    remindTime: '08:00'
  }, overrides)
}

/** 边界：记录存在但关联计划查不到，药名/剂量/提醒时间都缺失 */
export function createPendingRecordWithoutPlan(overrides = {}) {
  return createPendingRecord({
    planId: null,
    medicineName: '',
    dosage: null,
    remindTime: null,
    ...overrides
  })
}

/* ---------------- 今日计划（GET /api/elder/today-plans） ---------------- */

/** 单条计划：state 决定 stateText，与后端 resolveState()/stateText() 对齐 */
export function createTodayPlanItem(overrides = {}) {
  const state = overrides.state ?? 'pending'
  return merge({
    planId: 201,
    medicineName: '二甲双胍缓释片',
    dosage: '0.5g × 1 片',
    remark: '随餐服用',
    remindTime: '08:00',
    state,
    stateText: PLAN_STATE_TEXT[state] || '待吃',
    recordId: null
  }, overrides, { state })
}

/**
 * 今日计划聚合：total/taken/remaining 由 items 推导，与后端口径一致
 * （后端按当天已确认条数计数，而不是计划条数）。
 * 需要固定数字时用 overrides 显式覆盖。
 */
export function createTodayPlans(overrides = {}) {
  const { items = [], ...rest } = overrides
  const total = items.length
  const taken = items.filter((item) => item?.state === 'taken').length
  return merge({
    date: new Date().toISOString().slice(0, 10),
    items,
    total,
    taken,
    remaining: Math.max(0, total - taken)
  }, rest)
}

/** 覆盖五种状态的列表，用于验证状态文案与计数 */
export function createTodayPlansWithAllStates() {
  return createTodayPlans({
    items: [
      createTodayPlanItem({ state: 'taken', stateText: PLAN_STATE_TEXT.taken, recordId: 301 }),
      createTodayPlanItem({ planId: 202, state: 'missed', stateText: PLAN_STATE_TEXT.missed, recordId: 302 }),
      createTodayPlanItem({ planId: 203, state: 'attention', stateText: PLAN_STATE_TEXT.attention, recordId: 303 }),
      createTodayPlanItem({ planId: 204, state: 'pending', stateText: PLAN_STATE_TEXT.pending, recordId: 304 }),
      createTodayPlanItem({ planId: 205, state: 'upcoming', stateText: PLAN_STATE_TEXT.upcoming })
    ]
  })
}

/* ---------------- 数字健康助手（GET /api/elder/nurse/context、POST /chat） ---------------- */

/** 快捷指令项 */
export function createNurseSuggestion(overrides = {}) {
  return merge({ label: '我吃药了吗', text: '我吃药了吗' }, overrides)
}

/** 首屏情境：字段与 ElderNurseService.context() 的 Map 一一对应 */
export function createNurseContext(overrides = {}) {
  const { today: todayOverrides, ...rest } = overrides
  const today = merge({ total: 3, taken: 1, pending: 1, remaining: 2 }, todayOverrides)
  return merge({
    elderId: 1,
    nickname: '王秀兰',
    greeting: '早上好，该吃今天的第一次药了',
    today,
    nextDose: null,
    overdue: null,
    streakDays: 5,
    streakText: '已连续 5 天按时服药',
    unreadMessages: 0,
    suggestions: [
      createNurseSuggestion(),
      createNurseSuggestion({ label: '下一顿什么时候', text: '下一顿什么时候' }),
      createNurseSuggestion({ label: '我不舒服', text: '我有点不舒服' }),
      createNurseSuggestion({ label: '帮我叫家人', text: '帮我叫家人' })
    ],
    mood: 'idle'
  }, rest)
}

/** 护士动作项（如已呼叫家属与社区） */
export function createNurseAction(overrides = {}) {
  return merge({ type: 'emergency', text: '已呼叫家属与社区' }, overrides)
}

/** 一次对话结果：字段与 ElderNurseService.reply() 对齐 */
export function createNurseChatResult(overrides = {}) {
  const { actions, suggestions, ...rest } = overrides
  return merge({
    intent: 'MEDICINE',
    reply: '下一顿是中午 12 点',
    escalateLevel: 'none',
    source: 'rule',
    actions: actions ?? [],
    suggestions: suggestions ?? [
      createNurseSuggestion(),
      createNurseSuggestion({ label: '下一顿什么时候', text: '下一顿什么时候' })
    ],
    interactionId: null
  }, rest)
}

/* ---------------- 确认结果（POST /api/voice/confirm-text） ---------------- */

/** 确认成功：data 结构与 applyConfirm() 的返回一致 */
export function createConfirmResult(overrides = {}) {
  const { data: dataOverrides, ...rest } = overrides
  const data = merge({
    voiceRecordId: 101,
    asrText: '我吃药了',
    status: 3, // VoiceRecord.STATUS_CONFIRMED
    moderationResult: 0,
    evidenceType: 'voice',
    idempotent: false
  }, dataOverrides)
  return merge(createSuccessResult(data), rest, { data })
}

/* ---------------- 呼救结果（POST /api/emergency/sos） ---------------- */

/** 呼救成功：后端返回新事件 id（Long），包成 Result */
export function createSosResult(overrides = {}) {
  const { data, ...rest } = overrides
  return merge(createSuccessResult(9001), rest, { data: data ?? 9001 })
}

/* ---------------- 异常场景 ---------------- */

/**
 * 有响应的失败（HTTP 层/后端业务异常）。
 * request.js 拦截器会补 friendlyMessage：优先取 response.data.message。
 */
export function createApiError({ status = 500, message = '服务暂时不可用，请稍后重试', friendlyMessage } = {}) {
  const error = new Error(message)
  error.response = { status, data: { code: status, message } }
  error.friendlyMessage = friendlyMessage ?? message
  return error
}

/** 完全没有响应：请求层判为断网（无 response 字段） */
export function createNetworkError(message = '无法连接服务器，请确认后端服务已启动') {
  const error = new Error(message)
  error.friendlyMessage = message
  return error
}

/** 超时：request.js 对 ECONNABORTED 有单独文案 */
export function createTimeoutError() {
  const error = new Error('请求超时，请稍后重试')
  error.code = 'ECONNABORTED'
  error.friendlyMessage = '请求超时，请稍后重试'
  return error
}

/** 裸对象拒绝：组件里按「无 response 即断网」处理 */
export function createBareRejection() {
  return {}
}

/** 不带 friendlyMessage 的原生异常：验证组件自带的兜底文案 */
export function createRawError(message = 'boom') {
  return new Error(message)
}

/* ---------------- 通用构造工具（批量 / 自定义规则 / 分页 / 树 / 关联） ---------------- */

/**
 * 批量生成同构数据。
 * overrides 传对象则每条共用；传函数则按 (index, total) 动态生成，便于做递增 id、分片数据。
 */
export function createMany(factory, count, overrides = {}) {
  const resolve = typeof overrides === 'function' ? overrides : () => overrides
  return Array.from({ length: count }, (_, index) => factory(resolve(index, count), index))
}

/**
 * 在基础工厂上叠加自定义字段规则，返回一个新工厂。
 * rules 的值为固定值或函数 (index, baseData, overrides)，用于按批次或关联数据生成差异字段。
 */
export function defineFactory(baseFactory, rules = {}) {
  return (overrides = {}, index = 0) => {
    const data = baseFactory(overrides)
    const generated = {}
    for (const [field, rule] of Object.entries(rules)) {
      generated[field] = typeof rule === 'function' ? rule(index, data, overrides) : rule
    }
    return { ...data, ...generated }
  }
}

/** 分页响应：字段与 RecordController.alerts()/records() 保持一致（page/size/records/total） */
export function createPaged(items = [], { page = 1, size = 10, total } = {}) {
  const safePage = Math.max(1, Math.floor(Number(page)) || 1)
  const safeSize = Math.min(50, Math.max(1, Math.floor(Number(size)) || 10))
  return {
    page: safePage,
    size: safeSize,
    records: items,
    total: total ?? items.length
  }
}

/** 树节点：id/label/children 为 el-tree 等树形组件的常用结构 */
export function createTreeNode(overrides = {}) {
  const { children, ...rest } = overrides
  return { id: 1, label: '节点', children: children ?? [], ...rest }
}

/** 按嵌套定义递归生成树，children 缺失时视为叶子 */
export function createTree(definitions = []) {
  return definitions.map((node) => createTreeNode({
    ...node,
    children: createTree(node.children || [])
  }))
}

/** 关联数据：同一老人的身份、待确认记录、今日计划、护士情境，id 互相咬合 */
export function createElderBundle(overrides = {}) {
  const user = createElderUser(overrides.user)
  const pending = overrides.pending === undefined
    ? createPendingRecord({ elderId: user.id })
    : createPendingRecord({ elderId: user.id, ...overrides.pending })
  const items = overrides.items ?? [
    createTodayPlanItem({ planId: pending.planId, state: 'pending', recordId: pending.id })
  ]
  const todayPlans = createTodayPlans({ items, ...overrides.todayPlans })
  const pendingCount = items.filter((item) => item?.state === 'pending').length
  const nurseContext = createNurseContext({
    elderId: user.id,
    nickname: user.name,
    today: {
      total: todayPlans.total,
      taken: todayPlans.taken,
      pending: pendingCount,
      remaining: todayPlans.remaining
    },
    ...overrides.nurseContext
  })
  return { user, pending, todayPlans, nurseContext }
}

/* ---------------- 一键装配：把默认值铺到 vi.fn 上 ---------------- */

/**
 * 给守护空间首屏需要的全部 api mock 铺默认成功值。
 * 需要某个接口用别的数据时，在用例里单独 mockResolvedValue/mockRejectedValue 覆盖即可。
 */
export function installGuardianApiDefaults(api, authMock, overrides = {}) {
  const {
    pending = null,
    todayPlans = createTodayPlans(),
    nurseContext = createNurseContext(),
    nurseChat = createNurseChatResult(),
    confirm = createConfirmResult(),
    sos = createSosResult(),
    user = createElderUser()
  } = overrides

  api.getPendingRecord.mockResolvedValue(pending)
  api.getTodayPlans.mockResolvedValue(todayPlans)
  api.getNurseContext.mockResolvedValue(nurseContext)
  api.nurseChat.mockResolvedValue(nurseChat)
  api.confirmVoiceText.mockResolvedValue(confirm)
  api.triggerSos.mockResolvedValue(sos)
  authMock.getElderUser.mockReturnValue(user)
}

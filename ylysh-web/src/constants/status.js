/**
 * 全局统一状态口径。
 *
 * 与各后端实体常量一一对应（VoiceRecord / MedicationPlan / EdaTaskStatus 等），
 * 所有页面只允许引用本模块，禁止在组件内复制状态映射或自造中间态。
 * 后端改动状态语义时，只改这里。
 */

// ===== 语音上报记录 voice_report.status（对应后端 VoiceRecord.STATUS_*）=====
export const VOICE_STATUS = {
  PENDING: 0, // 待确认
  TRANSCRIBING: 1, // 转写中
  REVIEWING: 2, // 审核中
  CONFIRMED: 3, // 已确认
  FAILED: 4, // 失败
  ALERT: 5, // 需关注
  SUSPECTED: 6, // 疑似漏服
  SEVERE: 7, // 严重漏服
  SKIPPED: 8 // 已跳过
}

/** 完整文案 + Element Plus 标签类型 */
export const VOICE_STATUS_META = {
  [VOICE_STATUS.PENDING]: { text: '等待老人确认', type: 'info' },
  [VOICE_STATUS.TRANSCRIBING]: { text: '语音转写中', type: 'info' },
  [VOICE_STATUS.REVIEWING]: { text: '内容审核中', type: 'info' },
  [VOICE_STATUS.CONFIRMED]: { text: '已按时服药', type: 'success' },
  [VOICE_STATUS.FAILED]: { text: '处理失败', type: 'warning' },
  [VOICE_STATUS.ALERT]: { text: '需关注', type: 'danger' },
  [VOICE_STATUS.SUSPECTED]: { text: '疑似漏服（超时15分）', type: 'warning' },
  [VOICE_STATUS.SEVERE]: { text: '严重漏服（请立刻联系老人）', type: 'danger' },
  [VOICE_STATUS.SKIPPED]: { text: '老人主动跳过', type: 'info' }
}

/** 窄列短标签 */
export const VOICE_STATUS_SHORT = {
  [VOICE_STATUS.PENDING]: '待确认',
  [VOICE_STATUS.TRANSCRIBING]: '转写中',
  [VOICE_STATUS.REVIEWING]: '审核中',
  [VOICE_STATUS.CONFIRMED]: '已按时',
  [VOICE_STATUS.FAILED]: '失败',
  [VOICE_STATUS.ALERT]: '需关注',
  [VOICE_STATUS.SUSPECTED]: '疑似漏服',
  [VOICE_STATUS.SEVERE]: '严重漏服',
  [VOICE_STATUS.SKIPPED]: '已跳过'
}

/** 排序权重：严重漏服 > 疑似漏服 > 需关注 > 失败 > 已确认 > 进行中 > 待确认 */
export const VOICE_STATUS_WEIGHT = {
  [VOICE_STATUS.SEVERE]: 8,
  [VOICE_STATUS.SUSPECTED]: 7,
  [VOICE_STATUS.ALERT]: 6,
  [VOICE_STATUS.FAILED]: 5,
  [VOICE_STATUS.CONFIRMED]: 4,
  [VOICE_STATUS.REVIEWING]: 3,
  [VOICE_STATUS.TRANSCRIBING]: 2,
  [VOICE_STATUS.PENDING]: 1,
  [VOICE_STATUS.SKIPPED]: 0
}

// ===== 用药计划 medication_plan.status（对应后端 MedicationPlan.STATUS_*）=====
export const PLAN_STATUS = {
  DISABLED: 0,
  ENABLED: 1
}

// ===== 社区工单 community_work_order.status（对应后端 CommunityWorkOrder.STATUS_*）=====
export const WORK_ORDER_STATUS = {
  PENDING: 0, // 待接单
  PROCESSING: 1, // 处理中
  DONE: 2, // 已完成
  OVERDUE: 3 // 已超时
}

/** 工单列表筛选用查询态：1 小时内临期，不落库 */
export const WORK_ORDER_QUERY_DUE_SOON = 4

// ===== 工单家属回访 community_work_order.confirm_status =====
export const WORK_ORDER_CONFIRM_STATUS = {
  PENDING: 0,
  CONFIRMED: 1,
  DISPUTED: 2
}

// ===== EDA 任务 eda_task.status（对应后端 EdaTaskStatus 枚举）=====
export const EDA_TASK_STATUS = {
  CREATED: 'CREATED',
  QUEUED: 'QUEUED',
  RUNNING: 'RUNNING',
  WAITING_CONFIRMATION: 'WAITING_CONFIRMATION',
  SUCCEEDED: 'SUCCEEDED',
  FAILED: 'FAILED',
  CANCELLED: 'CANCELLED',
  TIMEOUT: 'TIMEOUT'
}

export const EDA_TASK_STATUS_META = {
  [EDA_TASK_STATUS.CREATED]: { label: '待投递', type: 'info' },
  [EDA_TASK_STATUS.QUEUED]: { label: '排队中', type: 'info' },
  [EDA_TASK_STATUS.RUNNING]: { label: '执行中', type: 'primary' },
  [EDA_TASK_STATUS.WAITING_CONFIRMATION]: { label: '待确认', type: 'warning' },
  [EDA_TASK_STATUS.SUCCEEDED]: { label: '已完成', type: 'success' },
  [EDA_TASK_STATUS.FAILED]: { label: '失败', type: 'danger' },
  [EDA_TASK_STATUS.CANCELLED]: { label: '已取消', type: 'info' },
  [EDA_TASK_STATUS.TIMEOUT]: { label: '超时', type: 'danger' }
}

/** 终态：不再推进，仅可显式重试 */
export const EDA_TASK_TERMINAL = [
  EDA_TASK_STATUS.SUCCEEDED,
  EDA_TASK_STATUS.FAILED,
  EDA_TASK_STATUS.CANCELLED,
  EDA_TASK_STATUS.TIMEOUT
]

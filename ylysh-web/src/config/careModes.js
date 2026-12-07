/**
 * 多人群数字守护模式
 *
 * 一个平台、多个守护对象：管理空间（成人/家属端）负责配置，
 * 数字守护空间（/guardian）按被守护人所属人群切换极简界面。
 * 一期只落地长者守护，儿童 / 青少年 / 特殊支持共用同一套底座：
 * 同样的「用药确认 / 紧急呼救 / 语音问答」三键，只替换文案、主题与安全提示。
 *
 * 这里只做前端演示配置，不写数据库、不推进后端策略；
 * 家属端的保存结果存在本地，后端人群策略接入后由接口覆盖。
 */

export const CARE_MODE_KEYS = ['elder', 'child', 'youth', 'support']
export const DEFAULT_CARE_MODE = 'elder'

const MODES = {
  elder: {
    key: 'elder',
    label: '长者守护',
    audience: '老人',
    eyebrow: '数字守护空间',
    themeClass: 'mode-elder',
    greeting: '您好，我是您的守护伙伴。有需要随时叫我。',
    careChannelLabel: '家属',
    safetyNote: '长者模式只保留用药、呼救与语音问答，大字、少选项、单任务。',
    actions: {
      medication: {
        title: '用药确认',
        loading: '正在读取今天的用药安排…',
        pendingPrefix: '待确认：',
        empty: '现在没有待确认的用药提醒'
      },
      sos: {
        title: '紧急呼救',
        armedTitle: '再按一次，立即呼救',
        hint: '有危险时按这里，马上通知家属',
        armedHint: '6 秒内再按一次生效，其他时间不会误发'
      },
      voice: {
        title: '语音问答',
        listeningTitle: '正在听，说完自动发送',
        hint: '点一下，直接问我问题'
      },
      confirm: {
        title: '请确认您已经服药',
        primary: '我吃了',
        ghost: '先等一下',
        command: '我吃药了'
      }
    },
    policies: [
      { label: '界面', value: '大字、少选项、单任务' },
      { label: '交互', value: '语音优先，二次确认防误触' },
      { label: '用药权限', value: '只能确认家属创建的用药计划' },
      { label: '可见性', value: '家属可见完整记录' },
      { label: '呼救', value: '呼叫家属并保留紧急联系电话' }
    ]
  },
  child: {
    key: 'child',
    label: '儿童守护',
    audience: '儿童',
    eyebrow: '数字守护空间',
    themeClass: 'mode-child',
    greeting: '小朋友你好，我是你的数字伙伴。有事就叫我。',
    careChannelLabel: '家长',
    safetyNote: '儿童模式保留用药确认、一键呼救与语音问答，呼救会同时通知家长。',
    actions: {
      medication: {
        title: '用药确认',
        loading: '正在读取今天的吃药安排…',
        pendingPrefix: '该吃药啦：',
        empty: '现在没有要吃的药'
      },
      sos: {
        title: '紧急呼救',
        armedTitle: '再按一次，马上叫家长',
        hint: '遇到危险按这里，马上通知家长',
        armedHint: '6 秒内再按一次生效，其他时间不会误发'
      },
      voice: {
        title: '语音问答',
        listeningTitle: '正在听，说完自动发送',
        hint: '点一下，直接问我问题'
      },
      confirm: {
        title: '请确认已经吃过药',
        primary: '我吃好了',
        ghost: '先等一下',
        command: '我吃好了'
      }
    },
    policies: [
      { label: '界面', value: '形象化按钮、少文字、单任务' },
      { label: '交互', value: '语音优先，一步确认' },
      { label: '用药权限', value: '只能确认家长创建的用药计划' },
      { label: '可见性', value: '家长可见，孩子只读' },
      { label: '呼救', value: '一键呼叫家长并通知紧急联系人' }
    ]
  },
  youth: {
    key: 'youth',
    label: '青少年守护',
    audience: '青少年',
    eyebrow: '数字守护空间',
    themeClass: 'mode-youth',
    greeting: '你好，我是你的数字伙伴。需要就叫我。',
    careChannelLabel: '家人',
    safetyNote: '青少年模式在用药提醒之外，保留自主管理入口与隐私说明。',
    actions: {
      medication: {
        title: '用药确认',
        loading: '正在读取今天的用药安排…',
        pendingPrefix: '待确认：',
        empty: '现在没有待确认的用药提醒'
      },
      sos: {
        title: '紧急呼救',
        armedTitle: '再按一次，立即呼救',
        hint: '有危险时按这里，马上通知家人',
        armedHint: '6 秒内再按一次生效，其他时间不会误发'
      },
      voice: {
        title: '语音问答',
        listeningTitle: '正在听，说完自动发送',
        hint: '点一下，直接问我问题'
      },
      confirm: {
        title: '请确认已经用过药',
        primary: '已服用',
        ghost: '先等一下',
        command: '已服用'
      }
    },
    policies: [
      { label: '界面', value: '信息更完整，保留自主管理入口' },
      { label: '交互', value: '语音与文字并用' },
      { label: '用药权限', value: '可自主确认，家人可见结果' },
      { label: '可见性', value: '家人可见用药与呼救记录' },
      { label: '呼救', value: '呼叫家人，可附加位置说明' }
    ]
  },
  support: {
    key: 'support',
    label: '特殊支持守护',
    audience: '需特殊支持人群',
    eyebrow: '数字守护空间',
    themeClass: 'mode-support',
    greeting: '您好，我在这里陪着您，需要就叫我。',
    careChannelLabel: '照护人',
    safetyNote: '特殊支持模式默认开启语音与极简交互，紧急呼救直达照护人。',
    actions: {
      medication: {
        title: '用药确认',
        loading: '正在读取今天的用药安排…',
        pendingPrefix: '待确认：',
        empty: '现在没有待确认的用药提醒'
      },
      sos: {
        title: '紧急呼救',
        armedTitle: '再按一次，立即呼叫',
        hint: '需要帮助时按这里，马上通知照护人',
        armedHint: '6 秒内再按一次生效，其他时间不会误发'
      },
      voice: {
        title: '语音问答',
        listeningTitle: '正在听，说完自动发送',
        hint: '点一下，直接问我问题'
      },
      confirm: {
        title: '请确认已经完成用药',
        primary: '已完成',
        ghost: '先等一下',
        command: '已完成'
      }
    },
    policies: [
      { label: '界面', value: '极简布局，可配合辅助操作' },
      { label: '交互', value: '默认语音播报与聆听' },
      { label: '用药权限', value: '由照护人创建并确认计划' },
      { label: '可见性', value: '照护人与家属可见' },
      { label: '呼救', value: '直达照护人并保留紧急联系电话' }
    ]
  }
}

/** 常见中英文与旧称的容错映射，避免地址栏或缓存里的旧值导致白屏 */
const ALIASES = {
  elder: 'elder',
  elderly: 'elder',
  old: 'elder',
  senior: 'elder',
  '老人': 'elder',
  '长者': 'elder',
  '老年': 'elder',
  '长者守护': 'elder',
  child: 'child',
  children: 'child',
  kid: 'child',
  kids: 'child',
  '儿童': 'child',
  '小孩': 'child',
  '孩子': 'child',
  '儿童守护': 'child',
  youth: 'youth',
  teenager: 'youth',
  teen: 'youth',
  '青少年': 'youth',
  '少年': 'youth',
  '青年': 'youth',
  '青少年守护': 'youth',
  support: 'support',
  special: 'support',
  '特殊': 'support',
  '特殊支持': 'support',
  '特殊支持守护': 'support',
  '关怀': 'support'
}

/** 任意输入统一收敛到四种模式之一，无法识别时回到长者守护 */
export function normalizeCareMode(value) {
  const raw = String(value ?? '').trim().toLowerCase()
  if (!raw) return DEFAULT_CARE_MODE
  return ALIASES[raw] || DEFAULT_CARE_MODE
}

/** 取模式配置，保证调用方永远拿到完整对象 */
export function getCareMode(key) {
  return MODES[normalizeCareMode(key)] || MODES[DEFAULT_CARE_MODE]
}

/** 模式配置存储键：按老人 id 隔离，未登录时用 guest，避免互相覆盖 */
export function careModeStorageKey(elderId) {
  const id = Number(elderId)
  return `guardian-care-mode:${Number.isFinite(id) && id > 0 ? id : 'guest'}`
}

/**
 * 读取某位老人的守护模式，读不到时回落长者守护。
 * serverMode 有值时优先使用（Phase 2 服务端就绪后），为空或非法时仍按本地值处理。
 */
export function readCareMode(elderId, serverMode) {
  try {
    return normalizeCareMode(serverMode ?? localStorage.getItem(careModeStorageKey(elderId)))
  } catch {
    return DEFAULT_CARE_MODE
  }
}

/** 保存某位老人的守护模式，返回规范化后的值 */
export function saveCareMode(elderId, key) {
  const normalized = normalizeCareMode(key)
  try {
    localStorage.setItem(careModeStorageKey(elderId), normalized)
  } catch {
    // 隐私模式下写不进去不影响本次选择
  }
  return normalized
}

/** 家属端配置页的卡片数据 */
export const careModeOptions = CARE_MODE_KEYS.map((key) => MODES[key])
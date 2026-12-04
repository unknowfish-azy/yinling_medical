import { computed, ref } from 'vue'
import { getElders } from '../utils/auth'

/**
 * 多老人上下文（模块级单例）
 *
 * 家属可能同时绑定多位老人。顶栏切换器、右侧上下文栏、首页横幅、记录页
 * 都要看「同一个当前照护对象」，否则切了老人但数据没跟着换。
 * 这里只用 Vue 响应式做单例，不引入 Pinia：状态很小，够用且不增加依赖。
 */
const ACTIVE_KEY = 'ylysh-active-elder'

function pickActiveId(list) {
  try {
    const stored = Number(localStorage.getItem(ACTIVE_KEY))
    if (stored && list.some((elder) => Number(elder.id) === stored)) {
      return stored
    }
  } catch {
    // 隐私模式读不到 localStorage 时退回第一位老人
  }
  return list[0]?.id ?? null
}

const elders = ref(getElders())
const activeElderId = ref(pickActiveId(elders.value))

const activeElder = computed(
  () => elders.value.find((elder) => Number(elder.id) === Number(activeElderId.value)) || null
)

/** 切换当前照护对象：只切已绑定的老人，避免地址里传来陌生 id */
function setActiveElder(id) {
  const target = elders.value.find((elder) => Number(elder.id) === Number(id))
  if (!target) return
  activeElderId.value = target.id
  try {
    localStorage.setItem(ACTIVE_KEY, String(target.id))
  } catch {
    // 写不进去只影响下次进入时是否记住，不影响本次切换
  }
}

/** 绑定/解绑后重新读取 localStorage，并保证当前对象仍然有效 */
function refreshElders() {
  elders.value = getElders()
  const stillBound = elders.value.some(
    (elder) => Number(elder.id) === Number(activeElderId.value)
  )
  if (stillBound) return elders.value

  activeElderId.value = pickActiveId(elders.value)
  try {
    if (activeElderId.value === null) {
      localStorage.removeItem(ACTIVE_KEY)
    } else {
      localStorage.setItem(ACTIVE_KEY, String(activeElderId.value))
    }
  } catch {
    // 同上
  }
  return elders.value
}

export function useElderStore() {
  return {
    elders,
    activeElderId,
    activeElder,
    setActiveElder,
    refreshElders
  }
}

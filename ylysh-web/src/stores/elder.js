import { computed, ref } from 'vue'
import { getElders, getToken, getUser, setAuth } from '../utils/auth'
import { getMyElders } from '../api/family'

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
    refreshElders,
    ensureEldersLoaded
  }
}

/**
 * 登录后主动同步一次绑定老人（幂等，失败静默）。
 *
 * 登录接口返回的 elders 在部分场景为空（旧会话、后台刚绑定），
 * 之前只有进入 /elders 才会重新拉取，导致首页显示「未绑定老人」
 * 却又能看到老人用药数据。这里把拉取提前到应用初始化。
 */
let ensurePromise = null

function ensureEldersLoaded() {
  if (!getToken()) return Promise.resolve(elders.value)
  if (ensurePromise) return ensurePromise
  ensurePromise = (async () => {
    try {
      const list = await getMyElders()
      const next = Array.isArray(list) ? list : []
      // 接口成功但为空时不覆盖已有本地数据，避免网络抖动把已绑定老人清空
      if (next.length || !elders.value.length) {
        setAuth({ token: getToken(), user: getUser(), elders: next })
        refreshElders()
      }
    } catch {
      // 未登录/离线时保持本地缓存，页面走空态即可
    } finally {
      ensurePromise = null
    }
    return elders.value
  })()
  return ensurePromise
}

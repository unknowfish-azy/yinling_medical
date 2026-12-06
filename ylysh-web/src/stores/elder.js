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

/** 统一清洗老人列表：过滤脏数据、按 id 去重、补齐可展示的名称 */
function normalizeElders(list) {
  const seen = new Set()
  const result = []
  for (const item of Array.isArray(list) ? list : []) {
    const id = Number(item?.id)
    if (!Number.isFinite(id) || id <= 0 || seen.has(id)) continue
    seen.add(id)
    result.push({
      ...item,
      id,
      name: String(item?.name || '').trim() || `老人${id}`
    })
  }
  return result
}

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

const elders = ref(normalizeElders(getElders()))
const activeElderId = ref(pickActiveId(elders.value))
// 是否已经和一次权威数据源（/api/family/elders）对齐过：页面据此区分「还在同步」和「确实未绑定」
const eldersLoaded = ref(false)
const eldersLoading = ref(false)
const eldersError = ref(false)

const activeElder = computed(
  () => elders.value.find((elder) => Number(elder.id) === Number(activeElderId.value)) || null
)

function persistActiveId() {
  try {
    if (activeElderId.value === null) {
      localStorage.removeItem(ACTIVE_KEY)
    } else {
      localStorage.setItem(ACTIVE_KEY, String(activeElderId.value))
    }
  } catch {
    // 写不进去只影响下次进入时是否记住，不影响本次切换
  }
}

/** 当前对象失效时重新选一个，保证 activeElderId 永远指向列表中真实存在的老人 */
function ensureActiveValid() {
  const stillBound = elders.value.some(
    (elder) => Number(elder.id) === Number(activeElderId.value)
  )
  if (stillBound) return
  activeElderId.value = pickActiveId(elders.value)
  persistActiveId()
}

/** 切换当前照护对象：只切已绑定的老人，避免地址里传来陌生 id */
function setActiveElder(id) {
  const target = elders.value.find((elder) => Number(elder.id) === Number(id))
  if (!target) return
  activeElderId.value = target.id
  persistActiveId()
}

/** 用一份权威列表覆盖内存与本地缓存（登录响应、绑定页拉取后调用） */
function applyElders(list) {
  if (!Array.isArray(list)) return elders.value
  elders.value = normalizeElders(list)
  // 内存与本地缓存保持同一份清洗后的数据，刷新页面不会读回脏字段
  setAuth({ elders: elders.value })
  eldersLoaded.value = true
  eldersError.value = false
  ensureActiveValid()
  return elders.value
}

/** 绑定/解绑后重新读取 localStorage，并保证当前对象仍然有效 */
function refreshElders() {
  elders.value = normalizeElders(getElders())
  ensureActiveValid()
  return elders.value
}

/** 退出登录：清空单例状态，避免下一个账号看到上一个账号的老人 */
function resetElders() {
  elders.value = []
  activeElderId.value = null
  eldersLoaded.value = true
  eldersLoading.value = false
  eldersError.value = false
  ensurePromise = null
  ensureToken = ''
  try {
    localStorage.removeItem(ACTIVE_KEY)
  } catch {
    // 忽略隐私模式写入失败
  }
}

/**
 * 登录后主动同步一次绑定老人（幂等，失败可重试）。
 *
 * 登录接口返回的 elders 在部分场景为空（旧会话、后台刚绑定），
 * 之前只有进入 /elders 才会重新拉取，导致首页显示「未绑定老人」
 * 却又能看到老人用药数据。这里把拉取提前到应用初始化与每次进入首页时。
 */
let ensurePromise = null
let ensureToken = ''

function ensureEldersLoaded({ force = false } = {}) {
  const token = getToken()
  if (!token) {
    resetElders()
    return Promise.resolve(elders.value)
  }
  // 同一账号的并发调用复用同一个请求；账号切换后 token 变化会重新拉取
  if (ensurePromise && ensureToken === token) return ensurePromise
  if (eldersLoaded.value && !eldersError.value && !force) {
    return Promise.resolve(elders.value)
  }
  ensureToken = token
  eldersLoading.value = true
  eldersError.value = false
  ensurePromise = (async () => {
    try {
      const list = normalizeElders(await getMyElders())
      // 请求期间切换了账号，丢弃旧账号的返回
      if (getToken() !== token) return elders.value
      // 接口成功即视为权威结果：空列表代表确实没有绑定，需要清掉旧缓存
      setAuth({ token, user: getUser(), elders: list })
      applyElders(list)
    } catch {
      // 网络/离线时保留本地缓存，页面按 eldersError 展示降级提示并可重试
      if (getToken() === token) eldersError.value = true
    } finally {
      if (getToken() === token) {
        eldersLoading.value = false
        eldersLoaded.value = true
      }
      ensurePromise = null
      ensureToken = ''
    }
    return elders.value
  })()
  return ensurePromise
}

export function useElderStore() {
  return {
    elders,
    activeElderId,
    activeElder,
    eldersLoaded,
    eldersLoading,
    eldersError,
    setActiveElder,
    refreshElders,
    applyElders,
    resetElders,
    ensureEldersLoaded
  }
}
const TOKEN_KEY = 'ylysh_token'
const USER_KEY = 'ylysh_user'
const ELDERS_KEY = 'ylysh_elders'

// 老人端登录态与家属端分开存，同一浏览器可同时登录两种身份
const ELDER_TOKEN_KEY = 'ylysh_elder_token'
const ELDER_USER_KEY = 'ylysh_elder_user'

// 社区工作台登录态独立存储，网格员/社区医生与家属端互不影响
const COMMUNITY_TOKEN_KEY = 'ylysh_community_token'
const COMMUNITY_USER_KEY = 'ylysh_community_user'

// 管理后台登录态独立存储，仅可访问 /api/admin/**
const ADMIN_TOKEN_KEY = 'ylysh_admin_token'
const ADMIN_USER_KEY = 'ylysh_admin_user'

// 刷新令牌（统一身份认证阶段 2）：与各端访问令牌分开存，仅用于换取新的访问令牌
const REFRESH_KEY = 'ylysh_refresh_token'
const ELDER_REFRESH_KEY = 'ylysh_elder_refresh_token'
const COMMUNITY_REFRESH_KEY = 'ylysh_community_refresh_token'
const ADMIN_REFRESH_KEY = 'ylysh_admin_refresh_token'

const TOKEN_KEYS = {
  family: TOKEN_KEY,
  elder: ELDER_TOKEN_KEY,
  community: COMMUNITY_TOKEN_KEY,
  admin: ADMIN_TOKEN_KEY
}

const REFRESH_KEYS = {
  family: REFRESH_KEY,
  elder: ELDER_REFRESH_KEY,
  community: COMMUNITY_REFRESH_KEY,
  admin: ADMIN_REFRESH_KEY
}

/** 兼容期双写：后端同时返回 token 与 accessToken，优先使用新格式令牌 */
function pickToken(data) {
  return data?.accessToken || data?.token || ''
}

/** 按角色写入访问令牌（续期成功后替换） */
export function setTokenByRole(role, token) {
  if (!token) return
  localStorage.setItem(TOKEN_KEYS[role] || TOKEN_KEY, token)
}

/** 按角色读取刷新令牌；旧版本登录态没有该值，返回空串 */
export function getRefreshToken(role = 'family') {
  return localStorage.getItem(REFRESH_KEYS[role] || REFRESH_KEY) || ''
}

/** 按角色写入刷新令牌（轮换后旧值立即被替换；未传该字段时保持原值不动） */
export function setRefreshToken(role, token) {
  if (token === undefined) return
  const key = REFRESH_KEYS[role] || REFRESH_KEY
  if (token) {
    localStorage.setItem(key, token)
  } else {
    localStorage.removeItem(key)
  }
}

export function getToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function getUser() {
  try {
    return JSON.parse(localStorage.getItem(USER_KEY) || 'null')
  } catch {
    return null
  }
}

export function getElders() {
  try {
    const elders = JSON.parse(localStorage.getItem(ELDERS_KEY) || '[]')
    return Array.isArray(elders) ? elders : []
  } catch {
    return []
  }
}

export function setAuth({ token, accessToken, refreshToken, user, elders } = {}) {
  const value = pickToken({ token, accessToken })
  if (value) localStorage.setItem(TOKEN_KEY, value)
  setRefreshToken('family', refreshToken)
  if (user) localStorage.setItem(USER_KEY, JSON.stringify(user))
  if (elders) localStorage.setItem(ELDERS_KEY, JSON.stringify(elders))
}

export function clearAuth() {
  localStorage.removeItem(TOKEN_KEY)
  localStorage.removeItem(REFRESH_KEY)
  localStorage.removeItem(USER_KEY)
  localStorage.removeItem(ELDERS_KEY)
}

export function getElderToken() {
  return localStorage.getItem(ELDER_TOKEN_KEY) || ''
}

export function getElderUser() {
  try {
    return JSON.parse(localStorage.getItem(ELDER_USER_KEY) || 'null')
  } catch {
    return null
  }
}

export function setElderAuth({ token, accessToken, refreshToken, user } = {}) {
  const value = pickToken({ token, accessToken })
  if (value) localStorage.setItem(ELDER_TOKEN_KEY, value)
  setRefreshToken('elder', refreshToken)
  if (user) localStorage.setItem(ELDER_USER_KEY, JSON.stringify(user))
}

export function clearElderAuth() {
  localStorage.removeItem(ELDER_TOKEN_KEY)
  localStorage.removeItem(ELDER_REFRESH_KEY)
  localStorage.removeItem(ELDER_USER_KEY)
}

export function getCommunityToken() {
  return localStorage.getItem(COMMUNITY_TOKEN_KEY) || ''
}

export function getCommunityUser() {
  try {
    return JSON.parse(localStorage.getItem(COMMUNITY_USER_KEY) || 'null')
  } catch {
    return null
  }
}

export function setCommunityAuth({ token, accessToken, refreshToken, user } = {}) {
  const value = pickToken({ token, accessToken })
  if (value) localStorage.setItem(COMMUNITY_TOKEN_KEY, value)
  setRefreshToken('community', refreshToken)
  if (user) localStorage.setItem(COMMUNITY_USER_KEY, JSON.stringify(user))
}

export function clearCommunityAuth() {
  localStorage.removeItem(COMMUNITY_TOKEN_KEY)
  localStorage.removeItem(COMMUNITY_REFRESH_KEY)
  localStorage.removeItem(COMMUNITY_USER_KEY)
}

export function getAdminToken() {
  return localStorage.getItem(ADMIN_TOKEN_KEY) || ''
}

export function getAdminUser() {
  try {
    return JSON.parse(localStorage.getItem(ADMIN_USER_KEY) || 'null')
  } catch {
    return null
  }
}

export function setAdminAuth({ token, accessToken, refreshToken, user } = {}) {
  const value = pickToken({ token, accessToken })
  if (value) localStorage.setItem(ADMIN_TOKEN_KEY, value)
  setRefreshToken('admin', refreshToken)
  if (user) localStorage.setItem(ADMIN_USER_KEY, JSON.stringify(user))
}

export function clearAdminAuth() {
  localStorage.removeItem(ADMIN_TOKEN_KEY)
  localStorage.removeItem(ADMIN_REFRESH_KEY)
  localStorage.removeItem(ADMIN_USER_KEY)
}

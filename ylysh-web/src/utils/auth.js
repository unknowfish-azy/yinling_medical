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

export function setAuth({ token, user, elders }) {
  if (token) localStorage.setItem(TOKEN_KEY, token)
  if (user) localStorage.setItem(USER_KEY, JSON.stringify(user))
  if (elders) localStorage.setItem(ELDERS_KEY, JSON.stringify(elders))
}

export function clearAuth() {
  localStorage.removeItem(TOKEN_KEY)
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

export function setElderAuth({ token, user }) {
  if (token) localStorage.setItem(ELDER_TOKEN_KEY, token)
  if (user) localStorage.setItem(ELDER_USER_KEY, JSON.stringify(user))
}

export function clearElderAuth() {
  localStorage.removeItem(ELDER_TOKEN_KEY)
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

export function setCommunityAuth({ token, user }) {
  if (token) localStorage.setItem(COMMUNITY_TOKEN_KEY, token)
  if (user) localStorage.setItem(COMMUNITY_USER_KEY, JSON.stringify(user))
}

export function clearCommunityAuth() {
  localStorage.removeItem(COMMUNITY_TOKEN_KEY)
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

export function setAdminAuth({ token, user }) {
  if (token) localStorage.setItem(ADMIN_TOKEN_KEY, token)
  if (user) localStorage.setItem(ADMIN_USER_KEY, JSON.stringify(user))
}

export function clearAdminAuth() {
  localStorage.removeItem(ADMIN_TOKEN_KEY)
  localStorage.removeItem(ADMIN_USER_KEY)
}

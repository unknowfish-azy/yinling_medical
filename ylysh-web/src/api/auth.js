import request from './request'
import { PRIVACY_VERSION } from '../constants/privacyPolicy'

/** 记录隐私协议同意，返回更新后的用户信息 */
export async function consentPrivacy(version = PRIVACY_VERSION) {
  const response = await request.post('/api/auth/privacy-consent', { version })
  return response.data
}

/** 家属端登录，返回 { token, user, elders } */
export async function login(username, password) {
  const response = await request.post('/api/auth/login', { username, password })
  return response.data
}

/** 家属端注册（可同时绑定老人），返回 { token, user, elders } */
export async function register(payload) {
  const response = await request.post('/api/auth/register', payload)
  return response.data
}

/** 当前登录信息 */
export async function getMe() {
  const response = await request.get('/api/auth/me')
  return response.data
}

/** 老人端登录，返回 { token, user } */
export async function elderLogin(username, password) {
  const response = await request.post('/api/auth/elder/login', { username, password })
  return response.data
}

/** 老人端自助注册，成功直接返回 { token, user } */
export async function elderRegister(payload) {
  const response = await request.post('/api/auth/elder/register', payload)
  return response.data
}

/** 老人端演示入口直登：slot = 1/2/3 */
export async function elderDemoLogin(slot) {
  const response = await request.post('/api/auth/elder/demo-login', { slot })
  return response.data
}

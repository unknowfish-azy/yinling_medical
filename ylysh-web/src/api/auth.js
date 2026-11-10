import request from './request'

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

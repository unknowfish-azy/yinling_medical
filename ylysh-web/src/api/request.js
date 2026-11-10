import axios from 'axios'
import { ElMessage } from 'element-plus'
import { API_BASE } from '../config'
import { clearAuth, clearCommunityAuth, clearElderAuth, getCommunityToken, getElderToken, getToken } from '../utils/auth'

/** 老人端专属接口：待确认查询、语音确认、数字人播报 */
function isElderApi(url = '') {
  return (
    url.includes('/api/voice/') ||
    url.includes('/api/avatar/') ||
    url.includes('/api/elder/') ||
    url.includes('/api/record/pending')
  )
}

/** 社区工作台接口：使用独立社区令牌，与家属端/老人端隔离 */
function isCommunityApi(url = '') {
  return url.includes('/api/community/')
}

/**
 * 统一错误文案：网络异常、超时、HTTP 状态码只在这里翻译一次，
 * 页面无需再各自拼「请确认后端服务已启动」之类的提示。
 */
function friendlyMessage(error) {
  const status = error?.response?.status
  if (error?.code === 'ECONNABORTED') return '请求超时，请稍后重试'
  if (!error?.response) return '无法连接服务器，请确认后端服务已启动'
  if (status === 401) return ''
  // 后端 GlobalExceptionHandler / 业务异常返回的 message 优先
  const serverMessage = error?.response?.data?.message
  if (serverMessage) return serverMessage
  if (status === 403) return '没有访问权限，请重新登录'
  if (status === 404) return '接口不存在，请确认前后端版本一致'
  if (status >= 500) return '服务暂时不可用，请稍后重试'
  return `请求失败（HTTP ${status}）`
}

const request = axios.create({
  baseURL: API_BASE,
  timeout: 15000,
  headers: { 'Content-Type': 'application/json' }
})

request.interceptors.request.use((config) => {
  // FormData 交给浏览器自动生成带 boundary 的 multipart Content-Type
  if (config.data instanceof FormData) {
    config.headers.setContentType(null)
  }
  // 老人端接口用老人 token，社区接口用社区 token，其余用家属 token，三套登录态互不影响
  const token = isElderApi(config.url)
    ? getElderToken()
    : isCommunityApi(config.url)
      ? getCommunityToken()
      : getToken()
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

request.interceptors.response.use(
  (response) => response,
  (error) => {
    const message = friendlyMessage(error)
    error.friendlyMessage = message
    // 轮询类请求传 silentError: true，失败时不打扰用户
    if (message && !error?.config?.silentError) {
      ElMessage.error(message)
    }
    // 登录过期：清空对应身份的本地凭证并回到该身份的登录页
    if (error?.response?.status === 401) {
      if (isCommunityApi(error?.config?.url)) {
        clearCommunityAuth()
        if (!window.location.pathname.startsWith('/community/login')) {
          window.location.href = '/community/login'
        }
      } else if (isElderApi(error?.config?.url)) {
        clearElderAuth()
        if (!window.location.pathname.startsWith('/elder-login')) {
          window.location.href = '/elder-login'
        }
      } else {
        clearAuth()
        if (!window.location.pathname.startsWith('/login')) {
          window.location.href = '/login'
        }
      }
    }
    return Promise.reject(error)
  }
)

export default request

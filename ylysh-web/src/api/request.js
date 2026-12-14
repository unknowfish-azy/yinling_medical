import axios from 'axios'
import { ElMessage } from 'element-plus'
import { API_BASE } from '../config'
import { clearAdminAuth, clearAuth, clearCommunityAuth, clearElderAuth, getAdminToken, getCommunityToken, getElderToken, getToken } from '../utils/auth'

/** 老人端专属接口：待确认查询、语音确认、照片核验、数字人播报 */
export function isElderApi(url = '') {
  return (
    url.includes('/api/voice/') ||
    url.includes('/api/avatar/') ||
    url.includes('/api/elder/') ||
    url.includes('/api/evidence/') ||
    url.includes('/api/record/pending')
  )
}

/** 社区工作台接口：使用独立社区令牌，与家属端/老人端隔离 */
function isCommunityApi(url = '') {
  return url.includes('/api/community/')
}

/** 管理后台接口：使用独立管理员令牌 */
function isAdminApi(url = '') {
  return url.includes('/api/admin/')
}

/** 管理后台内嵌的平台能力接口：模型、华为云、IoT 使用管理员令牌只读访问 */
function isAdminPlatformApi(url = '') {
  return url.includes('/api/model/') || url.includes('/api/cloud/') || url.includes('/api/iot/')
}

/** 管理后台内嵌平台能力对应的独立路由（不在 /admin 前缀下，但同样使用管理员令牌） */
const ADMIN_PLATFORM_PAGES = ['/model', '/cloud', '/device']

/**
 * 按接口前缀与当前页面选择令牌。
 * 抽成纯函数便于单测：页面路径与四类令牌来源都由调用方传入。
 */
export function resolveToken(
  url,
  pathname = '',
  sources = {
    admin: getAdminToken,
    elder: getElderToken,
    community: getCommunityToken,
    family: getToken
  }
) {
  const communityModelApi =
    String(url || '').startsWith('/api/model/') && pathname.startsWith('/community')
  const adminPlatformPage =
    pathname.startsWith('/admin') || ADMIN_PLATFORM_PAGES.includes(pathname)
  const adminPlatformApi = adminPlatformPage && isAdminPlatformApi(url)
  if (isAdminApi(url) || adminPlatformApi) return sources.admin()
  if (isElderApi(url)) return sources.elder()
  if (isCommunityApi(url) || communityModelApi) return sources.community()
  return sources.family()
}

/** 各角色登录页：已经在这类页面时不再跳转，避免 401 把管理端/社区端/老人端登录页踢回家属登录页 */
const LOGIN_PAGES = ['/login', '/admin/login', '/community/login', '/elder-login']

function onLoginPage() {
  return LOGIN_PAGES.includes(window.location.pathname.replace(/\/+$/, ''))
}

/**
 * 统一错误文案：网络异常、超时、HTTP 状态码只在这里翻译一次，
 * 页面无需再各自拼「请确认后端服务已启动」之类的提示。
 */
function friendlyMessage(error) {
  const status = error?.response?.status
  if (error?.code === 'ECONNABORTED') return '请求超时，请稍后重试'
  if (!error?.response) return '无法连接服务器，请确认后端服务已启动'
  // 后端 GlobalExceptionHandler / 业务异常返回的 message 优先
  const serverMessage = error?.response?.data?.message
  if (status === 401) {
    // 登录页必须给出明确原因；其他页面 401 交给跳转逻辑，避免重复打扰
    return onLoginPage() ? (serverMessage || '账号或密码错误，请重新输入') : ''
  }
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
  // 老人端接口用老人 token，社区接口用社区 token，管理后台用管理员 token，其余用家属 token
  const token = resolveToken(config.url, window.location.pathname)
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

request.interceptors.response.use(
  (response) => response,
  (error) => {
    // 主动取消的请求（切老人、连发覆盖旧请求）不是故障，不弹提示
    if (axios.isCancel(error) || error?.code === 'ERR_CANCELED') {
      return Promise.reject(error)
    }
    const message = friendlyMessage(error)
    error.friendlyMessage = message
    // 轮询类请求传 silentError: true，失败时不打扰用户
    if (message && !error?.config?.silentError) {
      ElMessage.error(message)
    }
    // 登录过期：清空对应身份的本地凭证并回到该身份的登录页
    if (error?.response?.status === 401) {
      if (isAdminApi(error?.config?.url)) {
        clearAdminAuth()
        if (!onLoginPage()) {
          window.location.href = '/admin/login'
        }
      } else if (isCommunityApi(error?.config?.url)) {
        clearCommunityAuth()
        if (!onLoginPage()) {
          window.location.href = '/community/login'
        }
      } else if (isElderApi(error?.config?.url)) {
        clearElderAuth()
        if (!onLoginPage()) {
          window.location.href = '/elder-login'
        }
      } else {
        clearAuth()
        if (!onLoginPage()) {
          window.location.href = '/login'
        }
      }
    }
    return Promise.reject(error)
  }
)

export default request

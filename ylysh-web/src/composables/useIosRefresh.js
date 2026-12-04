/**
 * iOS 下拉刷新桥接
 * ----------------------------------------------------------------------------
 * 手势由 App.vue 在最外层滚动容器统一监听（只有滚动到顶部、且处于手机宽度时才生效），
 * 页面用这个组合式函数注册自己的刷新回调，避免每个页面重复写触摸逻辑。
 */
import { onBeforeUnmount, onMounted } from 'vue'

export const IOS_REFRESH_EVENT = 'ios:pull-refresh'

export function useIosRefresh(handler) {
  if (typeof handler !== 'function') {
    throw new TypeError('useIosRefresh 需要传入刷新回调函数')
  }
  const listener = (event) => handler(event)
  onMounted(() => window.addEventListener(IOS_REFRESH_EVENT, listener))
  onBeforeUnmount(() => window.removeEventListener(IOS_REFRESH_EVENT, listener))
}

export function triggerIosRefresh() {
  if (typeof window === 'undefined') return false
  window.dispatchEvent(new CustomEvent(IOS_REFRESH_EVENT))
  return true
}

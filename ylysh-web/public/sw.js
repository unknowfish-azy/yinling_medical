/* 灵犀守护家属端 Service Worker：PWA 离线壳 + 系统通知点击回到告警页 */
const CACHE_NAME = 'lingxi-shell-v1'
const PRECACHE_URLS = [
  '/assets/manifest.webmanifest',
  '/assets/icons/icon-192.png',
  '/assets/icons/icon-512.png'
]

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(CACHE_NAME)
      .then((cache) => cache.addAll(PRECACHE_URLS))
      .then(() => self.skipWaiting())
  )
})

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(
        keys.filter((key) => key !== CACHE_NAME).map((key) => caches.delete(key))
      ))
      .then(() => self.clients.claim())
  )
})

self.addEventListener('fetch', (event) => {
  const request = event.request
  if (request.method !== 'GET') return
  const url = new URL(request.url)
  if (url.origin !== self.location.origin) return
  // 接口与实时事件不走缓存，避免脏数据。
  // 前端 API_BASE 是 /backend，所以真实路径是 /backend/api/...，不能只看 /api/ 前缀；
  // 否则 SW 会缓存带鉴权的接口响应，还会试图缓存永不结束的 SSE 流。
  if (url.pathname.includes('/api/') || url.pathname.includes('/sse')) return

  if (request.mode === 'navigate') {
    event.respondWith(
      fetch(request)
        .then((response) => {
          const copy = response.clone()
          caches.open(CACHE_NAME).then((cache) => cache.put('/', copy))
          return response
        })
        .catch(() => caches.match('/'))
    )
    return
  }

  // 静态资源：网络优先，失败时回退缓存，保证部署新版本后立即生效
  event.respondWith(
    fetch(request)
      .then((response) => {
        if (response.ok) {
          const copy = response.clone()
          caches.open(CACHE_NAME).then((cache) => cache.put(request, copy))
        }
        return response
      })
      .catch(() => caches.match(request))
  )
})

/* 页面通过 postMessage 触发的本地系统通知（无 VAPID 时的降级方案） */
self.addEventListener('message', (event) => {
  const data = event.data || {}
  if (data.type !== 'notify' || !data.title) return
  self.registration.showNotification(data.title, {
    body: data.body || '',
    icon: '/assets/icons/icon-192.png',
    badge: '/assets/icons/icon-192.png',
    tag: data.tag || 'lingxi',
    data: { url: data.url || '/emergency' }
  })
})

self.addEventListener('notificationclick', (event) => {
  event.notification.close()
  const target = event.notification.data?.url || '/emergency'
  event.waitUntil(
    self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((clients) => {
      for (const client of clients) {
        if ('focus' in client) {
          client.navigate(target)
          return client.focus()
        }
      }
      return self.clients.openWindow(target)
    })
  )
})

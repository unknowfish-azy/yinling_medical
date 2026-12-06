import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 仅用于本地验收：把 /backend 原样转发到线上 nginx，避免在本地起后端
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5174,
    strictPort: true,
    proxy: {
      '/backend': {
        target: 'http://47.110.73.0',
        changeOrigin: true,
        // 后端校验 Origin，转发时替换成本机域名，避免 403 Invalid CORS request
        configure: (proxy) => {
          proxy.on('proxyReq', (proxyReq) => {
            proxyReq.setHeader('Origin', 'http://47.110.73.0')
            proxyReq.setHeader('Referer', 'http://47.110.73.0/')
          })
        }
      }
    }
  }
})
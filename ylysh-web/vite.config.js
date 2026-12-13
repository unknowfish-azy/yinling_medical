import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 后端接口地址：http://localhost:8081（eval/dev profile 的 server.port）
// 通过 dev server 代理转发，避免浏览器跨域问题
export default defineConfig({
  plugins: [vue()],
  build: {
    rollupOptions: {
      output: {
        // 手动分包：首屏只加载框架与 UI，ECharts 仅在大屏页面按需加载
        manualChunks(id) {
          if (!id.includes('node_modules')) return undefined
          if (id.includes('echarts') || id.includes('zrender')) return 'echarts'
          if (id.includes('element-plus')) return 'element-plus'
          if (id.includes('vue-router') || id.includes('@vue/') || id.includes('/vue/')) {
            return 'vue'
          }
          return undefined
        }
      }
    }
  },
  server: {
    port: 5173,
    open: true,
    proxy: {
      // 用 /backend 前缀区分"接口请求"和"前端页面路由"（如 /plan 页面）
      // /backend/plan/list  -> http://localhost:8081/plan/list
      // /backend/api/record/alerts -> http://localhost:8081/api/record/alerts
      '/backend': {
        target: 'http://localhost:8081',
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/backend/, '')
      }
    }
  }
})

import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'

// 独立测试配置：仅覆盖 Vitest，不改动 Vite 构建配置。
// 组件挂载用例（如 home-features）在高负载机器上有偶发 >5s 的情况，
// 这里显式放宽超时，避免把环境抖动误判为功能失败。
export default defineConfig({
  plugins: [vue()],
  test: {
    testTimeout: 10000,
    hookTimeout: 20000
  }
})

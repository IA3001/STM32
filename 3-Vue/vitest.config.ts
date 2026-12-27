import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vitest/config'

// 纯逻辑模块的单元测试只跑 Node 环境，不加载 Three 场景与浏览器 DOM。
export default defineConfig({
  test: {
    environment: 'node',
    include: ['src/**/__tests__/*.test.ts'],
  },
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
})

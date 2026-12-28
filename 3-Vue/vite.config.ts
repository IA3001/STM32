import { fileURLToPath, URL } from 'node:url'

import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

function dashboardApiPort(mode: string, root: string) {
  const configuredPort = loadEnv(mode, root, '').DASHBOARD_API_PORT?.trim() || '5679'
  const port = Number(configuredPort)
  if (!/^\d+$/.test(configuredPort) || port < 1 || port > 65535) {
    throw new Error('DASHBOARD_API_PORT must be a whole number from 1 to 65535.')
  }
  return port
}

function createProxy(mode: string, root: string) {
  return {
    '/api/v1': { target: 'http://127.0.0.1:8000', ws: true },
    '/api/dashboard': { target: `http://127.0.0.1:${dashboardApiPort(mode, root)}` },
  }
}

function developmentServer(mode: string) {
  const root = fileURLToPath(new URL('.', import.meta.url))
  const proxy = createProxy(mode, root)
  const configuredPort = loadEnv(mode, root, 'VUE_DEV_PORT').VUE_DEV_PORT?.trim()
  if (!configuredPort) return { proxy }
  const port = Number(configuredPort)
  if (!/^\d+$/.test(configuredPort) || port < 1 || port > 65535) {
    throw new Error('VUE_DEV_PORT must be a whole number from 1 to 65535.')
  }
  return { proxy, port, strictPort: true }
}

// Vite 配置参考 https://vite.dev/config/
export default defineConfig(({ command, isPreview, mode }) => ({
  plugins: [vue()],
  server: command === 'serve' && !isPreview ? developmentServer(mode) : undefined,
  preview: { proxy: createProxy(mode, fileURLToPath(new URL('.', import.meta.url))) },
  build: {
    rolldownOptions: {
      input: {
        north: fileURLToPath(new URL('./north.html', import.meta.url)),
        world: fileURLToPath(new URL('./index.html', import.meta.url)),
        telemetry: fileURLToPath(new URL('./telemetry.html', import.meta.url)),
        can: fileURLToPath(new URL('./can.html', import.meta.url)),
        dashboard: fileURLToPath(new URL('./dashboard.html', import.meta.url)),
      },
      output: {
        codeSplitting: {
          groups: [{ name: 'three', test: /[\\/]node_modules[\\/]three[\\/]/ }],
        },
      },
    },
  },
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
}))

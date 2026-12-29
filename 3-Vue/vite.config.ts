import { fileURLToPath, URL } from 'node:url'

import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

function developmentServer(mode: string) {
  const root = fileURLToPath(new URL('.', import.meta.url))
  const proxy = { '/api/v1': { target: 'http://127.0.0.1:8000', ws: true } }
  const configuredPort = loadEnv(mode, root, 'VUE_DEV_PORT').VUE_DEV_PORT?.trim()
  if (!configuredPort) return { proxy }
  const port = Number(configuredPort)
  if (!/^\d+$/.test(configuredPort) || port < 1 || port > 65535) throw new Error('VUE_DEV_PORT must be a whole number from 1 to 65535.')
  return { proxy, port, strictPort: true }
}

export default defineConfig(({ command, isPreview, mode }) => ({
  plugins: [vue()],
  server: command === 'serve' && !isPreview ? developmentServer(mode) : undefined,
  preview: { proxy: { '/api/v1': { target: 'http://127.0.0.1:8000', ws: true } } },
  build: {
    rolldownOptions: {
      input: {
        north: fileURLToPath(new URL('./north.html', import.meta.url)),
        world: fileURLToPath(new URL('./index.html', import.meta.url)),
        bench: fileURLToPath(new URL('./bench.html', import.meta.url)),
        telemetry: fileURLToPath(new URL('./telemetry.html', import.meta.url)),
        can: fileURLToPath(new URL('./can.html', import.meta.url)),
        dashboard: fileURLToPath(new URL('./dashboard.html', import.meta.url)),
      },
      output: { codeSplitting: { groups: [{ name: 'three', test: /[\\/]node_modules[\\/]three[\\/]/ }] } },
    },
  },
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
}))

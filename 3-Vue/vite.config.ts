import { fileURLToPath, URL } from 'node:url'

import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

function twinProxy(mode: string) {
  const root = fileURLToPath(new URL('.', import.meta.url))
  const configured = loadEnv(mode, root, 'TWIN_SERVER_URL').TWIN_SERVER_URL?.trim()
  const url = new URL(configured || 'http://127.0.0.1:8000')
  if (!['http:', 'https:'].includes(url.protocol) || url.pathname !== '/' ||
      url.username || url.password || url.search || url.hash) {
    throw new Error('TWIN_SERVER_URL must be an HTTP(S) origin without credentials or path.')
  }
  return { '/api/v1': { target: url.origin, ws: true, changeOrigin: true } }
}

function developmentServer(mode: string) {
  const root = fileURLToPath(new URL('.', import.meta.url))
  const proxy = twinProxy(mode)
  const configuredPort = loadEnv(mode, root, 'VUE_DEV_PORT').VUE_DEV_PORT?.trim()
  if (!configuredPort) return { proxy }
  const port = Number(configuredPort)
  if (!/^\d+$/.test(configuredPort) || port < 1 || port > 65535) throw new Error('VUE_DEV_PORT must be a whole number from 1 to 65535.')
  return { proxy, port, strictPort: true }
}

export default defineConfig(({ command, isPreview, mode }) => ({
  plugins: [vue()],
  server: command === 'serve' && !isPreview ? developmentServer(mode) : undefined,
  preview: { proxy: twinProxy(mode) },
  build: {
    rolldownOptions: {
      input: {
        fleet: fileURLToPath(new URL('./fleet.html', import.meta.url)),
        world: fileURLToPath(new URL('./index.html', import.meta.url)),
        telemetry: fileURLToPath(new URL('./telemetry.html', import.meta.url)),
        can: fileURLToPath(new URL('./can.html', import.meta.url)),
        dashboard: fileURLToPath(new URL('./dashboard.html', import.meta.url)),
      },
      output: { codeSplitting: { groups: [{ name: 'three', test: /[\\/]node_modules[\\/]three[\\/]/ }] } },
    },
  },
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
}))

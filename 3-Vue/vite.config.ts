import { fileURLToPath, URL } from 'node:url'
import { readFileSync } from 'node:fs'

import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

function developmentServer(mode: string) {
  const root = fileURLToPath(new URL('.', import.meta.url))
  const env = loadEnv(mode, root, '')
  const target = env.VITE_TWIN_SERVER_URL?.trim() || 'http://127.0.0.1:8000'
  const proxy = { '/api/v1': { target, ws: true, secure: false } }
  const configuredPort = env.VUE_DEV_PORT?.trim()
  const cert = env.VITE_DEV_HTTPS_CERT?.trim()
  const key = env.VITE_DEV_HTTPS_KEY?.trim()
  const https = cert && key ? { cert: readFileSync(cert), key: readFileSync(key) } : undefined
  if (!configuredPort) return { proxy, https }
  const port = Number(configuredPort)
  if (!/^\d+$/.test(configuredPort) || port < 1 || port > 65535) throw new Error('VUE_DEV_PORT must be a whole number from 1 to 65535.')
  return { proxy, port, strictPort: true, https }
}

export default defineConfig(({ command, isPreview, mode }) => ({
  plugins: [vue()],
  server: command === 'serve' && !isPreview ? developmentServer(mode) : undefined,
  preview: { proxy: { '/api/v1': { target: 'http://127.0.0.1:8000', ws: true, secure: false } } },
  build: {
    rolldownOptions: {
      input: {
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

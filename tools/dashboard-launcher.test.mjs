import test from 'node:test'
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { createServer } from 'node:http'
import { existsSync } from 'node:fs'
import { mkdir, rm, writeFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const launcher = join(dirname(fileURLToPath(import.meta.url)), 'dashboard-launcher.mjs')
const distRoot = join(dirname(launcher), '..', '3-Vue', 'dist')
const fixture = join(distRoot, 'dashboard.html')
let createdFixture = false

async function ensureDashboardFixture() {
  if (existsSync(fixture)) return
  await mkdir(distRoot, { recursive: true })
  await writeFile(fixture, '<!doctype html><title>项目部署管理大屏</title>', 'utf8')
  createdFixture = true
}

await ensureDashboardFixture()

test.after(async () => {
  if (createdFixture) await rm(distRoot, { recursive: true, force: true })
})

function startLauncher() {
  const child = spawn(process.execPath, [launcher], { stdio: ['ignore', 'pipe', 'pipe'] })
  let output = ''
  child.stdout.setEncoding('utf8')
  child.stdout.on('data', chunk => { output += chunk })
  const url = new Promise((resolve, reject) => {
    const deadline = setTimeout(() => reject(new Error(`launcher did not start: ${output}`)), 5000)
    const poll = () => {
      const match = output.match(/http:\/\/127\.0\.0\.1:\d+\/dashboard\.html/)
      if (match) { clearTimeout(deadline); resolve(match[0]) } else setTimeout(poll, 20)
    }
    poll()
  })
  return { child, url }
}

async function listenOnTwinPort(handler) {
  const server = createServer(handler)
  await new Promise((resolve, reject) => {
    server.once('error', reject)
    server.listen(8000, '127.0.0.1', resolve)
  })
  return server
}

test('serves the deployment page on a dynamic port and preserves six modules', async t => {
  const instance = startLauncher()
  t.after(() => instance.child.kill())
  const page = await instance.url
  assert.notEqual(new URL(page).port, '5678')
  assert.match(await (await fetch(page)).text(), /项目部署管理大屏|智慧矿卡 · 项目部署管理大屏/)
  const snapshot = await (await fetch(`${page.replace('/dashboard.html', '')}/api/dashboard/status`)).json()
  assert.deepEqual(snapshot.services.map(service => service.id), ['stm32', 'can', 'su03t', 'android', 'vue', 'twin'])
  const android = snapshot.services.find(service => service.id === 'android')
  assert.ok(android.actions.some(action => action.id === 'start'))
  assert.ok(Array.isArray(android.artifacts))
})

test('exposes clear-log and event transport endpoints', async t => {
  const instance = startLauncher()
  t.after(() => instance.child.kill())
  const page = await instance.url
  const base = page.replace('/dashboard.html', '')
  assert.equal((await fetch(`${base}/api/dashboard/logs/stm32`)).status, 200)
  assert.equal((await fetch(`${base}/api/dashboard/logs/stm32/clear`, { method: 'POST' })).status, 200)
  assert.equal((await fetch(`${base}/api/dashboard/events/stm32`)).headers.get('content-type'), 'text/event-stream; charset=utf-8')
})

test('recognizes an already running twin service and skips duplicate start', async t => {
  let portServer
  try {
    portServer = await listenOnTwinPort((req, res) => {
      if (req.url !== '/api/v1/health') return res.writeHead(404).end()
      res.writeHead(200, { 'content-type': 'application/json' })
      res.end(JSON.stringify({ status: 'ok', mode: 'mock', version: '0.2.0' }))
    })
  } catch (error) {
    t.skip(`port 8000 is already in use: ${error.message}`)
    return
  }
  t.after(() => portServer.close())
  const instance = startLauncher()
  t.after(() => instance.child.kill())
  const page = await instance.url
  const base = page.replace('/dashboard.html', '')
  const response = await fetch(`${base}/api/dashboard/actions`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ service: 'twin', action: 'start' }),
  })
  assert.equal(response.status, 200)
  assert.equal((await response.json()).already_running, true)
  const status = await (await fetch(`${base}/api/dashboard/status`)).json()
  assert.equal(status.services.find(service => service.id === 'twin').status, 'running')
})

test('reports an explicit error when another HTTP service owns the twin port', async t => {
  let portServer
  try {
    portServer = await listenOnTwinPort((req, res) => res.writeHead(404).end())
  } catch (error) {
    t.skip(`port 8000 is already in use: ${error.message}`)
    return
  }
  t.after(() => portServer.close())
  const instance = startLauncher()
  t.after(() => instance.child.kill())
  const page = await instance.url
  const base = page.replace('/dashboard.html', '')
  const response = await fetch(`${base}/api/dashboard/actions`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ service: 'twin', action: 'start' }),
  })
  assert.equal(response.status, 409)
  assert.match((await response.json()).error, /端口 8000 已被/)
})

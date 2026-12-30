import test from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { createHash } from 'node:crypto'
import { createServer } from 'node:http'
import { existsSync } from 'node:fs'
import { copyFile, mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { once } from 'node:events'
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

function startLauncher(entry = launcher, env = process.env) {
  const child = spawn(process.execPath, [entry, '--no-prewarm'], { env, stdio: ['ignore', 'pipe', 'pipe'] })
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
  const stm32 = snapshot.services.find(service => service.id === 'stm32')
  assert.deepEqual(stm32.actions.map(action => action.id), ['host-test', 'build', 'flash-whatif', 'flash'])
  const android = snapshot.services.find(service => service.id === 'android')
  assert.ok(android.actions.some(action => action.id === 'start'))
  assert.ok(Array.isArray(android.artifacts))
})

test('STM32 flash checks the confirmed checksum before starting OpenOCD', { skip: process.platform !== 'win32' }, async t => {
  const root = await mkdtemp(join(tmpdir(), 'smartmine-flash-'))
  const entry = join(root, 'tools', 'dashboard-launcher.mjs')
  const stm32 = join(root, '1-STM32')
  const source = join(dirname(launcher), '..', '1-STM32')
  const openocd = join(root, 'fake-openocd.cmd')
  const image = ':00000001FF\n'
  await Promise.all([mkdir(dirname(entry)), mkdir(join(stm32, 'build'), { recursive: true })])
  await Promise.all([
    copyFile(launcher, entry),
    copyFile(join(source, 'flash.ps1'), join(stm32, 'flash.ps1')),
    copyFile(join(source, 'stm32-paths.ps1'), join(stm32, 'stm32-paths.ps1')),
    writeFile(join(stm32, 'test.ps1'), ''),
    writeFile(join(stm32, 'build.ps1'), ''),
    writeFile(join(stm32, 'build', 'mining_truck.hex'), image),
    writeFile(openocd, '@echo fake OpenOCD called\r\n'),
  ])
  const { child, url } = startLauncher(entry, { ...process.env, STM32_OPENOCD: openocd, STM32_PROBE_SERIAL: '' })
  t.after(async () => {
    const closed = once(child, 'close')
    child.kill()
    await closed
    await rm(root, { recursive: true, force: true })
  })
  const base = new URL(await url).origin
  const checksum = createHash('sha256').update(image).digest('hex')
  const post = (origin, firmwareSha256) => fetch(`${base}/api/dashboard/actions`, {
    method: 'POST',
    headers: { origin, 'content-type': 'application/json' },
    body: JSON.stringify({ service: 'stm32', action: 'flash', firmware_sha256: firmwareSha256 }),
  })
  assert.equal((await post('http://localhost:9999', checksum)).status, 403)
  assert.equal((await post(base)).status, 400)

  async function flashWithChecksum(value, after = 0) {
    assert.equal((await post(base, value)).status, 200)
    const signal = AbortSignal.timeout(5000)
    while (true) {
      const response = await fetch(`${base}/api/dashboard/logs/stm32?after=${after}`, { signal })
      const { events } = await response.json()
      if (events.at(-1)?.type === 'end') return events
      await new Promise(resolve => setTimeout(resolve, 30))
    }
  }

  const rejected = await flashWithChecksum('0'.repeat(64))
  assert.equal(rejected.at(-1).exitCode, 1)
  assert.ok(rejected.some(event => event.text?.includes('Firmware changed after confirmation')))
  assert.ok(!rejected.some(event => event.text === 'fake OpenOCD called'))

  const accepted = await flashWithChecksum(checksum, rejected.at(-1).seq)
  assert.equal(accepted.at(-1).exitCode, 0)
  assert.ok(accepted.some(event => event.text === 'fake OpenOCD called'))
})

test('exposes clear-log and event transport endpoints', async t => {
  const instance = startLauncher()
  t.after(() => instance.child.kill())
  const page = await instance.url
  const base = page.replace('/dashboard.html', '')
  assert.equal((await fetch(`${base}/api/dashboard/logs/stm32`)).status, 200)
  assert.equal((await fetch(`${base}/api/dashboard/logs/stm32/clear`, { method: 'POST' })).status, 200)
  const response = await fetch(`${base}/api/dashboard/events/stm32`)
  assert.equal(response.headers.get('content-type'), 'text/event-stream; charset=utf-8')
  await response.body.cancel()
})

test('streams both PowerShell outputs, runs queued stop and resumes logs by sequence', { skip: process.platform !== 'win32' }, async t => {
  const root = await mkdtemp(join(tmpdir(), 'smartmine-launcher-'))
  const entry = join(root, 'tools', 'dashboard-launcher.mjs')
  const vue = join(root, '3-Vue')
  await Promise.all([mkdir(dirname(entry)), mkdir(vue)])
  await Promise.all([
    copyFile(launcher, entry),
    writeFile(join(vue, 'START.ps1'), '\uFEFF[Console]::WriteLine("开始")\nStart-Sleep -Milliseconds 200\n[Console]::Error.Write("诊断")\nexit 7'),
    writeFile(join(vue, 'STOP.ps1'), '[Console]::WriteLine("stop output")\nexit 0'),
  ])
  const { child, url } = startLauncher(entry)
  t.after(async () => {
    const closed = once(child, 'close')
    child.kill()
    await closed
    await rm(root, { recursive: true, force: true })
  })
  const base = new URL(await url).origin
  const post = action => fetch(`${base}/api/dashboard/actions`, {
    method: 'POST', headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ service: 'vue', action }),
  })
  const stream = await fetch(`${base}/api/dashboard/events/vue`, { signal: AbortSignal.timeout(10_000) })
  const readEvents = (async () => {
    const reader = stream.body.pipeThrough(new TextDecoderStream()).getReader()
    const events = []
    let buffer = ''
    try {
      while (true) {
        const { done, value } = await reader.read()
        if (done) throw new Error('Log stream closed before stop finished')
        buffer += value
        let separator
        while ((separator = buffer.indexOf('\n\n')) >= 0) {
          const record = buffer.slice(0, separator)
          buffer = buffer.slice(separator + 2)
          if (!record.startsWith('id: ')) continue
          const event = JSON.parse(record.split('\ndata: ')[1])
          events.push(event)
          if (event.type === 'end' && event.action === 'stop') return events
        }
      }
    } finally {
      await reader.cancel().catch(() => {})
    }
  })()
  assert.equal((await post('start')).status, 200)
  const stop = await post('stop')
  assert.equal(stop.status, 200)
  assert.equal((await stop.json()).queued, true)
  const events = await readEvents
  assert.ok(events.some(event => event.stream === 'stdout' && event.text === '开始'))
  assert.ok(events.some(event => event.stream === 'stderr' && event.text === '诊断'))
  assert.deepEqual(events.filter(event => event.type === 'end').map(event => [event.action, event.exitCode]), [['start', 7], ['stop', 0]])
  const cursor = events.at(-2).seq
  const logs = await (await fetch(`${base}/api/dashboard/logs/vue?after=${cursor}`)).json()
  assert.deepEqual(logs.events, [events.at(-1)])
})

test('streams Android logcat after ADB daemon startup and reports real ADB failures', { skip: process.platform !== 'win32' }, async t => {
  const root = await mkdtemp(join(tmpdir(), 'smartmine-adb-'))
  const entry = join(root, 'tools', 'dashboard-launcher.mjs')
  const android = join(root, '2-HMI', 'android')
  const sdk = join(root, 'fake sdk')
  const platformTools = join(sdk, 'platform-tools')
  const source = join(root, 'FakeAdb.cs')
  const failure = join(android, 'fail-devices')
  let child
  t.after(async () => {
    if (child && child.exitCode === null && child.signalCode === null) {
      const closed = once(child, 'close')
      child.kill()
      await closed
    }
    await rm(root, { recursive: true, force: true })
  })
  await Promise.all([dirname(entry), android, platformTools].map(path => mkdir(path, { recursive: true })))
  await Promise.all([
    copyFile(launcher, entry),
    copyFile(join(dirname(launcher), '..', '2-HMI', 'android', 'START.ps1'), join(android, 'START.ps1')),
    writeFile(join(android, 'local.properties'), `sdk.dir=${sdk}\n`),
    writeFile(join(android, 'gradlew.bat'), ''),
    writeFile(join(dirname(entry), 'build_android.ps1'), ''),
    writeFile(source, String.raw`
using System;
using System.IO;
using System.Threading;

class FakeAdb {
    static int Main(string[] args) {
        if (args[0] == "devices") {
            if (File.Exists("fail-devices")) {
                Console.Error.WriteLine("adb: cannot connect to daemon");
                return 23;
            }
            Console.Error.WriteLine("* daemon not running; starting now at tcp:5037");
            Console.Error.WriteLine("* daemon started successfully");
            Console.WriteLine("List of devices attached");
            Console.WriteLine("test-device\tdevice");
            return 0;
        }
        if (args[0] != "-s" || args[1] != "test-device" || args[2] != "logcat") return 3;
        Console.WriteLine("first logcat line");
        Console.Error.WriteLine("logcat stderr");
        Thread.Sleep(100);
        Console.WriteLine("second logcat line");
        Thread.Sleep(12000);
        return 0;
    }
}`),
  ])
  const compiler = join(process.env.WINDIR, 'Microsoft.NET', 'Framework', 'v4.0.30319', 'csc.exe')
  execFileSync(compiler, ['/nologo', `/out:${join(platformTools, 'adb.exe')}`, source])
  const instance = startLauncher(entry)
  child = instance.child
  const base = new URL(await instance.url).origin
  const post = action => fetch(`${base}/api/dashboard/actions`, {
    method: 'POST', headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ service: 'android', action }),
  })
  async function waitForLogs(predicate, after = 0) {
    const signal = AbortSignal.timeout(8000)
    while (true) {
      const response = await fetch(`${base}/api/dashboard/logs/android?after=${after}`, { signal })
      const { events } = await response.json()
      if (predicate(events)) return events
      await new Promise(resolve => setTimeout(resolve, 25))
    }
  }
  assert.equal((await post('debug-logcat')).status, 200)
  const startup = await waitForLogs(events => events.some(event => event.type === 'end') ||
    (events.some(event => event.text === 'second logcat line') && events.some(event => event.text === 'logcat stderr')))
  const errors = events => events.filter(event => event.stream === 'stderr').map(event => event.text).join('\n')
  assert.doesNotMatch(errors(startup), /DASHBOARD_READY|NativeCommandError/)
  assert.ok(startup.some(event => event.stream === 'stderr' && event.text === '* daemon started successfully'))
  assert.ok(startup.some(event => event.stream === 'stderr' && event.text === 'logcat stderr'))
  assert.ok(startup.some(event => event.text === 'first logcat line'))
  assert.ok(startup.some(event => event.text === 'second logcat line'))
  assert.ok(!startup.some(event => event.type === 'end'))

  assert.equal((await post('stop-logcat')).status, 200)
  const stopped = await waitForLogs(events => events.some(event => event.type === 'end' && event.action === 'stop-logcat'))
  assert.equal(stopped.at(-1).exitCode, 0)

  await writeFile(failure, '')
  assert.equal((await post('debug-logcat')).status, 200)
  const failed = await waitForLogs(events => events.some(event => event.type === 'end'), stopped.at(-1).seq)
  assert.equal(failed.at(-1).status, 'failed')
  assert.equal(failed.at(-1).exitCode, 1)
  assert.match(errors(failed), /adb: cannot connect to daemon/)
  assert.match(errors(failed), /adb devices failed \(exit 23\)/)
  assert.doesNotMatch(errors(failed), /DASHBOARD_READY|NativeCommandError/)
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

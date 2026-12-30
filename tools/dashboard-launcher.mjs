#!/usr/bin/env node
import { createServer } from 'node:http'
import { spawn, execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { createHash } from 'node:crypto'
import { constants, existsSync, readFileSync, createReadStream } from 'node:fs'
import { access, lstat, mkdir, readFile, stat } from 'node:fs/promises'
import { delimiter, extname, isAbsolute, join, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)))
const VUE_ROOT = join(ROOT, '3-Vue')
const DIST_ROOT = join(VUE_ROOT, 'dist')
const exec = promisify(execFile)
const availabilityCache = new Map()

function commandExists(command) {
  const cached = availabilityCache.get(command)
  if (cached && Date.now() < cached.expires) return cached.result
  const executable = process.platform === 'win32' && !extname(command) ? `${command}.exe` : command
  const candidates = isAbsolute(executable) ? [executable] : (process.env.PATH ?? '')
    .split(delimiter).filter(Boolean).map(directory => join(directory.replace(/^"|"$/g, ''), executable))
  const result = Promise.any(candidates.map(async path => {
    await access(path, constants.X_OK)
    const info = await stat(path).catch(async error => {
      // Windows Store execution aliases can be launched even when stat cannot follow them.
      if (process.platform === 'win32' && error.code === 'EACCES' && (await lstat(path)).isSymbolicLink()) return null
      throw error
    })
    if (info && !info.isFile()) throw new Error('Not an executable file')
  })).then(() => true, () => false)
  availabilityCache.set(command, { result, expires: Date.now() + 2000 })
  return result
}

const powershell = process.env.SMARTMINE_DASHBOARD_POWERSHELL || (process.platform === 'win32'
  ? ((await commandExists('pwsh.exe')) ? 'pwsh.exe' : 'powershell.exe')
  : 'pwsh')
const repoPath = (...parts) => join(ROOT, ...parts)
const powershellScript = (script, ...args) => [powershell, '-NoLogo', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', script, ...args]

function readTomlValue(file, key, fallback = '') {
  try {
    const line = readFileSync(file, 'utf8').split(/\r?\n/).find(item => item.trim().startsWith(`${key} =`))
    const match = line?.match(/^\s*[^=]+\s*=\s*["']([^"']*)["']/)
    return match?.[1] ?? fallback
  } catch {
    return fallback
  }
}

function canStartArguments() {
  const config = repoPath('1-STM32', 'can-simulator', 'config.local.toml')
  const mode = readTomlValue(config, 'mode', 'virtual')
  if (mode !== 'hardware') return []
  const configuredDll = readTomlValue(config, 'dll', '') || process.env.CAN_CONTROL_DLL || ''
  if (!configuredDll) throw new Error('真机模式需要在 CAN 配置中填写 dll，或设置 CAN_CONTROL_DLL。')
  const dll = resolve(join(config, '..'), configuredDll)
  if (!existsSync(dll)) throw new Error(`找不到 CAN 驱动文件：${dll}`)
  const verifyPort = readTomlValue(config, 'verify_port', '')
  if (verifyPort && verifyPort.toLowerCase() !== 'auto' && !/^COM\d+$/i.test(verifyPort)) {
    throw new Error('CAN 串口回读端口必须是 auto 或 COM 加数字。')
  }
  const args = ['-Hardware', '-Dll', dll]
  if (verifyPort) args.push('-VerifyPort', verifyPort.toUpperCase())
  return args
}

function twinMode() {
  const mode = readTomlValue(repoPath('3-Vue', 'twin-server', 'config.local.toml'), 'mode', 'mock')
  return mode === 'live' ? 'live' : 'mock'
}

function action(id, label, command, options = {}) {
  return {
    id,
    label,
    command,
    timeoutMs: options.timeoutMs ?? 45_000,
    background: options.background ?? false,
    stopBackground: options.stopBackground ?? false,
  }
}

function artifact(path) {
  return path
}

async function readArtifacts(service) {
  const artifacts = await Promise.all((service.artifactPaths ?? []).map(async path => {
    try {
      const info = await stat(path)
      if (!info.isFile()) return null
      const key = [info.ino, info.size, info.mtimeMs, info.ctimeMs].join(':')
      const cached = artifactCache.get(path)
      if (cached?.key === key) return await cached.result
      const result = (async () => {
        const hash = createHash('sha256')
        for await (const chunk of createReadStream(path)) hash.update(chunk)
        return { path, size: info.size, sha256: hash.digest('hex'), modified_at: info.mtimeMs }
      })()
      artifactCache.set(path, { key, result })
      return await result
    } catch {
      artifactCache.delete(path)
      return null
    }
  }))
  return artifacts.filter(Boolean)
}

function buildServices() {
  const stm32 = repoPath('1-STM32')
  const can = repoPath('1-STM32', 'can-simulator')
  const su03tRoot = repoPath('1-STM32', 'local', 'uni_hb_m_solution')
  const su03tSdk = join(su03tRoot, 'unione_lite_app_hb_m')
  const android = repoPath('2-HMI', 'android')
  const twin = repoPath('3-Vue', 'twin-server')
  return [
    {
      id: 'stm32', label: 'STM32 固件', category: 'embedded', port: null,
      requiredPaths: [join(stm32, 'test.ps1'), join(stm32, 'build.ps1'), join(stm32, 'flash.ps1')], requiredCommands: [powershell], capabilities: [],
      artifactPaths: ['elf', 'hex', 'map'].map(extension => artifact(join(stm32, 'build', `mining_truck.${extension}`))),
      mode: 'local-build', modeLabel: '本地构建与烧录', sourceLabel: 'Windows 工具链和源码', verificationLabel: '烧录结果以 OpenOCD 的写入、校验和复位日志为准',
      actions: [
        action('host-test', '宿主测试', powershellScript(join(stm32, 'test.ps1')), { timeoutMs: 300_000 }),
        action('build', '构建固件', powershellScript(join(stm32, 'build.ps1')), { timeoutMs: 600_000 }),
        action('flash-whatif', '烧录预检查', powershellScript(join(stm32, 'flash.ps1'), '-WhatIf'), { timeoutMs: 120_000 }),
        action('flash', '烧录固件', powershellScript(join(stm32, 'flash.ps1')), { timeoutMs: 120_000 }),
      ],
    },
    {
      id: 'can', label: 'CAN 模拟器', category: 'embedded', port: 8765, workingDir: can, detachedStart: true,
      requiredPaths: [join(can, 'start.ps1'), join(can, 'stop.ps1')], requiredCommands: [powershell, 'uv'], capabilities: ['start', 'stop'],
      mode: 'can-bench', modeLabel: 'CAN 测试工具', sourceLabel: '由 config.local.toml 决定虚拟或真机', verificationLabel: '以卡片中的模式和回读说明为准',
      actions: [
        action('start', '启动', powershellScript(join(can, 'start.ps1'), '-Port', '8765'), { timeoutMs: 300_000 }),
        action('stop', '停止', powershellScript(join(can, 'stop.ps1'), '-Port', '8765'), { timeoutMs: 60_000 }),
        action('restart', '重启', [], { timeoutMs: 300_000 }),
      ],
    },
    {
      id: 'su03t', label: 'SU-03T 语音板', category: 'embedded', port: null,
      requiredPaths: [join(ROOT, 'tools', 'build_su03t_local.ps1'), join(ROOT, '1-STM32', 'flash_su03t.ps1'), join(su03tSdk, 'build.sh'), join(su03tSdk, 'tools', 'scripts', 'custom_config.json'), join(su03tRoot, 'image_demo', 'Hummingbird-M-Update-Tool', 'UniOneUpdateTool.exe')], requiredCommands: [powershell, 'wsl.exe'], capabilities: [],
      artifactPaths: [join(su03tSdk, 'output', 'uni_app_release_update.bin'), join(su03tSdk, 'output', 'uni_app_debug_update.bin')],
      mode: 'local-build', modeLabel: '本地构建', sourceLabel: 'WSL 中的 SU-03T SDK 和交叉编译器', verificationLabel: '只证明升级文件已生成，不证明语音板已烧录',
      actions: [
        action('build-release', '构建 Release', powershellScript(join(ROOT, 'tools', 'build_su03t_local.ps1'), '-Configuration', 'Release'), { timeoutMs: 900_000 }),
        action('build-debug', '构建 Debug', powershellScript(join(ROOT, 'tools', 'build_su03t_local.ps1'), '-Configuration', 'Debug'), { timeoutMs: 900_000 }),
        action('flash-whatif', '烧录预检查', powershellScript(join(ROOT, '1-STM32', 'flash_su03t.ps1'), '-Firmware', join(su03tSdk, 'output', 'uni_app_release_update.bin'), '-WhatIf'), { timeoutMs: 120_000 }),
      ],
    },
    {
      id: 'android', label: 'Android 车机', category: 'mobile', port: null, workingDir: android,
      requiredPaths: [join(ROOT, 'tools', 'build_android.ps1'), join(android, 'run.ps1'), join(android, 'gradlew.bat')], requiredCommands: [powershell], capabilities: ['start'],
      mode: 'android-device', modeLabel: 'Android 真机', sourceLabel: 'adb 连接的平板或车机', verificationLabel: '启动动作需要设备安装并运行 APK',
      actions: [
        action('start', '启动', powershellScript(join(android, 'run.ps1')), { timeoutMs: 1_200_000 }),
        action('build-debug', '构建 Debug APK', powershellScript(join(ROOT, 'tools', 'build_android.ps1')), { timeoutMs: 1_200_000 }),
        action('debug-logcat', '调试日志', powershellScript(join(android, 'run.ps1'), '-Logcat'), { timeoutMs: 0, background: true }),
        action('stop-app', '停止车机应用', powershellScript(join(android, 'run.ps1'), '-Stop'), { timeoutMs: 120_000 }),
        action('stop-logcat', '停止调试', [], { stopBackground: true }),
      ],
    },
    {
      id: 'vue', label: 'Vue 大屏', category: 'web', port: 5173, workingDir: VUE_ROOT, detachedStart: true,
      requiredPaths: [join(VUE_ROOT, 'start.ps1'), join(VUE_ROOT, 'stop.ps1')], requiredCommands: [powershell], capabilities: ['start', 'stop'],
      mode: 'local-web', modeLabel: '本地网页', sourceLabel: 'Vite 开发服务器', verificationLabel: '只证明网页进程可访问',
      actions: [
        action('start', '启动', powershellScript(join(VUE_ROOT, 'start.ps1'), '-Port', '5173', '-BypassLock'), { timeoutMs: 120_000 }),
        action('stop', '停止', powershellScript(join(VUE_ROOT, 'stop.ps1'), '-Port', '5173'), { timeoutMs: 60_000 }),
      ],
    },
    {
      id: 'twin', label: '孪生服务', category: 'web', port: 8000, workingDir: twin,
      requiredPaths: [join(twin, 'pyproject.toml')], requiredCommands: ['uv'], capabilities: ['start', 'stop'],
      mode: twinMode() === 'live' ? 'twin-live' : 'twin-mock', modeLabel: twinMode() === 'live' ? '孪生 Live' : '孪生 Mock', sourceLabel: twinMode() === 'live' ? 'IoTDA 设备影子和命令代理' : '本地内存模拟车辆', verificationLabel: twinMode() === 'live' ? '能证明云端接口回执，仍需实车动作验收' : '只证明孪生状态机，不连接 IoTDA 或实车',
      actions: [
        action('start', '启动', ['uv', 'run', '--locked', 'twin-server', '--mode', twinMode(), '--host', '127.0.0.1', '--port', '8000'], { timeoutMs: 120_000 }),
        action('stop', '停止', [], { stopBackground: true }),
      ],
    },
  ]
}

const services = buildServices()
const serviceMap = new Map(services.map(service => [service.id, service]))
const states = new Map(services.map(service => [service.id, { child: null, worker: null, action: null, running: false, events: [], clients: new Set(), last: {} }]))
const powershellWorkers = new Map()
const artifactCache = new Map()

async function availability(service) {
  const missingPath = service.requiredPaths.find(item => !existsSync(item))
  if (missingPath) return { available: false, reason: '缺少 ' + missingPath }
  const checks = await Promise.all(service.requiredCommands.map(commandExists))
  const missingCommand = service.requiredCommands.find((_, index) => !checks[index])
  return missingCommand ? { available: false, reason: '找不到 ' + missingCommand } : { available: true, reason: null }
}

async function serviceStatus(service, includeArtifacts) {
  const state = states.get(service.id)
  if (service.id === 'twin') void syncTwinStatus()
  const availabilityResult = await availability(service)
  return { id: service.id, label: service.label, category: service.category, status: state.running ? 'running' : 'stopped', available: availabilityResult.available, availability_reason: availabilityResult.reason, capabilities: service.capabilities, port: service.port, pid: state.child?.pid ?? state.portOwner?.pid ?? null, last_action: state.last.action ?? null, last_exit_code: state.last.exitCode ?? null, last_error: state.last.error ?? null, mode: service.mode, mode_label: service.modeLabel, source_label: service.sourceLabel, verification_label: service.verificationLabel, actions: service.actions.map(item => ({ id: item.id, label: item.label })), ...(includeArtifacts ? { artifacts: await readArtifacts(service) } : {}) }
}

function eventPayload(serviceId, event) {
  return { service: serviceId, at: Date.now(), ...event }
}
function publish(serviceId, event) {
  const state = states.get(serviceId)
  const payload = eventPayload(serviceId, { seq: (state.seq ?? 0) + 1, ...event })
  state.seq = payload.seq
  state.events.push(payload)
  if (!state.clients.size) return
  const message = eventMessage(payload)
  for (const client of state.clients) {
    client.write(message)
    if (client.writableLength > 512 * 1024) client.destroy()
  }
}
function eventMessage(event) {
  return `id: ${event.seq}\ndata: ${JSON.stringify(event)}\n\n`
}

function logSnapshot(serviceId) {
  const state = states.get(serviceId)
  const action = state.stopQueued ? 'stop' : powershellWorkers.get(serviceId)?.queue.at(-1)?.actionId ?? state.action
  return { service: serviceId, latest_seq: state.seq ?? 0, running: state.running, action }
}

function eventsAfter(state, after) {
  return state.events.slice(Math.max(0, after - (state.seq ?? 0) + state.events.length))
}
function emitChunk(serviceId, stream, chunk) {
  const state = states.get(serviceId)
  state.partial ??= { stdout: '', stderr: '' }
  state.partial[stream] += chunk.toString('utf8')
  const lines = state.partial[stream].split(/\r?\n/)
  state.partial[stream] = lines.pop() ?? ''
  for (const text of lines) publish(serviceId, { type: 'line', stream, text })
}
function flushChunk(serviceId, stream) {
  const state = states.get(serviceId)
  const text = state.partial?.[stream]
  if (text) publish(serviceId, { type: 'line', stream, text })
  if (state.partial) state.partial[stream] = ''
}
function closeChild(serviceId, signal = 'SIGTERM') {
  const state = states.get(serviceId)
  const child = state?.child ?? state?.worker
  if (!child) return false
  child.kill(signal)
  return true
}

async function portOwner(port) {
  if (process.platform !== 'win32') return null
  try {
    const script = `$rows = Get-NetTCPConnection -LocalPort ${Number(port)} -State Listen -ErrorAction SilentlyContinue | Select-Object -Unique OwningProcess; $items = foreach ($row in $rows) { $process = Get-CimInstance Win32_Process -Filter \"ProcessId=$($row.OwningProcess)\" -ErrorAction SilentlyContinue; [pscustomobject]@{ pid = [int]$row.OwningProcess; name = $process.Name; commandLine = $process.CommandLine } }; @($items) | ConvertTo-Json -Compress`
    const { stdout } = await exec(powershell, ['-NoLogo', '-NoProfile', '-Command', script], { windowsHide: true, timeout: 4000 })
    const output = stdout.trim()
    if (!output) return null
    const parsed = JSON.parse(output)
    return Array.isArray(parsed) ? parsed[0] : parsed
  } catch {
    return null
  }
}

async function probeHttp(port, path) {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), 700)
  try {
    const response = await fetch(`http://127.0.0.1:${port}${path}`, { signal: controller.signal, headers: { accept: 'application/json' } })
    let payload = null
    try { payload = await response.json() } catch { /* another process may own the port */ }
    return { listening: true, status: response.status, payload }
  } catch (error) {
    return { listening: false, refused: error.cause?.code === 'ECONNREFUSED', status: null, payload: null }
  } finally {
    clearTimeout(timer)
  }
}

async function inspectTwinPort() {
  const probe = await probeHttp(8000, '/api/v1/health')
  const owner = probe.refused ? null : await portOwner(8000)
  const healthy = probe.status === 200 && probe.payload?.status === 'ok' && typeof probe.payload?.mode === 'string'
  return { listening: probe.listening || Boolean(owner), healthy, owner, probe }
}

function twinOwnerLabel(info) {
  const owner = info.owner
  if (!owner?.pid) return '未知进程'
  return `PID ${owner.pid}${owner.name ? ` ${owner.name}` : ''}`
}

function isManagedTwinProcess(owner) {
  if (!owner) return false
  const commandLine = `${owner.name ?? ''} ${owner.commandLine ?? ''}`.toLowerCase()
  return commandLine.includes('twin-server') || commandLine.includes('twin_server')
}

async function stopTwinProcess(pid) {
  if (process.platform === 'win32') {
    await exec('taskkill.exe', ['/PID', String(pid), '/T', '/F'], { windowsHide: true, timeout: 5000 })
  } else {
    process.kill(pid, 'SIGTERM')
  }
}

async function syncTwinStatus() {
  const state = states.get('twin')
  if (!state) return null
  const now = Date.now()
  if (state.twinStatusPromise) return state.twinStatusPromise
  if (state.twinStatusAt && now - state.twinStatusAt < 1000) return state.twinStatusInfo
  state.twinStatusPromise = probeHttp(8000, '/api/v1/health').then(probe => {
    const info = { listening: probe.listening, refused: probe.refused, healthy: probe.status === 200 && probe.payload?.status === 'ok' && typeof probe.payload?.mode === 'string' }
    state.twinStatusInfo = info
    state.twinStatusAt = Date.now()
    if (info.healthy && !state.child) {
      state.running = true
      state.external = true
    } else if (!info.listening && !state.child) {
      state.running = false
      state.external = false
    } else if (info.listening && !info.healthy && !state.child) {
      state.running = false
      state.external = false
    }
    return info
  }).finally(() => { state.twinStatusPromise = null })
  return state.twinStatusPromise
}

function commandFor(service, spec, actionId) {
  if (service.id !== 'can') return spec.command
  if (actionId === 'start') return powershellScript(join(service.workingDir, 'start.ps1'), '-Port', '8765', ...canStartArguments())
  if (actionId !== 'restart') return spec.command
  const stop = powershellFileCommand(powershellScript(join(service.workingDir, 'stop.ps1'), '-Port', '8765'))
  const start = powershellFileCommand(powershellScript(join(service.workingDir, 'start.ps1'), '-Port', '8765', ...canStartArguments()))
  return [powershell, '-Command', stop + '; if ($LASTEXITCODE -eq 0) { ' + start + ' }']
}

function runStopCommand(serviceId, service, spec) {
  const state = states.get(serviceId)
  const [executable, ...args] = spec.command
  state.action = 'stop'
  state.stopRequested = true
  state.running = true
  publish(serviceId, { type: 'start', action: 'stop', status: 'stopping' })
  publish(serviceId, { type: 'line', stream: 'stdout', text: `[本地启动器] 已提交：${spec.label}` })
  const child = spawn(executable, args, { cwd: service.workingDir ?? ROOT, windowsHide: true })
  child.stdout?.setEncoding('utf8').on('data', chunk => emitChunk(serviceId, 'stdout', chunk))
  child.stderr?.setEncoding('utf8').on('data', chunk => emitChunk(serviceId, 'stderr', chunk))
  child.on('error', error => publish(serviceId, { type: 'line', stream: 'stderr', text: error.message }))
  child.on('close', code => {
    flushChunk(serviceId, 'stdout')
    flushChunk(serviceId, 'stderr')
    const exitCode = code ?? -1
    const failed = exitCode !== 0
    if (!failed) closeChild(serviceId)
    state.last = { action: 'stop', exitCode, error: failed ? 'stop command exited with ' + exitCode : null }
    state.action = null
    state.stopRequested = false
    state.running = failed
    publish(serviceId, { type: 'end', action: 'stop', exitCode, status: failed ? 'failed' : 'stopped' })
  })
  return { service: serviceId, action: 'stop', pid: child.pid, stopping: true }
}

async function runAction(serviceId, actionId, firmwareSha256) {
  const service = serviceMap.get(serviceId)
  const state = states.get(serviceId)
  if (!service) throw new Error(`未知模块：${serviceId}`)
  const spec = service.actions.find(item => item.id === actionId)
  if (!spec) throw new Error(`${service.label} 不支持动作：${actionId}`)
  const availabilityResult = await availability(service)
  if (!availabilityResult.available) throw new Error(`${service.label} 不可用：${availabilityResult.reason}`)
  if (service.id === 'twin' && actionId === 'start') {
    if (state.action) throw new Error(`${service.label} 正在执行“${state.action}”。`)
    const cached = state.twinStatusInfo && Date.now() - (state.twinStatusAt ?? 0) < 1000
      ? state.twinStatusInfo
      : null
    const info = cached ?? await syncTwinStatus()
    if (info.healthy) {
      state.running = true
      state.external = true
      state.portOwner = info.owner ?? null
      publish(serviceId, { type: 'line', stream: 'stdout', text: `孪生服务已在端口 8000 运行（${twinOwnerLabel(info)}），跳过重复启动。` })
      publish(serviceId, { type: 'end', action: actionId, exitCode: 0, status: 'running' })
      return { service: serviceId, action: actionId, already_running: true, pid: info.owner?.pid ?? null }
    }
    const owner = info.refused ? null : await portOwner(8000)
    if (info.listening || owner) throw new Error(`孪生服务无法启动：端口 8000 已被${twinOwnerLabel({ owner })}占用。请先停止占用进程。`)
  }
  if (service.id === 'twin' && actionId === 'stop') {
    if (state.stopRequested) throw new Error('孪生服务正在停止。')
    if (state.child) {
      state.action = actionId
      state.stopRequested = true
      publish(serviceId, { type: 'start', action: actionId, status: 'stopping' })
      const child = state.child
      void stopTwinProcess(child.pid).catch(error => {
        if (state.child !== child) return
        state.action = 'start'
        state.stopRequested = false
        publish(serviceId, { type: 'line', stream: 'stderr', text: error.message })
        publish(serviceId, { type: 'end', action: actionId, exitCode: 1, status: 'failed' })
      })
      return { service: serviceId, action: actionId, stopping: true }
    }
    const info = await inspectTwinPort()
    if (state.child || state.stopRequested) throw new Error('孪生服务的进程状态已变化，请重试停止。')
    if (!info.listening) {
      state.running = false
      state.external = false
      publish(serviceId, { type: 'end', action: actionId, exitCode: 0, status: 'stopped' })
      return { service: serviceId, action: actionId, already_stopped: true }
    }
    if (!info.healthy || !isManagedTwinProcess(info.owner)) throw new Error(`端口 8000 已被${twinOwnerLabel(info)}占用，未确认是孪生服务，未强制结束。`)
    state.action = actionId
    state.stopRequested = true
    publish(serviceId, { type: 'start', action: actionId, status: 'stopping' })
    const ownerLabel = twinOwnerLabel(info)
    void stopTwinProcess(info.owner.pid).then(() => {
      state.running = false
      state.external = false
      state.portOwner = null
      state.action = null
      state.stopRequested = false
      state.last = { action: actionId, exitCode: 0, error: null }
      publish(serviceId, { type: 'line', stream: 'stdout', text: `已停止孪生服务（${ownerLabel}）。` })
      publish(serviceId, { type: 'end', action: actionId, exitCode: 0, status: 'stopped' })
    }).catch(error => {
      state.action = null
      state.stopRequested = false
      state.last = { action: actionId, exitCode: -1, error: error instanceof Error ? error.message : String(error) }
      publish(serviceId, { type: 'line', stream: 'stderr', text: state.last.error })
      publish(serviceId, { type: 'end', action: actionId, exitCode: -1, status: 'failed' })
    })
    return { service: serviceId, action: actionId, stopping: true, pid: info.owner?.pid ?? null }
  }
  if (actionId === 'stop' && spec.command.length && !spec.stopBackground) {
    const stopCommand = commandFor(service, spec, actionId)
    if (state.action && !state.running) throw new Error(`${service.label} 正在执行“${state.action}”。`)
    const persistentStop = await runPersistentPowerShellAction(serviceId, service, { ...spec, command: stopCommand }, actionId)
    if (persistentStop) return persistentStop
    return runStopCommand(serviceId, service, { ...spec, command: stopCommand })
  }
  if (spec.stopBackground) {
    if (!state.child) {
      const worker = powershellWorkers.get(serviceId)
      if (worker && actionId === 'stop-logcat') worker.queue = worker.queue.filter(item => item.actionId !== 'debug-logcat')
      state.running = false
      publish(serviceId, { type: 'end', action: actionId, exitCode: 0, status: 'stopped' })
      return { service: serviceId, action: actionId, already_stopped: true }
    }
    if (state.action !== 'debug-logcat') throw new Error('当前未在监听调试日志。')
    state.action = actionId
    state.stopRequested = true
    publish(serviceId, { type: 'start', action: actionId, status: 'stopping' })
    void stopTwinProcess(state.child.pid).catch(() => closeChild(serviceId))
    return { service: serviceId, action: actionId, stopping: true }
  }
  if (state.child) throw new Error(`${service.label} 正在执行“${state.action}”。`)
  const command = [...commandFor(service, spec, actionId)]
  if (!command.length) throw new Error(`${service.label} 的动作命令为空。`)
  if (serviceId === 'stm32' && actionId === 'flash') {
    command.push('-ExpectedSha256', firmwareSha256)
    if (process.env.STM32_PROBE_SERIAL) command.push('-ProbeSerial', process.env.STM32_PROBE_SERIAL)
  }
  const persistentResult = await runPersistentPowerShellAction(serviceId, service, { ...spec, command }, actionId)
  if (persistentResult) return persistentResult
  const [executable, ...args] = command
  const child = spawn(executable, args, { cwd: service.workingDir ?? ROOT, windowsHide: true, env: { ...process.env, PYTHONUNBUFFERED: '1', PYTHONIOENCODING: 'utf-8' } })
  state.child = child
  state.action = actionId
  state.stopRequested = actionId === 'stop'
  state.running = spec.background || (service.port !== null && ['start', 'restart'].includes(actionId))
  state.startedAt = Date.now()
  state.partial = { stdout: '', stderr: '' }
  publish(serviceId, { type: 'start', action: actionId, pid: child.pid, status: 'running' })
  publish(serviceId, { type: 'line', stream: 'stdout', text: `[本地启动器] 已提交：${spec.label}` })
  const longLived = spec.background || (service.port !== null && ['start', 'restart'].includes(actionId))
  const timeout = spec.timeoutMs > 0 && !longLived ? setTimeout(() => {
    publish(serviceId, { type: 'line', stream: 'stderr', text: `动作超时（${Math.round(spec.timeoutMs / 1000)} 秒）。` })
    state.timedOut = true
    child.kill('SIGTERM')
  }, spec.timeoutMs) : null
  child.stdout?.setEncoding('utf8').on('data', chunk => emitChunk(serviceId, 'stdout', chunk))
  child.stderr?.setEncoding('utf8').on('data', chunk => emitChunk(serviceId, 'stderr', chunk))
  child.on('error', error => publish(serviceId, { type: 'line', stream: 'stderr', text: error.message }))
  child.on('close', async (code, signal) => {
    if (timeout) clearTimeout(timeout)
    flushChunk(serviceId, 'stdout'); flushChunk(serviceId, 'stderr')
    const intentionallyStopped = state.stopRequested && !state.timedOut
    const exitCode = intentionallyStopped ? 0 : (state.timedOut ? -1 : (code ?? -1))
    const failed = exitCode !== 0
    state.last = { action: intentionallyStopped ? state.action : actionId, exitCode, error: failed ? `${state.timedOut ? '超时' : `退出码 ${exitCode}`}${signal ? `（${signal}）` : ''}` : null }
    state.timedOut = false
    state.child = null
    state.action = null
    state.running = !failed && state.running && !state.stopRequested
    state.stopRequested = false
    publish(serviceId, { type: 'end', action: state.last.action, exitCode, signal, status: failed ? 'failed' : state.running ? 'running' : 'stopped' })
  })
  return { service: serviceId, action: actionId, pid: child.pid }
}

function dispatchAction(serviceId, actionId, firmwareSha256) {
  if (serviceId !== 'twin') return runAction(serviceId, actionId, firmwareSha256)
  const state = states.get(serviceId)
  if (actionId === 'start') {
    if (state.startSubmission || state.stopQueued) throw new Error('孪生服务正在处理启停。')
    state.startSubmission = runAction(serviceId, actionId).finally(() => { state.startSubmission = null })
    return state.startSubmission
  }
  if (actionId === 'stop' && state.startSubmission) {
    if (state.stopQueued) throw new Error('停止孪生服务已排队。')
    state.stopQueued = true
    publish(serviceId, { type: 'line', stream: 'stdout', text: '[本地启动器] 已排队：停止' })
    void state.startSubmission.catch(() => {}).then(() => runAction(serviceId, actionId)).catch(error => {
      publish(serviceId, { type: 'line', stream: 'stderr', text: error.message })
      publish(serviceId, { type: 'end', action: actionId, exitCode: -1, status: 'failed' })
    }).finally(() => { state.stopQueued = false })
    return { service: serviceId, action: actionId, queued: true }
  }
  return runAction(serviceId, actionId)
}

function clearLog(serviceId) {
  const state = states.get(serviceId)
  if (!state) throw new Error(`未知模块：${serviceId}`)
  state.events = []
  publish(serviceId, { type: 'clear' })
}

function powershellLiteral(value) {
  return `'${String(value).replaceAll("'", "''")}'`
}

function powershellFileCommand(command) {
  if (command[0] !== powershell) return null
  const fileIndex = command.indexOf('-File')
  if (fileIndex < 0) return command[command.indexOf('-Command') + 1] ?? null
  const args = command.slice(fileIndex + 2).map(item => /^-[A-Za-z][A-Za-z0-9]*$/.test(item) ? item : powershellLiteral(item))
  return ['&', powershellLiteral(command[fileIndex + 1]), ...args].join(' ')
}

// An idle worker reads stdin and exits on EOF when the launcher closes.
const workerScript = String.raw`
$utf8 = [Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [Console]::OutputEncoding = $OutputEncoding = $utf8
[Console]::WriteLine('__DASHBOARD_READY__')
while ($null -ne ($inputLine = [Console]::ReadLine())) {
    $global:LASTEXITCODE = 0
    try {
        $script = [ScriptBlock]::Create($utf8.GetString([Convert]::FromBase64String($inputLine)))
        & $script
        $exitCode = if (!$? -and !$LASTEXITCODE) { 1 } else { $LASTEXITCODE }
    } catch {
        [Console]::Error.WriteLine($_.Exception.Message)
        if ($_.InvocationInfo.ScriptName) {
            [Console]::Error.WriteLine('  at {0}:{1}', $_.InvocationInfo.ScriptName, $_.InvocationInfo.ScriptLineNumber)
        }
        $exitCode = 1
    }
    $marker = ([char]30).ToString() + "__DASHBOARD_DONE__:$exitCode"
    [Console]::Error.WriteLine($marker)
    [Console]::WriteLine($marker)
}
`

function finishPersistentAction(serviceId, code, signal = null) {
  const state = states.get(serviceId)
  if (!state?.action) return
  if (state.timeout) clearTimeout(state.timeout)
  const intentionallyStopped = state.stopRequested && !state.timedOut
  const exitCode = intentionallyStopped ? 0 : (state.timedOut ? -1 : (code ?? -1))
  const failed = exitCode !== 0
  state.last = { action: state.action, exitCode, error: failed ? `${state.timedOut ? '超时' : `退出码 ${exitCode}`}${signal ? `（${signal}）` : ''}` : null }
  state.timedOut = false
  state.child = null
  state.action = null
  state.running = failed ? Boolean(powershellWorkers.get(serviceId)?.wasRunning) : state.running && !state.stopRequested && state.last.action !== 'stop'
  state.stopRequested = false
  publish(serviceId, { type: 'end', action: state.last.action, exitCode, signal, status: failed ? 'failed' : state.running ? 'running' : 'stopped' })
}

function startPersistentPowerShellAction(serviceId, service, worker, spec, actionId) {
  const command = typeof spec.command === 'string' ? spec.command : powershellFileCommand(spec.command)
  if (!command) throw new Error(`${service.label} 的动作命令不是 PowerShell 文件命令。`)
  const state = states.get(serviceId)
  worker.wasRunning = state.running
  state.child = worker.child
  state.action = actionId
  state.stopRequested = false
  state.running = spec.background || (service.port !== null && ['start', 'restart'].includes(actionId))
  state.startedAt = Date.now()
  state.timedOut = false
  worker.currentAction = actionId
  worker.completedStreams = new Set()
  publish(serviceId, { type: 'start', action: actionId, pid: worker.child.pid, status: 'running' })
  publish(serviceId, { type: 'line', stream: 'stdout', text: `[本地启动器] 已提交：${spec.label}` })
  if (spec.timeoutMs > 0) {
    state.timeout = setTimeout(() => {
      publish(serviceId, { type: 'line', stream: 'stderr', text: `动作超时（${Math.round(spec.timeoutMs / 1000)} 秒）。` })
      state.timedOut = true
      worker.child.kill('SIGTERM')
    }, spec.timeoutMs)
  }
  worker.child.stdin.write(Buffer.from(command).toString('base64') + '\n')
  return { service: serviceId, action: actionId, pid: worker.child.pid, persistent: true }
}

function drainPersistentWorker(serviceId, worker) {
  if (!worker.ready || worker.closed || worker.currentAction) return
  const next = worker.queue.shift()
  if (!next) return
  try {
    startPersistentPowerShellAction(serviceId, next.service, worker, next.spec, next.actionId)
  } catch (error) {
    publish(serviceId, { type: 'line', stream: 'stderr', text: error instanceof Error ? error.message : String(error) })
    drainPersistentWorker(serviceId, worker)
  }
}

function createPowerShellWorker(serviceId, service) {
  const current = powershellWorkers.get(serviceId)
  if (current && !current.closed) return current
  const child = spawn(powershell, ['-NoLogo', '-NoProfile', '-NonInteractive', '-OutputFormat', 'Text', '-ExecutionPolicy', 'Bypass', '-Command', workerScript], { cwd: service.workingDir ?? ROOT, windowsHide: true })
  states.get(serviceId).worker = child
  const worker = { child, closed: false, ready: false, readyResolve: null, stdout: '', stderr: '', currentServiceId: serviceId, currentAction: null, queue: [] }
  worker.readyPromise = new Promise(resolve => { worker.readyResolve = resolve })
  const consume = (stream, chunk) => {
    worker[stream] += chunk.toString('utf8')
    const lines = worker[stream].split(/\r?\n/)
    worker[stream] = lines.pop() ?? ''
    for (const text of lines) {
      if (stream === 'stdout' && text === '__DASHBOARD_READY__') {
        worker.ready = true
        worker.readyResolve?.()
        drainPersistentWorker(serviceId, worker)
        continue
      }
      const done = /\x1e__DASHBOARD_DONE__:(-?\d+)$/.exec(text)
      if (done && worker.currentAction) {
        if (done.index) publish(serviceId, { type: 'line', stream, text: text.slice(0, done.index) })
        worker.completedStreams.add(stream)
        if (worker.completedStreams.size === 2) {
          finishPersistentAction(serviceId, Number(done[1]))
          worker.currentAction = null
          drainPersistentWorker(serviceId, worker)
        }
        continue
      }
      publish(serviceId, { type: 'line', stream, text })
    }
  }
  child.stdout?.setEncoding('utf8').on('data', chunk => consume('stdout', chunk))
  child.stderr?.setEncoding('utf8').on('data', chunk => consume('stderr', chunk))
  const reportError = error => publish(serviceId, { type: 'line', stream: 'stderr', text: error.message })
  child.on('error', reportError)
  child.stdin.on('error', reportError)
  const bootTimeout = setTimeout(() => { if (!worker.ready) child.kill() }, 5000)
  child.on('close', (code, signal) => {
    clearTimeout(bootTimeout)
    worker.closed = true
    if (worker.stdout) consume('stdout', '\n')
    if (worker.stderr) consume('stderr', '\n')
    if (worker.readyResolve) worker.readyResolve()
    const state = states.get(serviceId)
    if (state?.child === child) finishPersistentAction(serviceId, code, signal)
    if (state?.worker === child) state.worker = null
    if (powershellWorkers.get(serviceId) === worker) powershellWorkers.delete(serviceId)
    for (const { actionId } of worker.queue) {
      publish(serviceId, { type: 'end', action: actionId, exitCode: -1, status: 'failed' })
    }
  })
  powershellWorkers.set(serviceId, worker)
  return worker
}

async function runPersistentPowerShellAction(serviceId, service, spec, actionId) {
  const command = powershellFileCommand(spec.command)
  if (!command) return null
  const worker = createPowerShellWorker(serviceId, service)
  if (!worker.ready || worker.currentAction) {
    const previousAction = worker.currentAction ?? worker.queue[0]?.actionId
    if (previousAction && !(actionId === 'stop' && ['start', 'restart'].includes(previousAction) && !worker.queue.some(item => item.actionId === 'stop'))) {
      throw new Error(service.label + '正在执行操作。')
    }
    worker.queue.push({ service, spec: { ...spec, command }, actionId })
    publish(serviceId, { type: 'line', stream: 'stdout', text: `[本地启动器] 已排队：${spec.label}` })
    return { service: serviceId, action: actionId, pid: worker.child.pid, persistent: true, queued: true }
  }
  return startPersistentPowerShellAction(serviceId, service, worker, { ...spec, command }, actionId)
}

async function warmupService(serviceId) {
  const service = serviceMap.get(serviceId)
  if (!service) throw new Error(`未知模块：${serviceId}`)
  const available = await availability(service)
  if (!available.available) return { service: serviceId, ready: false, reason: available.reason }
  const spec = service.actions.find(item => powershellFileCommand(item.command))
  if (!spec) return { service: serviceId, ready: false }
  const worker = createPowerShellWorker(serviceId, service)
  await worker.readyPromise
  return { service: serviceId, ready: worker.ready, pid: worker.child.pid }
}

function json(res, status, body) {
  const payload = Buffer.from(JSON.stringify(body))
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', 'Content-Length': payload.length })
  res.end(payload)
}
function contentType(file) {
  return ({ '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8', '.json': 'application/json; charset=utf-8', '.svg': 'image/svg+xml' })[extname(file)] ?? 'application/octet-stream'
}
async function serveStatic(res, pathname) {
  const requested = pathname === '/' ? '/dashboard.html' : pathname
  const file = resolve(DIST_ROOT, `.${requested}`)
  if (!file.startsWith(`${DIST_ROOT}${sep}`) || !existsSync(file)) return false
  const info = await stat(file)
  if (!info.isFile()) return false
  const cacheControl = requested.startsWith('/assets/') ? 'public, max-age=31536000, immutable' : 'no-cache'
  res.writeHead(200, { 'Content-Type': contentType(file), 'Cache-Control': cacheControl })
  res.end(await readFile(file))
  return true
}
async function body(req) {
  const chunks = []
  for await (const chunk of req) chunks.push(chunk)
  return JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}')
}

const server = createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://127.0.0.1')
    if (req.method === 'GET' && url.pathname === '/api/dashboard/status') {
      const includeArtifacts = url.searchParams.get('artifacts') !== '0'
      return json(res, 200, { generated_at: Date.now() / 1000, services: await Promise.all(services.map(service => serviceStatus(service, includeArtifacts))) })
    }
    if (req.method === 'GET' && url.pathname.startsWith('/api/dashboard/logs/')) {
      const id = decodeURIComponent(url.pathname.split('/').pop())
      const state = states.get(id)
      if (!state) return json(res, 404, { error: '未知模块' })
      const after = Number(url.searchParams.get('after') ?? 0)
      return json(res, 200, { ...logSnapshot(id), events: eventsAfter(state, after) })
    }
    if (req.method === 'GET' && url.pathname.startsWith('/api/dashboard/events/')) {
      const id = decodeURIComponent(url.pathname.split('/').pop())
      const state = states.get(id)
      if (!state) return json(res, 404, { error: '未知模块' })
      const after = Number(req.headers['last-event-id'] ?? url.searchParams.get('after') ?? 0)
      res.writeHead(200, { 'Content-Type': 'text/event-stream; charset=utf-8', 'Cache-Control': 'no-cache', Connection: 'keep-alive' })
      res.flushHeaders()
      res.write('retry: 250\n\n')
      for (const event of eventsAfter(state, after)) res.write(eventMessage(event))
      res.write(`event: snapshot\ndata: ${JSON.stringify(logSnapshot(id))}\n\n`)
      state.clients.add(res)
      res.on('close', () => state.clients.delete(res))
      return
    }
    if (req.method === 'POST' && url.pathname === '/api/dashboard/actions') {
      const requestBody = await body(req)
      const serviceId = String(requestBody.service)
      const actionId = String(requestBody.action)
      const firmwareSha256 = requestBody.firmware_sha256
      if (serviceId === 'stm32' && actionId === 'flash') {
        const port = server.address().port
        const host = req.headers.host
        if ((host !== `127.0.0.1:${port}` && host !== `localhost:${port}`)
            || req.headers.origin !== `http://${host}`) {
          return json(res, 403, { error: '请在本地项目部署大屏上操作烧录。' })
        }
        if (typeof firmwareSha256 !== 'string' || !/^[a-f0-9]{64}$/i.test(firmwareSha256)) {
          return json(res, 400, { error: '请先确认要烧录的固件。' })
        }
      }
      return json(res, 200, await dispatchAction(serviceId, actionId, firmwareSha256))
    }
    if (req.method === 'POST' && url.pathname.startsWith('/api/dashboard/warmup/')) {
      const id = decodeURIComponent(url.pathname.split('/').pop())
      return json(res, 200, await warmupService(id))
    }
    if (req.method === 'POST' && url.pathname.startsWith('/api/dashboard/logs/') && url.pathname.endsWith('/clear')) {
      clearLog(decodeURIComponent(url.pathname.split('/')[4]))
      return json(res, 200, { ok: true })
    }
    if (req.method === 'GET' && await serveStatic(res, url.pathname)) return
    json(res, 404, { error: '未知路径' })
  } catch (error) {
    json(res, 409, { error: error instanceof Error ? error.message : String(error) })
  }
})

function runCleanupScript(serviceId) {
  if (serviceId === 'twin') {
    const pid = states.get(serviceId).child?.pid
    return pid ? stopTwinProcess(pid).catch(() => closeChild(serviceId)) : Promise.resolve()
  }
  if (!states.get(serviceId).running) return Promise.resolve()
  const service = serviceMap.get(serviceId)
  const stop = service?.actions.find(item => item.id === 'stop')
  if (!stop?.command.length) return Promise.resolve()
  return new Promise(resolveCleanup => {
    const [executable, ...args] = stop.command
    const child = spawn(executable, args, { cwd: service.workingDir ?? ROOT, windowsHide: true, stdio: 'ignore' })
    child.once('close', () => resolveCleanup())
    child.once('error', () => resolveCleanup())
  })
}
async function shutdown() {
  await Promise.all(['can', 'vue', 'twin'].map(runCleanupScript))
  for (const serviceId of states.keys()) closeChild(serviceId)
  for (const worker of powershellWorkers.values()) worker.child.kill('SIGTERM')
  for (const state of states.values()) for (const client of state.clients) client.end()
  server.close(() => process.exit(0))
  setTimeout(() => process.exit(0), 2000).unref()
}
process.once('SIGINT', () => { void shutdown() })
process.once('SIGTERM', () => { void shutdown() })
process.once('exit', () => {
  for (const worker of powershellWorkers.values()) worker.child.kill('SIGTERM')
})
await mkdir(DIST_ROOT, { recursive: true })
server.listen(0, '127.0.0.1', () => {
  const address = server.address()
  const url = `http://127.0.0.1:${address.port}/dashboard.html`
  console.log(`项目部署管理大屏已启动：${url}`)
  if (process.argv.includes('--open') && process.platform === 'win32') spawn('cmd.exe', ['/c', 'start', '', url], { detached: true, stdio: 'ignore' }).unref()
  void syncTwinStatus()
  if (!process.argv.includes('--no-prewarm')) {
    setTimeout(() => { void warmupService(services[0].id).catch(() => {}) }, 100).unref()
  }
})

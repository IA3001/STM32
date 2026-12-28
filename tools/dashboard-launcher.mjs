#!/usr/bin/env node
import { createServer } from 'node:http'
import { spawn, execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { existsSync, readFileSync, statSync } from 'node:fs'
import { mkdir, readFile, stat } from 'node:fs/promises'
import { extname, join, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)))
const VUE_ROOT = join(ROOT, '3-Vue')
const DIST_ROOT = join(VUE_ROOT, 'dist')
const LOG_LIMIT = 1200
const powershell = process.platform === 'win32' ? 'powershell.exe' : 'pwsh'

const commandExists = command => {
  try {
    execFileSync(process.platform === 'win32' ? 'where.exe' : 'which', [command], { stdio: 'ignore' })
    return true
  } catch {
    return false
  }
}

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

function readArtifacts(service) {
  return (service.artifactPaths ?? []).flatMap(path => {
    if (!existsSync(path)) return []
    try {
      const info = statSync(path)
      if (!info.isFile()) return []
      const sha256 = createHash('sha256').update(readFileSync(path)).digest('hex')
      return [{ path, size: info.size, sha256, modified_at: info.mtimeMs }]
    } catch {
      return []
    }
  })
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
      artifactPaths: ['build', 'build-bench'].flatMap(directory => ['elf', 'hex', 'map'].map(extension => artifact(join(stm32, directory, `mining_truck.${extension}`)))),
      mode: 'local-build', modeLabel: '本地构建', sourceLabel: 'Windows 工具链和源码', verificationLabel: '只证明固件可测试/可构建，不证明已烧录',
      actions: [
        action('host-test', '宿主测试', powershellScript(join(stm32, 'test.ps1')), { timeoutMs: 300_000 }),
        action('build', '普通构建', powershellScript(join(stm32, 'build.ps1')), { timeoutMs: 600_000 }),
        action('build-bench', '台架构建', powershellScript(join(stm32, 'build.ps1'), '-BenchCanAck'), { timeoutMs: 600_000 }),
        action('flash-whatif', '烧录预检查', powershellScript(join(stm32, 'flash.ps1'), '-WhatIf'), { timeoutMs: 120_000 }),
      ],
    },
    {
      id: 'can', label: 'CAN 模拟器', category: 'embedded', port: 8765, workingDir: can, detachedStart: true,
      requiredPaths: [join(can, 'start.ps1'), join(can, 'stop.ps1')], requiredCommands: [powershell, 'uv'], capabilities: ['start', 'stop'],
      mode: 'can-bench', modeLabel: 'CAN 台架', sourceLabel: '由 config.local.toml 决定虚拟或真机', verificationLabel: '以卡片中的模式和回读说明为准',
      actions: [
        action('start', '启动', powershellScript(join(can, 'start.ps1'), '-Port', '8765'), { timeoutMs: 300_000 }),
        action('stop', '停止', powershellScript(join(can, 'stop.ps1'), '-Port', '8765'), { timeoutMs: 60_000 }),
        action('restart', '重启', [], { timeoutMs: 300_000 }),
      ],
    },
    {
      id: 'su03t', label: 'SU-03T 语音板', category: 'embedded', port: null,
      requiredPaths: [join(ROOT, 'tools', 'build_su03t_local.ps1'), join(ROOT, 'tools', 'flash_su03t.ps1'), join(su03tSdk, 'build.sh'), join(su03tSdk, 'tools', 'scripts', 'custom_config.json'), join(su03tRoot, 'image_demo', 'Hummingbird-M-Update-Tool', 'UniOneUpdateTool.exe')], requiredCommands: [powershell, 'wsl.exe'], capabilities: [],
      artifactPaths: [join(su03tSdk, 'output', 'uni_app_release_update.bin'), join(su03tSdk, 'output', 'uni_app_debug_update.bin')],
      mode: 'local-build', modeLabel: '本地构建', sourceLabel: 'WSL 中的 SU-03T SDK 和交叉编译器', verificationLabel: '只证明升级文件已生成，不证明语音板已烧录',
      actions: [
        action('build-release', '构建 Release', powershellScript(join(ROOT, 'tools', 'build_su03t_local.ps1'), '-Configuration', 'Release'), { timeoutMs: 900_000 }),
        action('build-debug', '构建 Debug', powershellScript(join(ROOT, 'tools', 'build_su03t_local.ps1'), '-Configuration', 'Debug'), { timeoutMs: 900_000 }),
        action('flash-whatif', '烧录预检查', powershellScript(join(ROOT, 'tools', 'flash_su03t.ps1'), '-Firmware', join(su03tSdk, 'output', 'uni_app_release_update.bin'), '-WhatIf'), { timeoutMs: 120_000 }),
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
const states = new Map(services.map(service => [service.id, { child: null, action: null, running: false, events: [], clients: new Set(), last: {} }]))
const powershellWorkers = new Map()

function availability(service) {
  const missingPath = service.requiredPaths.find(item => !existsSync(item))
  if (missingPath) return { available: false, reason: `缺少 ${missingPath}` }
  const missingCommand = service.requiredCommands.find(item => !commandExists(item))
  if (missingCommand) return { available: false, reason: `找不到 ${missingCommand}` }
  return { available: true, reason: null }
}

async function serviceStatus(service) {
  const state = states.get(service.id)
  if (service.id === 'twin') await syncTwinStatus()
  const availabilityResult = availability(service)
  return { id: service.id, label: service.label, category: service.category, status: state.running ? 'running' : 'stopped', available: availabilityResult.available, availability_reason: availabilityResult.reason, capabilities: service.capabilities, port: service.port, pid: state.child?.pid ?? state.portOwner?.pid ?? null, last_action: state.last.action ?? null, last_exit_code: state.last.exitCode ?? null, last_error: state.last.error ?? null, mode: service.mode, mode_label: service.modeLabel, source_label: service.sourceLabel, verification_label: service.verificationLabel, actions: service.actions.map(item => ({ id: item.id, label: item.label })), artifacts: readArtifacts(service) }
}

function eventPayload(serviceId, event) {
  return { service: serviceId, at: Date.now(), ...event }
}
function publish(serviceId, event) {
  const state = states.get(serviceId)
  const payload = eventPayload(serviceId, { seq: (state.seq ?? 0) + 1, ...event })
  state.seq = payload.seq
  state.events.push(payload)
  if (state.events.length > LOG_LIMIT) state.events.splice(0, state.events.length - LOG_LIMIT)
  const message = `data: ${JSON.stringify(payload)}\n\n`
  for (const client of state.clients) client.write(message)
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

function portOwner(port) {
  if (process.platform !== 'win32') return null
  try {
    const script = `$rows = Get-NetTCPConnection -LocalPort ${Number(port)} -State Listen -ErrorAction SilentlyContinue | Select-Object -Unique OwningProcess; $items = foreach ($row in $rows) { $process = Get-CimInstance Win32_Process -Filter \"ProcessId=$($row.OwningProcess)\" -ErrorAction SilentlyContinue; [pscustomobject]@{ pid = [int]$row.OwningProcess; name = $process.Name; commandLine = $process.CommandLine } }; @($items) | ConvertTo-Json -Compress`
    const output = execFileSync(powershell, ['-NoLogo', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', script], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim()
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
  } catch {
    return { listening: false, status: null, payload: null }
  } finally {
    clearTimeout(timer)
  }
}

async function inspectTwinPort() {
  const probe = await probeHttp(8000, '/api/v1/health')
  const owner = portOwner(8000)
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

function managedTwinPids() {
  if (process.platform !== 'win32') return []
  try {
    const script = `$items = Get-CimInstance Win32_Process | Where-Object { $_.Name -notmatch '^(powershell|pwsh)(\.exe)?$' -and $_.CommandLine -and ($_.CommandLine -match 'twin-server|twin_server|3-Vue\\\\twin-server') }; @($items | Select-Object -ExpandProperty ProcessId) | ConvertTo-Json -Compress`
    const output = execFileSync(powershell, ['-NoLogo', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', script], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim()
    if (!output) return []
    const parsed = JSON.parse(output)
    return (Array.isArray(parsed) ? parsed : [parsed]).map(Number).filter(pid => pid > 0 && pid !== process.pid)
  } catch {
    return []
  }
}

function stopTwinOwner(owner) {
  try {
    const pids = new Set(managedTwinPids())
    if (owner?.pid && isManagedTwinProcess(owner)) pids.add(Number(owner.pid))
    if (!pids.size) return false
    if (process.platform === 'win32') {
      const script = `$items = Get-CimInstance Win32_Process | Where-Object { $_.Name -notmatch '^(powershell|pwsh)(\\.exe)?$' -and $_.CommandLine -and ($_.CommandLine -match 'twin-server|twin_server|3-Vue\\\\twin-server') }; foreach ($item in $items) { Stop-Process -Id $item.ProcessId -Force -ErrorAction SilentlyContinue }`
      execFileSync(powershell, ['-NoLogo', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', script], { stdio: 'ignore' })
    } else {
      for (const pid of pids) process.kill(pid, 'SIGTERM')
    }
    return true
  } catch {
    return false
  }
}

async function syncTwinStatus() {
  const state = states.get('twin')
  if (!state) return null
  const info = await inspectTwinPort()
  state.portOwner = info.owner ?? null
  if (info.healthy && !state.child) {
    state.running = true
    state.external = true
    state.last = { ...state.last, error: null }
  } else if (!info.listening && !state.child) {
    state.running = false
    state.external = false
  } else if (info.listening && !info.healthy && !state.child) {
    state.running = false
    state.external = false
    state.last = { ...state.last, error: `端口 8000 已被${twinOwnerLabel(info)}占用。` }
  }
  return info
}

function commandFor(service, spec, actionId) {
  if (service.id !== 'can') return spec.command
  if (actionId === 'start') return powershellScript(join(service.workingDir, 'start.ps1'), '-Port', '8765', ...canStartArguments())
  if (actionId !== 'restart') return spec.command
  const stop = join(service.workingDir, 'stop.ps1').replaceAll("'", "''")
  const start = join(service.workingDir, 'start.ps1').replaceAll("'", "''")
  const args = canStartArguments().map(item => `'${item.replaceAll("'", "''")}'`).join(' ')
  return [powershell, '-NoLogo', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', `& '${stop}' -Port 8765; if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }; & '${start}' -Port 8765 ${args}`]
}

function runStopCommand(serviceId, service, spec) {
  const state = states.get(serviceId)
  const [executable, ...args] = spec.command
  state.action = 'stop'
  state.stopRequested = true
  state.running = true
  publish(serviceId, { type: 'start', action: 'stop', status: 'stopping' })
  const child = spawn(executable, args, { cwd: service.workingDir ?? ROOT, windowsHide: true })
  child.stdout?.on('data', chunk => emitChunk(serviceId, 'stdout', chunk))
  child.stderr?.on('data', chunk => emitChunk(serviceId, 'stderr', chunk))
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

async function runAction(serviceId, actionId) {
  const service = serviceMap.get(serviceId)
  const state = states.get(serviceId)
  if (!service) throw new Error(`未知模块：${serviceId}`)
  const spec = service.actions.find(item => item.id === actionId)
  if (!spec) throw new Error(`${service.label} 不支持动作：${actionId}`)
  const availabilityResult = availability(service)
  if (!availabilityResult.available) throw new Error(`${service.label} 不可用：${availabilityResult.reason}`)
  if (service.id === 'twin' && actionId === 'start') {
    const info = await inspectTwinPort()
    if (info.healthy) {
      state.running = true
      state.external = true
      state.portOwner = info.owner ?? null
      publish(serviceId, { type: 'line', stream: 'stdout', text: `孪生服务已在端口 8000 运行（${twinOwnerLabel(info)}），跳过重复启动。` })
      return { service: serviceId, action: actionId, already_running: true, pid: info.owner?.pid ?? null }
    }
    if (info.listening) throw new Error(`孪生服务无法启动：端口 8000 已被${twinOwnerLabel(info)}占用。请先停止占用进程。`)
  }
  if (service.id === 'twin' && actionId === 'stop') {
    const info = await inspectTwinPort()
    if (state.child) {
      state.action = actionId
      state.stopRequested = true
      publish(serviceId, { type: 'start', action: actionId, status: 'stopping' })
      closeChild(serviceId)
      if (info.healthy && (isManagedTwinProcess(info.owner) || managedTwinPids().length)) stopTwinOwner(info.owner)
      return { service: serviceId, action: actionId, stopping: true }
    }
    if (!info.listening) {
      state.running = false
      state.external = false
      publish(serviceId, { type: 'end', action: actionId, exitCode: 0, status: 'stopped' })
      return { service: serviceId, action: actionId, already_stopped: true }
    }
    if (!info.healthy || (!isManagedTwinProcess(info.owner) && !managedTwinPids().length)) throw new Error(`端口 8000 已被${twinOwnerLabel(info)}占用，未确认是孪生服务，未强制结束。`)
    if (!stopTwinOwner(info.owner)) throw new Error(`无法停止孪生服务（${twinOwnerLabel(info)}）。`)
    state.running = false
    state.external = false
    state.portOwner = null
    publish(serviceId, { type: 'line', stream: 'stdout', text: `已停止孪生服务（${twinOwnerLabel(info)}）。` })
    publish(serviceId, { type: 'end', action: actionId, exitCode: 0, status: 'stopped' })
    return { service: serviceId, action: actionId, stopped: true, pid: info.owner?.pid ?? null }
  }
  if (actionId === 'stop' && spec.command.length && !spec.stopBackground) return runStopCommand(serviceId, service, spec)
  if (spec.stopBackground) {
    if (!state.child) {
      state.running = false
      publish(serviceId, { type: 'end', action: actionId, exitCode: 0, status: 'stopped' })
      return { service: serviceId, action: actionId, already_stopped: true }
    }
    state.action = actionId
    state.stopRequested = true
    publish(serviceId, { type: 'start', action: actionId, status: 'stopping' })
    const twinInfo = service.id === 'twin' ? await inspectTwinPort() : null
    closeChild(serviceId)
      if (twinInfo?.healthy && (isManagedTwinProcess(twinInfo.owner) || managedTwinPids().length)) stopTwinOwner(twinInfo.owner)
    return { service: serviceId, action: actionId, stopping: true }
  }
  if (state.child) throw new Error(`${service.label} 正在执行“${state.action}”。`)
  if (service.id === 'can' && actionId === 'restart') {
    const args = canStartArguments()
    spec.command = commandFor(service, spec, actionId)
    if (!args) throw new Error('无法读取 CAN 配置。')
  }
  const command = commandFor(service, spec, actionId)
  if (!command.length) throw new Error(`${service.label} 的动作命令为空。`)
  const persistentResult = await runPersistentPowerShellAction(serviceId, service, { ...spec, command }, actionId)
  if (persistentResult) return persistentResult
  const [executable, ...args] = command
  const child = spawn(executable, args, { cwd: service.workingDir ?? ROOT, windowsHide: true })
  state.child = child
  state.action = actionId
  state.stopRequested = actionId === 'stop'
  state.running = spec.background || (service.port !== null && ['start', 'restart'].includes(actionId))
    state.startedAt = Date.now()
  state.partial = { stdout: '', stderr: '' }
  publish(serviceId, { type: 'start', action: actionId, pid: child.pid, status: 'running' })
  const longLived = spec.background || (service.port !== null && ['start', 'restart'].includes(actionId))
  if (longLived) publish(serviceId, { type: 'end', action: actionId, exitCode: 0, status: 'running' })
  const timeout = spec.timeoutMs > 0 && !longLived ? setTimeout(() => {
    publish(serviceId, { type: 'line', stream: 'stderr', text: `动作超时（${Math.round(spec.timeoutMs / 1000)} 秒）。` })
    state.timedOut = true
    child.kill('SIGTERM')
  }, spec.timeoutMs) : null
  child.stdout?.on('data', chunk => emitChunk(serviceId, 'stdout', chunk))
  child.stderr?.on('data', chunk => emitChunk(serviceId, 'stderr', chunk))
  child.on('error', error => publish(serviceId, { type: 'line', stream: 'stderr', text: error.message }))
  child.on('close', async (code, signal) => {
    if (timeout) clearTimeout(timeout)
    flushChunk(serviceId, 'stdout'); flushChunk(serviceId, 'stderr')
    const intentionallyStopped = state.stopRequested && !state.timedOut
    const exitCode = intentionallyStopped ? 0 : (state.timedOut ? -1 : (code ?? -1))
    const failed = exitCode !== 0
    state.last = { action: intentionallyStopped ? 'stop' : actionId, exitCode, error: failed ? `${state.timedOut ? '超时' : `退出码 ${exitCode}`}${signal ? `（${signal}）` : ''}` : null }
    state.timedOut = false
    state.child = null
    state.action = null
    state.running = !failed && state.running && !state.stopRequested
    state.stopRequested = false
    publish(serviceId, { type: 'end', action: actionId, exitCode, signal, status: failed ? 'failed' : state.running ? 'running' : 'stopped' })
  })
  return { service: serviceId, action: actionId, pid: child.pid }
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
  if (fileIndex < 0 || !command[fileIndex + 1]) return null
  const script = command[fileIndex + 1]
  const args = command.slice(fileIndex + 2).map(item => /^-[A-Za-z]/.test(String(item)) ? String(item) : powershellLiteral(item)).join(' ')
  return `& ${powershellLiteral(script)}${args ? ` ${args}` : ''}\n$__dashboardExit = if ($null -eq $LASTEXITCODE) { 0 } else { $LASTEXITCODE }\nWrite-Output "__DASHBOARD_DONE__:$__dashboardExit"\n`
}

function finishPersistentAction(serviceId, code, signal = null) {
  const state = states.get(serviceId)
  if (!state?.action) return
  if (state.timeout) clearTimeout(state.timeout)
  const intentionallyStopped = state.stopRequested && !state.timedOut
  const exitCode = intentionallyStopped ? 0 : (state.timedOut ? -1 : (code ?? -1))
  const failed = exitCode !== 0
  state.last = { action: intentionallyStopped ? 'stop' : state.action, exitCode, error: failed ? `${state.timedOut ? '超时' : `退出码 ${exitCode}`}${signal ? `（${signal}）` : ''}` : null }
  state.timedOut = false
  state.child = null
  state.action = null
  state.running = !failed && state.running && !state.stopRequested
  state.stopRequested = false
  publish(serviceId, { type: 'end', action: state.last.action, exitCode, signal, status: failed ? 'failed' : state.running ? 'running' : 'stopped' })
}

function createPowerShellWorker(serviceId, service) {
  const current = powershellWorkers.get(serviceId)
  if (current && !current.closed) return current
  const child = spawn(powershell, ['-NoLogo', '-NoProfile', '-NoExit', '-ExecutionPolicy', 'Bypass', '-Command', '-'], { cwd: service.workingDir ?? ROOT, windowsHide: true })
  const worker = { child, closed: false, ready: false, readyResolve: null, stdout: '', stderr: '', currentServiceId: serviceId }
  worker.readyPromise = new Promise(resolve => { worker.readyResolve = resolve })
  const consume = (stream, chunk) => {
    worker[stream] += chunk.toString('utf8')
    const lines = worker[stream].split(/\r?\n/)
    worker[stream] = lines.pop() ?? ''
    for (const text of lines) {
      if (stream === 'stdout' && text === '__DASHBOARD_READY__') {
        worker.ready = true
        worker.readyResolve?.()
        continue
      }
      if (stream === 'stdout') {
        const done = text.match(/^__DASHBOARD_DONE__:(-?\d+)$/)
        if (done) {
          finishPersistentAction(serviceId, Number(done[1]))
          continue
        }
      }
      publish(serviceId, { type: 'line', stream, text })
    }
  }
  child.stdout?.on('data', chunk => consume('stdout', chunk))
  child.stderr?.on('data', chunk => consume('stderr', chunk))
  child.on('error', error => publish(serviceId, { type: 'line', stream: 'stderr', text: error.message }))
  child.on('close', (code, signal) => {
    worker.closed = true
    if (worker.stdout) consume('stdout', '\n')
    if (worker.stderr) consume('stderr', '\n')
    if (worker.readyResolve) worker.readyResolve()
    if (states.get(serviceId)?.child === child) finishPersistentAction(serviceId, code, signal)
    powershellWorkers.delete(serviceId)
  })
  powershellWorkers.set(serviceId, worker)
  child.stdin.write('$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new()\nWrite-Output "__DASHBOARD_READY__"\n')
  return worker
}

async function runPersistentPowerShellAction(serviceId, service, spec, actionId) {
  const command = powershellFileCommand(spec.command)
  if (!command) return null
  const worker = createPowerShellWorker(serviceId, service)
  await worker.readyPromise
  const state = states.get(serviceId)
  state.worker = worker.child
  state.child = worker.child
  state.action = actionId
  state.stopRequested = actionId === 'stop'
  state.running = spec.background || (service.port !== null && ['start', 'restart'].includes(actionId))
  state.startedAt = Date.now()
  state.timedOut = false
  publish(serviceId, { type: 'start', action: actionId, pid: worker.child.pid, status: 'running' })
  const longLived = spec.background || (service.port !== null && ['start', 'restart'].includes(actionId))
  if (longLived) publish(serviceId, { type: 'end', action: actionId, exitCode: 0, status: 'running' })
  if (spec.timeoutMs > 0 && !longLived) {
    state.timeout = setTimeout(() => {
      publish(serviceId, { type: 'line', stream: 'stderr', text: `动作超时（${Math.round(spec.timeoutMs / 1000)} 秒）。` })
      state.timedOut = true
      worker.child.kill('SIGTERM')
    }, spec.timeoutMs)
  }
  worker.child.stdin.write(command)
  return { service: serviceId, action: actionId, pid: worker.child.pid, persistent: true }
}

async function warmupService(serviceId) {
  const service = serviceMap.get(serviceId)
  if (!service) throw new Error(`未知模块：${serviceId}`)
  const spec = service.actions.find(item => powershellFileCommand(item.command))
  if (!spec) return { service: serviceId, ready: false }
  const worker = createPowerShellWorker(serviceId, service)
  await worker.readyPromise
  return { service: serviceId, ready: true, pid: worker.child.pid }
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
  res.writeHead(200, { 'Content-Type': contentType(file), 'Cache-Control': 'no-store' })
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
    if (req.method === 'GET' && url.pathname === '/api/dashboard/status') return json(res, 200, { generated_at: Date.now() / 1000, services: await Promise.all(services.map(serviceStatus)) })
    if (req.method === 'GET' && url.pathname.startsWith('/api/dashboard/logs/')) {
      const id = decodeURIComponent(url.pathname.split('/').pop())
      const state = states.get(id)
      if (!state) return json(res, 404, { error: '未知模块' })
      return json(res, 200, { service: id, events: state.events, latest_seq: state.seq ?? 0, running: state.running, action: state.action })
    }
    if (req.method === 'GET' && url.pathname.startsWith('/api/dashboard/events/')) {
      const id = decodeURIComponent(url.pathname.split('/').pop())
      const state = states.get(id)
      if (!state) return json(res, 404, { error: '未知模块' })
      const after = Number(url.searchParams.get('after') ?? 0)
      res.writeHead(200, { 'Content-Type': 'text/event-stream; charset=utf-8', 'Cache-Control': 'no-cache', Connection: 'keep-alive' })
      for (const event of state.events.filter(item => (item.seq ?? 0) > after)) res.write(`data: ${JSON.stringify(event)}\n\n`)
      state.clients.add(res)
      req.on('close', () => state.clients.delete(res))
      return
    }
    if (req.method === 'POST' && url.pathname === '/api/dashboard/actions') {
      const requestBody = await body(req)
      return json(res, 200, await runAction(String(requestBody.service), String(requestBody.action)))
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
    return inspectTwinPort().then(info => {
      if (info.healthy && (isManagedTwinProcess(info.owner) || managedTwinPids().length)) stopTwinOwner(info.owner)
      else if (managedTwinPids().length) stopTwinOwner(info.owner)
    }).catch(() => {})
  }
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
  server.close(() => process.exit(0))
  setTimeout(() => process.exit(0), 2000).unref()
}
process.once('SIGINT', () => { void shutdown() })
process.once('SIGTERM', () => { void shutdown() })
process.once('exit', () => {
  try {
    const info = portOwner(8000)
    if (info && (isManagedTwinProcess(info) || managedTwinPids().length)) stopTwinOwner(info)
  } catch { /* process is already exiting */ }
})
await mkdir(DIST_ROOT, { recursive: true })
server.listen(0, '127.0.0.1', () => {
  const address = server.address()
  const url = `http://127.0.0.1:${address.port}/dashboard.html`
  console.log(`项目部署管理大屏已启动：${url}`)
  if (process.argv.includes('--open') && process.platform === 'win32') spawn('cmd.exe', ['/c', 'start', '', url], { detached: true, stdio: 'ignore' }).unref()
})

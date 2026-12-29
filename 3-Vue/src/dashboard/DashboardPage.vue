<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { clearLogs, readLogs, readStatus, runAction, subscribeEvents, warmupService } from './dashboardApi'
import type { DashboardEvent, DashboardLogSnapshot, DashboardService } from './dashboardApi'
import { emptyModuleLog, reduceModuleLog } from './dashboardState'
import type { ModuleLogState } from './dashboardState'

const services = ref<DashboardService[]>([])
const selectedId = ref('')
const logs = ref(new Map<string, ModuleLogState>())
const lastSeq = ref(new Map<string, number>())
const pendingActions = ref(new Map<string, string>())
const actionErrors = ref(new Map<string, string>())
const statusError = ref('')
const logError = ref('')
const autoScroll = ref(true)
const logQuery = ref('')
const logStream = ref<'all' | 'stdout' | 'stderr'>('all')
const logView = ref<HTMLElement | null>(null)
const logLimit = ref(500)
let unsubscribe: (() => void) | undefined
let statusPollTimer: number | undefined
let logPollTimer: number | undefined
let refreshInFlight: Promise<void> | undefined
let logPollInFlight = false
let watchingLogs = false
let connectedModule: string | undefined
let streamLive = false
let scrollFrame = 0
let eventFrame = 0
const queuedEvents: DashboardEvent[] = []
const timeFormatter = new Intl.DateTimeFormat(undefined, {
  hour12: false, hour: '2-digit', minute: '2-digit', second: '2-digit',
})

const selected = computed(() => services.value.find(service => service.id === selectedId.value) ?? services.value[0])
const pendingLabel = computed(() => {
  const service = selected.value
  return service?.actions.find(item => item.id === pendingActions.value.get(service.id))?.label
})
const selectedLog = computed(() => logs.value.get(selected.value?.id ?? '') ?? emptyModuleLog())
const runningCount = computed(() => services.value.filter(service => service.status === 'running' || logs.value.get(service.id)?.running).length)
const availableCount = computed(() => services.value.filter(service => service.available).length)
const visibleEntries = computed(() => {
  const query = logQuery.value.trim().toLowerCase()
  if (!query && logStream.value === 'all') return selectedLog.value.entries
  return selectedLog.value.entries.filter(entry => {
    const matchesStream = logStream.value === 'all' || entry.stream === logStream.value
    const matchesQuery = !query || entry.text.toLowerCase().includes(query)
    return matchesStream && matchesQuery
  })
})
const renderedEntries = computed(() => visibleEntries.value.slice(-logLimit.value))

function tabLabel(service: DashboardService) {
  const labels: Record<string, string> = { stm32: 'STM32', can: 'CAN', su03t: '\u8bed\u97f3\u677f', android: '\u8f66\u673a', vue: 'Vue', twin: '\u5b6a\u751f' }
  return labels[service.id] ?? service.label
}
function statusText(service: DashboardService) {
  if (!service.available) return '待接入'
  return service.status === 'running' || logs.value.get(service.id)?.running ? '运行中' : '已停止'
}
function statusClass(service: DashboardService) { return !service.available ? 'pending' : statusText(service) === '运行中' ? 'running' : 'stopped' }
function artifactName(path: string) { return path.split(/[\\/]/).pop() ?? path }
function ensureLog(id: string) { if (!logs.value.has(id)) logs.value.set(id, emptyModuleLog()); return logs.value.get(id)! }
function logStatusText() {
  if (selectedLog.value.action) return `正在执行 ${selectedLog.value.action}…`
  if (selectedLog.value.status === 'success') return `完成 · 退出码 ${selectedLog.value.exitCode ?? 0}`
  if (selectedLog.value.status === 'failed') return `失败 · 退出码 ${selectedLog.value.exitCode ?? -1}`
  return '等待操作'
}
function formatTime(timestamp: number) {
  const date = new Date(timestamp)
  return Number.isNaN(date.getTime()) ? '--:--:--' : timeFormatter.format(date)
}
function linkifyLogText(text: string) {
  const parts: Array<{ text: string; url?: string }> = []
  const pattern = /(https?|file):\/\/[^\s<>"']+/gi
  let cursor = 0
  let match: RegExpExecArray | null
  while ((match = pattern.exec(text)) !== null) {
    let url = match[0]
    const trailing = url.match(/[),.;:!?}\]]+$/)?.[0] ?? ''
    if (trailing) url = url.slice(0, -trailing.length)
    if (match.index > cursor) parts.push({ text: text.slice(cursor, match.index) })
    parts.push({ text: url, url })
    if (trailing) parts.push({ text: trailing })
    cursor = match.index + match[0].length
  }
  if (cursor < text.length) parts.push({ text: text.slice(cursor) })
  return parts.length ? parts : [{ text }]
}
function applyEvent(event: DashboardEvent) {
  const previous = lastSeq.value.get(event.service) ?? 0
  if (event.seq !== undefined && event.seq <= previous) return
  if (event.seq !== undefined) lastSeq.value.set(event.service, event.seq)
  logs.value.set(event.service, reduceModuleLog(ensureLog(event.service), event))
  if (event.type === 'end') {
    if (pendingActions.value.get(event.service) === event.action) pendingActions.value.delete(event.service)
    if (event.exitCode === 0) actionErrors.value.delete(event.service)
    else actionErrors.value.set(event.service, `动作失败（退出码 ${event.exitCode ?? -1}）`)
    if (streamLive) {
      if (event.exitCode === 0 && /^(build|flash)/.test(event.action ?? '')) void refreshArtifacts()
      void refresh()
    }
  }
  if (!scrollFrame && autoScroll.value) {
    scrollFrame = window.requestAnimationFrame(() => {
      scrollFrame = 0
      void scrollLog()
    })
  }
}
function flushEvents() {
  if (eventFrame) window.cancelAnimationFrame(eventFrame)
  eventFrame = 0
  for (const event of queuedEvents.splice(0)) applyEvent(event)
}
function receiveEvent(event: DashboardEvent) {
  queuedEvents.push(event)
  if (event.type !== 'line' || document.hidden) flushEvents()
  else if (!eventFrame) eventFrame = window.requestAnimationFrame(flushEvents)
}
async function refresh() {
  if (refreshInFlight) return refreshInFlight
  refreshInFlight = (async () => {
    try {
      const snapshot = await readStatus()
      const previous = new Map(services.value.map(service => [service.id, service.artifacts]))
      services.value = snapshot.services.map(service => ({
        ...service, artifacts: service.artifacts ?? previous.get(service.id) ?? [],
      }))
      statusError.value = ''
      if (!services.value.some(item => item.id === selectedId.value) && services.value[0]) {
        selectedId.value = services.value[0].id
        window.localStorage.setItem('smartmine-dashboard-selected-module', selectedId.value)
      }
    } catch (cause) { statusError.value = cause instanceof Error ? cause.message : '无法连接本地启动器。' }
    finally { refreshInFlight = undefined }
  })()
  return refreshInFlight
}
async function refreshArtifacts() {
  try {
    const { services: snapshot } = await readStatus(true)
    for (const service of services.value) {
      service.artifacts = snapshot.find(item => item.id === service.id)?.artifacts ?? []
    }
  } catch { /* Status and actions do not depend on artifact metadata. */ }
}

function applySnapshot(snapshot: DashboardLogSnapshot) {
  const log = ensureLog(snapshot.service)
  log.running = snapshot.running
  log.action = snapshot.action
  if (snapshot.action && !pendingActions.value.has(snapshot.service)) pendingActions.value.set(snapshot.service, snapshot.action)
}

function connectEvents() {
  const serviceId = selected.value?.id
  if (!watchingLogs || !serviceId || connectedModule === serviceId) return
  unsubscribe?.()
  flushEvents()
  streamLive = false
  connectedModule = serviceId
  unsubscribe = subscribeEvents(serviceId, lastSeq.value.get(serviceId) ?? 0, receiveEvent, snapshot => {
    if (connectedModule !== serviceId) return
    flushEvents()
    streamLive = true
    applySnapshot(snapshot)
    logError.value = ''
    void scrollLog()
  }, () => {
    if (connectedModule !== serviceId) return
    flushEvents()
    streamLive = false
    void pollSelectedLogs()
  })
}
async function pollSelectedLogs() {
  if (logPollInFlight || streamLive) return
  const service = selected.value
  if (!service) return
  logPollInFlight = true
  try {
    const result = await readLogs(service.id, lastSeq.value.get(service.id))
    for (const event of result.events) applyEvent(event)
    if (selected.value?.id === service.id && !streamLive) {
      applySnapshot(result)
      logError.value = ''
    }
  } catch (cause) {
    logError.value = cause instanceof Error ? cause.message : '无法读取日志。'
  } finally {
    logPollInFlight = false
  }
}
function selectService(service: DashboardService) {
  if (selectedId.value === service.id) return
  selectedId.value = service.id
  window.localStorage.setItem('smartmine-dashboard-selected-module', service.id)
  logQuery.value = ''
  logStream.value = 'all'
  logLimit.value = 500
}
function actionDisabled(service: DashboardService, actionId: string) {
  if (!service.available) return true
  const pending = pendingActions.value.get(service.id)
  if (!pending) return false
  if (actionId === 'stop') return pending !== 'start' && pending !== 'restart'
  if (actionId === 'stop-logcat') return pending !== 'debug-logcat'
  return true
}
async function action(service: DashboardService, actionId: string) {
  if (actionDisabled(service, actionId)) return
  let firmwareSha256: string | undefined
  if (service.id === 'stm32' && actionId === 'flash') {
    const firmware = service.artifacts.find(item => artifactName(item.path) === 'mining_truck.hex')
    if (!firmware) {
      actionErrors.value.set(service.id, '找不到固件产物，请先构建固件。')
      return
    }
    if (!window.confirm(`将通过 ST-Link 写入并复位 STM32。\n\n固件文件\n${firmware.path}\n\nSHA-256\n${firmware.sha256}`)) return
    firmwareSha256 = firmware.sha256
  }
  const previous = pendingActions.value.get(service.id)
  const label = service.actions.find(item => item.id === actionId)?.label ?? actionId
  pendingActions.value.set(service.id, actionId)
  actionErrors.value.delete(service.id)
  try {
    connectEvents()
    const result = await runAction(service.id, actionId, firmwareSha256)
    if (result.already_running && pendingActions.value.get(service.id) === actionId) pendingActions.value.delete(service.id)
    void pollSelectedLogs()
  }
  catch (cause) {
    if (pendingActions.value.get(service.id) === actionId) {
      if (previous && ensureLog(service.id).action === previous) pendingActions.value.set(service.id, previous)
      else pendingActions.value.delete(service.id)
    }
    actionErrors.value.set(service.id, `${label}失败：${cause instanceof Error ? cause.message : String(cause)}`)
    void pollSelectedLogs()
  }
}
async function clearSelectedLogs() {
  if (!selected.value) return
  try { await clearLogs(selected.value.id); void pollSelectedLogs(); logError.value = '' }
  catch (cause) { logError.value = cause instanceof Error ? cause.message : '无法清空日志。' }
}
async function copySelectedLogs() {
  const content = selectedLog.value.entries.map(entry => '[' + formatTime(entry.at) + '] ' + entry.stream.toUpperCase() + ' ' + entry.text).join('\n')
  if (!content) return
  try {
    await navigator.clipboard.writeText(content)
  } catch { logError.value = 'Clipboard access failed. Select the log text manually.' }
}
async function scrollLog() { await nextTick(); if (autoScroll.value && logView.value) logView.value.scrollTop = logView.value.scrollHeight }
function buttonHint(service: DashboardService, actionId: string) {
  if (service.id === 'stm32' && actionId === 'flash') return '通过 ST-Link 写入已构建的固件，校验后复位主板。'
  return `执行${service.label}的“${service.actions.find(item => item.id === actionId)?.label ?? actionId}”操作，输出直接来自对应脚本。`
}
function openService(service: DashboardService) { if (service.port) window.open(`http://127.0.0.1:${service.port}/`, '_blank', 'noopener') }

watch(() => selected.value?.id, () => {
  if (watchingLogs && selected.value) {
    connectEvents()
    void warmupService(selected.value.id).catch(() => {})
  }
})
onMounted(() => {
  const rememberedId = window.localStorage.getItem('smartmine-dashboard-selected-module')
  if (rememberedId) selectedId.value = rememberedId
  watchingLogs = true
  void refresh().then(() => { if (watchingLogs) void refreshArtifacts() })
  statusPollTimer = window.setInterval(() => { void refresh() }, 1500)
  logPollTimer = window.setInterval(() => { void pollSelectedLogs() }, 2000)
})
onUnmounted(() => {
  watchingLogs = false
  unsubscribe?.()
  if (eventFrame) window.cancelAnimationFrame(eventFrame)
  if (scrollFrame) window.cancelAnimationFrame(scrollFrame)
  if (statusPollTimer) window.clearInterval(statusPollTimer)
  if (logPollTimer) window.clearInterval(logPollTimer)
})
</script>

<template>
  <main class="dashboard-shell">
    <header class="dashboard-header">
      <div class="title-block">
        <p class="eyebrow">SMARTMINE DEPLOYMENT CONSOLE</p>
        <h1>项目部署管理</h1>
        <p class="subtitle">选择一个模块，查看状态、运行脚本和实时日志。</p>
      </div>
      <div class="summary" aria-label="本地运行摘要">
        <span><strong>{{ runningCount }}</strong><small>运行中</small></span>
        <span><strong>{{ availableCount }}</strong><small>已接入</small></span>
        <span><strong>{{ services.length }}</strong><small>模块</small></span>
      </div>
    </header>
    <nav class="module-tabs" aria-label="部署模块">
      <button v-for="service in services" :key="service.id" type="button" class="module-tab" :class="{ active: selected?.id === service.id }" :aria-current="selected?.id === service.id ? 'page' : undefined" @click="selectService(service)">
        <span class="tab-dot" :class="statusClass(service)"></span><span>{{ tabLabel(service) }}</span><em>{{ statusText(service) }}</em>
      </button>
    </nav>
    <section v-if="selected" class="module-workspace" :aria-label="selected.label + '模块'">
      <article class="module-panel">
        <div class="module-heading">
          <div><p class="category">{{ selected.category }}</p><h2>{{ selected.label }}</h2></div>
          <span class="status-pill" :class="statusClass(selected)">{{ statusText(selected) }}</span>
        </div>
        <div class="module-facts">
          <div><span>模式</span><strong>{{ selected.mode_label }}</strong></div>
          <div><span>来源</span><strong>{{ selected.source_label }}</strong></div>
          <div v-if="selected.port"><span>端口</span><strong>{{ selected.port }}</strong></div>
          <div v-if="selected.pid"><span>PID</span><strong>{{ selected.pid }}</strong></div>
          <div v-if="!selected.available" class="fact-wide"><span>接入状态</span><strong>{{ selected.availability_reason }}</strong></div>
        </div>
        <div class="verification-note"><span>当前能证明到</span><strong>{{ selected.verification_label }}</strong></div>
        <div class="module-actions" @click.stop>
          <button v-for="item in selected.actions" :key="item.id" type="button" :title="buttonHint(selected, item.id)" :disabled="actionDisabled(selected, item.id)" @click="action(selected, item.id)">{{ item.label }}</button>
          <button v-if="selected.port" type="button" class="quiet" :disabled="!selected.available" @click="openService(selected)">打开页面</button>
        </div>
        <p v-if="pendingLabel" class="action-message pending-action" role="status">正在执行 {{ pendingLabel }}…</p>
        <p v-if="actionErrors.has(selected.id)" class="action-message action-error" role="alert">{{ actionErrors.get(selected.id) }}</p>
        <p v-else-if="selected.last_error" class="action-message action-error" role="alert">上次操作失败：{{ selected.last_error }}</p>
        <div class="artifact-section">
          <div class="section-label"><span>最近产物</span><span>{{ selected.artifacts.length }} 个</span></div>
          <div v-if="selected.artifacts.length" class="artifact-list">
            <div v-for="artifact in selected.artifacts" :key="artifact.path" class="artifact-row" :title="artifact.path">
              <span>{{ artifactName(artifact.path) }}</span><small>{{ artifact.size }} bytes · {{ artifact.sha256.slice(0, 12) }}</small>
            </div>
          </div>
          <p v-else class="muted">暂无产物记录</p>
        </div>
      </article>
      <section class="log-panel" aria-labelledby="log-title">
        <header class="log-header">
          <div><div class="log-title-row"><p class="category">LIVE OUTPUT</p><span class="entry-count">{{ visibleEntries.length }}/{{ selectedLog.entries.length }} 行</span></div><h2 id="log-title">{{ selected.label }}日志</h2></div>
          <div class="log-status-block"><span class="log-status" :class="selectedLog.status">{{ logStatusText() }}</span><small v-if="selectedLog.action">动作：{{ selectedLog.action }}</small></div>
        </header>
        <div class="log-toolbar">
          <label class="search-box"><span aria-hidden="true">⌕</span><input v-model="logQuery" type="search" placeholder="搜索日志内容" aria-label="搜索日志" /></label>
          <div class="stream-filter" role="group" aria-label="日志流筛选">
            <button type="button" :class="{ active: logStream === 'all' }" @click="logStream = 'all'">全部</button>
            <button type="button" :class="{ active: logStream === 'stdout' }" @click="logStream = 'stdout'">stdout</button>
            <button type="button" :class="{ active: logStream === 'stderr' }" @click="logStream = 'stderr'">stderr</button>
          </div>
          <label class="auto-scroll"><input v-model="autoScroll" type="checkbox" /> 自动跟随</label>
          <button v-if="visibleEntries.length > logLimit" type="button" class="quiet" @click="autoScroll = false; logLimit += 500">更早日志</button>
          <button type="button" class="quiet" @click="autoScroll = true; scrollLog()">到底部</button>
          <button type="button" class="quiet" @click="copySelectedLogs">复制</button>
          <button type="button" class="quiet danger-button" @click="clearSelectedLogs">清空</button>
        </div>
        <div ref="logView" class="log-view" role="log" aria-live="polite">
          <p v-for="entry in renderedEntries" :key="entry.id" class="log-line" :class="entry.stream" v-memo="[entry]">
            <time>{{ formatTime(entry.at) }}</time><span class="stream-label">{{ entry.stream }}</span><span class="log-text"><template v-for="(part, partIndex) in linkifyLogText(entry.text)" :key="partIndex"><a v-if="part.url" class="log-link" :href="part.url" target="_blank" rel="noopener noreferrer">{{ part.text }}</a><span v-else>{{ part.text }}</span></template></span>
          </p>
          <p v-if="!visibleEntries.length" class="empty-log">暂无匹配日志。运行模块后，脚本的 stdout 和 stderr 会实时显示在这里。</p>
        </div>
        <footer class="log-footer"><span role="status">{{ statusError || logError || '日志来自本地启动器' }}</span><span v-if="selectedLog.running" class="live-indicator"><i></i>实时接收中</span></footer>
      </section>
    </section>
  </main>
</template>

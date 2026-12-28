<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { clearLogs, readLogs, readStatus, runAction, subscribeEvents } from './dashboardApi'
import type { DashboardEvent, DashboardService } from './dashboardApi'
import { emptyModuleLog, reduceEvents, reduceModuleLog } from './dashboardState'
import type { ModuleLogState } from './dashboardState'

const services = ref<DashboardService[]>([])
const selectedId = ref('vue')
const logs = ref(new Map<string, ModuleLogState>())
const lastSeq = ref(new Map<string, number>())
const pendingActions = ref(new Map<string, string>())
const actionErrors = ref(new Map<string, string>())
const statusError = ref('')
const logError = ref('')
const notice = ref('')
const autoScroll = ref(true)
const logQuery = ref('')
const logView = ref<HTMLElement | null>(null)
let unsubscribe: (() => void) | undefined
let reconnectTimer: number | undefined

const selected = computed(() => services.value.find(service => service.id === selectedId.value) ?? services.value[0])
const selectedLog = computed(() => logs.value.get(selected.value?.id ?? '') ?? emptyModuleLog())
const runningCount = computed(() => services.value.filter(service => service.status === 'running' || logs.value.get(service.id)?.running).length)
const availableCount = computed(() => services.value.filter(service => service.available).length)
const visibleEntries = computed(() => {
  const query = logQuery.value.trim().toLowerCase()
  return query ? selectedLog.value.entries.filter(entry => entry.text.toLowerCase().includes(query)) : selectedLog.value.entries
})

function statusText(service: DashboardService) {
  if (!service.available) return '待接入'
  return service.status === 'running' || logs.value.get(service.id)?.running ? '运行中' : '已停止'
}
function statusClass(service: DashboardService) { return !service.available ? 'pending' : statusText(service) === '运行中' ? 'running' : 'stopped' }
function artifactName(path: string) { return path.split(/[\\/]/).pop() ?? path }
function ensureLog(id: string) { if (!logs.value.has(id)) logs.value.set(id, emptyModuleLog()); return logs.value.get(id)! }
function logStatusText() {
  if (selectedLog.value.running) return `正在执行${selectedLog.value.action ?? '动作'}…`
  if (selectedLog.value.status === 'success') return `完成 · 退出码 ${selectedLog.value.exitCode ?? 0}`
  if (selectedLog.value.status === 'failed') return `失败 · 退出码 ${selectedLog.value.exitCode ?? -1}`
  return '等待操作'
}
function applyEvent(event: DashboardEvent) {
  const previous = lastSeq.value.get(event.service) ?? 0
  if (event.seq !== undefined && event.seq <= previous) return
  if (event.seq !== undefined) lastSeq.value.set(event.service, event.seq)
  logs.value.set(event.service, reduceModuleLog(ensureLog(event.service), event))
  if (event.type === 'end') {
    pendingActions.value.delete(event.service)
    if (event.exitCode === 0) notice.value = `${services.value.find(item => item.id === event.service)?.label ?? event.service}已完成`
    else actionErrors.value.set(event.service, `动作失败（退出码 ${event.exitCode ?? -1}）`)
    void refresh()
  }
  void scrollLog()
}
async function refresh() {
  try {
    const snapshot = await readStatus()
    services.value = snapshot.services
    statusError.value = ''
    if (!services.value.some(item => item.id === selectedId.value) && services.value[0]) selectedId.value = services.value[0].id
  } catch (cause) { statusError.value = cause instanceof Error ? cause.message : '无法连接本地启动器。' }
}
function connectEvents(after = 0) {
  unsubscribe?.()
  if (!selected.value) return
  const serviceId = selected.value.id
  unsubscribe = subscribeEvents(selected.value.id, after, applyEvent, () => {
    unsubscribe?.()
    pendingActions.value.delete(serviceId)
    actionErrors.value.set(serviceId, '日志连接已断开，按钮已恢复。')
    reconnectTimer = window.setTimeout(() => {
      const latest = lastSeq.value.get(serviceId) ?? 0
      if (selected.value?.id === serviceId) connectEvents(latest)
    }, 1000)
  })
}
async function loadService(service: DashboardService) {
  try {
    const result = await readLogs(service.id)
    logs.value.set(service.id, reduceEvents(result.events))
    const latest = result.latest_seq ?? result.events.at(-1)?.seq ?? 0
    lastSeq.value.set(service.id, latest)
    logError.value = ''
    connectEvents(latest)
    await scrollLog()
  } catch (cause) { logError.value = cause instanceof Error ? cause.message : '无法读取日志。' }
}
function selectService(service: DashboardService) { selectedId.value = service.id }
async function action(service: DashboardService, actionId: string) {
  if (pendingActions.value.has(service.id)) return
  const label = service.actions.find(item => item.id === actionId)?.label ?? actionId
  pendingActions.value.set(service.id, label)
  actionErrors.value.delete(service.id)
  notice.value = ''
  try { await runAction(service.id, actionId); await refresh(); await loadService(service) }
  catch (cause) { pendingActions.value.delete(service.id); actionErrors.value.set(service.id, `${label}失败：${cause instanceof Error ? cause.message : String(cause)}`) }
}
async function clearSelectedLogs() {
  if (!selected.value) return
  try { await clearLogs(selected.value.id); logs.value.set(selected.value.id, emptyModuleLog()); logError.value = '' }
  catch (cause) { logError.value = cause instanceof Error ? cause.message : '无法清空日志。' }
}
async function scrollLog() { await nextTick(); if (autoScroll.value && logView.value) logView.value.scrollTop = logView.value.scrollHeight }
function buttonHint(service: DashboardService, actionId: string) { return `执行${service.label}的“${service.actions.find(item => item.id === actionId)?.label ?? actionId}”操作，输出直接来自对应脚本。` }
function openService(service: DashboardService) { if (service.port) window.open(`http://127.0.0.1:${service.port}/`, '_blank', 'noopener') }

watch(selectedId, () => { if (selected.value) void loadService(selected.value) })
onMounted(async () => { await refresh(); if (selected.value) await loadService(selected.value) })
onUnmounted(() => { unsubscribe?.(); if (reconnectTimer) window.clearTimeout(reconnectTimer) })
</script>

<template>
  <main class="dashboard-shell">
    <header class="dashboard-header">
      <div><p class="eyebrow">SMARTMINE DEPLOYMENT CONSOLE</p><h1>项目部署管理大屏</h1><p class="subtitle">网页只负责展示和触发已有脚本；脚本的 stdout、stderr、退出码和设备回读直接显示。</p></div>
      <div class="summary" aria-label="本地运行摘要"><span><strong>{{ runningCount }}</strong> 运行中</span><span><strong>{{ availableCount }}</strong> 已接入</span><span><strong>{{ services.length }}</strong> 模块</span></div>
    </header>
    <p v-if="statusError" class="banner error" role="alert">状态刷新失败：{{ statusError }}</p>
    <p v-if="logError" class="banner error" role="alert">日志操作失败：{{ logError }}</p>
    <p v-if="notice" class="banner notice" role="status">{{ notice }}</p>
    <section class="service-grid" aria-label="模块状态">
      <article v-for="service in services" :key="service.id" class="service-card" :class="{ selected: selected?.id === service.id }" @click="selectService(service)">
        <div class="card-heading"><div><p class="category">{{ service.category }}</p><h2>{{ service.label }}</h2></div><span class="status-pill" :class="statusClass(service)">{{ statusText(service) }}</span></div>
        <div class="service-mode" :class="`mode-${service.mode}`"><strong>{{ service.mode_label }}</strong><span>{{ service.source_label }}</span></div>
        <p class="service-detail"><span v-if="service.port">端口 {{ service.port }}</span><span v-if="service.pid">PID {{ service.pid }}</span><span v-if="!service.available">{{ service.availability_reason }}</span><span>能证明到：{{ service.verification_label }}</span><span v-if="pendingActions.has(service.id)" role="status">正在{{ pendingActions.get(service.id) }}…</span><span v-if="actionErrors.has(service.id)" class="action-error" role="alert">{{ actionErrors.get(service.id) }}</span><span v-else-if="service.last_error" class="action-error" role="alert">上次操作失败：{{ service.last_error }}</span></p>
        <div v-if="service.artifacts.length" class="service-artifacts">
          <div v-for="artifact in service.artifacts" :key="artifact.path" class="artifact-row" :title="artifact.path">
            {{ artifactName(artifact.path) }} · {{ artifact.size }} bytes · {{ artifact.sha256.slice(0, 12) }}
          </div>
        </div>
        <div class="card-actions" @click.stop><button v-for="item in service.actions" :key="item.id" type="button" class="quiet" :title="buttonHint(service, item.id)" :disabled="pendingActions.has(service.id) || !service.available" @click="action(service, item.id)">{{ item.label }}</button><button v-if="service.port" type="button" class="quiet open-button" :disabled="!service.available" @click="openService(service)">打开</button></div>
      </article>
    </section>
    <section class="log-panel" aria-labelledby="log-title">
      <header class="log-header"><div><p class="category">LIVE OUTPUT · {{ selectedLog.status.toUpperCase() }}</p><h2 id="log-title">{{ selected?.label ?? '选择模块' }} 日志</h2></div><div class="log-status" :class="selectedLog.status">{{ logStatusText() }}</div></header>
      <div class="log-toolbar"><input v-model="logQuery" type="search" placeholder="筛选当前模块日志" aria-label="筛选日志" /><label><input v-model="autoScroll" type="checkbox" /> 自动滚动到底部</label><button type="button" class="quiet" @click="scrollLog">滚动到底部</button><button type="button" class="quiet" @click="clearSelectedLogs">清空日志</button></div>
      <div ref="logView" class="log-view" role="log" aria-live="polite"><p v-for="(entry, index) in visibleEntries" :key="`${entry.at}-${index}`" class="log-line" :class="entry.stream"><span class="stream-label">{{ entry.stream }}</span><span>{{ entry.text }}</span></p><p v-if="!visibleEntries.length" class="empty-log">暂无日志。选择模块后，脚本的实时 stdout/stderr 会显示在这里；刷新页面会重新连接当前启动器。</p></div>
    </section>
  </main>
</template>

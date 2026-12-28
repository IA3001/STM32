<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { readLogs, readStatus, runAction } from './dashboardApi'
import type { DashboardService } from './dashboardApi'

const services = ref<DashboardService[]>([])
const selectedId = ref('vue')
const lines = ref<string[]>([])
const logPath = ref('')
const statusError = ref('')
const logError = ref('')
const notice = ref('')
const pendingActions = ref(new Map<string, string>())
const actionErrors = ref(new Map<string, string>())
let refreshTimer: number | undefined

const selected = computed(() => services.value.find(service => service.id === selectedId.value) ?? services.value[0])
const runningCount = computed(() => services.value.filter(service => service.status === 'running').length)
const availableCount = computed(() => services.value.filter(service => service.available).length)

function statusText(service: DashboardService) {
  if (!service.available) return '待接入'
  return service.status === 'running' ? '运行中' : '已停止'
}

function statusClass(service: DashboardService) {
  if (!service.available) return 'pending'
  return service.status === 'running' ? 'running' : 'stopped'
}

function artifactName(path: string) {
  return path.split(/[\\/]/).pop() ?? path
}

function buttonHint(service: DashboardService, actionId: string) {
  switch (actionId) {
    case 'start':
      return service.id === 'can'
        ? '按台架的 config.local.toml 启动 CAN 模拟器。未配置时使用虚拟设备。'
        : `启动${service.label}。`
    case 'stop':
      return `停止${service.label}。`
    case 'host-test':
      return '运行 STM32 宿主机测试，不连接真实设备。'
    case 'build':
      return '构建 STM32 普通固件，生成 ELF、HEX 和 MAP 文件。'
    case 'build-silent':
      return '构建仅用于抓包或诊断的 STM32 静默 CAN 固件。'
    case 'flash-whatif':
      return '检查烧录命令和参数，不会实际烧录设备。'
    case 'restart':
      return '重新读取台架配置后重启 CAN 模拟器。用于切换虚拟设备和真实设备。'
    case 'build-debug':
      return service.id === 'android'
        ? '调用 Android Gradle wrapper 构建 Debug APK，不连接平板。'
        : '构建 SU-03T Debug 固件，生成语音板升级文件。'
    case 'debug-logcat':
      return '持续监听唯一已连接 Android 设备的 adb logcat，并把输出写入日志面板。'
    case 'stop-app':
      return '通过 adb 停止已连接 Android 设备上的车机应用。'
    case 'stop-logcat':
      return '停止管理大屏后台运行的 adb logcat 监听进程。'
    default: {
      const label = service.actions.find(item => item.id === actionId)?.label ?? actionId
      return `执行${service.label}的“${label}”操作。`
    }
  }
}

async function refresh() {
  try {
    const snapshot = await readStatus()
    services.value = snapshot.services
    statusError.value = ''
    const firstService = snapshot.services[0]
    if (!selected.value && firstService) selectedId.value = firstService.id
  } catch (cause) {
    statusError.value = cause instanceof Error ? cause.message : '无法连接本地编排服务。'
  }
}

async function selectService(service: DashboardService) {
  selectedId.value = service.id
  try {
    const result = await readLogs(service.id)
    lines.value = result.lines
    logPath.value = result.path
    logError.value = ''
  } catch (cause) {
    logError.value = cause instanceof Error ? cause.message : '无法读取日志。'
  }
}

async function action(service: DashboardService, next: string) {
  const supported = service.capabilities.includes(next) || service.actions.some(item => item.id === next)
  if (!supported || pendingActions.value.has(service.id)) return
  const label = next === 'start'
    ? '启动'
    : next === 'stop'
      ? '停止'
      : service.actions.find(item => item.id === next)?.label ?? next
  pendingActions.value.set(service.id, label)
  actionErrors.value.delete(service.id)
  notice.value = ''
  try {
    await runAction(service.id, next)
    notice.value = `${service.label}已${label}`
    await refresh()
    if (selected.value) await selectService(selected.value)
  } catch (cause) {
    const message = cause instanceof Error ? `（${cause.message}）` : ''
    actionErrors.value.set(service.id, `${label}失败${message}`)
  } finally {
    pendingActions.value.delete(service.id)
  }
}

function openService(service: DashboardService) {
  if (service.port) window.open(`http://127.0.0.1:${service.port}/`, '_blank', 'noopener')
}

onMounted(async () => {
  await refresh()
  refreshTimer = window.setInterval(refresh, 2000)
  if (selected.value) await selectService(selected.value)
})

onUnmounted(() => {
  if (refreshTimer) window.clearInterval(refreshTimer)
})
</script>

<template>
  <main class="dashboard-shell">
    <header class="dashboard-header">
      <div>
        <p class="eyebrow">SMARTMINE LOCAL CONTROL</p>
        <h1>一键启动管理大屏</h1>
        <p class="subtitle">统一观测本地构建、服务、模拟器和设备入口</p>
      </div>
      <div class="summary" aria-label="本地运行摘要">
        <span><strong>{{ runningCount }}</strong> 运行中</span>
        <span><strong>{{ availableCount }}</strong> 已接入</span>
        <span><strong>{{ services.length }}</strong> 模块</span>
      </div>
    </header>

    <p v-if="statusError" class="banner error" role="alert">状态刷新失败：{{ statusError }}</p>
    <p v-if="logError" class="banner error" role="alert">日志读取失败：{{ logError }}</p>
    <p v-if="notice" class="banner notice" role="status">{{ notice }}</p>

    <section class="service-grid" aria-label="模块状态">
      <article
        v-for="service in services"
        :key="service.id"
        class="service-card"
        :class="{ selected: selected?.id === service.id }"
        @click="selectService(service)"
      >
        <div class="card-heading">
          <div>
            <p class="category">{{ service.category }}</p>
            <h2>{{ service.label }}</h2>
          </div>
          <span class="status-pill" :class="statusClass(service)">{{ statusText(service) }}</span>
        </div>
        <div class="service-mode" :class="`mode-${service.mode}`">
          <strong>{{ service.mode_label }}</strong>
          <span>{{ service.source_label }}</span>
        </div>
        <p class="service-detail">
          <span v-if="service.port">端口 {{ service.port }}</span>
          <span v-if="service.pid">PID {{ service.pid }}</span>
          <span v-if="!service.available">{{ service.availability_reason }}</span>
          <span>能证明到：{{ service.verification_label }}</span>
          <span v-if="pendingActions.has(service.id)" role="status">正在{{ pendingActions.get(service.id) }}…</span>
          <span v-if="actionErrors.has(service.id)" class="action-error" role="alert">{{ actionErrors.get(service.id) }}</span>
          <span v-else-if="service.last_error" class="action-error" role="alert">上次操作失败：{{ service.last_error }}</span>
        </p>
        <div v-if="service.artifacts.length" class="service-artifacts">
          <div
            v-for="artifact in service.artifacts"
            :key="artifact.path"
            class="artifact-row"
            :title="artifact.path"
          >
            {{ artifactName(artifact.path) }} · {{ artifact.size }} bytes · {{ artifact.sha256.slice(0, 12) }}
          </div>
        </div>
        <div class="card-actions" @click.stop>
          <button
            type="button"
            :title="buttonHint(service, 'start')"
            :aria-label="buttonHint(service, 'start')"
            :disabled="pendingActions.has(service.id) || !service.capabilities.includes('start') || service.status === 'running'"
            @click="action(service, 'start')"
          >启动</button>
          <button
            type="button"
            :title="buttonHint(service, 'stop')"
            :aria-label="buttonHint(service, 'stop')"
            :disabled="pendingActions.has(service.id) || !service.capabilities.includes('stop') || service.status !== 'running'"
            @click="action(service, 'stop')"
          >停止</button>
          <button
            v-for="item in service.actions"
            :key="item.id"
            type="button"
            class="quiet"
            :title="buttonHint(service, item.id)"
            :aria-label="buttonHint(service, item.id)"
            :disabled="pendingActions.has(service.id)"
            @click="action(service, item.id)"
          >{{ item.label }}</button>
          <button
            v-if="service.port"
            type="button"
            class="quiet open-button"
            :title="`打开${service.label}的本地页面（端口 ${service.port}）。`"
            :aria-label="`打开${service.label}的本地页面（端口 ${service.port}）。`"
            @click="openService(service)"
          >打开</button>
        </div>
      </article>
    </section>

    <section class="log-panel" aria-labelledby="log-title">
      <header class="log-header">
        <div>
          <p class="category">LIVE OUTPUT</p>
          <h2 id="log-title">{{ selected?.label ?? '选择模块' }} 日志</h2>
        </div>
        <code v-if="logPath">{{ logPath }}</code>
      </header>
      <pre v-if="lines.length" class="log-view">{{ lines.join('\n') }}</pre>
      <p v-else class="empty-log">暂无日志。选择一个模块后，启动或刷新即可查看本机输出。</p>
    </section>
  </main>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, shallowRef, useTemplateRef } from 'vue'
import type { SimulationStatus } from './simulation'
import { mountViewport, type WorldView } from './viewport'
import type { GeofenceEventRequest, TimelineEntry } from '../contracts'
import DispatchPanel from '../dispatch/DispatchPanel.vue'
import FieldDrivePanel from './FieldDrivePanel.vue'
import { createTwinApi, TwinApiError } from '../dispatch/api'
import { initialDispatchState, offlineTrucks, timelineFromAlert } from '../dispatch/model'
import { createTwinSession } from '../dispatch/session'
import { zoneById, zonesAt } from './geofence'
import type { SceneStatus } from './fleetScene'
import './world.css'

const views = [
  { id: 'overview', label: '全局视角' },
  { id: 'follow', label: '跟随视角' },
  { id: 'cabin', label: '驾驶舱镜头' },
  { id: 'road', label: '前方道路镜头' },
] as const
const modeLabels = { observe: '观察中', walk: '步行中', drive: '驾驶中' }
const interactionHints = {
  approach: '走到矿卡左侧的黄色圆环。',
  board: '可以上车，按 E 或点击「上车」。',
  stop: '松开油门或按空格，停车后可以下车。',
  blocked: '左侧出口被挡住，请将车移到空地。',
  exit: '可以下车，按 E 或点击「下车」。',
}

const fieldDriveEnabled = import.meta.env.VITE_DRIVE_HANDOFF === 'true'
const configuredCanUrl = import.meta.env.VITE_CAN_BENCH_URL?.trim()
const canBenchUrl = configuredCanUrl && /^https?:\/\//i.test(configuredCanUrl) && URL.canParse(configuredCanUrl)
  ? new URL(configuredCanUrl).href
  : undefined

const host = useTemplateRef('host')
const controlButton = useTemplateRef('controlButton')
const view = ref<WorldView>('overview')
const error = ref('')
const cruiseEnabled = ref(false)
const sceneStatus = ref<SceneStatus>({ zones: [], speedLimitPct: 100, cruising: false })
const status = ref<SimulationStatus>({ mode: 'observe', speedKmh: 0, interaction: 'approach' })
let viewport: ReturnType<typeof mountViewport> | undefined
const api = createTwinApi()
const dispatch = shallowRef({ ...initialDispatchState(), trucks: offlineTrucks(new Date().toISOString()) })
const zoneFeedback = ref('')
const unmappedAlert = ref(false)
let reportQueue = Promise.resolve()
let connectionEpoch = 0
const demo = computed(() => dispatch.value.trucks.find((truck) => truck.truck_id === 'DEMO-01'))
const connectionLabel = computed(() => {
  if (dispatch.value.connection === 'connecting') return '连接孪生服务'
  if (dispatch.value.connection === 'offline') return '离线仿真 · 本机样例'
  return dispatch.value.mode === 'mock' ? '在线 · 本机 Mock' : '在线 · Live'
})

function reportFence(event: GeofenceEventRequest) {
  const epoch = connectionEpoch
  if (dispatch.value.connection !== 'online' || !demo.value || dispatch.value.mode !== 'mock') return Promise.resolve()
  reportQueue = reportQueue.then(async () => {
    if (epoch !== connectionEpoch || dispatch.value.mode !== 'mock') return
    try {
      const reply = await api.reportGeofence('DEMO-01', event, { expectedMode: 'mock' })
      if (epoch !== connectionEpoch) return
      const outcomes = reply.commands.map((command) => {
        const limit = command.paras.speed_limit_pct
        const detail = limit == null ? '' : ` ${limit}%`
        return `${command.command_name}${detail} · ${command.status}${command.error_code ? ` · ${command.error_code}` : ''}`
      })
      zoneFeedback.value = `${event.event === 'enter' ? '进入' : '离开'} ${event.zone}${outcomes.length ? ` · ${outcomes.join(' / ')}` : ' · 已同步'}`
    } catch (cause) {
      if (epoch === connectionEpoch) {
        zoneFeedback.value = `围栏上报失败 · ${cause instanceof TwinApiError ? cause.message : String(cause)}`
      }
    }
  })
  return reportQueue
}

const session = createTwinSession({
  api,
  wsUrl: `${location.protocol === 'https:' ? 'wss:' : 'ws:'}//${location.host}/api/v1/ws`,
  createSocket: (url) => new WebSocket(url),
  onState(next) {
    const wasOnline = dispatch.value.connection === 'online' && !!demo.value
    const changedMode = dispatch.value.mode !== next.mode
    dispatch.value = next
    if (changedMode) connectionEpoch += 1
    if (next.connection === 'online' && next.mode === 'live') {
      viewport?.setActive(false)
      setCruise(false)
    }
    const online = next.connection === 'online' && !!demo.value
    if (wasOnline !== online) {
      connectionEpoch += 1
      reportQueue = Promise.resolve()
      if (!online) {
        setCruise(false)
        zoneFeedback.value = ''
      }
    }
    viewport?.setFleet(next.trucks, online)
    if (online && !wasOnline) {
      const position = viewport?.position()
      const remote = demo.value?.zones ?? []
      if (position) {
        const local = zonesAt(position.x, position.z)
        const at = new Date().toISOString()
        for (const zone of remote.filter((entry) => !local.includes(entry))) void reportFence({ zone, event: 'exit', position, at })
        for (const zone of local.filter((entry) => !remote.includes(entry))) void reportFence({ zone, event: 'enter', position, at })
      }
    }
  },
  onAlert: (alert) => viewport?.markAlert(timelineFromAlert(alert)),
})

function locateAlert(entry: TimelineEntry) {
  unmappedAlert.value = !viewport?.focusAlert(entry.event_id)
  if (!unmappedAlert.value) view.value = 'overview'
}

onMounted(() => {
  try {
    if (!host.value) return
    viewport = mountViewport(host.value, (next) => { status.value = next }, releaseControl,
      (next) => { sceneStatus.value = next }, reportFence)
    viewport.setFleet(dispatch.value.trucks, false)
  } catch (cause) {
    console.error('启动矿区场景失败', cause)
    error.value = '无法启动 3D 场景，请检查浏览器的 WebGL 2 支持与图形加速设置。'
  } finally {
    session.start()
  }
})

onUnmounted(() => {
  connectionEpoch += 1
  session.stop()
  viewport?.dispose()
})

function selectView(next: WorldView) {
  viewport?.setView(next)
  view.value = next
  if (status.value.mode !== 'observe') viewport?.focus()
}

function releaseControl() {
  viewport?.setActive(false)
  selectView('overview')
  controlButton.value?.focus({ preventScroll: true })
}

function toggleControl() {
  if (dispatch.value.connection === 'online' && dispatch.value.mode === 'live') return
  if (status.value.mode === 'observe') {
    viewport?.setActive(true)
    selectView('follow')
  } else {
    releaseControl()
  }
}

function setCruise(on: boolean) {
  const allowed = on && !(dispatch.value.connection === 'online' && dispatch.value.mode === 'live')
  cruiseEnabled.value = allowed
  viewport?.setCruise(allowed)
}

function interact() {
  viewport?.interact()
  viewport?.focus()
}
</script>

<template>
  <header class="topbar">
    <a class="brand" href="./" aria-label="智慧矿卡首页">
      <span class="brand-icon" aria-hidden="true">▦</span>
      智慧矿卡
    </a>
    <nav aria-label="项目模块">
      <a href="./" aria-current="page">矿区仿真</a>
      <a href="./north.html">北采区演练</a>
      <a href="./telemetry.html">实时车况</a>
      <a v-if="canBenchUrl" :href="canBenchUrl">CAN 测试工具</a>
    </nav>
  </header>

  <main class="world">
    <div class="world-heading">
      <h1>矿区调度大屏</h1>
      <span class="local-status"><span aria-hidden="true"></span>{{ connectionLabel }}</span>
    </div>

    <div class="world-layout">
      <section class="viewport" aria-label="场景视口">
        <div ref="host" class="viewport-canvas"></div>
        <p v-if="error" class="viewport-error" role="alert">{{ error }}</p>
        <div v-else class="viewport-hint">
          <template v-if="view === 'overview'">拖动旋转 · 滚轮缩放 · 右键平移</template>
          <template v-else-if="view === 'follow'">跟随 {{ status.mode === 'drive' ? 'DEMO-01' : '当前角色' }}</template>
          <template v-else>DEMO-01 · {{ view === 'cabin' ? '驾驶舱镜头' : '前方道路镜头' }}</template>
        </div>
        <div v-if="demo?.task?.status === 'SAFETY_HOLD' || demo?.telemetry.SafetyHold" class="viewport-alert" role="alert">DEMO-01 · SAFETY_HOLD</div>
      </section>
      <aside class="controls" aria-label="场景控制">
        <div class="vehicle">
          <div>
            <div class="vehicle-label">场景车辆</div>
            <p class="vehicle-id">DEMO-01</p>
          </div>
          <div class="vehicle-speed" aria-label="当前车速">
            <strong>{{ status.speedKmh }}</strong> <span>km/h</span>
          </div>
        </div>
        <FieldDrivePanel v-if="fieldDriveEnabled && dispatch.connection === 'online' && dispatch.mode === 'live' && demo?.online"
          :truck-id="demo.truck_id" />
        <section v-if="dispatch.mode !== 'live' || dispatch.connection !== 'online'" aria-labelledby="control-heading">
          <div class="control-heading">
            <h2 id="control-heading">人员与车辆</h2>
            <span role="status">{{ modeLabels[status.mode] }}</span>
          </div>
          <button ref="controlButton" type="button" class="take-control" :disabled="!!error" @click="toggleControl">
            {{ status.mode === 'observe' ? '接管作业员' : '退出接管' }}
          </button>
          <div v-if="status.mode !== 'observe'" class="interaction">
            <button
              type="button"
              :disabled="status.interaction !== 'board' && status.interaction !== 'exit'"
              aria-describedby="interaction-hint"
              @click="interact"
            >
              {{ status.mode === 'drive' ? '下车' : '上车' }}
            </button>
            <p id="interaction-hint">{{ interactionHints[status.interaction] }}</p>
          </div>
          <p id="world-keyboard" class="keyboard">
            <template v-if="status.mode === 'walk'">W A S D / 方向键移动 · E 上车 · Esc 退出接管</template>
            <template v-else-if="status.mode === 'drive'">W 前进 · S 倒车 · A / D 转向 · 空格刹车 · E 下车 · Esc 退出接管</template>
            <template v-else>接管后使用键盘在矿区步行或驾驶。</template>
          </p>
        </section>
        <section v-if="dispatch.mode !== 'live' || dispatch.connection !== 'online'" aria-labelledby="cruise-heading">
          <h2 id="cruise-heading">场景巡航与电子围栏</h2>
          <button type="button" :aria-pressed="cruiseEnabled" :disabled="!!error" @click="setCruise(!cruiseEnabled)">
            {{ cruiseEnabled ? '暂停场景巡航' : '启动场景巡航' }}
          </button>
          <p v-if="zoneFeedback" class="keyboard" role="status">{{ zoneFeedback }}</p>
          <p class="keyboard" role="status">场景限速 {{ sceneStatus.speedLimitPct }}% · {{ sceneStatus.zones.map((id) => zoneById(id)?.label).join(' / ') || '围栏外' }}</p>
        </section>
        <section aria-labelledby="camera-heading">
          <h2 id="camera-heading">观察视角</h2>
          <div class="view-buttons">
            <button
              v-for="item in views"
              :key="item.id"
              type="button"
              :aria-pressed="view === item.id"
              :disabled="!!error || (item.id === 'follow' && status.mode === 'observe')"
              @click="selectView(item.id)"
            >
              {{ item.label }}
            </button>
          </div>
          <button
            class="reset"
            type="button"
            :disabled="!!error || view !== 'overview'"
            @click="viewport?.resetOverview()"
          >
            重置全局视角
          </button>
        </section>
        <DispatchPanel :state="dispatch" :api="api" :mapped-here="sceneStatus.zones.includes('LOAD_ZONE') || (demo?.zones.includes('LOAD_ZONE') ?? false)"
          @dispatched="setCruise(true)" @locate="locateAlert" />
        <p v-if="unmappedAlert" class="operation-feedback" role="status">此历史告警没有可用的场景坐标。</p>
      </aside>
    </div>
  </main>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, shallowRef, useTemplateRef } from 'vue'
import type { SimulationStatus } from './simulation'
import { mountViewport, type WorldView } from './viewport'
import { TRUCK_IDS, type GeofenceEventRequest, type TimelineEntry, type TruckId } from '../contracts'
import DispatchPanel from '../dispatch/DispatchPanel.vue'
import FieldDrivePanel from './FieldDrivePanel.vue'
import { createTwinApi, TwinApiError } from '../dispatch/api'
import { initialDispatchState, offlineTrucks, taskStatusLabel, timelineFromAlert, type DispatchState } from '../dispatch/model'
import { createTwinSession } from '../dispatch/session'
import { zoneById, zonesAt } from './geofence'
import type { SceneStatus } from './fleetScene'
import { createMineDriving, type MineConnection } from './driving'
import './world.css'

const views = [
  { id: 'overview', label: '全局视角' },
  { id: 'follow', label: '跟随视角' },
  { id: 'cabin', label: '驾驶舱镜头' },
  { id: 'road', label: '前方道路镜头' },
] as const
const driveLabels = { automatic: '自动模拟运行', manual: '人工接管', paused: '驻车待命' }
const pauseLabels = {
  released: '已交还，等待恢复自动驾驶',
  operator: '已暂停自动驾驶',
  focus: '失焦停车，接管已结束',
  expired: '接管超时，车辆已停车',
  link: '孪生断链或车辆离线，车辆已停车',
  mode: '数据源已切换，车辆已停车',
  interlock: '安全联锁，车辆已停车',
  cleared: '联锁已解除，等待恢复驾驶',
  live: 'IoTDA live 已连接，仿真驾控不可用',
  departure: '已离场，车辆已停车',
}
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
const sceneStatus = ref<SceneStatus>({ zones: [], speedLimitPct: 100 })
const selected = ref<TruckId>('DEMO-01')
const driving = shallowRef(createMineDriving().inspect(0))
const selectedDriving = computed(() => driving.value[selected.value])
const status = ref<SimulationStatus>({ mode: 'observe', speedKmh: 0, interaction: 'approach' })
let viewport: ReturnType<typeof mountViewport> | undefined
const api = createTwinApi()
const dispatch = shallowRef({ ...initialDispatchState(), trucks: offlineTrucks(new Date().toISOString()) })
const zoneFeedback = ref('')
const unmappedAlert = ref(false)
let reportQueue = Promise.resolve()
let fenceEpoch = new AbortController()
let fenceInFlight = false
const demo = computed(() => dispatch.value.trucks.find((truck) => truck.truck_id === 'DEMO-01'))
const target = computed(() => dispatch.value.trucks.find((truck) => truck.truck_id === selected.value))

function connection(state: DispatchState): MineConnection {
  if (state.connection !== 'online') return state.connection
  return state.mode === 'mock' ? 'mock' : 'live'
}

function canReportFence(state: DispatchState) {
  return connection(state) === 'mock' && state.trucks.some(truck => truck.truck_id === 'DEMO-01' && truck.online)
}

const connectionLabel = computed(() => ({
  connecting: '孪生连接中',
  offline: '离线仿真 · 本机样例',
  mock: '孪生 Mock · 已连接',
  live: 'IoTDA live · 已连接',
})[connection(dispatch.value)])

function cancelFenceReports() {
  fenceEpoch.abort()
  fenceEpoch = new AbortController()
  reportQueue = Promise.resolve()
  zoneFeedback.value = fenceInFlight ? '连接切换，围栏结果待确认' : ''
  fenceInFlight = false
}

function reportFence(event: GeofenceEventRequest) {
  if (!canReportFence(dispatch.value)) return Promise.resolve()
  const { signal } = fenceEpoch
  reportQueue = reportQueue.then(async () => {
    if (signal.aborted || !canReportFence(dispatch.value)) return
    try {
      fenceInFlight = true
      const reply = await api.reportGeofence('DEMO-01', event, {
        expectedMode: 'mock',
        signal: AbortSignal.any([signal, AbortSignal.timeout(25_000)]),
      })
      if (signal.aborted) return
      const outcomes = reply.commands.map((command) => {
        const limit = command.paras.speed_limit_pct
        const detail = limit == null ? '' : ` ${limit}%`
        return `${command.command_name}${detail} · ${command.status}${command.error_code ? ` · ${command.error_code}` : ''}`
      })
      zoneFeedback.value = `${event.event === 'enter' ? '进入' : '离开'} ${event.zone}${outcomes.length ? ` · ${outcomes.join(' / ')}` : ' · 已同步'}`
    } catch (cause) {
      if (!signal.aborted) {
        const uncertain = !(cause instanceof TwinApiError) || cause.code === 'NETWORK_ERROR' || cause.code === 'INVALID_RESPONSE'
        zoneFeedback.value = `${uncertain ? '围栏结果待确认' : '围栏上报失败'} · ${cause instanceof Error ? cause.message : String(cause)}`
      }
    } finally {
      if (!signal.aborted) fenceInFlight = false
    }
  })
  return reportQueue
}

const session = createTwinSession({
  api,
  wsUrl: `${location.protocol === 'https:' ? 'wss:' : 'ws:'}//${location.host}/api/v1/ws`,
  createSocket: (url) => new WebSocket(url),
  onState(next) {
    const wasMock = canReportFence(dispatch.value)
    dispatch.value = next
    const isMock = canReportFence(next)
    if (wasMock !== isMock) cancelFenceReports()
    viewport?.setFleet(next.trucks, connection(next))
    if (isMock && !wasMock) {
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

function leave() {
  cancelFenceReports()
  session.stop()
  dispatch.value = { ...dispatch.value, connection: 'connecting' }
  viewport?.setFleet(dispatch.value.trucks, 'connecting')
  viewport?.leave()
}

function restore(event: PageTransitionEvent) {
  if (event.persisted) session.start()
}

onMounted(() => {
  window.addEventListener('pagehide', leave)
  window.addEventListener('pageshow', restore)
  try {
    if (!host.value) return
    viewport = mountViewport(host.value, (next) => { status.value = next }, releaseControl,
      (next) => { sceneStatus.value = next }, (next) => { driving.value = next }, reportFence)
    viewport.setFleet(dispatch.value.trucks, connection(dispatch.value))
  } catch (cause) {
    console.error('启动矿区场景失败', cause)
    error.value = '无法启动 3D 场景，请检查浏览器的 WebGL 2 支持与图形加速设置。'
  } finally {
    session.start()
  }
})

onUnmounted(() => {
  leave()
  window.removeEventListener('pagehide', leave)
  window.removeEventListener('pageshow', restore)
  viewport?.dispose()
})

function selectView(next: WorldView) {
  viewport?.setView(next)
  view.value = next
  if (status.value.mode !== 'observe') viewport?.focus()
}

function releaseControl() {
  viewport?.releaseControl()
  selectView('overview')
  void nextTick(() => controlButton.value?.focus({ preventScroll: true }))
}

function selectTruck(id: TruckId) {
  selected.value = id
  viewport?.selectTruck(id)
}

function takeControl() {
  if (viewport?.takeControl()) selectView('follow')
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
      <h1>开放矿区</h1>
      <span class="local-status"><span aria-hidden="true"></span>{{ connectionLabel }}</span>
    </div>

    <div class="world-layout">
      <section class="viewport" aria-label="场景视口">
        <div ref="host" class="viewport-canvas"></div>
        <p v-if="error" class="viewport-error" role="alert">{{ error }}</p>
        <div v-else class="viewport-hint">
          <template v-if="view === 'overview'">拖动旋转 · 滚轮缩放 · 右键平移</template>
          <template v-else-if="view === 'follow'">跟随 {{ status.mode === 'walk' ? '当前作业员' : selected }}</template>
          <template v-else>{{ selected }} · {{ view === 'cabin' ? '驾驶舱镜头' : '前方道路镜头' }}</template>
        </div>
        <div v-if="selectedDriving.reason === 'interlock'" class="viewport-alert" role="alert">{{ selected }} · SAFETY_HOLD</div>
      </section>
      <aside class="controls" aria-label="场景控制">
        <div class="vehicle" data-drive-ui>
          <label class="dispatch-target">目标车辆
            <select :value="selected" @change="selectTruck(($event.target as HTMLSelectElement).value as TruckId)">
              <option v-for="id in TRUCK_IDS" :key="id" :value="id">{{ id }}</option>
            </select>
          </label>
          <div class="vehicle-speed" aria-label="当前车速">
            <strong>{{ status.speedKmh }}</strong> <span>km/h</span>
          </div>
        </div>
        <template v-if="connection(dispatch) === 'live'">
          <FieldDrivePanel
            v-if="fieldDriveEnabled && target?.truck_id === 'DEMO-01' && target.online"
            :truck-id="target.truck_id"
            data-drive-ui
          />
          <p v-else class="keyboard" role="status">{{ selected }} · 实车接管不可用</p>
        </template>
        <section v-else aria-labelledby="control-heading" data-drive-ui>
          <div class="control-heading">
            <h2 id="control-heading">驾驶来源</h2>
            <span role="status">{{ driveLabels[selectedDriving.source] }}</span>
          </div>
          <p v-if="target?.task" class="keyboard">当前任务 {{ taskStatusLabel(target.task.status) }}</p>
          <p v-if="selectedDriving.reason" class="keyboard" role="status">{{ pauseLabels[selectedDriving.reason] }}</p>
          <p v-if="selectedDriving.source === 'manual'" class="keyboard">接管剩余 {{ selectedDriving.remainingSeconds }} 秒</p>
          <button v-if="selectedDriving.source === 'manual'" type="button" class="take-control" @click="releaseControl">交还车辆</button>
          <button v-else ref="controlButton" type="button" class="take-control" :disabled="!!error || !selectedDriving.allowed" @click="takeControl">接管车辆</button>
          <button v-if="selectedDriving.source === 'paused'" type="button" class="reset" :disabled="!!error || !selectedDriving.allowed" @click="viewport?.resumeAutomatic()">恢复自动驾驶</button>
          <button v-if="selectedDriving.source === 'automatic'" type="button" class="reset" :disabled="!!error" @click="viewport?.pauseAutomatic()">暂停自动驾驶</button>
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
            <template v-if="status.mode === 'walk'">W A S D / 方向键移动 · E 上车 · Esc 交还</template>
            <template v-else-if="status.mode === 'drive'">W 前进 · S 倒车 · A / D 转向 · 空格刹车 · E 下车 · Esc 交还</template>
            <template v-else>接管后点击场景即可用键盘驾驶。</template>
          </p>
        </section>
        <section aria-labelledby="cruise-heading">
          <h2 id="cruise-heading">电子围栏</h2>
          <p v-if="zoneFeedback" class="keyboard" role="status">{{ zoneFeedback }}</p>
          <p class="keyboard" role="status">场景限速 {{ sceneStatus.speedLimitPct }}% · {{ sceneStatus.zones.map((id) => zoneById(id)?.label).join(' / ') || '围栏外' }}</p>
        </section>
        <section aria-labelledby="camera-heading" data-drive-ui>
          <h2 id="camera-heading">观察视角</h2>
          <div class="view-buttons">
            <button
              v-for="item in views"
              :key="item.id"
              type="button"
              :aria-pressed="view === item.id"
              :disabled="!!error"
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
        <DispatchPanel :selected="selected" :state="dispatch" :api="api"
          :mapped-here="(selected === 'DEMO-01' && connection(dispatch) === 'mock' && sceneStatus.zones.includes('LOAD_ZONE')) || (demo?.zones.includes('LOAD_ZONE') ?? false)"
          @locate="locateAlert" />
        <p v-if="unmappedAlert" class="operation-feedback" role="status">此历史告警没有可用的场景坐标。</p>
      </aside>
    </div>
  </main>
</template>

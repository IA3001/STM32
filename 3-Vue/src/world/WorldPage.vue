<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, shallowRef, useTemplateRef, watch } from 'vue'
import type { SimulationStatus } from './simulation'
import { MAX_LENS_ZOOM } from './cameras'
import { mountViewport, type WorldView } from './viewport'
import { TRUCK_IDS, type GeofenceEventRequest, type TimelineEntry, type TruckId } from '../contracts'
import DispatchPanel from '../dispatch/DispatchPanel.vue'
import FieldDrivePanel from './FieldDrivePanel.vue'
import { createTwinApi, TwinApiError } from '../dispatch/api'
import { initialDispatchState, offlineTrucks, taskStatusLabel, timelineFromAlert, type DispatchState } from '../dispatch/model'
import { createTwinSession } from '../dispatch/session'
import { GEOFENCE_ZONES, zonesAt } from './geofence'
import type { SceneStatus } from './fleetScene'
import type { LiveWheelMotion } from './liveDrive'
import { createMineDriving, type MineConnection } from './driving'
import MapIcon from './MapIcon.vue'
import TruckOverview from './TruckOverview.vue'
import type { MapItem } from './mapInteraction'
import './world.css'

const views = [
  { id: 'overview', label: '全景' },
  { id: 'follow', label: '跟随' },
  { id: 'cabin', label: '驾驶舱' },
  { id: 'road', label: '道路' },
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
const lensZoom = ref<number | null>(null)
const resetLabel = computed(() => ({
  overview: '重置全局视角',
  follow: '重置跟随视角',
  cabin: '前摄恢复 1×',
  road: '后摄恢复 1×',
})[view.value])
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
let programMotionActive = false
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

const panels = [
  { id: 'overview', label: '车况', icon: 'pulse' },
  { id: 'tasks', label: '调度', icon: 'dispatch' },
  { id: 'drive', label: '驾控', icon: 'cabin' },
  { id: 'alerts', label: '告警', icon: 'bell' },
] as const
const panel = ref<typeof panels[number]['id']>('overview')
const details = useTemplateRef('details')
const labels = new Map<MapItem, HTMLElement>()
const items = [
  ...TRUCK_IDS.map(id => ({ id, label: id, icon: 'truck' as const })),
  { id: 'worker', label: '作业员', icon: 'worker' },
  ...GEOFENCE_ZONES.map(zone => ({ id: zone.id, label: zone.label, icon: zone.kind })),
] as const
const zoneRules = {
  ramp: '进入坡道后按区域上限限速',
  dark: '进入暗区后按策略开启前照灯',
  load: '运石车辆到位后停留装料',
  dump: '满载车辆到位后停留卸料',
}
const showItems = ref(false)
const inspected = ref<MapItem | null>(null)
const inspectedItem = computed(() => items.find(item => item.id === inspected.value))
const inspectedTruck = computed(() => dispatch.value.trucks.find(truck => truck.truck_id === inspected.value))
const inspectedZone = computed(() => GEOFENCE_ZONES.find(zone => zone.id === inspected.value))
const live = computed(() => connection(dispatch.value) === 'live')
const handoff = computed(() => live.value && fieldDriveEnabled && selected.value === 'DEMO-01')
const fieldPinned = ref(false)
const mapPin = useTemplateRef('mapPin')
const pairing = ref(false)
watch(handoff, async (enabled, _, onCleanup) => {
  // Keep the login and PIN entry visible as soon as the live handoff is available.
  // Health is an enhancement check and may briefly fail while twin-server starts.
  pairing.value = enabled
  if (!enabled) return
  let current = true
  onCleanup(() => { current = false })
  const health = await api.fetchHealth().catch(() => null)
  if (current && health?.drive_pairing_enabled === false) pairing.value = false
}, { immediate: true })
const zoneVehicles = computed(() => {
  const zone = inspectedZone.value
  if (!zone || dispatch.value.connection !== 'online') return '待连接'
  const vehicles = dispatch.value.trucks.filter(truck => truck.zones.includes(zone.id))
  return vehicles.map(truck => truck.truck_id).join('、') || '无'
})
const pinned = computed(() => (handoff.value && target.value?.online && fieldPinned.value) ||
  selectedDriving.value.source === 'manual')
watch([panel, selected], () => { if (details.value) details.value.scrollTop = 0 })

function registerLabel(id: MapItem, element: unknown) {
  if (element instanceof HTMLElement) labels.set(id, element)
  else labels.delete(id)
}

function inspect(item: MapItem | null) {
  showItems.value = false
  inspected.value = item
  viewport?.highlight(item ?? selected.value)
  if (item === 'DEMO-01' || item === 'SIM-02') {
    if (pinned.value) return
    selected.value = item
    viewport?.selectTruck(item)
    panel.value = 'overview'
    if (details.value) details.value.scrollTop = 0
  }
}

function selectFromList(id: MapItem) {
  selectView('overview')
  inspect(id)
  viewport?.center(id)
}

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
    const programMotion = next.trucks.find((truck) => truck.truck_id === 'DEMO-01')?.program_motion
    if (programMotion) {
      programMotionActive = true
      viewport?.setLiveMotion(programMotion)
    } else if (programMotionActive) {
      programMotionActive = false
      viewport?.setLiveMotion(null)
    }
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
  inspect(null)
  unmappedAlert.value = !viewport?.focusAlert(entry.event_id)
  if (!unmappedAlert.value) view.value = 'overview'
}

function leave() {
  cancelFenceReports()
  session.stop()
  viewport?.setLiveMotion(null)
  dispatch.value = { ...dispatch.value, connection: 'connecting' }
  viewport?.setFleet(dispatch.value.trucks, 'connecting')
  viewport?.leave()
}

function updateLiveMotion(motion: LiveWheelMotion & { armed: boolean; safetyHold: boolean }) {
  programMotionActive = false
  viewport?.setLiveMotion(motion)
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
      (next) => { sceneStatus.value = next }, (next) => { driving.value = next }, reportFence, labels, inspect,
      (zoom) => { lensZoom.value = zoom })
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
  inspect(null)
  viewport?.setView(next)
  view.value = next
  if (status.value.mode !== 'observe') viewport?.focus()
}

function adjustView(factor?: number) {
  if (factor) viewport?.zoom(factor)
  else {
    if (view.value === 'overview') inspect(null)
    viewport?.resetView()
  }
  if (status.value.mode !== 'observe') viewport?.focus()
}

function releaseControl() {
  viewport?.releaseControl()
  selectView('overview')
  void nextTick(() => controlButton.value?.focus({ preventScroll: true }))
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
    <a class="brand" href="./" aria-label="智慧矿卡首页"><MapIcon name="mine" />智慧矿卡</a>
    <nav aria-label="项目模块">
      <a href="./" aria-current="page"><MapIcon name="map" />开放矿区</a>
      <a href="./telemetry.html"><MapIcon name="pulse" />实时车况</a>
      <a v-if="canBenchUrl" :href="canBenchUrl">CAN 测试工具</a>
    </nav>
    <span class="local-status"><span class="dot" :class="{ connected: dispatch.connection === 'online' }"></span>{{ connectionLabel }}</span>
  </header>

  <main class="world">
    <section class="viewport" aria-label="场景视口" data-drive-ui @keydown.esc="inspect(null)">
      <div ref="host" class="viewport-canvas" :data-view="view"></div>
      <p v-if="error" class="viewport-error" role="alert">{{ error }}</p>
      <div v-show="view === 'overview' && !error" class="map-labels">
        <button v-for="item in items" :key="item.id"
          :ref="element => registerLabel(item.id, element)"
          :data-item="item.id" :class="['marker', item.icon]"
          :aria-pressed="(inspected ?? selected) === item.id" @click="inspect(item.id)">
          <MapIcon :name="item.icon" />{{ item.label }}
        </button>
      </div>
      <div class="objects">
        <button class="overlay" :aria-expanded="showItems" :disabled="!!error" @click="showItems = !showItems">
          <MapIcon name="layers" />场景对象<MapIcon name="down" />
        </button>
        <div v-if="showItems" class="object-list overlay">
          <button v-for="item in items" :key="item.id" :disabled="item.id === 'worker' && status.mode === 'drive'"
            @click="selectFromList(item.id)"><MapIcon :name="item.icon" />{{ item.label }}</button>
        </div>
      </div>
      <div v-if="!error" class="zoom overlay">
        <button aria-label="放大" title="放大" :disabled="lensZoom === MAX_LENS_ZOOM" @click="adjustView(1.25)">
          <MapIcon name="plus" />
        </button>
        <span v-if="lensZoom !== null" class="magnification">{{ Number(lensZoom.toFixed(2)) }}×</span>
        <button aria-label="缩小" title="缩小" :disabled="lensZoom === 1" @click="adjustView(0.8)">
          <MapIcon name="minus" />
        </button>
        <button :aria-label="resetLabel" :title="resetLabel" @click="adjustView()"><MapIcon name="reset" /></button>
      </div>
      <article v-if="inspectedItem && !showItems" class="map-card overlay" role="status">
        <header>
          <MapIcon :name="inspectedItem.icon" /><strong>{{ inspectedItem.label }}</strong>
          <button title="关闭" aria-label="关闭详情" @click="inspect(null)"><MapIcon name="close" /></button>
        </header>
        <template v-if="inspectedItem.icon === 'truck'">
          <p v-if="inspectedTruck">
            {{ inspectedTruck.telemetry_source.kind === 'local_sample' ? '本机样例' : inspectedTruck.online ? '在线' : '离线' }}
            · {{ taskStatusLabel(inspectedTruck.task?.status) }} · 输出 {{ inspectedTruck.telemetry.SpeedPct ?? '—' }}%
          </p>
          <p v-else>等待车辆数据</p>
          <div v-if="pairing && inspected === selected" ref="mapPin"></div>
          <p v-if="inspected !== selected">当前目标 {{ selected }} · 仅查看车况</p>
          <button v-else-if="!error && status.mode !== 'walk'" class="inline-link" @click="selectView('follow')"><MapIcon name="follow" />跟随车辆</button>
        </template>
        <template v-else-if="inspectedZone">
          <p>{{ zoneRules[inspectedZone.kind] }} {{ inspectedZone.speedLimitPct ? inspectedZone.speedLimitPct + '%' : '' }}</p>
          <p>服务端区内车辆 · {{ zoneVehicles }}</p>
        </template>
        <template v-else>
          <p>仿真作业员 · {{ status.mode === 'walk' ? '步行操作中' : '地面待命' }}</p>
          <p>{{ status.mode === 'walk' ? interactionHints[status.interaction] : '在仿真驾控中接管车辆，停车下车后可步行。' }}</p>
        </template>
      </article>
      <div v-if="selectedDriving.reason === 'interlock'" class="viewport-alert" role="alert">{{ selected }} · 安全联锁</div>
      <div class="view-dock overlay" aria-label="观察视角">
        <button v-for="item in views" :key="item.id" :aria-pressed="view === item.id"
          :disabled="!!error" @click="selectView(item.id)">
          <MapIcon :name="item.id" />{{ item.label }}
        </button>
      </div>
      <div v-if="!error" class="viewport-hint">
        <template v-if="view === 'overview'"><MapIcon name="mouse" />点选对象查看详情 · 拖动旋转 · 滚轮缩放 · 右键平移</template>
        <template v-else-if="view === 'follow'">
          <MapIcon name="follow" />跟随 {{ status.mode === 'walk' ? '作业员' : selected }} · 拖动环绕 · 滚轮或双指缩放
        </template>
        <template v-else>
          {{ selected }} · 模拟平板{{ view === 'cabin' ? '前摄 · 驾驶舱' : '后摄 · 道路' }} · 滚轮或双指变焦
        </template>
      </div>
    </section>

    <aside class="controls" aria-label="场景控制" data-drive-ui>
      <div class="fleet-select" aria-label="目标车辆">
        <button v-for="id in TRUCK_IDS" :key="id" :aria-pressed="selected === id" :disabled="pinned && id !== selected"
          @click="inspect(id)"><MapIcon name="truck" />{{ id }}</button>
      </div>
      <div class="panel-tabs" aria-label="车辆工具">
        <button v-for="tab in panels" :key="tab.id" :aria-pressed="panel === tab.id"
          @click="panel = tab.id">
          <MapIcon :name="tab.icon" />{{ tab.label }}
          <i v-if="tab.id === 'alerts' && dispatch.timeline.length">{{ dispatch.timeline.length }}</i>
        </button>
      </div>
      <div ref="details" class="details">
        <template v-if="panel === 'overview'">
          <TruckOverview v-if="target" :truck="target" :scene="sceneStatus" :live="live" :speed="status.speedKmh"
            :connected="dispatch.connection === 'online'" :driving="driveLabels[selectedDriving.source]">
            <p v-if="selected === 'DEMO-01' && zoneFeedback" class="keyboard" role="status">{{ zoneFeedback }}</p>
          </TruckOverview>
          <p v-else role="status">{{ selected }} · 等待车辆数据</p>
        </template>
        <div v-show="panel === 'drive'">
          <template v-if="live">
            <FieldDrivePanel
              v-if="handoff && target?.online"
              :truck-id="target.truck_id"
              :pairing="pairing"
              :map-pin="mapPin"
              :visible="panel === 'drive'"
              @login="panel = 'drive'"
              @pinned="fieldPinned = $event"
              @motion="updateLiveMotion"
              data-drive-ui
            />
            <p v-else class="keyboard" role="status">{{ selected }} · 实车接管不可用</p>
          </template>
          <section v-else aria-labelledby="control-heading" data-drive-ui>
            <div class="control-heading">
              <h2 id="control-heading">驾驶来源</h2>
              <span role="status">{{ driveLabels[selectedDriving.source] }}</span>
            </div>
            <p class="keyboard">{{ selected }} · 场景速度 {{ status.speedKmh }} km/h · {{ taskStatusLabel(target?.task?.status) }}</p>
            <p v-if="selectedDriving.reason" class="keyboard" role="status">{{ pauseLabels[selectedDriving.reason] }}</p>
            <p v-if="selectedDriving.source === 'manual'" class="keyboard">接管剩余 {{ selectedDriving.remainingSeconds }} 秒</p>
            <button v-if="selectedDriving.source === 'manual'" type="button" class="take-control" @click="releaseControl">交还车辆</button>
            <button v-else ref="controlButton" type="button" class="take-control" :disabled="!!error || !selectedDriving.allowed" @click="takeControl"><MapIcon name="cabin" />接管车辆</button>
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
        </div>
        <DispatchPanel :selected="selected" :state="dispatch" :api="api" :panel="panel" :handoff="handoff"
          :mapped-here="(selected === 'DEMO-01' && connection(dispatch) === 'mock' && sceneStatus.zones.includes('LOAD_ZONE')) || (demo?.zones.includes('LOAD_ZONE') ?? false)"
          @locate="locateAlert" />
        <p v-if="panel === 'alerts' && unmappedAlert" class="operation-feedback" role="status">此历史告警没有可用的场景坐标。</p>
      </div>
    </aside>
  </main>
</template>

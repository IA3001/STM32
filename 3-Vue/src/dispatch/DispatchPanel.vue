<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import type { CommandName, TimelineEntry, Truck, TruckId } from '../contracts'
import MapIcon from '../world/MapIcon.vue'
import { TwinApiError, type TwinApi } from './api'
import {
  cameraFacingLabel,
  dwellRemainingMs,
  eventTypeLabel,
  frameSourceLabel,
  sceneModeLabel,
  sourceLabel,
  taskStatusLabel,
  taskTypeLabel,
  type DispatchState,
} from './model'

const props = defineProps<{ state: DispatchState; api: TwinApi; mappedHere: boolean; selected: TruckId; panel: string; handoff: boolean }>()
const emit = defineEmits<{ locate: [event: TimelineEntry] }>()
const unlockLabel = '解锁动力'
const forwardLabel = '前进'
const parkLabel = '停车'
const lockLabel = '停车并锁定'
const selected = computed(() => props.selected)
const busy = ref(false)
const confirmingRelease = ref(false)
const feedback = ref('')
const failure = ref(false)
const feedbackTruck = ref<TruckId | null>(null)
const feedbackPanel = ref('')
const pendingBuzzerReadback = ref<{ completedAt: string; enabled: boolean } | null>(null)
const previousBuzzerReadbacks = reactive(new Map<TruckId, Truck>())
const online = computed(() => props.state.connection === 'online')
const demo = computed(() => props.state.trucks.find((truck) => truck.truck_id === 'DEMO-01'))
const current = computed(() => props.state.trucks.find((truck) => truck.truck_id === selected.value))
const demoTask = computed(() => demo.value?.task)
const task = computed(() => current.value?.task)
const taskActive = (status?: string) => !!status && status !== 'COMPLETED' && status !== 'IDLE'
const demoHeld = computed(() => demoTask.value?.status === 'SAFETY_HOLD' || demo.value?.telemetry.SafetyHold === true)
const selectedHeld = computed(() => task.value?.status === 'SAFETY_HOLD' || current.value?.telemetry.SafetyHold === true)
const canSend = computed(() => online.value && !busy.value)
const fleetAvailable = computed(() => canSend.value && !!current.value)
const demoOnline = computed(() => canSend.value && demo.value?.online === true)
const selectedOnline = computed(() => canSend.value && current.value?.online === true)
const mockDwellSeconds = ref<3 | 15>(3)
const showMockDwell = computed(() => props.state.mode === 'mock' && selected.value === 'DEMO-01' && online.value)
const serverAnchorLocalMs = ref(Date.now())
const localNowMs = ref(serverAnchorLocalMs.value)
let clockTimer: ReturnType<typeof setInterval> | undefined
watch(() => props.state.serverTime, () => {
  const stamp = Date.now()
  serverAnchorLocalMs.value = stamp
  localNowMs.value = stamp
})
onMounted(() => {
  const stamp = Date.now()
  serverAnchorLocalMs.value = stamp
  localNowMs.value = stamp
  clockTimer = setInterval(() => {
    localNowMs.value = Date.now()
  }, 250)
})
onUnmounted(() => {
  if (clockTimer !== undefined) clearInterval(clockTimer)
})
const dwellRemaining = computed(() => dwellRemainingMs(
  task.value?.dwell_until,
  props.state.serverTime,
  serverAnchorLocalMs.value,
  localNowMs.value,
))
const dwellLabel = computed(() => {
  const currentTask = task.value
  const remaining = dwellRemaining.value
  if (!currentTask?.dwell_until || remaining === null) return ''
  const phase = currentTask.status === 'LOADING'
    ? '装料停留'
    : currentTask.status === 'DUMPING' ? '卸料停留' : '装卸停留'
  const deadline = `${currentTask.dwell_until.slice(11, 19)} UTC`
  if (remaining === 0) return `${currentTask.task_id} · ${phase}已到 ${deadline}，等待服务确认`
  return `${currentTask.task_id} · ${phase}剩余 ${Math.ceil(remaining / 1000)} 秒 · 截止 ${deadline}`
})
watch(() => props.state, ({ connection, trucks }) => {
  if (connection !== 'online') return
  for (const truck of trucks) {
    if (truck.telemetry.BuzzerActive != null) previousBuzzerReadbacks.set(truck.truck_id, truck)
  }
}, { immediate: true })

const buzzerState = computed(() => {
  const live = online.value && current.value?.online && current.value.telemetry.BuzzerActive != null
  const truck = live ? current.value : previousBuzzerReadbacks.get(selected.value)
  if (!truck || truck.telemetry.BuzzerActive == null) return '等待蜂鸣器回读'
  const telemetry = truck.telemetry
  const source = truck.telemetry_source.kind === 'sim' ? '模拟' : 'STM32 回读'
  const freshness = live ? '' : '上次'
  const sounding = telemetry.BuzzerAlarmActive ? '告警鸣响中' : telemetry.BuzzerActive ? '鸣响中' : '已静音'
  const manual = telemetry.BuzzerEnabled == null ? '' : telemetry.BuzzerEnabled ? ' · 手动已开启' : ' · 手动已关闭'
  return `${freshness}${source} · ${sounding}${manual}`
})
const buzzerFeedback = computed(() => {
  const pending = pendingBuzzerReadback.value
  if (!pending) return feedback.value
  const truck = current.value
  const reportedAt = truck?.telemetry_source.reported_at
  if (!online.value || !truck?.online) return `${feedback.value} · 离线，属性回读待确认`
  if (!reportedAt || !(Date.parse(reportedAt) > Date.parse(pending.completedAt)) || truck.telemetry.BuzzerEnabled == null) {
    return `${feedback.value} · 等待属性更新`
  }
  const status = truck.telemetry.BuzzerEnabled === pending.enabled ? '车端属性已回读' : '车端当前读数与指令不一致'
  return `${feedback.value} · ${status}`
})
const canRelease = computed(() => fleetAvailable.value && selectedHeld.value &&
  (task.value?.status === 'SAFETY_HOLD' || selected.value === 'DEMO-01'))
watch([selected, canRelease, () => props.panel], () => { confirmingRelease.value = false })

async function run(action: () => Promise<string>, buzzerAction?: { truckId: TruckId; label: string }, commandLabel?: string) {
  if (!canSend.value) return
  busy.value = true
  failure.value = false
  feedbackTruck.value = selected.value
  feedbackPanel.value = props.panel
  pendingBuzzerReadback.value = null
  feedback.value = commandLabel ? `${commandLabel} · 等待回执` : ''
  try {
    feedback.value = await action()
  } catch (error) {
    failure.value = true
    if (error instanceof TwinApiError) {
      const uncertain = ['IOTDA_TIMEOUT', 'NETWORK_ERROR', 'INVALID_RESPONSE'].includes(error.code) || error.status >= 500
      const reason = commandLabel && uncertain ? '执行待确认' : error.code
      feedback.value = `${reason} · ${error.message}`
    } else {
      feedback.value = commandLabel ? '执行待确认，请检查网络连接' : '请求失败，请检查网络连接'
    }
  } finally {
    busy.value = false
  }
}

function dispatch(type: 'HAUL' | 'INSPECT') {
  const truckId = selected.value
  const mockDwell = type === 'HAUL' && showMockDwell.value ? mockDwellSeconds.value : undefined
  void run(async () => {
    const created = await props.api.dispatchTask({
      truck_id: truckId,
      task_type: type,
      ...(mockDwell === undefined ? {} : { mock_dwell_s: mockDwell }),
    })
    const suffix = mockDwell === undefined ? '' : ` · 停留 ${mockDwell} 秒`
    return `已派发 ${taskTypeLabel(type)} · ${created.task_id}${suffix}`
  })
}

function reset() {
  const id = task.value?.task_id
  if (id) void run(async () => `${(await props.api.resetTask(id)).task_id} 已复位至 IDLE`)
}

function release() {
  const active = task.value
  if (!canRelease.value || !confirmingRelease.value) return
  confirmingRelease.value = false
  if (active?.status === 'SAFETY_HOLD') {
    void run(async () => {
      const released = await props.api.releaseTask(active.task_id)
      return `任务已恢复至 ${released.status}，请核对车端安全锁读数`
    })
  } else if (selected.value === 'DEMO-01') {
    control('ActuatorAction', { mode: 'IDLE', alarm: false })
  }
}

function control(name: CommandName, parameters: Record<string, unknown>, label?: string) {
  const truckId = selected.value
  const buzzerAction = name === 'BuzzerControl' && label && typeof parameters.enabled === 'boolean'
    ? { truckId, label, enabled: parameters.enabled } : undefined
  void run(async () => {
    const response = await props.api.controlProxy(truckId, name, parameters)
    const description = label ?? response.command_name
    const execution = response.execution
    if (!execution) return `${description} · 回执 ${response.result_code} · ${response.completed_at}`
    const readback = {
      simulated: '本地模拟回读',
      confirmed: '车端属性已回读',
      pending: '回执时暂无新的车端属性',
      mismatch: '车端当前读数与指令不一致',
      motion_not_observed: '车况未采到短时运动',
      not_applicable: '未产生回读',
    }[execution.readback_status]
    const physical = execution.physical_status === 'simulated' ? '实物动作=模拟' : '实物动作待现场确认'
    const receipt = execution.physical_status === 'simulated' ? '模拟回执' : 'STM32 回执'
    const observed = execution.telemetry_reported_at ?? execution.telemetry_observed_at
    const source = `${sourceLabel(execution.telemetry_source)} · ${observed}`
    if (buzzerAction && execution.readback_status === 'pending') {
      pendingBuzzerReadback.value = { completedAt: response.completed_at, enabled: buzzerAction.enabled }
      return `${description} · ${receipt} ${response.result_code} · ${physical}`
    }
    return `${description} · 已受理 · ${receipt} ${response.result_code} · ${readback} · ${source} · ${physical}`
  }, buzzerAction, label ?? name)
}

function simulateHelmetAlert() {
  if (props.state.mode !== 'mock') return
  void run(async () => {
    await props.api.simulateHelmetAlert()
    return '本机模拟告警已受理'
  })
}
</script>

<template>
  <div class="dispatch">
    <section v-show="panel === 'tasks'" aria-labelledby="dispatch-heading">
      <h2 id="dispatch-heading">调度与主动安全 · {{ selected }}</h2>
      <div class="dispatch-actions">
        <button type="button" :disabled="!fleetAvailable || selectedHeld || taskActive(task?.status) || (selected === 'DEMO-01' && mappedHere)" @click="dispatch('HAUL')"><MapIcon name="truck" />派发运石</button>
        <button type="button" :disabled="!fleetAvailable || selectedHeld || taskActive(task?.status)" @click="dispatch('INSPECT')"><MapIcon name="map" />派发巡检</button>
        <button type="button" :disabled="!fleetAvailable || !task || selectedHeld || task.status === 'IDLE'" @click="reset"><MapIcon name="reset" />复位任务</button>
        <button type="button" :disabled="!canRelease" :aria-expanded="confirmingRelease" @click="confirmingRelease = !confirmingRelease"><MapIcon name="shield" />安全解除</button>
      </div>
      <div v-if="showMockDwell" class="dispatch-actions" role="group" aria-label="Mock 装卸停留时长">
        <button type="button" :aria-pressed="mockDwellSeconds === 3" :disabled="busy" @click="mockDwellSeconds = 3">3 秒 · 普通轮</button>
        <button type="button" :aria-pressed="mockDwellSeconds === 15" :disabled="busy" @click="mockDwellSeconds = 15">15 秒 · 异常轮</button>
      </div>
      <p v-if="showMockDwell" class="keyboard">仅 Mock 的 DEMO-01 运石任务；两轮都记录 task_id、截止时刻和状态广播。</p>
      <p v-if="dwellLabel" class="keyboard" role="timer">{{ dwellLabel }}</p>
      <div v-if="confirmingRelease">
        <p class="keyboard">请确认 {{ selected }} 的现场风险已解除。</p>
        <div class="dispatch-actions">
          <button type="button" @click="release">确认解除联锁</button>
          <button type="button" @click="confirmingRelease = false">取消</button>
        </div>
      </div>
      <p v-if="mappedHere && selected === 'DEMO-01'" class="keyboard">驶离装料位后可派发运石。</p>
      <p v-if="!online" class="keyboard">离线仿真可用。派车和车端控制需要孪生服务连接。</p>
      <p v-if="feedback && feedbackPanel === panel && feedbackTruck === selected" class="operation-feedback" :class="{ danger: failure }" role="status">{{ feedback }}</p>
    </section>

    <section v-show="panel === 'drive'" aria-labelledby="control-proxy-heading">
      <h2 id="control-proxy-heading">{{ selected }} 车端控制</h2>
      <div class="dispatch-actions">
        <button type="button" :disabled="!selectedOnline || current?.telemetry.AmbientOn == null" @click="control('AmbientStrip', { on: !current?.telemetry.AmbientOn })"><MapIcon name="sun" />{{ current?.telemetry.AmbientOn ? '关闭氛围灯' : '开启氛围灯' }}</button>
        <template v-if="!handoff">
          <button type="button" :disabled="!selectedOnline || selectedHeld" @click="control('CarEnable', { armed: true }, unlockLabel)">{{ unlockLabel }}</button>
          <button type="button" :disabled="!selectedOnline" @click="control('VehicleMotion', { throttle: 40, steer: 0, duration_ms: 300 }, forwardLabel)">{{ forwardLabel }}</button>
          <button type="button" class="danger" :disabled="!selectedOnline" @click="control('VehicleMotion', { throttle: 0, steer: 0, duration_ms: 100 }, parkLabel)">{{ parkLabel }}</button>
          <button v-for="[mode, label] in [['LOAD', '装料灯'], ['DUMP', '卸料灯'], ['IDLE', '结束装卸']]" :key="mode" type="button" :disabled="!selectedOnline || selectedHeld" @click="control('ActuatorAction', { mode, alarm: false })">{{ label }}</button>
        </template>
        <button type="button" class="danger" :disabled="!selectedOnline" @click="control('CarEnable', { armed: false }, lockLabel)">
          <MapIcon name="lock" />{{ handoff ? '紧急停车锁定' : lockLabel }}
        </button>
      </div>
      <h3>蜂鸣器</h3>
      <p class="keyboard">{{ buzzerState }}</p>
      <div class="dispatch-actions">
        <button type="button" :disabled="!selectedOnline" @click="control('BuzzerControl', { enabled: true }, '开启蜂鸣器')"><MapIcon name="bell" />开启蜂鸣器</button>
        <button type="button" :disabled="!selectedOnline" @click="control('BuzzerControl', { enabled: false }, '关闭蜂鸣器')"><MapIcon name="bell" />关闭蜂鸣器</button>
      </div>
      <p v-if="buzzerFeedback && feedbackPanel === panel && feedbackTruck === selected" class="operation-feedback" :class="{ danger: failure }" role="status">{{ buzzerFeedback }}</p>
    </section>

    <section v-show="panel === 'tasks'" aria-labelledby="tasks-heading">
      <h2 id="tasks-heading">任务列表</h2>
      <p v-if="!state.tasks.length" class="keyboard">暂无任务</p>
      <ul v-else class="dispatch-feed">
        <li v-for="item in state.tasks.slice(0, 12)" :key="item.task_id">
          <strong>{{ item.truck_id }} · {{ taskTypeLabel(item.task_type) }}</strong>
          <span :class="{ danger: item.status === 'SAFETY_HOLD' }">{{ item.status }} · {{ taskStatusLabel(item.status) }}</span>
          <small>{{ item.task_id }} · {{ item.updated_at }}</small>
        </li>
      </ul>
    </section>

    <section v-show="panel === 'alerts'" aria-labelledby="alerts-heading">
      <h2 id="alerts-heading">AI 告警时间轴</h2>
      <button v-if="state.mode === 'mock'" type="button" :disabled="!demoOnline || !taskActive(demoTask?.status) || demoHeld" @click="simulateHelmetAlert">模拟未戴安全帽（CRITICAL）</button>
      <p v-if="feedback && feedbackPanel === panel && feedbackTruck === selected" class="operation-feedback" :class="{ danger: failure }" role="status">{{ feedback }}</p>
      <p v-if="!state.timeline.length" class="keyboard">暂无告警</p>
      <ul v-else class="dispatch-feed">
        <li v-for="entry in state.timeline.slice(0, 20)" :key="entry.event_id">
          <button type="button" @click="emit('locate', entry)">{{ entry.truck_id }} · {{ eventTypeLabel(entry.event_type) }} · {{ entry.severity }}</button>
          <time :datetime="entry.occurred_at">{{ entry.occurred_at }}</time>
          <span>{{ frameSourceLabel(entry.frame_source) }}{{ entry.scene_mode ? ` · ${sceneModeLabel(entry.scene_mode)}` : '' }}{{ entry.camera_facing ? ` · ${cameraFacingLabel(entry.camera_facing)}` : '' }} · {{ entry.task_status ?? '无任务' }}</span>
          <small v-for="command in entry.commands" :key="command.command_name">{{ command.command_name }} · {{ command.status }} {{ command.error_code }}</small>
        </li>
      </ul>
    </section>
  </div>
</template>

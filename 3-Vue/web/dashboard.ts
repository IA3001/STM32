import { computed, onMounted, onUnmounted, ref, shallowRef } from 'vue'
import { scene } from './scene'
import type {
  ApiError, LightReply, LightValue, MineNode, MineRequest, MineState, PpeResult,
  SimulationCar, TaskPhase, VehicleField, VehicleState,
} from './types'

const names: Record<MineNode, string> = {
  LOAD: '装载区', UNLOAD: '卸料区', MAIN: '主路', BYPASS: '绕行路',
  STAGING: '待命区', PARK: '停车区', FORK: '分岔口',
}
const ppe: Record<PpeResult, string> = {
  UNKNOWN: '待复核', SUSPECTED_NO_HELMET: '疑似未戴帽', WORN: '已戴帽',
}
const phaseNames: Partial<Record<TaskPhase, string>> = {
  TO_LOAD: '前往装载区', LOADING: '装载中', WAIT_DRIVER: '待司机确认',
  HAULING: '运输中', WAIT_ROUTE: '等待通路', WAIT_UNLOAD: '等待卸料', UNLOADING: '卸料中',
}
const vehicleFields: [VehicleField, string, string][] = [
  ['Temp', '温度', '℃'], ['Humi', '湿度', '%'], ['Lumi', '亮度', ''],
  ['carSpd', '车速', 'km/h'], ['btrNum', '电量', '%'], ['egnSt', '引擎', ''], ['lampSt', '车灯', ''],
]

interface PendingLight {
  value: LightValue
  previous: number
  sentAt: number
  deadline: number
}

function sampleMillis(value: string | null | undefined): number {
  return Date.parse(value?.replace(
    /^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})Z$/, '$1-$2-$3T$4:$5:$6Z',
  ) ?? '')
}

async function vehicleRequest<T extends VehicleState | LightReply>(
  path: 'state' | 'light', body?: { Light: LightValue },
): Promise<T> {
  const response = await fetch('/api/vehicle/' + path, body === undefined ? undefined : {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
  const data: T | ApiError = await response.json()
  if ('error' in data) throw new Error(data.error)
  if (!response.ok) throw new Error('实车接口不可用')
  return data
}

export function useDashboard() {
  const mapElement = ref<HTMLDivElement | null>(null)
  const s = shallowRef<MineState>({
    runId: '', clock: 0, rate: 1, cars: [], tasks: {}, queue: [],
    load: null, unload: null, reason: '', closed: [], path: null, source: 'test_fixture', log: [],
  })
  const focus = ref(0)
  const view = ref(0)
  const toast = ref('')
  const error = ref(true)
  const cloud = shallowRef<VehicleState | null>(null)
  const cloudError = ref('')
  const lightMessage = ref('')
  const lightBusy = ref(false)
  const pendingLight = shallowRef<PendingLight | null>(null)
  let stage: Awaited<ReturnType<typeof scene>> | undefined
  let active = true
  let sequence = 0
  let toastTimer: number | undefined
  let mineTimer: number | undefined
  let vehicleTimer: number | undefined

  const device = computed(() => cloud.value?.configured ? cloud.value : null)
  const canSetLight = computed(() => !!device.value && !cloudError.value && !lightBusy.value &&
    !pendingLight.value && Number.isFinite(sampleMillis(device.value.sampleTime)))
  const check = computed(() => Object.values(s.value.tasks).find(task => task.phase === 'WAIT_DRIVER'))
  const busy = computed(() => s.value.cars.filter(car => car.task_id || car.move).length)
  const done = computed(() => Object.values(s.value.tasks).filter(task => task.phase === 'DONE').length)

  function clock(seconds: number) {
    return new Date(seconds * 1000).toISOString().slice(11, 19)
  }

  function phase(car: SimulationCar) {
    if (!car.task_id && car.move) return '空车返场'
    const task = car.task_id ? s.value.tasks[car.task_id] : undefined
    return (task && phaseNames[task.phase]) || '空闲'
  }

  function cam(index: number) {
    view.value = index
    stage?.view(index, focus.value)
  }

  function follow(index: number) {
    focus.value = index
    cam(2)
  }

  function reset() {
    if (confirm('清空本轮运单和记录？')) void post('reset')
  }

  async function readVehicle() {
    try {
      cloud.value = await vehicleRequest<VehicleState>('state')
      cloudError.value = ''
    } catch (cause) {
      cloudError.value = cause instanceof Error ? cause.message : '实车接口不可用'
    }
    const pending = pendingLight.value
    if (!pending) return
    const sample = sampleMillis(device.value?.sampleTime)
    if (!cloudError.value && sample > pending.previous && sample >= pending.sentAt &&
        device.value?.properties.lampSt === pending.value) {
      lightMessage.value = '已收到新的车灯状态回读'
      pendingLight.value = null
    } else if (Date.now() > pending.deadline) {
      lightMessage.value = '等待新回读超时，请核对实体灯状态'
      pendingLight.value = null
    }
  }

  async function setLight(value: LightValue) {
    if (!canSetLight.value) return
    const previous = sampleMillis(device.value?.sampleTime)
    lightBusy.value = true
    lightMessage.value = '等待设备应答…'
    const sentAt = Math.floor(Date.now() / 1000) * 1000
    try {
      const result = await vehicleRequest<LightReply>('light', { Light: value })
      if (result.status === 'rejected') {
        lightMessage.value = '设备拒绝灯控'
        return
      }
      pendingLight.value = { value, previous, sentAt, deadline: Date.now() + 15000 }
      lightMessage.value = '等待新的车灯状态上报'
    } catch (cause) {
      lightMessage.value = cause instanceof Error ? cause.message : '实车接口不可用'
    } finally {
      lightBusy.value = false
    }
  }

  async function post(...[operation, value]: MineRequest) {
    const task = check.value
    const id = ++sequence
    try {
      const response = await fetch('/api/mine/' + operation, operation === 'state' ? undefined : {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          value, taskId: task?.task_id, checkId: task?.check_id, vehicleId: task?.vehicle_id,
          sampleSeq: (task?.last_sample ?? -1) + 1, result: value, source: 'test_fixture',
        }),
      })
      const data: MineState | ApiError = await response.json()
      if ('error' in data) {
        toast.value = data.error
        window.clearTimeout(toastTimer)
        if (active) toastTimer = window.setTimeout(() => { toast.value = '' }, 2400)
      } else if (id === sequence) {
        const changed = JSON.stringify(s.value) !== JSON.stringify(data)
        s.value = data
        error.value = false
        if (changed) stage?.draw(data)
      }
    } catch (cause) {
      error.value = true
      console.error(cause)
    }
  }

  async function poll() {
    await post('state')
    if (active) mineTimer = window.setTimeout(poll, 90)
  }

  async function pollVehicle() {
    await readVehicle()
    if (active && cloud.value?.configured !== false) {
      vehicleTimer = window.setTimeout(pollVehicle, 3000)
    }
  }

  onMounted(async () => {
    void poll()
    void pollVehicle()
    if (!mapElement.value) return
    try {
      const loaded = await scene(mapElement.value, names)
      if (!active) {
        loaded.dispose()
        return
      }
      stage = loaded
      stage.draw(s.value)
      stage.view(view.value, focus.value)
    } catch (cause) {
      console.error(cause)
      if (active) toast.value = '无法加载 3D 矿区'
    }
  })

  onUnmounted(() => {
    active = false
    window.clearTimeout(mineTimer)
    window.clearTimeout(vehicleTimer)
    window.clearTimeout(toastTimer)
    stage?.dispose()
  })

  return {
    mapElement, s, focus, view, toast, error, device, cloudError, lightMessage,
    canSetLight, check, busy, done, vehicleFields, names, ppe, clock, phase, cam, follow, reset,
    setLight, post,
  }
}

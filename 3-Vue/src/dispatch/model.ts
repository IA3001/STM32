import type {
  ActuatorMode,
  AlertRecord,
  CameraFacing,
  EventType,
  FleetSnapshot,
  FrameSource,
  Scenario,
  SceneMode,
  Severity,
  Task,
  TaskStatus,
  TaskType,
  TimelineEntry,
  Truck,
  WsMessage,
} from '../contracts'
import { sampleReadings } from '../telemetry/samples'

export interface LampStates {
  headlight: boolean
  lock: boolean
  load: boolean
  fan: boolean
  cloud: boolean
}

export interface DispatchState {
  connection: 'connecting' | 'online' | 'offline'
  mode: string | null
  serverTime: string | null
  trucks: Truck[]
  tasks: Task[]
  timeline: TimelineEntry[]
  lastSeq: number | null
}

export function initialDispatchState(): DispatchState {
  return {
    connection: 'connecting',
    mode: null,
    serverTime: null,
    trucks: [],
    tasks: [],
    timeline: [],
    lastSeq: null,
  }
}

export function lampStates(mask: number): LampStates {
  const value = Number.isFinite(mask) ? Math.max(0, Math.trunc(mask)) : 0
  return {
    headlight: (value & 1) !== 0,
    lock: (value & 2) !== 0,
    load: (value & 4) !== 0,
    fan: (value & 8) !== 0,
    cloud: (value & 16) !== 0,
  }
}

export function composeLampMask(input: {
  headlight: boolean
  motorArmed: boolean
  actuatorMode: ActuatorMode
  fanPct: number
  cloudLamp: boolean
}): number {
  let mask = 0
  if (input.headlight) mask |= 1
  if (!input.motorArmed) mask |= 2
  if (input.actuatorMode === 'LOAD' || input.actuatorMode === 'DUMP') mask |= 4
  if (input.fanPct > 0) mask |= 8
  if (input.cloudLamp) mask |= 16
  return mask
}

const sourceLabels: Record<string, string> = {
  iotda_shadow: 'IoTDA 影子',
  sim: '孪生仿真',
  local_sample: '本机样例',
}

export function sourceLabel(kind: string): string {
  return sourceLabels[kind] ?? kind
}

const taskStatusLabels: Record<TaskStatus, string> = {
  IDLE: '待命',
  TO_LOAD: '前往装料',
  LOADING: '装料中',
  HAULING: '运输中',
  DUMPING: '卸料中',
  COMPLETED: '已完成',
  SAFETY_HOLD: '安全锁定',
}

export function taskStatusLabel(status: TaskStatus | null | undefined): string {
  return status ? (taskStatusLabels[status] ?? status) : '无任务'
}

const taskTypeLabels: Record<TaskType, string> = {
  HAUL: '运石任务',
  INSPECT: '巡检任务',
}

export function taskTypeLabel(type: TaskType): string {
  return taskTypeLabels[type] ?? type
}

/**
 * 用服务端时间锚点校正本地流逝。到零只表示等待服务推进，不在客户端自行改状态。
 */
export function dwellRemainingMs(
  dwellUntil: string | null | undefined,
  serverTime: string | null | undefined,
  anchoredAtMs: number,
  nowMs: number,
): number | null {
  if (!dwellUntil || !serverTime) return null
  const deadline = Date.parse(dwellUntil)
  const server = Date.parse(serverTime)
  if (!Number.isFinite(deadline) || !Number.isFinite(server)) return null
  const elapsed = Math.max(0, nowMs - anchoredAtMs)
  return Math.max(0, deadline - server - elapsed)
}

const severityLabels: Record<Severity, string> = {
  HIGH: '高危',
  CRITICAL: '严重',
}

export function severityLabel(severity: Severity): string {
  return severityLabels[severity] ?? severity
}

const scenarioLabels: Record<Scenario, string> = {
  ADAS: '矿道避障',
  DMS: '驾驶监测',
  HELMET: '安全帽',
}

export function scenarioLabel(scenario: Scenario): string {
  return scenarioLabels[scenario] ?? scenario
}

const frameSourceLabels: Record<FrameSource, string> = {
  camera: '相机',
  sample: '样例回放',
  twin: '孪生画面',
}

export function frameSourceLabel(source: FrameSource | null | undefined): string {
  return source ? (frameSourceLabels[source] ?? source) : '未知来源'
}

const sceneModeLabels: Record<SceneMode, string> = {
  reality: '现实',
  twin: '孪生',
}

export function sceneModeLabel(mode: SceneMode | null | undefined): string {
  return mode ? (sceneModeLabels[mode] ?? mode) : '未上报'
}

const cameraFacingLabels: Record<CameraFacing, string> = {
  front: '前摄',
  rear: '后摄',
}

export function cameraFacingLabel(facing: CameraFacing | null | undefined): string {
  return facing ? (cameraFacingLabels[facing] ?? facing) : '未上报'
}

/** 车机当前画面来源的组合标签；旧客户端未上报时退回 frame_source。 */
export function tabletSourceLabel(tablet: {
  frame_source: FrameSource | null
  scene_mode?: SceneMode | null
  camera_facing?: CameraFacing | null
}): string {
  const parts: string[] = []
  if (tablet.scene_mode) parts.push(sceneModeLabel(tablet.scene_mode))
  if (tablet.camera_facing) parts.push(cameraFacingLabel(tablet.camera_facing))
  if (parts.length) return parts.join(' · ')
  return frameSourceLabel(tablet.frame_source)
}

const eventTypeLabels: Record<EventType, string> = {
  ADAS_COLLISION_RISK: '近距碰撞风险',
  DMS_DRIVER_ALERT: '驾驶员行为告警',
  NO_HELMET: '未戴安全帽',
}

export function eventTypeLabel(type: EventType): string {
  return eventTypeLabels[type] ?? type
}

/** 离线兜底：无孪生服务时按本机样例与本机时间展示两辆车。 */
export function offlineTrucks(nowIso: string): Truck[] {
  const sample = sampleReadings[0]
  const basePolicy = { auto_headlight: true, auto_fan: true, speed_limit_pct: 100 }
  const source = { kind: 'local_sample', observed_at: nowIso, reported_at: nowIso, age_ms: 0 }
  const tablet = { online: false, last_heartbeat_at: null, scenario: null, frame_source: null }
  const demoLamps = composeLampMask({
    headlight: false,
    motorArmed: false,
    actuatorMode: 'IDLE',
    fanPct: 0,
    cloudLamp: false,
  })
  const simFanPct = 13
  const simLamps = composeLampMask({
    headlight: false,
    motorArmed: true,
    actuatorMode: 'IDLE',
    fanPct: simFanPct,
    cloudLamp: false,
  })
  return [
    {
      truck_id: 'DEMO-01',
      kind: 'real',
      device_id: null,
      online: false,
      telemetry: {
        Temp: sample.temperatureC,
        Humi: sample.relativeHumidityPct,
        LightPct: 62,
        AmbientOn: true,
        MotorArmed: false,
        SpeedPct: 0,
        FanPct: 0,
        ActuatorMode: 'IDLE',
        SafetyHold: false,
        LampMask: demoLamps,
      },
      telemetry_source: { ...source },
      policy: { ...basePolicy },
      zones: [],
      tablet: { ...tablet },
      task: null,
      last_alert: null,
    },
    {
      truck_id: 'SIM-02',
      kind: 'sim',
      device_id: null,
      online: false,
      telemetry: {
        Temp: 32,
        Humi: 49,
        LightPct: 88,
        AmbientOn: false,
        MotorArmed: true,
        SpeedPct: -40,
        FanPct: simFanPct,
        ActuatorMode: 'IDLE',
        SafetyHold: false,
        LampMask: simLamps,
      },
      telemetry_source: { ...source },
      policy: { ...basePolicy },
      zones: [],
      tablet: { ...tablet },
      task: null,
      last_alert: null,
    },
  ]
}

function sortTasks(tasks: Task[]): Task[] {
  return [...tasks].sort((left, right) => right.created_at.localeCompare(left.created_at))
}

function upsertTask(tasks: Task[], incoming: Task): Task[] {
  const index = tasks.findIndex((task) => task.task_id === incoming.task_id)
  if (index >= 0) {
    const next = [...tasks]
    next[index] = incoming
    return next
  }
  return sortTasks([...tasks, incoming])
}

function upsertTimeline(entries: TimelineEntry[], incoming: TimelineEntry[]): TimelineEntry[] {
  const byId = new Map<string, TimelineEntry>()
  for (const entry of entries) byId.set(entry.event_id, entry)
  for (const entry of incoming) {
    if (!byId.has(entry.event_id)) byId.set(entry.event_id, entry)
  }
  return [...byId.values()].sort((left, right) => {
    const leftAt = left.received_at || left.occurred_at
    const rightAt = right.received_at || right.occurred_at
    return rightAt.localeCompare(leftAt)
  })
}

export function timelineFromAlert(alert: AlertRecord): TimelineEntry {
  return {
    ...alert.event,
    received_at: alert.received_at,
    task_status: alert.task_status,
    hold_triggered: alert.task_status === 'SAFETY_HOLD',
    commands: alert.commands,
  }
}

function mergeTruckTasks(tasks: Task[], trucks: Truck[]): Task[] {
  let next = tasks
  for (const truck of trucks) {
    if (truck.task) next = upsertTask(next, truck.task)
  }
  return next
}

export function applyFleetSnapshot(state: DispatchState, snapshot: FleetSnapshot): DispatchState {
  return {
    ...state,
    mode: snapshot.mode,
    serverTime: snapshot.server_time,
    trucks: snapshot.trucks,
    tasks: mergeTruckTasks(state.tasks, snapshot.trucks),
  }
}

export function applyTaskList(state: DispatchState, tasks: Task[]): DispatchState {
  return { ...state, tasks: sortTasks(tasks) }
}

export function applyTimeline(state: DispatchState, entries: TimelineEntry[]): DispatchState {
  return { ...state, timeline: upsertTimeline(state.timeline, entries) }
}

export function markOffline(state: DispatchState, nowIso: string): DispatchState {
  return {
    ...state,
    connection: 'offline',
    mode: null,
    serverTime: nowIso,
    trucks: offlineTrucks(nowIso),
    tasks: [],
    timeline: [],
    lastSeq: null,
  }
}

export interface WsApplyResult {
  state: DispatchState
  resync: boolean
}

export function applyWsMessage(state: DispatchState, message: WsMessage): WsApplyResult {
  if (state.lastSeq !== null && message.seq <= state.lastSeq) return { state, resync: false }
  if (message.type === 'hello') {
    if (state.lastSeq !== null) return { state, resync: false }
    return {
      state: {
        ...state,
        connection: 'online',
        mode: message.data.mode,
        serverTime: message.server_time,
        trucks: message.data.trucks,
        tasks: mergeTruckTasks(state.tasks, message.data.trucks),
        lastSeq: message.seq,
      },
      resync: false,
    }
  }

  if (state.lastSeq === null) return { state, resync: false }
  const resync = message.seq > state.lastSeq + 1
  const base: DispatchState = { ...state, lastSeq: message.seq, serverTime: message.server_time }

  if (message.type === 'fleet.update') {
    return {
      state: {
        ...base,
        trucks: message.data.trucks,
        tasks: mergeTruckTasks(base.tasks, message.data.trucks),
      },
      resync,
    }
  }

  if (message.type === 'task.update') {
    const task = message.data.task
    return {
      state: {
        ...base,
        tasks: upsertTask(base.tasks, task),
        trucks: base.trucks.map((truck) =>
          truck.truck_id === task.truck_id ? { ...truck, task } : truck,
        ),
      },
      resync,
    }
  }

  if (message.type === 'alert') {
    const alert = message.data
    const entry = timelineFromAlert(alert)
    return {
      state: {
        ...base,
        timeline: upsertTimeline(base.timeline, [entry]),
        trucks: base.trucks.map((truck) =>
          truck.truck_id === alert.truck_id ? { ...truck, last_alert: alert } : truck,
        ),
      },
      resync,
    }
  }

  return { state: base, resync }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

export function parseWsMessage(raw: unknown): WsMessage | null {
  let value: unknown = raw
  if (typeof raw === 'string') {
    try {
      value = JSON.parse(raw)
    } catch {
      return null
    }
  }
  if (!isRecord(value)) return null
  const { type, seq, server_time: serverTime, data } = value
  if (typeof type !== 'string' || typeof seq !== 'number' || !Number.isFinite(seq)) return null
  if (typeof serverTime !== 'string' || !isRecord(data)) return null
  if (type === 'hello') {
    if (typeof data.mode !== 'string' || !Array.isArray(data.trucks)) return null
  } else if (type === 'fleet.update') {
    if (!Array.isArray(data.trucks)) return null
  } else if (type === 'task.update') {
    if (!isRecord(data.task) || typeof data.task.task_id !== 'string') return null
  } else if (type === 'alert') {
    if (
      typeof data.truck_id !== 'string' ||
      !isRecord(data.event) ||
      typeof data.event.event_id !== 'string'
    ) {
      return null
    }
  } else if (type === 'camera.link') {
    if (typeof data.truck_id !== 'string') return null
  } else {
    return null
  }
  return value as unknown as WsMessage
}

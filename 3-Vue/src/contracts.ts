// SmartMine Co-Pilot v0.2 跨端契约（docs/smartmine-contract.md）在 Vue 侧的纯类型定义。
// 这里不依赖 Three、DOM 或 Vue，供仿真、调度与遥测模块共享。

export type TruckId = 'DEMO-01' | 'SIM-02'
export const TRUCK_IDS: readonly TruckId[] = ['DEMO-01', 'SIM-02']

export type ZoneId = 'DARK_ZONE' | 'LOAD_ZONE' | 'DUMP_ZONE' | 'RAMP_ZONE'
export type ZoneEventKind = 'enter' | 'exit'

export type TaskType = 'HAUL' | 'INSPECT'
export type TaskStatus =
  | 'IDLE'
  | 'TO_LOAD'
  | 'LOADING'
  | 'HAULING'
  | 'DUMPING'
  | 'COMPLETED'
  | 'SAFETY_HOLD'

export type ActuatorMode = 'IDLE' | 'LOAD' | 'DUMP' | 'ALARM'
export type Scenario = 'ADAS' | 'DMS' | 'HELMET'
export type EventType = 'ADAS_COLLISION_RISK' | 'DMS_DRIVER_ALERT' | 'NO_HELMET'
export type Severity = 'HIGH' | 'CRITICAL'
export type FrameSource = 'camera' | 'sample' | 'twin'
export type SceneMode = 'reality' | 'twin'
export type CameraFacing = 'front' | 'rear'
export type CommandName =
  | 'AmbientStrip'
  | 'CarEnable'
  | 'VehicleMotion'
  | 'ActuatorAction'
  | 'EdgePolicy'
  | 'BuzzerControl'
export type CommandStatus = 'applied' | 'confirmed' | 'rejected' | 'failed'

export interface TelemetryValues {
  Temp: number
  Humi: number
  LightPct: number
  AmbientOn: boolean
  MotorArmed: boolean
  SpeedPct: number
  FanPct: number
  ActuatorMode: ActuatorMode
  SafetyHold: boolean
  LampMask: number
  BuzzerEnabled?: boolean
  BuzzerActive?: boolean
  BuzzerAlarmActive?: boolean
}

export interface TelemetrySource {
  kind: string
  observed_at: string
  reported_at: string | null
  age_ms: number
}

export interface EdgePolicy {
  auto_headlight: boolean
  auto_fan: boolean
  speed_limit_pct: number
}

export interface TabletState {
  online: boolean
  last_heartbeat_at: string | null
  scenario: Scenario | null
  frame_source: FrameSource | null
  scene_mode?: SceneMode | null
  camera_facing?: CameraFacing | null
}

export interface TaskHistoryEntry {
  status: TaskStatus
  at: string
  event: string
}

export interface Task {
  task_id: string
  truck_id: TruckId
  task_type: TaskType
  status: TaskStatus
  created_at: string
  updated_at: string
  held_from: TaskStatus | null
  duration_s: number | null
  history: TaskHistoryEntry[]
  objective?: {
    stops: Array<{
      zone: 'LOAD_ZONE' | 'DARK_ZONE' | 'RAMP_ZONE' | 'DUMP_ZONE'
      action: 'LOAD' | 'DUMP' | 'IDLE'
      dwell_s: number
    }>
  }
}

export interface DetectionEvent {
  event_id: string
  truck_id: TruckId
  scenario: Scenario
  event_type: EventType
  severity: Severity
  label?: string | null
  confidence?: number | null
  distance_m?: number | null
  bbox?: [number, number, number, number] | null
  frame_source?: FrameSource | null
  scene_mode?: SceneMode | null
  camera_facing?: CameraFacing | null
  frame_id?: string | null
  occurred_at: string
  debounce?: {
    confirm_frames: number
    cooldown_ms: number
    suppressed_count: number
  }
}

export interface CommandResult {
  command_name: CommandName
  paras: Record<string, unknown>
  status: CommandStatus
  result_code?: number
  error_code?: string
}

export interface AlertRecord {
  truck_id: TruckId
  event: DetectionEvent
  received_at: string
  task_status: TaskStatus | null
  commands: CommandResult[]
}

export interface TimelineEntry extends DetectionEvent {
  received_at: string
  task_status: TaskStatus | null
  hold_triggered?: boolean
  commands: CommandResult[]
}

export interface Truck {
  truck_id: TruckId
  kind: 'real' | 'sim' | string
  device_id: string | null
  online: boolean
  telemetry: TelemetryValues
  program_motion?: {
    left: number
    right: number
    armed: boolean
    safetyHold: boolean
    route?: {
      task_id: string
      goal: string | null
      phase: 'planning' | 'enroute' | 'turning' | 'arrived' | 'dwell'
      waypoint_index: number
      waypoint_count: number
      remaining_m: number
      pose: { x: number; z: number; heading: number }
      target: { x: number; z: number }
      arrived: boolean
      stop_index: number
      stop_count: number
      speed_limit_pct: number
    } | null
  } | null
  telemetry_source: TelemetrySource
  policy: EdgePolicy
  zones: ZoneId[]
  tablet: TabletState
  task: Task | null
  last_alert: AlertRecord | null
}

export interface FleetSnapshot {
  server_time: string
  mode: string
  trucks: Truck[]
}

export interface TaskListResponse {
  tasks: Task[]
}

export interface EventListResponse {
  truck_id: TruckId
  events: TimelineEntry[]
}

export interface TelemetrySample {
  ts: string
  reported_at: string | null
  source: string
  values: TelemetryValues
}

export interface TelemetryHistory {
  truck_id: TruckId
  interval_ms: number
  samples: TelemetrySample[]
}

export interface GeofenceEventRequest {
  zone: ZoneId
  event: ZoneEventKind
  at: string
  position?: { x: number; y: number; z: number }
}

export interface GeofenceResponse {
  accepted: boolean
  truck_id: TruckId
  zones: ZoneId[]
  task_status: TaskStatus | null
  commands: CommandResult[]
}

export interface WsBase {
  seq: number
  server_time: string
}

export type WsMessage =
  | (WsBase & { type: 'hello'; data: { mode: string; trucks: Truck[] } })
  | (WsBase & { type: 'fleet.update'; data: { trucks: Truck[] } })
  | (WsBase & { type: 'task.update'; data: { task: Task } })
  | (WsBase & { type: 'alert'; data: AlertRecord })
  | (WsBase & {
      type: 'camera.link'
      data: { truck_id: TruckId; cab_frame_id: string; road_frame_id: string; captured_at: string }
    })

export interface ErrorEnvelope {
  error: {
    code: string
    message: string
    details?: Record<string, unknown>
  }
}

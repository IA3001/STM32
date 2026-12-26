export const roadIds = ['MAIN', 'BYPASS'] as const
export const lightValues = ['ON', 'OFF'] as const
export const simulationRates = [0, 1, 2, 4] as const

export type RoadId = typeof roadIds[number]
export type LightValue = typeof lightValues[number]
export type SimulationRate = typeof simulationRates[number]
export type MineNode = RoadId | 'LOAD' | 'UNLOAD' | 'STAGING' | 'PARK' | 'FORK'
export type PpeResult = 'UNKNOWN' | 'SUSPECTED_NO_HELMET' | 'WORN'
export type TaskPhase =
  | 'WAIT_ASSIGN' | 'TO_LOAD' | 'LOADING' | 'WAIT_DRIVER' | 'HAULING'
  | 'WAIT_ROUTE' | 'WAIT_UNLOAD' | 'UNLOADING' | 'DONE'

export interface DispatchTask {
  task_id: string
  vehicle_id: string | null
  check_id: string | null
  phase: TaskPhase
  last_sample: number
  ppe_result: PpeResult
  departure_area_clear: boolean | null
}

export interface SimulationCar {
  vehicle_id: string
  node: MineNode
  task_id: string | null
  move: { to: MineNode; p: number; duration: number } | null
}

export interface MineState {
  runId: string
  clock: number
  rate: SimulationRate
  cars: SimulationCar[]
  tasks: Record<string, DispatchTask>
  queue: string[]
  load: string | null
  unload: string | null
  reason: string
  closed: RoadId[]
  path: [seconds: number, nodes: MineNode[]] | null
  source: 'test_fixture' | 'android_camera'
  log: [timestamp: number, message: string][]
}

export type MineRequest =
  | [operation: 'state' | 'tasks' | 'approve' | 'reset']
  | [operation: 'rate', value: SimulationRate]
  | [operation: 'road', value: RoadId]
  | [operation: 'lane', value: boolean]
  | [operation: 'vision-events', value: PpeResult]

export type VehicleField = 'Temp' | 'Humi' | 'Lumi' | 'carSpd' | 'btrNum' | 'egnSt' | 'lampSt'

export interface DeviceShadow {
  configured: true
  deviceId: string
  sampleTime: string | null
  properties: Partial<Record<VehicleField, string | number | boolean | null>>
}

export type VehicleState = DeviceShadow | { configured: false }
export type LightReply = { status: 'acknowledged' | 'pending' | 'rejected' }
export type ApiError = { error: string }

export type Point = [x: number, z: number]

export interface MineMap {
  nodes: Record<MineNode, Point>
  roads: [from: MineNode, to: MineNode, seconds: number, via: Point[]][]
}

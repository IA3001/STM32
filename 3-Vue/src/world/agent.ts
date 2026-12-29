import type { GeofenceEventRequest, Task, TruckId, ZoneId } from '../contracts'
import { approachPose, CRUISE_BASE_SPEED, CruiseController, instructionForTask, type CruisePose } from './cruise'
import { GeofenceTracker, zoneSpeedLimitPct, type GeofenceChange } from './geofence'

export interface TruckAgentOptions {
  truckId: TruckId
  initialPose: CruisePose
  reportGeofence: (truckId: TruckId, event: GeofenceEventRequest) => Promise<unknown>
  onReportError?: (error: unknown, change: GeofenceChange) => void
  clock?: () => string
}

export interface TruckAgentStepOptions {
  /** 服务端保存的 EdgePolicy.speed_limit_pct，和本地围栏限速取较小值。 */
  serverLimitPct?: number
}

const GROUND_Y = 0.07

/**
 * 单辆车的纯逻辑代理：负责自动巡航、电子围栏判定与上报、本地限速提示。
 * Three 场景只读取 pose / cruising，不反向依赖渲染对象。
 */
export function createTruckAgent(options: TruckAgentOptions) {
  const { truckId, reportGeofence, onReportError } = options
  const clock = options.clock ?? (() => new Date().toISOString())
  const cruise = new CruiseController(options.initialPose)
  const tracker = new GeofenceTracker(truckId)
  let cruising = true
  let pose: CruisePose = cruise.position
  let task: Task | null = null
  let serverLimitPct = 100

  function report(change: GeofenceChange) {
    const payload: GeofenceEventRequest = {
      zone: change.zone,
      event: change.event,
      at: change.at,
      position: { x: change.position.x, y: change.position.y, z: change.position.z },
    }
    try {
      void Promise.resolve(reportGeofence(truckId, payload)).catch((error: unknown) =>
        onReportError?.(error, change),
      )
    } catch (error) {
      onReportError?.(error, change)
    }
  }

  function track(pose: CruisePose) {
    const changes = tracker.update({ x: pose.x, y: GROUND_Y, z: pose.z }, clock())
    for (const change of changes) report(change)
    return changes
  }

  return {
    get pose(): CruisePose {
      return pose
    },
    get cruising(): boolean {
      return cruising
    },
    get activeZones(): ZoneId[] {
      return tracker.activeZones
    },
    get speedLimitPct(): number {
      return Math.min(zoneSpeedLimitPct(tracker.activeZones), serverLimitPct)
    },
    get task(): Task | null {
      return task
    },

    setTask(next: Task | null) {
      task = next
    },

    /** 手动驾驶接管：后续 step 不再移动车辆，但仍跟踪围栏。 */
    setManualPose(next: CruisePose) {
      cruising = false
      pose = { ...next }
      track(pose)
    },

    /** 恢复自动巡航，从车辆当前位置继续沿环路前进。 */
    setCruising(next: boolean) {
      if (next === cruising) return
      if (next) cruise.sync(pose)
      cruising = next
    },

    step(dt: number, stepOptions: TruckAgentStepOptions = {}) {
      if (stepOptions.serverLimitPct !== undefined) {
        serverLimitPct = stepOptions.serverLimitPct
      }
      if (cruising) {
        const instruction = instructionForTask(task)
        if (instruction.kind !== 'hold' && dt > 0) {
          const path = cruise.position
          const speed = CRUISE_BASE_SPEED * this.speedLimitPct / 100
          pose = Math.hypot(path.x - pose.x, path.z - pose.z) > 0.001
            ? approachPose(pose, path, speed * dt)
            : cruise.step(dt, instruction, this.speedLimitPct)
        }
        track(pose)
      }
      return pose
    },
  }
}

export type TruckAgent = ReturnType<typeof createTruckAgent>

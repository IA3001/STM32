import type { Task } from '../contracts'
import { zonesAt } from './geofence'
import { ROAD_NODES } from './roadNetwork'

export interface PathPoint {
  x: number
  z: number
}

export interface CruisePose extends PathPoint {
  /** 车辆 rotation.y；车头是车辆局部 -Z，与 mine/truck.ts 一致。 */
  heading: number
}

export type StopZoneId = 'LOAD_ZONE' | 'DUMP_ZONE'

export type CruiseInstruction =
  | { kind: 'hold' }
  | { kind: 'patrol' }
  | { kind: 'stop-at'; zone: StopZoneId }

/** 矿区环路基础巡航速度（m/s）。 */
export const CRUISE_BASE_SPEED = 4

// 矿区环路矩形：北侧路 z=8.5（东行）、东侧路 x=29.8（下行）、
// 东侧分支 z=-11（西行经过装料/卸料位）、西侧主路 x=0（上行）。
export const LOOP_PATH: readonly PathPoint[] = [
  ROAD_NODES.WEST_NORTH,
  ROAD_NODES.EAST_NORTH,
  ROAD_NODES.EAST_SOUTH,
  ROAD_NODES.WEST_SOUTH,
]

interface PathSegment {
  start: PathPoint
  end: PathPoint
  length: number
  offset: number
  dx: number
  dz: number
}

const segments: PathSegment[] = LOOP_PATH.map((start, index) => {
  const end = LOOP_PATH[(index + 1) % LOOP_PATH.length] as PathPoint
  return {
    start,
    end,
    length: Math.hypot(end.x - start.x, end.z - start.z),
    offset: 0,
    dx: end.x - start.x,
    dz: end.z - start.z,
  }
})
let runningOffset = 0
for (const segment of segments) {
  segment.offset = runningOffset
  runningOffset += segment.length
}
export const LOOP_LENGTH = runningOffset

const STOP_EPSILON = 0.02

export const STOP_POINTS: Record<StopZoneId, PathPoint> = {
  LOAD_ZONE: ROAD_NODES.LOAD_ZONE,
  DUMP_ZONE: ROAD_NODES.DUMP_ZONE,
}

function headingForDirection(dx: number, dz: number): number {
  // 用 0 - dx 避免 dx 为 0 时产生 -0，atan2(-0, -dz) 会把正北方向算成 -π。
  return Math.atan2(0 - dx, 0 - dz)
}

export function approachPose(from: CruisePose, to: CruisePose, maxDistance: number): CruisePose {
  const distance = Math.hypot(to.x - from.x, to.z - from.z)
  if (distance <= maxDistance || distance < 0.001) return to
  const fraction = maxDistance / distance
  return {
    x: from.x + (to.x - from.x) * fraction,
    z: from.z + (to.z - from.z) * fraction,
    heading: headingForDirection(to.x - from.x, to.z - from.z),
  }
}

export function samplePathPose(distance: number): CruisePose {
  const wrapped = ((distance % LOOP_LENGTH) + LOOP_LENGTH) % LOOP_LENGTH
  for (const segment of segments) {
    const end = segment.offset + segment.length
    if (wrapped < end || segment === segments.at(-1)) {
      const t = Math.min(1, Math.max(0, (wrapped - segment.offset) / segment.length))
      return {
        x: segment.start.x + segment.dx * t,
        z: segment.start.z + segment.dz * t,
        heading: headingForDirection(segment.dx, segment.dz),
      }
    }
  }
  const first = segments[0] as PathSegment
  return { x: first.start.x, z: first.start.z, heading: headingForDirection(first.dx, first.dz) }
}

function projectOntoLoop(x: number, z: number): number {
  let bestDistanceSq = Number.POSITIVE_INFINITY
  let bestS = 0
  for (const segment of segments) {
    const lengthSq = segment.length * segment.length
    const t = Math.min(
      1,
      Math.max(0, ((x - segment.start.x) * segment.dx + (z - segment.start.z) * segment.dz) / lengthSq),
    )
    const px = segment.start.x + segment.dx * t
    const pz = segment.start.z + segment.dz * t
    const distanceSq = (x - px) ** 2 + (z - pz) ** 2
    if (distanceSq < bestDistanceSq) {
      bestDistanceSq = distanceSq
      bestS = segment.offset + segment.length * t
    }
  }
  return bestS
}

export function pathDistanceForZone(zone: StopZoneId): number {
  const point = STOP_POINTS[zone]
  return projectOntoLoop(point.x, point.z)
}

export function instructionForTask(
  task: Pick<Task, 'task_type' | 'status'> | null | undefined,
): CruiseInstruction {
  if (!task) return { kind: 'patrol' }
  if (task.status === 'SAFETY_HOLD') return { kind: 'hold' }
  if (task.task_type === 'INSPECT') {
    return task.status === 'HAULING' ? { kind: 'patrol' } : { kind: 'hold' }
  }
  if (task.status === 'TO_LOAD') return { kind: 'stop-at', zone: 'LOAD_ZONE' }
  if (task.status === 'HAULING') return { kind: 'stop-at', zone: 'DUMP_ZONE' }
  return { kind: 'hold' }
}

/** 纯 TS 环路巡航控制器：只维护沿环路的里程 s 与采样姿态。 */
export class CruiseController {
  private s: number

  constructor(initial: CruisePose) {
    this.s = projectOntoLoop(initial.x, initial.z)
  }

  get position(): CruisePose {
    return samplePathPose(this.s)
  }

  get distanceAlongPath(): number {
    return this.s
  }

  /** 手动驾驶或外部移动车辆后，把巡航起点重新同步到车辆当前位置。 */
  sync(pose: CruisePose) {
    this.s = projectOntoLoop(pose.x, pose.z)
  }

  step(dt: number, instruction: CruiseInstruction, speedLimitPct = 100): CruisePose {
    if (dt <= 0 || instruction.kind === 'hold') return this.position
    const limit = Math.min(100, Math.max(20, speedLimitPct))
    const speed = (CRUISE_BASE_SPEED * limit) / 100
    if (instruction.kind === 'patrol') {
      this.s = (this.s + speed * dt) % LOOP_LENGTH
      return this.position
    }

    const current = this.position
    const target = pathDistanceForZone(instruction.zone)
    const forward = (target - this.s + LOOP_LENGTH) % LOOP_LENGTH
    const inTargetZone = zonesAt(current.x, current.z).includes(instruction.zone)
    // 已经在目标围栏内但越过了停车点（例如手动停在围栏里再开启巡航）：原地等待，不再绕圈。
    if (inTargetZone && forward > LOOP_LENGTH / 2) return current
    if (forward <= STOP_EPSILON) return current
    this.s = (this.s + Math.min(speed * dt, forward)) % LOOP_LENGTH
    return this.position
  }
}

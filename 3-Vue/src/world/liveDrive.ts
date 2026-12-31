import { CRUISE_BASE_SPEED, type CruisePose } from './cruise'

export interface LiveWheelMotion {
  left: number
  right: number
}

export interface LiveProgramRoute {
  task_id?: string
  pose: CruisePose
  arrived: boolean
}

export interface LiveDriveMotion extends LiveWheelMotion {
  armed: boolean
  safetyHold: boolean
  route?: LiveProgramRoute | null
}

const MAX_WHEEL_POWER = 100
// Keep the estimator in the same differential-drive model as the twin
// planner. A steer command changes the wheel difference, not the position
// directly, so the scene must integrate it over time.
const LIVE_TURN_RATE = 1.2
// WebSocket snapshots are discrete while the scene renders continuously.
// Use the server route pose as a bounded correction target so a command
// transition at a corner cannot leave the model drifting away from the road.
const LIVE_SYNC_SPEED = 6
const LIVE_SYNC_TURN_RATE = 2.4
const LIVE_SYNC_POSITION_DEADBAND = 0.8

function clampPower(value: number): number {
  return Math.min(MAX_WHEEL_POWER, Math.max(-MAX_WHEEL_POWER, value))
}

function normalizeAngle(value: number): number {
  return ((((value + Math.PI) % (Math.PI * 2)) + Math.PI * 2) % (Math.PI * 2)) - Math.PI
}

function reconcilePose(predicted: CruisePose, target: CruisePose, dt: number): CruisePose {
  const dx = target.x - predicted.x
  const dz = target.z - predicted.z
  const distance = Math.hypot(dx, dz)
  const maxDistance = LIVE_SYNC_SPEED * dt
  const correctionDistance = Math.max(0, distance - LIVE_SYNC_POSITION_DEADBAND)
  const ratio = distance > 0 ? Math.min(1, correctionDistance / distance, maxDistance / distance) : 0
  const headingDelta = normalizeAngle(target.heading - predicted.heading)
  const headingStep = Math.min(LIVE_SYNC_TURN_RATE * dt, Math.abs(headingDelta))
  return {
    x: predicted.x + dx * ratio,
    z: predicted.z + dz * ratio,
    heading: predicted.heading + Math.sign(headingDelta) * headingStep,
  }
}

/**
 * Estimate the live vehicle pose from the latest signed wheel readback.
 * The estimate is intentionally local to the twin scene because the device
 * readback contains wheel output, but no world position or heading.
 */
export function stepLivePose(pose: CruisePose, motion: LiveWheelMotion, dt: number): CruisePose {
  if (dt <= 0) return { ...pose }

  const left = clampPower(motion.left)
  const right = clampPower(motion.right)
  const average = (left + right) / 2 / MAX_WHEEL_POWER
  const speed = CRUISE_BASE_SPEED * average
  const heading = pose.heading + ((right - left) / (2 * MAX_WHEEL_POWER)) * LIVE_TURN_RATE * dt

  return {
    x: pose.x - Math.sin(heading) * speed * dt,
    z: pose.z - Math.cos(heading) * speed * dt,
    heading,
  }
}

/**
 * Keeps a continuous scene pose for a programmatic drive.
 *
 * The route pose sent by the server is a planning estimate. It is used once
 * when a route becomes visible. Subsequent frames are produced from the
 * latched wheel outputs, which prevents every websocket update from moving
 * the model directly to a new coordinate.
 */
export class ProgramPoseTracker {
  private current: CruisePose | null = null
  private taskId: string | null = null

  reset() {
    this.current = null
    this.taskId = null
  }

  ensure(initial: CruisePose, taskId?: string) {
    if (this.current === null || (taskId !== undefined && taskId !== this.taskId)) {
      this.current = { ...initial }
      this.taskId = taskId ?? null
    }
  }

  step(motion: LiveDriveMotion, dt: number): CruisePose | null {
    if (!motion.route) return this.current ? { ...this.current } : null
    this.ensure(motion.route.pose, motion.route.task_id)
    if (this.current === null) return null
    let predicted = this.current
    if (motion.armed && !motion.safetyHold && (motion.left !== 0 || motion.right !== 0)) {
      predicted = stepLivePose(this.current, motion, dt)
    }
    this.current = dt > 0 ? reconcilePose(predicted, motion.route.pose, dt) : predicted
    return { ...this.current }
  }
}

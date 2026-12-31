import { CRUISE_BASE_SPEED, type CruisePose } from './cruise'

export interface LiveWheelMotion {
  left: number
  right: number
}

export interface LiveProgramRoute {
  pose: CruisePose
  arrived: boolean
}

export interface LiveDriveMotion extends LiveWheelMotion {
  armed: boolean
  safetyHold: boolean
  route?: LiveProgramRoute | null
}

const MAX_WHEEL_POWER = 100
const LIVE_TURN_RATE = 2.4

function clampPower(value: number): number {
  return Math.min(MAX_WHEEL_POWER, Math.max(-MAX_WHEEL_POWER, value))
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

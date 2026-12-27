import { MathUtils, Vector3 } from 'three'
import type { createMine } from './mine'

export type MotionKey = 'forward' | 'back' | 'left' | 'right' | 'brake'
type Interaction = 'approach' | 'board' | 'stop' | 'blocked' | 'exit'

export interface SimulationStatus {
  mode: 'observe' | 'walk' | 'drive'
  speedKmh: number
  interaction: Interaction
}

export interface SimulationStepOptions {
  /** 当前生效的限速百分比（20..100），来自电子围栏或孪生策略。 */
  speedLimitPct?: number
}

const groundHeight = 0.07
const up = new Vector3(0, 1, 0)
const workerRadius = 0.34
const doorReach = 1.35

export function createSimulation({ truck, driver, worker, doorMarker, barriers }: ReturnType<typeof createMine>) {
  let active = false
  let seated = false
  let speed = 0
  let interaction: Interaction = 'approach'
  const candidate = new Vector3()
  const movement = new Vector3()
  const door = new Vector3()
  const local = new Vector3()

  function isClear(x: number, z: number, radius: number) {
    if (x - radius < -38 || x + radius > 43 || z - radius < -40 || z + radius > 19) return false
    return !barriers.some(({ min, max }) => {
      const dx = x - MathUtils.clamp(x, min.x, max.x)
      const dz = z - MathUtils.clamp(z, min.z, max.z)
      return dx * dx + dz * dz < radius * radius
    })
  }

  function canWalkTo(position: Vector3) {
    local.copy(position).sub(truck.position).applyAxisAngle(up, -truck.rotation.y)
    const overlapsTruck = Math.abs(local.x) < 1.31 + workerRadius && Math.abs(local.z) < 2.26 + workerRadius
    return !overlapsTruck && isClear(position.x, position.z, workerRadius)
  }

  function canDriveTo(position: Vector3, heading: number) {
    const dx = 1.1 * Math.sin(heading)
    const dz = 1.1 * Math.cos(heading)
    return isClear(position.x - dx, position.z - dz, 1.32) &&
      isClear(position.x + dx, position.z + dz, 1.32)
  }

  function updateInteraction() {
    door.set(-2.15, 0, -1.03).applyAxisAngle(up, truck.rotation.y).add(truck.position)
    doorMarker.position.copy(door)
    doorMarker.position.y = groundHeight + 0.022
    doorMarker.visible = active && !seated
    worker.visible = !seated
    driver.visible = seated
    if (seated) {
      interaction = speed !== 0 ? 'stop' : canWalkTo(door) ? 'exit' : 'blocked'
    } else {
      interaction = worker.position.distanceToSquared(door) <= doorReach * doorReach ? 'board' : 'approach'
    }
  }

  function walk(dt: number, keys: ReadonlySet<MotionKey>) {
    movement.set(Number(keys.has('right')) - Number(keys.has('left')), 0,
      Number(keys.has('back')) - Number(keys.has('forward')))
    if (movement.lengthSq() === 0) return
    worker.rotation.y = Math.atan2(-movement.x, -movement.z)
    movement.setLength(3.4 * dt)
    candidate.copy(worker.position)
    candidate.x += movement.x
    if (canWalkTo(candidate)) worker.position.x = candidate.x
    candidate.copy(worker.position)
    candidate.z += movement.z
    if (canWalkTo(candidate)) worker.position.z = candidate.z
  }

  function drive(dt: number, keys: ReadonlySet<MotionKey>, speedLimitPct: number) {
    const limit = MathUtils.clamp(speedLimitPct, 20, 100) / 100
    const forward = keys.has('forward')
    const reverse = keys.has('back')
    const target = keys.has('brake') || forward === reverse ? 0 : forward ? 7 * limit : -3 * limit
    const deceleration = keys.has('brake') ? 12 : 4
    const rate = target === 0 || target * speed < 0 ? deceleration : 3.6
    speed += MathUtils.clamp(target - speed, -rate * dt, rate * dt)
    if (Math.abs(speed) < 0.01) speed = 0
    if (speed === 0) return

    const steer = Number(keys.has('left')) - Number(keys.has('right'))
    const heading = truck.rotation.y + steer * speed * 0.24 * dt
    movement.set(0, 0, -speed * dt).applyAxisAngle(up, heading)
    candidate.copy(truck.position).add(movement)
    if (canDriveTo(candidate, heading)) {
      truck.position.copy(candidate)
      truck.rotation.y = heading
    } else {
      speed = 0
    }
  }

  updateInteraction()

  return {
    status(): SimulationStatus {
      return {
        mode: active ? (seated ? 'drive' : 'walk') : 'observe',
        speedKmh: Math.ceil(Math.abs(speed) * 3.6),
        interaction,
      }
    },
    get subject() {
      return seated ? truck : worker
    },
    setActive(next: boolean) {
      active = next
      if (!active) speed = 0
      updateInteraction()
    },
    stop() {
      speed = 0
      updateInteraction()
    },
    interact() {
      if (!active) return false
      if (interaction === 'board') {
        seated = true
      } else if (interaction === 'exit') {
        worker.position.copy(door)
        worker.rotation.y = truck.rotation.y
        seated = false
      } else {
        return false
      }
      updateInteraction()
      return true
    },
    step(dt: number, keys: ReadonlySet<MotionKey>, options: SimulationStepOptions = {}) {
      if (!active) return
      if (seated) drive(dt, keys, options.speedLimitPct ?? 100)
      else walk(dt, keys)
      updateInteraction()
    },
  }
}

import type { ScenePosition } from './geofence'

type Actor = { position: ScenePosition; rotation: { y: number } }
interface SimulationInput {
  truck: Actor
  worker: Actor & { visible: boolean }
  driver: { visible: boolean }
  doorMarker: { position: ScenePosition; visible: boolean }
  barriers: readonly { min: ScenePosition; max: ScenePosition }[]
}

const clamp = (value: number, min: number, max: number) => Math.max(min, Math.min(max, value))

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
  hold?: boolean
}

const groundHeight = 0.07
const workerRadius = 0.34
const doorReach = 1.35

export function createSimulation({ truck, driver, worker, doorMarker, barriers }: SimulationInput) {
  let active = false
  let seated = false
  let speed = 0
  let interaction: Interaction = 'approach'
  const door: ScenePosition = { x: 0, y: groundHeight, z: 0 }

  function isClear(x: number, z: number, radius: number) {
    if (x - radius < -38 || x + radius > 43 || z - radius < -40 || z + radius > 19) return false
    return !barriers.some(({ min, max }) => {
      const dx = x - clamp(x, min.x, max.x)
      const dz = z - clamp(z, min.z, max.z)
      return dx * dx + dz * dz < radius * radius
    })
  }

  function canWalkTo(position: ScenePosition) {
    const dx = position.x - truck.position.x
    const dz = position.z - truck.position.z
    const cosine = Math.cos(truck.rotation.y)
    const sine = Math.sin(truck.rotation.y)
    const overlapsTruck = Math.abs(dx * cosine - dz * sine) < 1.31 + workerRadius &&
      Math.abs(dx * sine + dz * cosine) < 2.26 + workerRadius
    return !overlapsTruck && isClear(position.x, position.z, workerRadius)
  }

  function canDriveTo(position: ScenePosition, heading: number) {
    const dx = 1.1 * Math.sin(heading)
    const dz = 1.1 * Math.cos(heading)
    return isClear(position.x - dx, position.z - dz, 1.32) &&
      isClear(position.x + dx, position.z + dz, 1.32)
  }

  function updateInteraction() {
    const cosine = Math.cos(truck.rotation.y)
    const sine = Math.sin(truck.rotation.y)
    door.x = truck.position.x - 2.15 * cosine - 1.03 * sine
    door.z = truck.position.z + 2.15 * sine - 1.03 * cosine
    Object.assign(doorMarker.position, door)
    doorMarker.position.y = groundHeight + 0.022
    doorMarker.visible = active && !seated
    worker.visible = !seated
    driver.visible = seated
    if (seated) {
      interaction = speed !== 0 ? 'stop' : canWalkTo(door) ? 'exit' : 'blocked'
    } else {
      interaction = ((worker.position.x - door.x) ** 2 + (worker.position.z - door.z) ** 2) <= doorReach * doorReach ? 'board' : 'approach'
    }
  }

  function walk(dt: number, keys: ReadonlySet<MotionKey>) {
    const dx = Number(keys.has('right')) - Number(keys.has('left'))
    const dz = Number(keys.has('back')) - Number(keys.has('forward'))
    const length = Math.hypot(dx, dz)
    if (!length) return
    worker.rotation.y = Math.atan2(-dx, -dz)
    const stride = 3.4 * dt / length
    const xStep = { ...worker.position, x: worker.position.x + dx * stride }
    if (canWalkTo(xStep)) worker.position.x = xStep.x
    const zStep = { ...worker.position, z: worker.position.z + dz * stride }
    if (canWalkTo(zStep)) worker.position.z = zStep.z
  }

  function drive(dt: number, keys: ReadonlySet<MotionKey>, speedLimitPct: number) {
    const limit = clamp(speedLimitPct, 20, 100) / 100
    const forward = keys.has('forward')
    const reverse = keys.has('back')
    const target = keys.has('brake') || forward === reverse ? 0 : forward ? 7 * limit : -3 * limit
    const deceleration = keys.has('brake') ? 12 : 4
    const rate = target === 0 || target * speed < 0 ? deceleration : 3.6
    speed += clamp(target - speed, -rate * dt, rate * dt)
    if (Math.abs(speed) < 0.01) speed = 0
    if (speed === 0) return

    const steer = Number(keys.has('left')) - Number(keys.has('right'))
    const heading = truck.rotation.y + steer * speed * 0.24 * dt
    const candidate = {
      x: truck.position.x - Math.sin(heading) * speed * dt,
      y: truck.position.y,
      z: truck.position.z - Math.cos(heading) * speed * dt,
    }
    if (canDriveTo(candidate, heading)) {
      Object.assign(truck.position, candidate)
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
    get seated() {
      return seated
    },
    get subject() {
      return seated ? truck : worker
    },
    setActive(next: boolean) {
      active = next
      if (!active) speed = 0
      updateInteraction()
    },
    beginDriving() {
      active = true
      seated = true
      speed = 0
      updateInteraction()
    },
    endDriving() {
      speed = 0
      updateInteraction()
      if (seated && interaction !== 'blocked') {
        Object.assign(worker.position, door)
        worker.rotation.y = truck.rotation.y
      }
      active = false
      seated = false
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
        Object.assign(worker.position, door)
        worker.rotation.y = truck.rotation.y
        seated = false
      } else {
        return false
      }
      updateInteraction()
      return true
    },
    step(dt: number, keys: ReadonlySet<MotionKey>, options: SimulationStepOptions = {}) {
      if (active && seated) {
        if (options.hold) speed = 0
        else drive(dt, keys, options.speedLimitPct ?? 100)
      } else if (active) {
        walk(dt, keys)
      }
      updateInteraction()
    },
  }
}

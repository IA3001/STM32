import { TRUCK_IDS, type Truck, type TruckId } from '../contracts'

export type MineConnection = 'connecting' | 'offline' | 'mock' | 'live'
export type DriveSource = 'automatic' | 'manual' | 'paused'
type PauseReason = 'released' | 'operator' | 'focus' | 'expired' | 'link' | 'mode' | 'interlock' | 'cleared' | 'live' | 'departure'
type Driver = { source: DriveSource; reason?: PauseReason; expiresAt: number }
export type DrivingView = Record<TruckId, {
  source: DriveSource
  allowed: boolean
  reason?: PauseReason
  remainingSeconds: number
}>

const MANUAL_LEASE_MS = 30_000
const freshDriver = (): Driver => ({ source: 'automatic', expiresAt: 0 })

export function createMineDriving() {
  const drivers = { 'DEMO-01': freshDriver(), 'SIM-02': freshDriver() }
  const held = { 'DEMO-01': false, 'SIM-02': false }
  const online = { 'DEMO-01': false, 'SIM-02': false }
  let connection: MineConnection = 'connecting'

  function allowed(id: TruckId) {
    return !held[id] && (connection === 'offline' || connection === 'mock' && online[id])
  }

  function pause(id: TruckId, reason: PauseReason) {
    drivers[id] = { source: 'paused', reason, expiresAt: 0 }
  }

  function source(id: TruckId): DriveSource {
    return allowed(id) ? drivers[id].source : 'paused'
  }

  return {
    source,
    pause,
    setFleet(next: MineConnection, trucks: readonly Truck[]) {
      const dropped = connection === 'mock' && next !== 'mock'
      const connectedAfterOffline = connection === 'offline' && next === 'mock'
      connection = next
      for (const id of TRUCK_IDS) {
        if (next === 'mock' || next === 'live') {
          const truck = trucks.find(entry => entry.truck_id === id)
          online[id] = truck?.online === true
          if (truck?.task?.status === 'SAFETY_HOLD' || truck?.telemetry.SafetyHold === true) {
            held[id] = true
          } else if (truck?.online && truck.telemetry.SafetyHold === false) {
            held[id] = false
          }
        }
        if (held[id]) pause(id, 'interlock')
        else if (next === 'live') pause(id, 'live')
        else if (dropped || next === 'mock' && !online[id]) pause(id, 'link')
        else if (connectedAfterOffline && drivers[id].source !== 'paused') pause(id, 'mode')
        else if (drivers[id].reason === 'interlock') pause(id, 'cleared')
      }
    },
    take(id: TruckId, now: number) {
      if (!allowed(id) || source(id) === 'manual') return false
      for (const other of TRUCK_IDS) {
        if (drivers[other].source === 'manual') pause(other, 'released')
      }
      drivers[id] = { source: 'manual', expiresAt: now + MANUAL_LEASE_MS }
      return true
    },
    release(id: TruckId, reason: 'released' | 'focus') {
      if (drivers[id].source === 'manual') pause(id, reason)
    },
    resume(id: TruckId) {
      if (!allowed(id) || drivers[id].source !== 'paused') return false
      drivers[id] = freshDriver()
      return true
    },
    leave() {
      for (const id of TRUCK_IDS) pause(id, 'departure')
    },
    inspect(now: number): DrivingView {
      function view(id: TruckId): DrivingView[TruckId] {
        const driver = drivers[id]
        if (driver.source === 'manual' && now >= driver.expiresAt) pause(id, 'expired')
        return {
          source: source(id),
          allowed: allowed(id),
          reason: drivers[id].reason,
          remainingSeconds: Math.ceil(Math.max(0, drivers[id].expiresAt - now) / 1000),
        }
      }
      return { 'DEMO-01': view('DEMO-01'), 'SIM-02': view('SIM-02') }
    },
  }
}

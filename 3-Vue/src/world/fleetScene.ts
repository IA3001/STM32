import type { GeofenceEventRequest, TimelineEntry, Truck, TruckId, ZoneId } from '../contracts'
import { twinSample } from '../fleet/telemetry'
import { createTruckAgent } from './agent'
import { approachPose, CRUISE_BASE_SPEED, CruiseController, instructionForTask, type CruisePose } from './cruise'
import type { DriveSource } from './driving'
import { zoneSpeedLimitPct, zonesAt } from './geofence'
import type { createMine } from './mine'
import { createAlertMarker } from './sceneOverlay'

export interface SceneStatus {
  zones: ZoneId[]
  speedLimitPct: number
}

export function createFleetScene(
  mine: ReturnType<typeof createMine>,
  report: (event: GeofenceEventRequest) => Promise<unknown>,
  onStatus: (status: SceneStatus) => void,
) {
  const { demo, secondary, scene } = mine
  const truck = demo.truck
  const readPose = (rig = demo): CruisePose => ({
    x: rig.truck.position.x, z: rig.truck.position.z, heading: rig.truck.rotation.y,
  })
  function place(rig: typeof demo, pose: CruisePose) {
    rig.truck.position.set(pose.x, 0.07, pose.z)
    rig.truck.rotation.y = pose.heading
  }
  const onSecondaryLane = (pose: CruisePose) => ({
    x: 6 + pose.x * 0.52, z: -1.1 + pose.z * 0.26, heading: pose.heading,
  })
  const agent = createTruckAgent({ truckId: 'DEMO-01', initialPose: readPose(), reportGeofence: (_, event) => report(event) })
  agent.setManualPose(readPose())
  const simCruise = new CruiseController({ x: 18, z: -11, heading: 0 })
  place(secondary, onSecondaryLane(simCruise.position))
  let demoData: Truck | undefined
  let simData: Truck | undefined
  let held = false
  let connected = false
  let received = 0
  let serverTime: string | null = null
  let mode: string | null = null
  let secondaryAutomatic = false
  let lastStatus = ''
  let selectedAlert: string | null = null
  const markers = new Map<string, ReturnType<typeof createAlertMarker>>()

  function speedLimitPct(id: TruckId) {
    const limit = id === 'DEMO-01' ? demoData?.policy.speed_limit_pct : simData?.policy.speed_limit_pct
    const { x, z } = readPose(id === 'DEMO-01' ? demo : secondary)
    return Math.min(limit ?? 100, zoneSpeedLimitPct(zonesAt(x, z)))
  }

  return {
    setFleet(trucks: Truck[], online: boolean, source?: string, time?: string | null) {
      mode = source ?? null
      serverTime = time ?? null
      received = performance.now()
      connected = online
      demoData = trucks.find((entry) => entry.truck_id === 'DEMO-01')
      simData = trucks.find((entry) => entry.truck_id === 'SIM-02')
      if (online && demoData) held = demoData.task?.status === 'SAFETY_HOLD' || demoData.telemetry.SafetyHold === true
    },
    position() { return { ...readPose(), y: truck.position.y } },
    speedLimitPct,
    step(dt: number, now: number, source: (id: TruckId) => DriveSource, selected: TruckId) {
      const task = connected ? demoData?.task ?? null : null
      const before = readPose()
      const automatic = source('DEMO-01') === 'automatic' && !held && (!connected || !!task)
      agent.setCruising(automatic)
      agent.setTask(task)
      if (!automatic) agent.setManualPose(before)
      const pose = agent.step(dt, { serverLimitPct: demoData?.policy.speed_limit_pct ?? 100 })
      const moving = automatic && instructionForTask(task).kind !== 'hold'
      if (moving) place(demo, pose)
      const zones = agent.activeZones

      // The second truck retains its independent lane and service task context.
      const simTask = simData?.task?.status
      const simHeld = simData?.telemetry.SafetyHold || simTask === 'SAFETY_HOLD'
      const simWaiting = simTask === 'LOADING' || simTask === 'DUMPING'
      const secondaryBefore = readPose(secondary)
      const simAutomatic = source('SIM-02') === 'automatic'
      if (simAutomatic && !secondaryAutomatic) {
        simCruise.sync({ x: (secondaryBefore.x - 6) / 0.52, z: (secondaryBefore.z + 1.1) / 0.26, heading: secondaryBefore.heading })
      }
      secondaryAutomatic = simAutomatic
      if (simAutomatic && !simHeld && !simWaiting && dt > 0) {
        const path = onSecondaryLane(simCruise.position)
        const limit = simData?.policy.speed_limit_pct ?? 100
        const speed = CRUISE_BASE_SPEED * limit / 100
        const next = Math.hypot(path.x - secondaryBefore.x, path.z - secondaryBefore.z) > 0.001
          ? approachPose(secondaryBefore, path, speed * dt)
          : onSecondaryLane(simCruise.step(dt * 1.6, { kind: 'patrol' }, limit))
        place(secondary, next)
      }
      const secondaryPose = readPose(secondary)
      const selectedZones = selected === 'DEMO-01' ? zones : zonesAt(secondaryPose.x, secondaryPose.z)
      const limit = speedLimitPct(selected)
      const key = `${selected}/${selectedZones.join(',')}/${limit}`
      if (key !== lastStatus) {
        lastStatus = key
        onStatus({ zones: selectedZones, speedLimitPct: limit })
      }
      for (const fence of mine.fences) fence.fill.opacity = selectedZones.includes(fence.zone) ? 0.38 : 0.2

      const elapsed = Math.max(0, performance.now() - received)
      const demoSample = connected && serverTime ? twinSample(demoData, mode, serverTime, elapsed) : undefined
      const simSample = connected && serverTime ? twinSample(simData, mode, serverTime, elapsed) : undefined
      demo.updateRig(demoSample, dt)
      secondary.updateRig(simSample, dt)
      const stale = demoSample && !demoSample.ready
      const sceneHeadlight = !stale && zones.includes('DARK_ZONE') && demoData?.telemetry_source.kind !== 'iotda_shadow' &&
        (demoData?.policy.auto_headlight ?? true)
      const staleSim = simSample && !simSample.ready
      const demoMask = (demoData?.telemetry.LampMask ?? 0) | (sceneHeadlight ? 1 : 0)
      demo.updateLamps(stale ? 0 : demoMask, held, !stale && !!demoData?.telemetry.AmbientOn, now)
      secondary.updateLamps(staleSim ? 0 : simData?.telemetry.LampMask ?? 0, !!simHeld,
        !staleSim && !!simData?.telemetry.AmbientOn, now)
      for (const [id, marker] of markers) marker.pulse(now, id === selectedAlert)
      if (source(selected) !== 'automatic') return null
      const from = selected === 'DEMO-01' ? before : secondaryBefore
      const to = selected === 'DEMO-01' ? readPose() : secondaryPose
      return dt > 0 ? Math.round(3.6 * Math.hypot(to.x - from.x, to.z - from.z) / dt) : 0
    },
    markAlert(event: TimelineEntry) {
      if (markers.has(event.event_id)) return
      const position = event.truck_id === 'SIM-02' ? secondary.truck.position : truck.position
      const marker = createAlertMarker(event, position)
      markers.set(event.event_id, marker)
      scene.add(marker.group)
      selectedAlert = event.event_id
      if (markers.size > 50) {
        const oldest = markers.keys().next().value
        if (oldest) {
          markers.get(oldest)?.dispose()
          markers.delete(oldest)
        }
      }
    },
    selectAlert(eventId: string) {
      const marker = markers.get(eventId)
      if (!marker) return null
      selectedAlert = eventId
      return marker.group.position
    },
    dispose() {
      for (const marker of markers.values()) marker.dispose()
    },
  }
}

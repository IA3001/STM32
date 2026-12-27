import type { GeofenceEventRequest, TimelineEntry, Truck, ZoneId } from '../contracts'
import { createTruckAgent } from './agent'
import { CruiseController, instructionForTask } from './cruise'
import type { createMine } from './mine'
import { createAlertMarker, createTruckLabel } from './sceneOverlay'

export interface SceneStatus {
  zones: ZoneId[]
  speedLimitPct: number
  cruising: boolean
}

export function createFleetScene(
  mine: ReturnType<typeof createMine>,
  report: (event: GeofenceEventRequest) => Promise<unknown>,
  onStatus: (status: SceneStatus) => void,
) {
  const { demo, secondary, scene } = mine
  const truck = demo.truck
  const readPose = () => ({ x: truck.position.x, z: truck.position.z, heading: truck.rotation.y })
  const agent = createTruckAgent({ truckId: 'DEMO-01', initialPose: readPose(), reportGeofence: (_, event) => report(event) })
  agent.setManualPose(readPose())
  const simCruise = new CruiseController({ x: 18, z: -11, heading: 0 })
  const demoLabel = createTruckLabel('DEMO-01', '#ffc171')
  const simLabel = createTruckLabel('SIM-02', '#6ee7e7')
  truck.add(demoLabel.sprite)
  secondary.truck.add(simLabel.sprite)
  demoLabel.show(undefined)
  simLabel.show(undefined)
  let demoData: Truck | undefined
  let simData: Truck | undefined
  let held = false
  let connected = false
  let cruiseEnabled = false
  let lastStatus = ''
  let selectedAlert: string | null = null
  const markers = new Map<string, ReturnType<typeof createAlertMarker>>()

  return {
    setFleet(trucks: Truck[], online: boolean) {
      connected = online
      demoData = trucks.find((entry) => entry.truck_id === 'DEMO-01')
      simData = trucks.find((entry) => entry.truck_id === 'SIM-02')
      if (online && demoData) held = demoData.task?.status === 'SAFETY_HOLD' || demoData.telemetry.SafetyHold === true
      demoLabel.show(demoData)
      simLabel.show(simData)
    },
    setCruise(on: boolean) { cruiseEnabled = on },
    position() { return { ...readPose(), y: truck.position.y } },
    get held() { return held },
    get speedLimitPct() {
      return Math.min(agent.speedLimitPct, demoData?.policy.speed_limit_pct ?? 100)
    },
    step(dt: number, now: number, manualControl: boolean) {
      const task = connected ? demoData?.task ?? null : null
      const before = readPose()
      const automatic = cruiseEnabled && !manualControl && !held && (!connected || !!task)
      agent.setCruising(automatic)
      agent.setTask(task)
      if (!automatic) agent.setManualPose(before)
      const pose = agent.step(dt, { serverLimitPct: demoData?.policy.speed_limit_pct ?? 100 })
      const moving = automatic && instructionForTask(task).kind !== 'hold'
      if (moving) {
        truck.position.set(pose.x, 0.07, pose.z)
        truck.rotation.y = pose.heading
      }
      const zones = agent.activeZones
      const key = `${zones.join(',')}/${agent.speedLimitPct}/${automatic}`
      if (key !== lastStatus) {
        lastStatus = key
        onStatus({ zones, speedLimitPct: agent.speedLimitPct, cruising: automatic })
      }
      for (const fence of mine.fences) fence.fill.opacity = zones.includes(fence.zone) ? 0.38 : 0.2

      // Fleet publishes phases and telemetry, so the second lane uses a local pose animation.
      const simTask = simData?.task?.status
      const simHeld = simData?.telemetry.SafetyHold || simTask === 'SAFETY_HOLD'
      const simWaiting = simTask === 'LOADING' || simTask === 'DUMPING'
      const simPose = simCruise.step(dt * 1.6, { kind: simHeld || simWaiting ? 'hold' : 'patrol' }, simData?.policy.speed_limit_pct ?? 100)
      secondary.truck.position.set(6 + simPose.x * 0.52, 0.07, -1.1 + simPose.z * 0.26)
      secondary.truck.rotation.y = simPose.heading
      const sceneHeadlight = zones.includes('DARK_ZONE') && demoData?.telemetry_source.kind !== 'iotda_shadow' &&
        (demoData?.policy.auto_headlight ?? true)
      demo.updateLamps((demoData?.telemetry.LampMask ?? 0) | (sceneHeadlight ? 1 : 0), held, demoData?.telemetry.AmbientOn ?? false, now)
      secondary.updateLamps(simData?.telemetry.LampMask ?? 0, !!simHeld, simData?.telemetry.AmbientOn ?? false, now)
      for (const [id, marker] of markers) marker.pulse(now, id === selectedAlert)
      const cruiseSpeed = moving && dt ? Math.round(3.6 * Math.hypot(pose.x - before.x, pose.z - before.z) / dt) : 0
      return automatic ? Math.min(cruiseSpeed, 15) : null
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
      for (const label of [demoLabel, simLabel]) label.dispose()
    },
  }
}

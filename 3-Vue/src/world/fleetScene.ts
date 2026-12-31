import type { GeofenceEventRequest, TimelineEntry, Truck, TruckId, ZoneId } from '../contracts'
import { createTruckAgent } from './agent'
import { approachPose, CRUISE_BASE_SPEED, CruiseController, instructionForTask, type CruisePose } from './cruise'
import type { DriveSource, MineConnection } from './driving'
import { ProgramPoseTracker, stepLivePose, type LiveDriveMotion } from './liveDrive'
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
  let connection: MineConnection = 'connecting'
  let secondaryAutomatic = false
  let lastStatus = ''
  let selectedAlert: string | null = null
  let liveMotion: LiveDriveMotion | null = null
  const programPose = new ProgramPoseTracker()
  const markers = new Map<string, ReturnType<typeof createAlertMarker>>()

  function speedLimitPct(id: TruckId) {
    const limit = id === 'DEMO-01' ? demoData?.policy.speed_limit_pct : simData?.policy.speed_limit_pct
    const { x, z } = readPose(id === 'DEMO-01' ? demo : secondary)
    return Math.min(limit ?? 100, zoneSpeedLimitPct(zonesAt(x, z)))
  }

  return {
    setFleet(trucks: Truck[], next: MineConnection) {
      connection = next
      demoData = trucks.find((entry) => entry.truck_id === 'DEMO-01')
      simData = trucks.find((entry) => entry.truck_id === 'SIM-02')
      if (next !== 'live') {
        liveMotion = null
        programPose.reset()
      }
      if (next === 'live' && !demoData) liveMotion = null
      if ((next === 'mock' || next === 'live') && demoData) {
        held = demoData.task?.status === 'SAFETY_HOLD' || demoData.telemetry.SafetyHold === true
        if (next === 'live' && !demoData.online) liveMotion = null
      }
    },
    setLiveMotion(next: LiveDriveMotion | null) {
      liveMotion = connection === 'live' ? next : null
      if (liveMotion?.route) programPose.ensure(liveMotion.route.pose, liveMotion.route.task_id)
    },
    position() { return { ...readPose(), y: truck.position.y } },
    speedLimitPct,
    step(dt: number, now: number, source: (id: TruckId) => DriveSource, selected: TruckId) {
      const before = readPose()
      const task = connection === 'mock' ? demoData?.task ?? null : null
      const liveMoving = connection === 'live' && demoData?.online === true && !held &&
        liveMotion?.armed === true && liveMotion.safetyHold === false &&
        (liveMotion.left !== 0 || liveMotion.right !== 0)
      let pose: CruisePose
      if (connection === 'live' && liveMotion?.route) {
        // route.pose is only the initial planning anchor. The visible vehicle
        // advances from the continuously latched wheel outputs instead of
        // being assigned a new server coordinate on every websocket update.
        pose = programPose.step(liveMotion, dt) ?? readPose()
        agent.setManualPose(pose)
        place(demo, pose)
      } else if (liveMoving && liveMotion) {
        pose = stepLivePose(before, liveMotion, dt)
        agent.setManualPose(pose)
        place(demo, pose)
      } else {
        const automatic = source('DEMO-01') === 'automatic' && !held && (connection !== 'mock' || !!task)
        agent.setCruising(automatic)
        agent.setTask(task)
        if (!automatic) agent.setManualPose(before)
        pose = agent.step(dt, { serverLimitPct: demoData?.policy.speed_limit_pct ?? 100 })
        const moving = automatic && instructionForTask(task).kind !== 'hold'
        if (moving) place(demo, pose)
      }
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

      const sceneHeadlight = zones.includes('DARK_ZONE') && demoData?.telemetry_source.kind !== 'iotda_shadow' &&
        (demoData?.policy.auto_headlight ?? true)
      demo.updateLamps((demoData?.telemetry.LampMask ?? 0) | (sceneHeadlight ? 1 : 0), held, demoData?.telemetry.AmbientOn ?? false, now)
      secondary.updateLamps(simData?.telemetry.LampMask ?? 0, !!simHeld, simData?.telemetry.AmbientOn ?? false, now)
      for (const [id, marker] of markers) marker.pulse(now, id === selectedAlert)
      const selectedLive = selected === 'DEMO-01' && connection === 'live'
      if (source(selected) !== 'automatic' && !selectedLive) return null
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

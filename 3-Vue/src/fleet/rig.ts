import type { Object3D } from 'three'
import type { MiningTruck } from './truck.mjs'
import { loadTruck } from './blender.mjs'
import type { TruckAssetLoader } from '../world/assets'
import type { Sample } from './telemetry'

const rigs = new WeakMap<Object3D, MiningTruck>()

export const loadMiningTruck: TruckAssetLoader = async ({ role, color }) => {
  const rig = await loadTruck(role === 'real' ? 1 : 2, color)
  rig.root.rotation.y = -Math.PI / 2
  rig.cargo.visible = false
  rigs.set(rig.root, rig)
  return rig.root
}

export function findRig(model: Object3D) {
  return rigs.get(model)
}

export function animateRig(rig: MiningTruck, sample: Sample | undefined, dt: number, distance: number) {
  const t = sample?.ready ? sample.truck.telemetry : undefined
  const stopped = sample && (!sample.ready || sample.hold)
  const angle = -rig.bed.rotation.z
  const target = sample?.ready && sample.dump ? 0.85 : 0
  if (!stopped) {
    rig.pose(angle + Math.sign(target - angle) * Math.min(Math.abs(target - angle), dt * 0.42), 0)
    if (sample?.ready && (sample.load || sample.truck.task?.status === 'HAULING')) rig.cargo.visible = true
    if (
      !sample ||
      (sample.ready && (sample.truck.task?.status === 'COMPLETED' || (sample.dump && angle > 0.54)))
    )
      rig.cargo.visible = false
    // Scene distance is in scaled world units. Live wheel rotation illustrates throttle only.
    const delta =
      sample?.ready && sample.live ? sample.output * dt * 0.05 : distance / (1.49 * rig.root.scale.x)
    for (const wheel of rig.wheels) wheel.rotation.z += delta
  }
  rig.strip.emissive.setHex(t?.AmbientOn ? 0x844cff : 0)
  rig.strip.emissiveIntensity = 2
}

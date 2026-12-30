import { readFileSync } from 'node:fs'
import { describe, expect, it, vi } from 'vitest'
import { offlineTrucks } from '../../dispatch/model'
import { twinSample, FRAME_TTL, REPORT_TTL } from '../telemetry'
import { animateRig, loadMiningTruck, findRig } from '../rig'
import { normalizeTruckAsset } from '../../world/assets'
import { Vector3 } from 'three'

const now = '2026-12-30T01:02:03.000Z'
function fixture() {
  const car = offlineTrucks(now)[0]!
  car.online = true
  car.telemetry_source = { kind: 'iotda_shadow', age_ms: 0, observed_at: now, reported_at: now }
  Object.assign(car.telemetry, {
    MotorArmed: true,
    SpeedPct: -30,
    ActuatorMode: 'IDLE',
    SafetyHold: false,
    LampMask: 1,
  })
  return car
}
describe('rig and twin source mapping', () => {
  it('only accepts device reports in live mode; retains signed throttle', () => {
    const car = fixture()
    expect(twinSample(car, 'live', now, 30)).toMatchObject({
      ready: true,
      live: true,
      output: -30,
      lights: true,
    })
    expect(twinSample(car, 'mock', now, 0).ready).toBe(false)
    car.telemetry_source.kind = 'sim'
    expect(twinSample(car, 'live', now, 0).ready).toBe(false)
    expect(twinSample(car, 'mock', now, 0).ready).toBe(true)
    car.telemetry_source.kind = 'local_sample'
    expect(twinSample(car, 'mock', now, 0).ready).toBe(false)
  })
  it('rejects stale broadcasts, old reports, missing timestamps, offline and malformed telemetry', () => {
    const car = fixture()
    expect(twinSample(car, 'live', now, FRAME_TTL + 1).ready).toBe(false)
    expect(twinSample(car, 'live', new Date(Date.parse(now) + REPORT_TTL + 1).toISOString(), 0).ready).toBe(
      false,
    )
    car.telemetry_source.reported_at = null
    expect(twinSample(car, 'live', now, 0).ready).toBe(false)
    car.telemetry_source.reported_at = now
    car.online = false
    expect(twinSample(car, 'live', now, 0).ready).toBe(false)
    car.online = true
    car.telemetry.SpeedPct = 101
    expect(twinSample(car, 'live', now, 0).ready).toBe(false)
  })
  it('freezes motion on interlock or disconnection and animates the bed for a stopped truck', async () => {
    const car = fixture()
    const bytes = readFileSync(new URL('../../../models/MK-01.glb', import.meta.url))
    const fetchModel = vi.fn(async () => new Response(bytes))
    vi.stubGlobal('fetch', fetchModel)
    try {
      await checkRig(car)
      expect(fetchModel).toHaveBeenCalledTimes(1)
    } finally {
      vi.unstubAllGlobals()
    }
  })
  async function checkRig(car: ReturnType<typeof fixture>) {
    const model = (await loadMiningTruck({ role: 'real', truckId: 'DEMO-01', color: 0xffae22 }))!
    expect(model.userData.modelSource).toBe('MK-01.glb')
    const second = (await loadMiningTruck({ role: 'sim', truckId: 'SIM-02', color: 0x0799b6 }))!
    const other = findRig(second)!
    expect(second.userData.modelSource).toBe('MK-01.glb')
    expect(second.getObjectByName('FleetNumber')).toBeDefined()
    normalizeTruckAsset(model)
    const rig = findRig(model)!
    expect(new Vector3(-1, 0, 0).applyQuaternion(model.quaternion).z).toBeCloseTo(-1)
    expect(rig.wheels.length).toBe(6)
    rig.pose(0.7, 1)
    expect(rig.doors[1]!.rotation.y).toBe(-1)
    expect(other.doors[1]!.rotation.y).toBeCloseTo(0)
    expect(other.bed.rotation.z).toBeCloseTo(0)
    expect(other.light).not.toBe(rig.light)
    expect(other.strip).not.toBe(rig.strip)
    expect(other.beacon).not.toBe(rig.beacon)
    for (const side of [-1, 1]) {
      const pin = model.getObjectByName('LiftPin_' + side)!
      const piston = model.getObjectByName('Piston_' + side)!
      const end = piston.localToWorld(new Vector3(0, 1, 0))
      expect(end.distanceTo(pin.getWorldPosition(new Vector3()))).toBeLessThan(0.0001)
    }
    rig.pose(0, 0)
    const step = () => animateRig(rig, twinSample(car, 'live', now, 1), 0.5, 0)
    step()
    const wheel = rig.wheels[0]!
    const a = wheel.rotation.z
    expect(a).toBeLessThan(0)
    car.telemetry.SafetyHold = true
    step()
    expect(wheel.rotation.z).toBe(a)
    Object.assign(car.telemetry, { SafetyHold: false, SpeedPct: 0, ActuatorMode: 'LOAD' })
    step()
    expect(rig.cargo.visible).toBe(true)
    car.telemetry.ActuatorMode = 'DUMP'
    step()
    const angle = rig.bed.rotation.z
    expect(angle).toBeLessThan(0)
    car.online = false
    step()
    expect(rig.bed.rotation.z).toBe(angle)
  }
})

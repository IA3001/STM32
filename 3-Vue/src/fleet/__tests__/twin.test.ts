import { describe, expect, it } from 'vitest'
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
    const model = (await loadMiningTruck({ role: 'real', truckId: 'DEMO-01', color: 0xffae22 }))!
    normalizeTruckAsset(model)
    const rig = findRig(model)!
    expect(new Vector3(-1, 0, 0).applyQuaternion(model.quaternion).z).toBeCloseTo(-1)
    expect(rig.wheels.length).toBe(6)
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
  })
})

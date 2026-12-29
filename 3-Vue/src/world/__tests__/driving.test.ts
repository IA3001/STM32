import { describe, expect, it } from 'vitest'
import { offlineTrucks } from '../../dispatch/model'
import { createMineDriving } from '../driving'

const trucks = () => offlineTrucks('2026-12-29T12:00:00Z').map(truck => ({ ...truck, online: true }))
const first = 'DEMO-01'
const second = 'SIM-02'

describe('open mine driving authority', () => {
  it('keeps one source per vehicle and requires explicit automatic recovery', () => {
    const drive = createMineDriving()
    drive.setFleet('mock', trucks())
    expect(drive.source(first)).toBe('automatic')
    expect(drive.take(first, 100)).toBe(true)
    expect(drive.resume(first)).toBe(false)
    expect(drive.source(second)).toBe('automatic')
    drive.release(first, 'released')
    expect(drive.inspect(101)[first]).toMatchObject({ source: 'paused', reason: 'released' })
    drive.setFleet('mock', trucks())
    expect(drive.source(first)).toBe('paused')
    expect(drive.resume(first)).toBe(true)
    expect(drive.source(first)).toBe('automatic')
  })

  it('clears leases on focus loss, timeout and departure', () => {
    const drive = createMineDriving()
    drive.setFleet('offline', [])
    drive.take(first, 0)
    drive.release(first, 'focus')
    expect(drive.inspect(0)[first]).toMatchObject({ source: 'paused', reason: 'focus' })
    drive.take(second, 10)
    expect(drive.inspect(30_009)[second].source).toBe('manual')
    expect(drive.inspect(30_010)[second]).toMatchObject({ source: 'paused', reason: 'expired' })
    drive.leave()
    expect(drive.inspect(31_000)[first]).toMatchObject({ source: 'paused', reason: 'departure' })
    expect(drive.source(second)).toBe('paused')
  })

  it('stops on a Mock disconnect and rejects any live takeover', () => {
    const drive = createMineDriving()
    drive.setFleet('mock', trucks())
    drive.take(first, 1)
    drive.setFleet('offline', [])
    expect(drive.inspect(2)[first]).toMatchObject({ source: 'paused', reason: 'link' })
    drive.setFleet('mock', trucks())
    expect(drive.source(first)).toBe('paused')
    drive.setFleet('live', trucks())
    expect(drive.take(first, 3)).toBe(false)
    expect(drive.resume(second)).toBe(false)
  })

  it('stops offline input when a Mock connection becomes available', () => {
    const drive = createMineDriving()
    drive.setFleet('offline', [])
    drive.take(first, 0)
    drive.setFleet('mock', trucks())
    expect(drive.inspect(1)[first]).toMatchObject({ source: 'paused', reason: 'mode' })
  })

  it('retains the interlock after disconnection until telemetry clears it', () => {
    const drive = createMineDriving()
    const fleet = trucks()
    drive.setFleet('mock', fleet)
    drive.take(first, 0)
    fleet[0]!.telemetry.SafetyHold = true
    drive.setFleet('mock', fleet)
    expect(drive.inspect(1)[first]).toMatchObject({ source: 'paused', allowed: false, reason: 'interlock' })
    drive.setFleet('offline', [])
    expect(drive.take(first, 2)).toBe(false)
    fleet[0]!.telemetry.SafetyHold = false
    drive.setFleet('mock', fleet)
    expect(drive.inspect(3)[first]).toMatchObject({ source: 'paused', reason: 'cleared' })
    expect(drive.resume(first)).toBe(true)
  })
})

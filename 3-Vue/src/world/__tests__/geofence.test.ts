import { describe, expect, it } from 'vitest'
import { GEOFENCE_ZONES, GeofenceTracker, hasDarkZone, zoneById, zoneSpeedLimitPct, zonesAt } from '../geofence'

const at = (second: number) => `2026-12-26T12:00:${String(second).padStart(2, '0')}.000Z`

describe('电子围栏区域定义', () => {
  it('把矿区米制坐标映射到契约围栏枚举', () => {
    expect(zonesAt(1.7, 7)).toEqual([])
    expect(zonesAt(6, 8.5)).toEqual(['RAMP_ZONE'])
    expect(zonesAt(19.5, 8.5)).toEqual(['DARK_ZONE'])
    expect(zonesAt(16.8, -11)).toEqual(['LOAD_ZONE'])
    expect(zonesAt(9.2, -11)).toEqual(['DUMP_ZONE'])
    expect(GEOFENCE_ZONES.map((zone) => zone.id)).toEqual([
      'RAMP_ZONE',
      'DARK_ZONE',
      'LOAD_ZONE',
      'DUMP_ZONE',
    ])
  })

  it('装料位与卸料位相邻且不重叠', () => {
    expect(zonesAt(13.0, -11)).toEqual(['LOAD_ZONE'])
    expect(zonesAt(12.99, -11)).toEqual(['DUMP_ZONE'])
    expect(zonesAt(4.0, -11)).toEqual([])
    expect(zonesAt(21.0, -11)).toEqual([])
  })

  it('从围栏定义推导本地限速与暗区提示', () => {
    expect(zoneSpeedLimitPct([])).toBe(100)
    expect(zoneSpeedLimitPct(['RAMP_ZONE'])).toBe(40)
    expect(zoneSpeedLimitPct(['DARK_ZONE', 'RAMP_ZONE'])).toBe(40)
    expect(hasDarkZone(['DARK_ZONE'])).toBe(true)
    expect(hasDarkZone(['RAMP_ZONE'])).toBe(false)
    expect(zoneById('LOAD_ZONE')?.label).toBe('装料位')
  })
})

describe('GeofenceTracker', () => {
  it('进入和离开围栏各上报一次，带场景时间与位置', () => {
    const tracker = new GeofenceTracker('DEMO-01')
    expect(tracker.update({ x: 0, y: 0.07, z: 8.5 }, at(0))).toEqual([])

    expect(tracker.update({ x: 6, y: 0.07, z: 8.5 }, at(1))).toEqual([
      {
        truckId: 'DEMO-01',
        zone: 'RAMP_ZONE',
        event: 'enter',
        at: at(1),
        position: { x: 6, y: 0.07, z: 8.5 },
      },
    ])
    expect(tracker.update({ x: 7, y: 0.07, z: 8.5 }, at(2))).toEqual([])
    expect(tracker.activeZones).toEqual(['RAMP_ZONE'])

    expect(tracker.update({ x: 2, y: 0.07, z: 8.5 }, at(3))).toEqual([
      {
        truckId: 'DEMO-01',
        zone: 'RAMP_ZONE',
        event: 'exit',
        at: at(3),
        position: { x: 2, y: 0.07, z: 8.5 },
      },
    ])
    expect(tracker.activeZones).toEqual([])
  })

  it('一次跳变先报离开再报进入，并保持进入顺序', () => {
    const tracker = new GeofenceTracker('DEMO-01')
    tracker.update({ x: 6, y: 0, z: 8.5 }, at(0))

    const jump = tracker.update({ x: 19.5, y: 0, z: 8.5 }, at(1))
    expect(jump.map((change) => `${change.event}:${change.zone}`)).toEqual([
      'exit:RAMP_ZONE',
      'enter:DARK_ZONE',
    ])
    expect(tracker.activeZones).toEqual(['DARK_ZONE'])

    const back = tracker.update({ x: 6, y: 0, z: 8.5 }, at(2))
    expect(back.map((change) => `${change.event}:${change.zone}`)).toEqual([
      'exit:DARK_ZONE',
      'enter:RAMP_ZONE',
    ])
    expect(tracker.activeZones).toEqual(['RAMP_ZONE'])
  })

  it('支持复位后重新上报进入', () => {
    const tracker = new GeofenceTracker('SIM-02')
    tracker.update({ x: 9.2, y: 0, z: -11 }, at(0))
    expect(tracker.activeZones).toEqual(['DUMP_ZONE'])
    tracker.reset()
    expect(tracker.activeZones).toEqual([])
    const again = tracker.update({ x: 9.2, y: 0, z: -11 }, at(1))
    expect(again.map((change) => `${change.truckId}:${change.event}:${change.zone}`)).toEqual([
      'SIM-02:enter:DUMP_ZONE',
    ])
  })
})

import { describe, expect, it } from 'vitest'
import type { Truck } from '../../contracts'
import { offlineTelemetryRows, telemetryRow, telemetryRowsFromFleet } from '../view'

const truck = (overrides: Partial<Truck> = {}): Truck => ({
  truck_id: 'DEMO-01',
  kind: 'real',
  device_id: 'device-1',
  online: true,
  telemetry: {
    Temp: 23.4,
    Humi: 56,
    LightPct: 18,
    AmbientOn: true,
    MotorArmed: true,
    SpeedPct: 40,
    FanPct: 13,
    ActuatorMode: 'LOAD',
    SafetyHold: false,
    LampMask: 21,
  },
  telemetry_source: {
    kind: 'iotda_shadow',
    observed_at: '2026-12-26T12:00:01.000Z',
    reported_at: '2026-12-26T12:00:00.000Z',
    age_ms: 1000,
  },
  policy: { auto_headlight: true, auto_fan: true, speed_limit_pct: 100 },
  zones: ['DARK_ZONE', 'LOAD_ZONE'],
  tablet: { online: true, last_heartbeat_at: '2026-12-26T12:00:00.500Z', scenario: 'HELMET', frame_source: 'camera' },
  task: null,
  last_alert: null,
  ...overrides,
})

describe('遥测实时视图映射', () => {
  it('把车队车辆映射为遥测行并保留来源与时间戳', () => {
    const row = telemetryRow(truck())
    expect(row).toMatchObject({
      truckId: 'DEMO-01',
      kind: 'real',
      online: true,
      sourceKind: 'iotda_shadow',
      sourceLabel: 'IoTDA 影子',
      observedAt: '2026-12-26T12:00:01.000Z',
      reportedAt: '2026-12-26T12:00:00.000Z',
      ageMs: 1000,
      temperatureC: 23.4,
      relativeHumidityPct: 56,
      lightPct: 18,
      fanPct: 13,
      speedPct: 40,
      motorArmed: true,
      safetyHold: false,
      lampMask: 21,
      zones: ['DARK_ZONE', 'LOAD_ZONE'],
    })
  })

  it('仿真来源没有 reported_at 时回落到 observed_at', () => {
    const row = telemetryRow(
      truck({
        truck_id: 'SIM-02',
        kind: 'sim',
        telemetry_source: {
          kind: 'sim',
          observed_at: '2026-12-26T12:00:02.000Z',
          reported_at: null,
          age_ms: 0,
        },
      }),
    )
    expect(row.reportedAt).toBeNull()
    expect(row.sampledAt).toBe('2026-12-26T12:00:02.000Z')
    expect(row.sourceLabel).toBe('孪生仿真')
  })

  it('车队行按契约车号顺序排列', () => {
    const rows = telemetryRowsFromFleet([truck({ truck_id: 'SIM-02' }), truck()])
    expect(rows.map((row) => row.truckId)).toEqual(['DEMO-01', 'SIM-02'])
  })

  it('离线兜底保留两条本地样例的车况、采样时间与来源标签', () => {
    const rows = offlineTelemetryRows()
    expect(rows).toHaveLength(2)
    expect(rows.map((row) => row.deviceId)).toEqual(['demo-truck-01', 'demo-truck-01'])
    expect(rows.map((row) => row.sampledAt)).toEqual(['2026-01-01T08:00:00Z', '2026-01-01T08:00:30Z'])
    expect(rows.map((row) => row.temperatureC)).toEqual([23.4, 24.1])
    expect(rows.map((row) => row.relativeHumidityPct)).toEqual([56, 54])
    for (const row of rows) {
      expect(row.sourceKind).toBe('local_sample')
      expect(row.sourceLabel).toBe('本机样例')
      expect(row.online).toBe(false)
      expect(row.truckId).toBe('DEMO-01')
      expect(row.kind).toBe('real')
    }
  })
})

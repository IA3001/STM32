import type { Truck, TruckId, ZoneId } from '../contracts'
import { sourceLabel } from '../dispatch/model'
import { sampleReadings } from './samples'

export interface TelemetryRow {
  key: string
  truckId: TruckId
  deviceId: string
  kind: string
  online: boolean
  sourceKind: string
  sourceLabel: string
  observedAt: string
  reportedAt: string | null
  /** 页面展示用的采样时间：优先设备上报时间，没有时用服务端观测时间。 */
  sampledAt: string
  ageMs: number
  temperatureC: number
  relativeHumidityPct: number
  lightPct: number
  fanPct: number
  speedPct: number
  motorArmed: boolean
  safetyHold: boolean
  lampMask: number
  zones: ZoneId[]
}

export function telemetryRow(truck: Truck): TelemetryRow {
  const source = truck.telemetry_source
  return {
    key: truck.truck_id,
    truckId: truck.truck_id,
    deviceId: truck.device_id ?? '—',
    kind: truck.kind,
    online: truck.online,
    sourceKind: source.kind,
    sourceLabel: sourceLabel(source.kind),
    observedAt: source.observed_at,
    reportedAt: source.reported_at,
    sampledAt: source.reported_at ?? source.observed_at,
    ageMs: source.age_ms,
    temperatureC: truck.telemetry.Temp,
    relativeHumidityPct: truck.telemetry.Humi,
    lightPct: truck.telemetry.LightPct,
    fanPct: truck.telemetry.FanPct,
    speedPct: truck.telemetry.SpeedPct,
    motorArmed: truck.telemetry.MotorArmed,
    safetyHold: truck.telemetry.SafetyHold,
    lampMask: truck.telemetry.LampMask,
    zones: truck.zones,
  }
}

const truckOrder: Record<string, number> = { 'DEMO-01': 0, 'SIM-02': 1 }

export function telemetryRowsFromFleet(trucks: Truck[]): TelemetryRow[] {
  return [...trucks]
    .sort((left, right) => {
      const leftOrder = truckOrder[left.truck_id] ?? 99
      const rightOrder = truckOrder[right.truck_id] ?? 99
      return leftOrder - rightOrder || left.truck_id.localeCompare(right.truck_id)
    })
    .map(telemetryRow)
}

/** 断网兜底：沿用 v0.1 的两条本地车况样例。 */
export function offlineTelemetryRows(): TelemetryRow[] {
  return sampleReadings.map((sample, index) => ({
    key: `sample-${index}`,
    truckId: 'DEMO-01',
    deviceId: sample.deviceId,
    kind: 'real',
    online: false,
    sourceKind: 'local_sample',
    sourceLabel: sourceLabel('local_sample'),
    observedAt: sample.sampledAt,
    reportedAt: sample.sampledAt,
    sampledAt: sample.sampledAt,
    ageMs: 0,
    temperatureC: sample.temperatureC,
    relativeHumidityPct: sample.relativeHumidityPct,
    lightPct: 0,
    fanPct: 0,
    speedPct: 0,
    motorArmed: false,
    safetyHold: false,
    lampMask: 0,
    zones: [],
  }))
}

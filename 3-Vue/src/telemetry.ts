export interface VehicleReading {
  deviceId: string
  sampledAt: string
  temperatureC: number
  relativeHumidityPct: number
}

export const sampleReadings: readonly [VehicleReading, VehicleReading] = [
  {
    deviceId: 'demo-truck-01',
    sampledAt: '2026-01-01T08:00:00Z',
    temperatureC: 23.4,
    relativeHumidityPct: 56,
  },
  {
    deviceId: 'demo-truck-01',
    sampledAt: '2026-01-01T08:00:30Z',
    temperatureC: 24.1,
    relativeHumidityPct: 54,
  },
]

import type { TruckId, ZoneEventKind, ZoneId } from '../contracts'

export interface ScenePosition {
  x: number
  y: number
  z: number
}

export interface GeofenceZone {
  id: ZoneId
  label: string
  code: string
  kind: 'dark' | 'ramp' | 'load' | 'dump'
  minX: number
  maxX: number
  minZ: number
  maxZ: number
  height: number
  color: number
  /** 本地限速提示（百分比），仅坡道限速区使用。 */
  speedLimitPct?: number
  /** 进入后需要自动前照灯策略（矿洞暗区）。 */
  autoHeadlight?: boolean
}

// 矿区场景米制布局：与 mine.ts 中的北侧环路、东侧分支道路一一对应。
// 围栏判定用半开区间 [min, max)，避免相邻的装料位与卸料位在边界重叠。
export const GEOFENCE_ZONES: readonly GeofenceZone[] = [
  {
    id: 'RAMP_ZONE',
    label: '坡道限速区',
    code: 'RAMP_ZONE · 40%',
    kind: 'ramp',
    minX: 4,
    maxX: 10.5,
    minZ: 5.4,
    maxZ: 11.6,
    height: 1.9,
    color: 0xe0743c,
    speedLimitPct: 40,
  },
  {
    id: 'DARK_ZONE',
    label: '矿洞暗区',
    code: 'DARK_ZONE · 自动前照灯',
    kind: 'dark',
    minX: 14,
    maxX: 25,
    minZ: 5.4,
    maxZ: 11.6,
    height: 4.6,
    color: 0x3d6b9e,
    autoHeadlight: true,
  },
  {
    id: 'LOAD_ZONE',
    label: '装料位',
    code: 'LOAD_ZONE',
    kind: 'load',
    minX: 13,
    maxX: 20.6,
    minZ: -14.6,
    maxZ: -7.4,
    height: 2.2,
    color: 0x63b06d,
  },
  {
    id: 'DUMP_ZONE',
    label: '卸料位',
    code: 'DUMP_ZONE',
    kind: 'dump',
    minX: 5.4,
    maxX: 13,
    minZ: -14.6,
    maxZ: -7.4,
    height: 2.2,
    color: 0xd8b25a,
  },
]

export function zoneById(id: ZoneId): GeofenceZone | undefined {
  return GEOFENCE_ZONES.find((zone) => zone.id === id)
}

export function zonesAt(
  x: number,
  z: number,
  zones: readonly GeofenceZone[] = GEOFENCE_ZONES,
): ZoneId[] {
  return zones
    .filter((zone) => x >= zone.minX && x < zone.maxX && z >= zone.minZ && z < zone.maxZ)
    .map((zone) => zone.id)
}

export function zoneSpeedLimitPct(activeZones: readonly ZoneId[]): number {
  let limit = 100
  for (const id of activeZones) {
    const zone = zoneById(id)
    if (zone?.speedLimitPct !== undefined) limit = Math.min(limit, zone.speedLimitPct)
  }
  return limit
}

export function hasDarkZone(activeZones: readonly ZoneId[]): boolean {
  return activeZones.some((id) => zoneById(id)?.autoHeadlight === true)
}

export interface GeofenceChange {
  truckId: TruckId
  zone: ZoneId
  event: ZoneEventKind
  at: string
  position: ScenePosition
}

/** 纯 TS 电子围栏跟踪器：每帧喂入车辆位置，只产出进入/离开的变化。 */
export class GeofenceTracker {
  private active: ZoneId[] = []
  private readonly zones: readonly GeofenceZone[]

  constructor(
    readonly truckId: TruckId,
    zones: readonly GeofenceZone[] = GEOFENCE_ZONES,
  ) {
    this.zones = zones
  }

  get activeZones(): ZoneId[] {
    return [...this.active]
  }

  reset() {
    this.active = []
  }

  update(position: ScenePosition, at: string): GeofenceChange[] {
    const current = zonesAt(position.x, position.z, this.zones)
    const exits = this.active.filter((id) => !current.includes(id))
    const enters = current.filter((id) => !this.active.includes(id))
    this.active = [...this.active.filter((id) => current.includes(id)), ...enters]
    const changes: GeofenceChange[] = []
    for (const zone of exits) {
      changes.push({ truckId: this.truckId, zone, event: 'exit', at, position: { ...position } })
    }
    for (const zone of enters) {
      changes.push({ truckId: this.truckId, zone, event: 'enter', at, position: { ...position } })
    }
    return changes
  }
}

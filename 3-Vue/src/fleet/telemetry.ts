import type { Truck } from '../contracts'
import { lampStates } from '../dispatch/model'

// Broadcasts normally arrive every 500 ms. A working socket is not proof of a new device report.
export const FRAME_TTL = 3500
export const REPORT_TTL = 15000

export function twinSample(
  truck: Truck | undefined,
  mode: string | null,
  serverTime: string | null,
  elapsed: number,
) {
  const unknown = (reason: string) => ({ ready: false as const, reason })
  if (!truck || !serverTime || !['mock', 'live'].includes(mode ?? '')) return unknown('等待孪生数据')
  if (!Number.isFinite(elapsed) || elapsed < 0 || elapsed > FRAME_TTL) return unknown('数据流中断')
  if (!truck.online) return unknown('车辆离线')
  const src = truck.telemetry_source
  const live = mode === 'live' && truck.truck_id === 'DEMO-01'
  if (src?.kind !== (live ? 'iotda_shadow' : 'sim')) return unknown('来源不匹配')
  const time = live ? src.reported_at : src.observed_at
  if (!time) return unknown('等待设备上报')
  const delta = Date.parse(serverTime) - Date.parse(time)
  if (!Number.isFinite(delta) || delta < -2000) return unknown('采样时间异常')
  const age = Math.max(0, delta, live ? src.age_ms : 0) + elapsed
  if (!Number.isFinite(age) || age > (live ? REPORT_TTL : FRAME_TTL)) return unknown('数据过期')
  const t = truck.telemetry
  if (
    !t ||
    !Number.isFinite(t.SpeedPct) ||
    Math.abs(t.SpeedPct) > 100 ||
    !Number.isInteger(t.LampMask) ||
    typeof t.MotorArmed !== 'boolean' ||
    typeof t.SafetyHold !== 'boolean' ||
    !['ALARM', 'LOAD', 'IDLE', 'DUMP'].includes(t.ActuatorMode)
  )
    return unknown('车况不完整')
  const hold = t.SafetyHold || t.ActuatorMode === 'ALARM' || truck.task?.status === 'SAFETY_HOLD'
  const output = !hold && t.MotorArmed && t.ActuatorMode === 'IDLE' ? t.SpeedPct : 0
  return {
    ready: true as const,
    truck,
    live,
    age,
    time,
    hold,
    output,
    lights: lampStates(t.LampMask).headlight,
    dump: !hold && t.SpeedPct === 0 && t.ActuatorMode === 'DUMP',
    load: !hold && t.SpeedPct === 0 && t.ActuatorMode === 'LOAD',
  }
}
export type Sample = ReturnType<typeof twinSample>

export type Mode = 'virtual' | 'hardware'
export type AmbientState = 'on' | 'off'
export type ActuatorMode = 'IDLE' | 'LOAD' | 'DUMP' | 'ALARM'
export type CommandStatus = 'simulated' | 'adapter_accepted' | 'firmware_confirmed' | 'confirmation_failed' | 'error'

export interface BenchStatus {
  mode: Mode
  ambient_light: AmbientState | null
  armed: boolean | null
  throttle: number | null
  steer: number | null
  actuator_mode: ActuatorMode | null
  alarm: boolean | null
  speed_limit_pct: number | null
}

type CanCommand = { kind: 'ambient'; state: AmbientState }
  | { kind: 'motion'; armed: boolean; throttle: number; steer: number; ttl_100ms: number }
  | { kind: 'actuator'; actuator_mode: ActuatorMode; alarm: boolean; speed_limit_pct: number }

type FirmwareReceipt = { can_rx: number; ambient_cmds: number } & (
  { last_ambient: string } | { motor_cmds: number; actuator_cmds: number; last_frame: string }
)

export interface CommandResult {
  ok: boolean
  mode: Mode
  status: CommandStatus
  command: string
  frame: { id: string; extended: boolean; bitrate: number; dlc: number; data: string }
  firmware: FirmwareReceipt | null
  error: string | null
}

export async function readBenchStatus(): Promise<Record<Mode, BenchStatus | null>> {
  const response = await fetch('/api/can/status')
  if (!response.ok) throw new Error('无法读取台架状态。')
  return response.json()
}

export async function sendCanCommand(mode: Mode, { kind, ...fields }: CanCommand): Promise<CommandResult> {
  const response = await fetch(`/api/can/${kind}`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ mode, ...fields }),
  })
  const result: CommandResult | { error: string } = await response.json()
  if (!('frame' in result)) throw new Error(result.error)
  return result
}

export function formatFirmwareReceipt(receipt: FirmwareReceipt | null): string {
  if (!receipt) return ''
  const counters = `RX ${receipt.can_rx} · 氛围灯 ${receipt.ambient_cmds}`
  return 'last_frame' in receipt
    ? `${counters} · 动力 ${receipt.motor_cmds} · 执行器 ${receipt.actuator_cmds} · ${receipt.last_frame}`
    : `${counters} · ${receipt.last_ambient}`
}

export type { CanCommand }

export type Mode = 'virtual' | 'hardware'
export type AmbientState = 'on' | 'off'
export type ActuatorMode = 'IDLE' | 'LOAD' | 'DUMP' | 'ALARM'
export type CommandStatus = 'simulated' | 'adapter_accepted' | 'firmware_confirmed' | 'confirmation_failed' | 'error'

interface BuzzerSnapshot {
  buzzer_enabled?: boolean | null
  buzzer_active?: boolean | null
  buzzer_alarm_active?: boolean | null
}

export interface BenchStatus extends BuzzerSnapshot {
  mode: Mode
  hold_available?: boolean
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
  | { kind: 'buzzer'; enabled: boolean }

type FirmwareReceipt = { can_rx: number; ambient_cmds: number; alarm?: boolean } & (
  { last_ambient: string } | {
    motor_cmds: number
    actuator_cmds: number
    last_frame: string
    motor_armed?: boolean
    safety_hold?: boolean
    left?: number
    right?: number
    beeper?: boolean
    buzzer_cmds?: number
    buzzer_enabled?: boolean
    buzzer_active?: boolean
    buzzer_alarm_active?: boolean
    mode?: ActuatorMode
  }
)

export interface CommandResult extends BuzzerSnapshot {
  ok: boolean
  mode: Mode
  status: CommandStatus
  command: string
  frame: { id: string; extended: boolean; bitrate: number; dlc: number; data: string }
  transmit_attempted?: boolean
  adapter_accepted: boolean
  firmware: FirmwareReceipt | null
  error: string | null
}

export interface HoldStatus {
  id: string
  phase: 'starting' | 'holding' | 'parking' | 'stopped' | 'error'
  sent: number
  confirmed: number
  firmware: FirmwareReceipt | null
  error: string | null
  parked: boolean
}

export type HoldRequest = { action: 'start'; throttle: number; steer: number }
  | { action: 'renew' | 'release' | 'status'; id: string }

export async function sendHoldRequest(mode: Mode, { action, ...fields }: HoldRequest): Promise<HoldStatus> {
  const response = await fetch(`/api/can/hold/${action}`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ mode, ...fields }),
    keepalive: action === 'release',
    signal: AbortSignal.timeout(action === 'renew' ? 300 : 1500),
  })
  const result: HoldStatus | { error?: string } = await response.json()
  if (!response.ok || !('id' in result)) throw new Error(result.error || '无法执行 CAN 长按操作。')
  return result
}

export async function readBenchStatus(): Promise<Record<Mode, BenchStatus | null>> {
  const response = await fetch('/api/can/status')
  if (!response.ok) throw new Error('无法读取 CAN 状态。')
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

export function formatTransmission(result: Pick<CommandResult, 'mode' | 'transmit_attempted' | 'adapter_accepted'>): string {
  if (result.mode !== 'hardware') return ''
  if (result.adapter_accepted) return '适配器已受理，不代表总线送达'
  if (result.transmit_attempted === false) return '未调用适配器发送'
  if (result.transmit_attempted) return '已尝试发送，未获适配器受理'
  return '发送状态未知'
}

export function formatBuzzerState(state: BuzzerSnapshot | null): string {
  if (state?.buzzer_alarm_active) return '告警鸣响中'
  if (state?.buzzer_active) return '鸣响中'
  return state?.buzzer_active === false ? '已静音' : '状态未确认'
}

export function formatFirmwareReceipt(receipt: FirmwareReceipt | null): string {
  if (!receipt) return ''
  const counters = `RX ${receipt.can_rx} · 氛围灯 ${receipt.ambient_cmds}`
  if (!('last_frame' in receipt)) return `${counters} · ${receipt.last_ambient}`
  const state = receipt.motor_armed === undefined
    ? ''
    : ` · 动力${receipt.motor_armed ? '已解锁' : '已锁定'} · 左轮 ${receipt.left ?? '—'}% · 右轮 ${receipt.right ?? '—'}%`
  const alarm = receipt.buzzer_cmds !== undefined
    ? ` · 蜂鸣器 ${receipt.buzzer_cmds} · 手动${receipt.buzzer_enabled ? '开启' : '关闭'} · ${formatBuzzerState(receipt)}`
    : receipt.alarm === undefined ? '' : ` · 蜂鸣器请求${receipt.alarm ? '开' : '关'}`
  const beeper = receipt.beeper === undefined ? '' : ` · PB8${receipt.beeper ? '高' : '低'}`
  const hold = receipt.safety_hold === undefined ? '' : ` · 安全联锁${receipt.safety_hold ? '开' : '关'}`
  const mode = receipt.mode ? ` · 模式 ${receipt.mode}` : ''
  return `${counters} · 动力 ${receipt.motor_cmds} · 执行器 ${receipt.actuator_cmds} · ${receipt.last_frame}${state}${alarm}${beeper}${hold}${mode}`
}

export type { CanCommand }

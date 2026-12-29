import type { ActuatorMode, EdgePolicy, TelemetryValues } from '../contracts'
import { composeLampMask, lampStates } from '../dispatch/model'

type BenchCommand =
  | { name: 'CarEnable'; paras: { armed: boolean } }
  | { name: 'VehicleMotion'; paras: { throttle: number; steer: number; duration_ms: number } }
  | { name: 'AmbientStrip'; paras: { on: boolean } }
  | { name: 'ActuatorAction'; paras: { mode: ActuatorMode; alarm: boolean } }
  | { name: 'BuzzerControl'; paras: { enabled: boolean } }
  | { name: 'EdgePolicy'; paras: EdgePolicy }

const WORK_AREA = 13
const clamp = (value: number, max: number) => Math.max(-max, Math.min(max, value))

export function createBench(now: number) {
  return {
    values: {
      Temp: 32, Humi: 47, LightPct: 65, AmbientOn: false, MotorArmed: false, SpeedPct: 0,
      FanPct: 13, ActuatorMode: 'IDLE', SafetyHold: false, LampMask: 10,
      BuzzerEnabled: false, BuzzerAlarmActive: false, BuzzerActive: false,
    } as TelemetryValues,
    policy: { auto_headlight: true, auto_fan: true, speed_limit_pct: 100 },
    pose: { x: 0, z: 0, heading: 0 },
    motion: { throttle: 0, steer: 0, until: 0 },
    speedKmh: 0,
    observedAt: now,
    stopReason: '车辆驻车',
  }
}

type Bench = ReturnType<typeof createBench>

function refreshReadback(state: Bench, now: number) {
  const values = state.values
  let headlight = lampStates(values.LampMask).headlight
  if (state.policy.auto_headlight) {
    if (values.LightPct <= 30) headlight = true
    else if (values.LightPct >= 40) headlight = false
  }
  if (state.policy.auto_fan) values.FanPct = Math.max(0, Math.min(100, Math.round(100 * (values.Temp - 30) / 15)))
  values.BuzzerActive = values.BuzzerEnabled || values.BuzzerAlarmActive
  values.LampMask = composeLampMask({
    headlight, motorArmed: values.MotorArmed, actuatorMode: values.ActuatorMode, fanPct: values.FanPct, cloudLamp: false,
  })
  values.SpeedPct = clamp(state.motion.throttle, state.policy.speed_limit_pct)
  state.speedKmh = Math.abs(values.SpeedPct) * 0.25
  state.observedAt = now
}

export function stopBench(state: Bench, now: number, reason: string) {
  state.motion = { throttle: 0, steer: 0, until: 0 }
  state.stopReason = reason
  refreshReadback(state, now)
}

export function applyBenchCommand(state: Bench, command: BenchCommand, now: number) {
  const { values } = state
  switch (command.name) {
    case 'CarEnable':
      if (command.paras.armed && values.SafetyHold) return { code: 2, text: '安全联锁已锁存' }
      values.MotorArmed = command.paras.armed
      if (!values.MotorArmed) stopBench(state, now, '动力已锁定')
      break
    case 'VehicleMotion': {
      const { throttle, steer, duration_ms } = command.paras
      if (!values.MotorArmed || values.SafetyHold) return { code: 2, text: '动力锁定或安全联锁' }
      if (!throttle) stopBench(state, now, '驻车')
      else {
        state.motion = { throttle, steer, until: now + Math.min(duration_ms, 500) }
        state.stopReason = ''
      }
      break
    }
    case 'AmbientStrip':
      values.AmbientOn = command.paras.on
      break
    case 'ActuatorAction':
      values.ActuatorMode = command.paras.mode
      values.BuzzerAlarmActive = command.paras.alarm
      values.SafetyHold = command.paras.mode === 'ALARM'
      if (values.SafetyHold) {
        values.MotorArmed = false
        stopBench(state, now, '安全联锁')
      }
      break
    case 'BuzzerControl':
      values.BuzzerEnabled = command.paras.enabled
      break
    case 'EdgePolicy':
      state.policy = { ...command.paras }
      break
  }
  refreshReadback(state, now)
  return { code: 0, text: '已受理 · 模拟执行' }
}

export function benchEnvironment(state: Bench, light: number, temperature: number, now: number) {
  state.values.LightPct = light
  state.values.Temp = temperature
  refreshReadback(state, now)
}

export function stepBench(state: Bench, since: number, now: number) {
  if (!state.motion.until) return
  const dt = Math.min(0.05, Math.max(0, Math.min(now, state.motion.until) - since) / 1000)
  const signedSpeed = Math.sign(state.values.SpeedPct) * state.speedKmh / 3.6
  const heading = state.pose.heading - state.motion.steer / 100 * signedSpeed * dt * 0.7
  const x = state.pose.x - Math.sin(heading) * signedSpeed * dt
  const z = state.pose.z - Math.cos(heading) * signedSpeed * dt
  if (Math.abs(x) > WORK_AREA || Math.abs(z) > WORK_AREA) {
    stopBench(state, now, '台架边界停车')
    return
  }
  state.pose = { x, z, heading }
  if (now >= state.motion.until) stopBench(state, now, '运动看门狗到期，输出归零')
}

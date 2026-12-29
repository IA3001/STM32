import { afterEach, expect, it, vi } from 'vitest'
import { formatBuzzerState, formatFirmwareReceipt, formatTransmission, sendCanCommand } from '../benchApi'

afterEach(() => vi.unstubAllGlobals())

it('sends all four controls through their same-origin JSON endpoints', async () => {
  const fetch = vi.fn(async () => new Response(JSON.stringify({ frame: {} })))
  vi.stubGlobal('fetch', fetch)
  await sendCanCommand('virtual', { kind: 'ambient', state: 'off' })
  await sendCanCommand('virtual', { kind: 'motion', armed: false, throttle: 0, steer: 0, ttl_100ms: 1 })
  await sendCanCommand('hardware', { kind: 'actuator', actuator_mode: 'ALARM', alarm: true, speed_limit_pct: 40 })
  await sendCanCommand('hardware', { kind: 'buzzer', enabled: false })
  for (const [index, kind, body] of [
    [1, 'ambient', { mode: 'virtual', state: 'off' }],
    [2, 'motion', { mode: 'virtual', armed: false, throttle: 0, steer: 0, ttl_100ms: 1 }],
    [3, 'actuator', { mode: 'hardware', actuator_mode: 'ALARM', alarm: true, speed_limit_pct: 40 }],
    [4, 'buzzer', { mode: 'hardware', enabled: false }],
  ] as const) {
    expect(fetch).toHaveBeenNthCalledWith(index, `/api/can/${kind}`, {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
    })
  }
})

it('distinguishes a blocked send, a transmit attempt and adapter acceptance', () => {
  expect(formatTransmission({ mode: 'hardware', transmit_attempted: false, adapter_accepted: false })).toBe('未调用适配器发送')
  expect(formatTransmission({ mode: 'hardware', transmit_attempted: true, adapter_accepted: false })).toBe('已尝试发送，未获适配器受理')
  expect(formatTransmission({ mode: 'hardware', transmit_attempted: true, adapter_accepted: true })).toBe('适配器已受理，不代表总线送达')
  expect(formatTransmission({ mode: 'virtual', transmit_attempted: false, adapter_accepted: false })).toBe('')
})

it('keeps extended and legacy receipt fields distinct from adapter acceptance', () => {
  expect(formatFirmwareReceipt(null)).toBe('')
  expect(formatFirmwareReceipt({ can_rx: 2, ambient_cmds: 1, last_ambient: '1ABCDE01#00' }))
    .toBe('RX 2 · 氛围灯 1 · 1ABCDE01#00')
  expect(formatFirmwareReceipt({ can_rx: 3, ambient_cmds: 1, motor_cmds: 1, actuator_cmds: 1, last_frame: '1ABCDE03#030128' }))
    .toBe('RX 3 · 氛围灯 1 · 动力 1 · 执行器 1 · 1ABCDE03#030128')
})

it('shows the STM32 execution snapshot separately from the CAN counters', () => {
  expect(formatFirmwareReceipt({
    can_rx: 4,
    ambient_cmds: 1,
    motor_cmds: 1,
    actuator_cmds: 1,
    last_frame: '1ABCDE03#030128',
    alarm: true,
    motor_armed: false,
    safety_hold: true,
    left: 0,
    right: 0,
    beeper: true,
    mode: 'ALARM',
  })).toBe('RX 4 · 氛围灯 1 · 动力 1 · 执行器 1 · 1ABCDE03#030128 · 动力已锁定 · 左轮 0% · 右轮 0% · 蜂鸣器请求开 · PB8高 · 安全联锁开 · 模式 ALARM')
})

it('distinguishes alarm sound from a manual request and transient PB8 level', () => {
  expect(formatBuzzerState(null)).toBe('状态未确认')
  expect(formatBuzzerState({ buzzer_active: false })).toBe('已静音')
  expect(formatBuzzerState({ buzzer_active: true })).toBe('鸣响中')
  expect(formatFirmwareReceipt({
    can_rx: 2, ambient_cmds: 0, motor_cmds: 0, actuator_cmds: 1, last_frame: '1ABCDE04#00',
    buzzer_cmds: 1, buzzer_enabled: false, buzzer_active: true, buzzer_alarm_active: true, beeper: false,
  })).toContain('蜂鸣器 1 · 手动关闭 · 告警鸣响中 · PB8低')
})

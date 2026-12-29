import { describe, expect, it } from 'vitest'
import { applyBenchCommand, benchEnvironment, createBench, stepBench, stopBench } from '../vehicle'

const arm = { name: 'CarEnable', paras: { armed: true } } as const
const drive = { name: 'VehicleMotion', paras: { throttle: -60, steer: 50, duration_ms: 800 } } as const

describe('single truck bench', () => {
  it('reports signed limited output and stops at the watchdog deadline', () => {
    const bench = createBench(0)
    expect(applyBenchCommand(bench, drive, 0).code).toBe(2)
    applyBenchCommand(bench, arm, 1)
    applyBenchCommand(bench, { name: 'EdgePolicy', paras: { ...bench.policy, speed_limit_pct: 30 } }, 1)
    expect(applyBenchCommand(bench, drive, 10).code).toBe(0)
    expect(bench.values.SpeedPct).toBe(-30)
    expect(bench.speedKmh).toBe(7.5)
    stepBench(bench, 10, 60)
    expect(bench.pose.z).toBeGreaterThan(0)
    expect(bench.pose.heading).toBeGreaterThan(0)
    stepBench(bench, 490, 510)
    expect(bench.values).toMatchObject({ SpeedPct: 0, MotorArmed: true })
    expect(bench.observedAt).toBe(510)
  })

  it('clears motion on input loss and requires rearming after an alarm', () => {
    const bench = createBench(0)
    applyBenchCommand(bench, arm, 1)
    applyBenchCommand(bench, drive, 2)
    stopBench(bench, 3, 'blur')
    expect(bench.values.SpeedPct).toBe(0)
    applyBenchCommand(bench, drive, 4)
    applyBenchCommand(bench, { name: 'ActuatorAction', paras: { mode: 'ALARM', alarm: true } }, 5)
    expect(bench.values).toMatchObject({ SpeedPct: 0, MotorArmed: false, SafetyHold: true, BuzzerActive: true })
    expect(applyBenchCommand(bench, arm, 6).code).toBe(2)
    applyBenchCommand(bench, { name: 'ActuatorAction', paras: { mode: 'IDLE', alarm: false } }, 7)
    expect(bench.values).toMatchObject({ MotorArmed: false, SafetyHold: false, BuzzerActive: false })
    expect(applyBenchCommand(bench, drive, 8).code).toBe(2)
  })

  it('shows local ambient, headlight and fan readings independently', () => {
    const bench = createBench(0)
    applyBenchCommand(bench, { name: 'AmbientStrip', paras: { on: true } }, 1)
    benchEnvironment(bench, 10, 42, 2)
    expect(bench.values.AmbientOn).toBe(true)
    expect(bench.values.LampMask & 1).toBe(1)
    expect(bench.values.FanPct).toBe(80)
  })
})

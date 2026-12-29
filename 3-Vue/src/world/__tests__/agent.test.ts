import { describe, expect, it, vi } from 'vitest'
import type { GeofenceEventRequest, Task, TruckId } from '../../contracts'
import { createTruckAgent } from '../agent'
import { STOP_POINTS } from '../cruise'

const baseTask = (overrides: Partial<Task> = {}): Task => ({
  task_id: 't-20261226-0007',
  truck_id: 'DEMO-01',
  task_type: 'HAUL',
  status: 'TO_LOAD',
  created_at: '2026-12-26T11:58:00.000Z',
  updated_at: '2026-12-26T11:58:00.000Z',
  held_from: null,
  duration_s: null,
  history: [],
  ...overrides,
})

function makeAgent(reportImpl?: (truckId: TruckId, event: GeofenceEventRequest) => Promise<unknown>) {
  const reports: Array<{ truckId: TruckId; event: GeofenceEventRequest }> = []
  const report =
    reportImpl ??
    vi.fn(async (truckId: TruckId, event: GeofenceEventRequest) => {
      reports.push({ truckId, event })
      return { accepted: true }
    })
  const agent = createTruckAgent({
    truckId: 'DEMO-01',
    initialPose: { x: 1.7, z: 8.5, heading: 0 },
    reportGeofence: report,
    clock: (() => {
      let tick = 0
      return () => `2026-12-26T12:00:${String(tick++).padStart(2, '0')}.000Z`
    })(),
  })
  return { agent, reports, report }
}

function advance(
  agent: ReturnType<typeof createTruckAgent>,
  seconds: number,
  options: { serverLimitPct?: number } = {},
) {
  const dt = 0.1
  for (let i = 0; i < Math.round(seconds / dt); i += 1) {
    agent.step(dt, { serverLimitPct: options.serverLimitPct ?? 100 })
  }
  return agent.pose
}

describe('TruckAgent 自动巡航与围栏上报', () => {
  it('默认巡航沿环路行驶，进入坡道限速区时上报并本地限速 40%', () => {
    const { agent, reports } = makeAgent()
    expect(agent.cruising).toBe(true)
    expect(agent.speedLimitPct).toBe(100)

    advance(agent, 1)
    expect(reports).toHaveLength(1)
    expect(reports[0]).toEqual({
      truckId: 'DEMO-01',
      event: {
        zone: 'RAMP_ZONE',
        event: 'enter',
        at: expect.any(String),
        position: { x: expect.any(Number), y: 0.07, z: expect.any(Number) },
      },
    })
    expect(agent.activeZones).toEqual(['RAMP_ZONE'])
    expect(agent.speedLimitPct).toBe(40)
    expect(reports[0]?.event.at).toMatch(/^2026-12-26T12:00:\d\d\.000Z$/)
  })

  it('运石任务 TO_LOAD 自动驶向装料位并按顺序上报经过的围栏', () => {
    const { agent, reports } = makeAgent()
    agent.setTask(baseTask())
    const pose = advance(agent, 40)
    expect(pose.x).toBeCloseTo(STOP_POINTS.LOAD_ZONE.x, 4)
    expect(pose.z).toBeCloseTo(STOP_POINTS.LOAD_ZONE.z, 4)
    expect(reports.map(({ event }) => `${event.event}:${event.zone}`)).toEqual([
      'enter:RAMP_ZONE',
      'exit:RAMP_ZONE',
      'enter:DARK_ZONE',
      'exit:DARK_ZONE',
      'enter:LOAD_ZONE',
    ])
    expect(agent.activeZones).toEqual(['LOAD_ZONE'])
  })

  it('LOADING 期间原地等待，HAULING 时驶向卸料位并跨越装卸边界', () => {
    const { agent, reports } = makeAgent()
    agent.setTask(baseTask())
    advance(agent, 40)
    reports.length = 0

    agent.setTask(baseTask({ status: 'LOADING' }))
    const held = advance(agent, 5)
    expect(held.x).toBeCloseTo(STOP_POINTS.LOAD_ZONE.x, 4)
    expect(reports).toEqual([])

    agent.setTask(baseTask({ status: 'HAULING' }))
    const dumped = advance(agent, 10)
    expect(dumped.x).toBeCloseTo(STOP_POINTS.DUMP_ZONE.x, 4)
    expect(dumped.z).toBeCloseTo(STOP_POINTS.DUMP_ZONE.z, 4)
    expect(reports.map(({ event }) => `${event.event}:${event.zone}`)).toEqual([
      'exit:LOAD_ZONE',
      'enter:DUMP_ZONE',
    ])
    expect(agent.activeZones).toEqual(['DUMP_ZONE'])
  })

  it('SAFETY_HOLD 时自动巡航停住，不移动也不上报新围栏', () => {
    const { agent, reports } = makeAgent()
    agent.setTask(baseTask())
    advance(agent, 40)
    reports.length = 0
    agent.setTask(baseTask({ status: 'SAFETY_HOLD', held_from: 'LOADING' }))
    const pose = advance(agent, 5)
    expect(pose.x).toBeCloseTo(STOP_POINTS.LOAD_ZONE.x, 4)
    expect(reports).toEqual([])
  })

  it('服务端策略限速与本地围栏限速取较小值', () => {
    const { agent } = makeAgent()
    agent.setTask(baseTask({ task_type: 'INSPECT', status: 'HAULING' }))
    advance(agent, 1, { serverLimitPct: 60 })
    expect(agent.activeZones).toEqual(['RAMP_ZONE'])
    expect(agent.speedLimitPct).toBe(40)
    advance(agent, 5, { serverLimitPct: 30 })
    expect(agent.speedLimitPct).toBe(30)
  })

  it('手动驾驶位置覆盖自动巡航，驶入围栏仍然上报', () => {
    const { agent, reports } = makeAgent()
    agent.setManualPose({ x: 16, z: 8.5, heading: -Math.PI / 2 })
    expect(agent.cruising).toBe(false)
    advance(agent, 2)
    expect(agent.pose.x).toBeCloseTo(16, 5)
    expect(agent.pose.z).toBeCloseTo(8.5, 5)
    expect(reports.map(({ event }) => `${event.event}:${event.zone}`)).toEqual(['enter:DARK_ZONE'])

    agent.setCruising(true)
    advance(agent, 1)
    expect(agent.cruising).toBe(true)
    expect(agent.pose.x).toBeGreaterThan(16)
  })

  it('恢复自动驾驶后按限速驶回环路，保持当前位置连续', () => {
    const { agent } = makeAgent()
    agent.setManualPose({ x: 11, z: 12, heading: 0 })
    agent.setCruising(true)
    const pose = agent.step(0.25, { serverLimitPct: 40 })
    expect(pose.x).toBe(11)
    expect(pose.z).toBeCloseTo(11.6)
    expect(agent.activeZones).toEqual([])
  })

  it('围栏上报失败不中断巡航，并通知 onReportError', async () => {
    const onReportError = vi.fn()
    const failing = createTruckAgent({
      truckId: 'DEMO-01',
      initialPose: { x: 1.7, z: 8.5, heading: 0 },
      reportGeofence: vi.fn(async () => {
        throw new Error('offline')
      }),
      onReportError,
      clock: () => '2026-12-26T12:00:00.000Z',
    })
    advance(failing, 2)
    await new Promise((resolve) => setTimeout(resolve, 0))
    // 进入坡道限速区后按 40% 限速继续前进：2.3 m @ 4 m/s + 1.425 s @ 1.6 m/s ≈ 6.28 m。
    expect(failing.pose.x).toBeGreaterThan(6)
    expect(failing.activeZones).toEqual(['RAMP_ZONE'])
    expect(onReportError).toHaveBeenCalledTimes(1)
  })
})

import { describe, expect, it, vi } from 'vitest'
import type { AlertRecord, FleetSnapshot, Task, TimelineEntry, Truck } from '../../contracts'
import type { DispatchState } from '../model'
import { createTwinSession, type SocketLike, type TwinSessionApi } from '../session'

const NOW = '2026-12-26T12:00:00.000Z'
const flush = () => new Promise((resolve) => setTimeout(resolve, 0))

function makeTruck(temp: number): Truck {
  return {
    truck_id: 'DEMO-01',
    kind: 'real',
    device_id: null,
    online: true,
    telemetry: {
      Temp: temp,
      Humi: 56,
      LightPct: 62,
      AmbientOn: true,
      MotorArmed: false,
      SpeedPct: 0,
      FanPct: 0,
      ActuatorMode: 'IDLE',
      SafetyHold: false,
      LampMask: 2,
    },
    telemetry_source: { kind: 'sim', observed_at: NOW, reported_at: null, age_ms: 0 },
    policy: { auto_headlight: true, auto_fan: true, speed_limit_pct: 100 },
    zones: [],
    tablet: { online: false, last_heartbeat_at: null, scenario: null, frame_source: null },
    task: null,
    last_alert: null,
  }
}

function makeTask(): Task {
  return {
    task_id: 't-20261226-0001',
    truck_id: 'DEMO-01',
    task_type: 'HAUL',
    status: 'TO_LOAD',
    created_at: NOW,
    updated_at: NOW,
    held_from: null,
    duration_s: null,
    history: [{ status: 'TO_LOAD', at: NOW, event: 'dispatch' }],
  }
}

function makeEntry(): TimelineEntry {
  return {
    event_id: 'evt-1',
    truck_id: 'DEMO-01',
    scenario: 'HELMET',
    event_type: 'NO_HELMET',
    severity: 'CRITICAL',
    label: 'head',
    confidence: 0.87,
    distance_m: null,
    bbox: [0.4, 0.2, 0.6, 0.6],
    frame_source: 'camera',
    frame_id: 'road-1',
    occurred_at: NOW,
    debounce: { confirm_frames: 3, cooldown_ms: 3000, suppressed_count: 2 },
    received_at: NOW,
    task_status: 'SAFETY_HOLD',
    hold_triggered: true,
    commands: [],
  }
}

function makeAlert(): AlertRecord {
  const { received_at: _received, task_status, hold_triggered: _held, commands, ...event } = makeEntry()
  return {
    truck_id: 'DEMO-01',
    event,
    received_at: NOW,
    task_status,
    commands,
  }
}

class FakeSocket implements SocketLike {
  onopen: ((event: unknown) => void) | null = null
  onmessage: ((event: MessageEvent<unknown>) => void) | null = null
  onerror: ((event: Event) => void) | null = null
  onclose: ((event: CloseEvent) => void) | null = null
  closed = false

  close() {
    this.closed = true
  }

  emitMessage(message: unknown) {
    this.onmessage?.(new MessageEvent('message', { data: typeof message === 'string' ? message : JSON.stringify(message) }))
  }

  emitClose() {
    this.onclose?.(new Event('close') as CloseEvent)
  }

  emitError() {
    this.onerror?.(new Event('error'))
  }
}

function setup(overrides: {
  fetchFleet?: (() => Promise<FleetSnapshot>) | undefined
  fetchTasks?: (() => Promise<Task[]>) | undefined
  fetchEvents?: ((id: 'DEMO-01' | 'SIM-02') => Promise<TimelineEntry[]>) | undefined
} = {}) {
  const snapshot: FleetSnapshot = { server_time: NOW, mode: 'mock', trucks: [makeTruck(23.4)] }
  const api: TwinSessionApi = {
    fetchFleet: overrides.fetchFleet ?? vi.fn(async () => snapshot),
    fetchTasks: overrides.fetchTasks ?? vi.fn(async () => [makeTask()]),
    fetchEvents: overrides.fetchEvents ?? vi.fn(async (id) => (id === 'DEMO-01' ? [makeEntry()] : [])),
  }
  const sockets: FakeSocket[] = []
  const states: DispatchState[] = []
  const alerts: AlertRecord[] = []
  const scheduled: Array<{ fn: () => void; delayMs: number }> = []
  const cancelled: unknown[] = []
  let now = NOW
  const session = createTwinSession({
    api,
    wsUrl: 'ws://127.0.0.1:5173/api/v1/ws',
    createSocket: () => {
      const socket = new FakeSocket()
      sockets.push(socket)
      return socket
    },
    now: () => now,
    reconnectDelayMs: 2500,
    onState: (state) => states.push(state),
    onAlert: (alert) => alerts.push(alert),
    schedule: (fn, delayMs) => {
      scheduled.push({ fn, delayMs })
      return scheduled.length
    },
    cancelSchedule: (handle) => {
      cancelled.push(handle)
    },
  })
  return {
    api,
    sockets,
    states,
    alerts,
    scheduled,
    cancelled,
    session,
    setNow: (value: string) => {
      now = value
    },
  }
}

describe('TwinSession 连接与数据流', () => {
  it('hello 建立在线状态并拉取任务列表与两车告警时间轴', async () => {
    const context = setup()
    context.session.start()
    expect(context.sockets).toHaveLength(1)
    context.sockets[0]?.emitMessage({
      type: 'hello',
      seq: 1,
      server_time: NOW,
      data: { mode: 'mock', trucks: [makeTruck(23.4)] },
    })
    expect(context.states.at(-1)?.connection).toBe('online')
    await flush()
    const state = context.states.at(-1)
    expect(state?.mode).toBe('mock')
    expect(state?.tasks.map((task) => task.task_id)).toEqual(['t-20261226-0001'])
    expect(state?.timeline.map((entry) => entry.event_id)).toEqual(['evt-1'])
    expect(context.api.fetchEvents).toHaveBeenCalledWith('DEMO-01')
    expect(context.api.fetchEvents).toHaveBeenCalledWith('SIM-02')
  })

  it('页面返回后重新报告仍然离线的连接', () => {
    const { session, sockets, states } = setup()
    session.start()
    sockets[0]?.emitClose()
    session.stop()
    session.start()
    sockets[1]?.emitClose()
    expect(states.map(state => state.connection)).toEqual(['offline', 'connecting', 'offline'])
  })

  it('seq 跳号时重新拉取 /fleet 并合并快照', async () => {
    const fetchFleet = vi.fn(async () => ({
      server_time: NOW,
      mode: 'mock',
      trucks: [makeTruck(31.5)],
    }))
    const context = setup({ fetchFleet })
    context.session.start()
    context.sockets[0]?.emitMessage({
      type: 'hello',
      seq: 1,
      server_time: NOW,
      data: { mode: 'mock', trucks: [makeTruck(23.4)] },
    })
    await flush()
    context.sockets[0]?.emitMessage({
      type: 'fleet.update',
      seq: 4,
      server_time: NOW,
      data: { trucks: [makeTruck(24)] },
    })
    expect(context.states.at(-1)?.lastSeq).toBe(4)
    await flush()
    expect(fetchFleet).toHaveBeenCalledTimes(1)
    expect(context.states.at(-1)?.trucks[0]?.telemetry.Temp).toBe(31.5)
  })

  it('忽略旧包、重复包和迟到的车队重拉，不回退安全联锁', async () => {
    let finish!: (fleet: FleetSnapshot) => void
    const fetchFleet = vi.fn(() => new Promise<FleetSnapshot>((resolve) => { finish = resolve }))
    const context = setup({ fetchFleet })
    context.session.start()
    const ws = context.sockets[0]!
    const open = makeTruck(23.4)
    const held = { ...open, telemetry: { ...open.telemetry, SafetyHold: true } }
    ws.emitMessage({ type: 'hello', seq: 1, server_time: NOW, data: { mode: 'mock', trucks: [open] } })
    ws.emitMessage({ type: 'alert', seq: 3, server_time: NOW, data: makeAlert() })
    ws.emitMessage({ type: 'alert', seq: 3, server_time: NOW, data: makeAlert() })
    ws.emitMessage({ type: 'fleet.update', seq: 4, server_time: NOW, data: { trucks: [held] } })
    ws.emitMessage({ type: 'fleet.update', seq: 2, server_time: NOW, data: { trucks: [open] } })
    expect(context.alerts).toHaveLength(1)
    expect(context.session.getState().trucks[0]?.telemetry.SafetyHold).toBe(true)
    finish({ mode: 'mock', server_time: NOW, trucks: [open] })
    await flush()
    expect(fetchFleet).toHaveBeenCalledOnce()
    expect(context.session.getState().trucks[0]?.telemetry.SafetyHold).toBe(true)
  })

  it('alert 报文写入时间轴并通知 3D 场景高亮', async () => {
    const context = setup()
    context.session.start()
    context.sockets[0]?.emitMessage({
      type: 'hello',
      seq: 1,
      server_time: NOW,
      data: { mode: 'mock', trucks: [makeTruck(23.4)] },
    })
    await flush()
    const alert = makeAlert()
    context.sockets[0]?.emitMessage({
      type: 'alert',
      seq: 2,
      server_time: NOW,
      data: alert,
    })
    expect(context.alerts).toEqual([alert])
    expect(context.states.at(-1)?.timeline[0]?.event_id).toBe('evt-1')
    expect(context.states.at(-1)?.trucks[0]?.last_alert?.event.event_id).toBe('evt-1')
  })

  it('忽略非法或未知 WebSocket 报文', async () => {
    const context = setup()
    context.session.start()
    const before = context.states.at(-1)
    context.sockets[0]?.emitMessage('oops')
    context.sockets[0]?.emitMessage({ type: 'future.event', seq: 2, server_time: NOW, data: {} })
    expect(context.states.at(-1)).toEqual(before)
    context.sockets[0]?.emitMessage({
      type: 'hello',
      seq: 1,
      server_time: NOW,
      data: { mode: 'mock', trucks: [makeTruck(23.4)] },
    })
    expect(context.states.at(-1)?.connection).toBe('online')
  })

  it('断线时切换离线样例并定时重连', async () => {
    const context = setup()
    context.session.start()
    context.sockets[0]?.emitMessage({
      type: 'hello',
      seq: 1,
      server_time: NOW,
      data: { mode: 'mock', trucks: [makeTruck(23.4)] },
    })
    await flush()
    context.setNow('2026-12-26T13:00:00.000Z')
    context.sockets[0]?.emitClose()
    const offline = context.states.at(-1)
    expect(offline?.connection).toBe('offline')
    expect(offline?.trucks.map((truck) => truck.truck_id)).toEqual(['DEMO-01', 'SIM-02'])
    expect(offline?.trucks[0]?.telemetry_source.reported_at).toBe('2026-12-26T13:00:00.000Z')
    expect(context.scheduled).toHaveLength(1)
    expect(context.scheduled[0]?.delayMs).toBe(2500)

    context.scheduled[0]?.fn()
    expect(context.sockets).toHaveLength(2)
    context.sockets[1]?.emitMessage({
      type: 'hello',
      seq: 1,
      server_time: NOW,
      data: { mode: 'mock', trucks: [makeTruck(23.4)] },
    })
    expect(context.states.at(-1)?.connection).toBe('online')
    await flush()
  })

  it('重复的 error/close 只标记一次离线并只安排一次重连', async () => {
    const context = setup()
    context.session.start()
    context.sockets[0]?.emitError()
    context.sockets[0]?.emitClose()
    expect(context.states.filter((state) => state.connection === 'offline')).toHaveLength(1)
    expect(context.scheduled).toHaveLength(1)
    expect(context.sockets[0]?.closed).toBe(true)
  })

  it('stop 关闭连接并取消已安排的重连', async () => {
    const context = setup()
    context.session.start()
    context.sockets[0]?.emitClose()
    expect(context.scheduled).toHaveLength(1)
    context.session.stop()
    expect(context.cancelled).toEqual([1])
    expect(context.sockets[0]?.closed).toBe(true)
    context.scheduled[0]?.fn()
    expect(context.sockets).toHaveLength(1)
  })
})

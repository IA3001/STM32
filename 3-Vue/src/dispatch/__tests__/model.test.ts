import { describe, expect, it } from 'vitest'
import type { AlertRecord, Task, TimelineEntry, Truck, TruckId, WsMessage } from '../../contracts'
import {
  applyFleetSnapshot,
  applyTaskList,
  applyTimeline,
  applyWsMessage,
  cameraFacingLabel,
  composeLampMask,
  dwellRemainingMs,
  frameSourceLabel,
  initialDispatchState,
  lampStates,
  markOffline,
  offlineTrucks,
  parseWsMessage,
  sceneModeLabel,
  sourceLabel,
  tabletSourceLabel,
} from '../model'

const t = (second: number) => `2026-12-26T12:00:${String(second).padStart(2, '0')}.000Z`

function makeTruck(id: TruckId, overrides: Partial<Truck> = {}): Truck {
  return {
    truck_id: id,
    kind: id === 'DEMO-01' ? 'real' : 'sim',
    device_id: null,
    online: true,
    telemetry: {
      Temp: 23.4,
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
    telemetry_source: { kind: 'sim', observed_at: t(1), reported_at: null, age_ms: 0 },
    policy: { auto_headlight: true, auto_fan: true, speed_limit_pct: 100 },
    zones: [],
    tablet: { online: false, last_heartbeat_at: null, scenario: null, frame_source: null },
    task: null,
    last_alert: null,
    ...overrides,
  }
}

function makeTask(overrides: Partial<Task> = {}): Task {
  return {
    task_id: 't-20261226-0001',
    truck_id: 'DEMO-01',
    task_type: 'HAUL',
    status: 'TO_LOAD',
    created_at: t(0),
    updated_at: t(0),
    held_from: null,
    duration_s: null,
    history: [{ status: 'TO_LOAD', at: t(0), event: 'dispatch' }],
    ...overrides,
  }
}

function makeAlert(overrides: Partial<AlertRecord> = {}): AlertRecord {
  return {
    truck_id: 'DEMO-01',
    event: {
      event_id: '3f2a9c1e-7b4d-4e8a-9c21-5d6f7a8b9c0d',
      truck_id: 'DEMO-01',
      scenario: 'HELMET',
      event_type: 'NO_HELMET',
      severity: 'CRITICAL',
      label: 'head',
      confidence: 0.87,
      distance_m: null,
      bbox: [0.41, 0.22, 0.58, 0.61],
      frame_source: 'camera',
      frame_id: 'road-000173',
      occurred_at: t(10),
      debounce: { confirm_frames: 3, cooldown_ms: 3000, suppressed_count: 2 },
    },
    received_at: t(11),
    task_status: 'SAFETY_HOLD',
    commands: [
      { command_name: 'CarEnable', paras: { armed: false }, status: 'applied', result_code: 0 },
      { command_name: 'ActuatorAction', paras: { mode: 'ALARM', alarm: true }, status: 'applied', result_code: 0 },
    ],
    ...overrides,
  }
}

const hello = (seq: number, trucks: Truck[]): WsMessage => ({
  type: 'hello',
  seq,
  server_time: t(1),
  data: { mode: 'mock', trucks },
})

describe('LampMask 位映射', () => {
  it('按契约 4.3 解析 5 路灯位', () => {
    expect(lampStates(0)).toEqual({ headlight: false, lock: false, load: false, fan: false, cloud: false })
    expect(lampStates(2)).toEqual({ headlight: false, lock: true, load: false, fan: false, cloud: false })
    expect(lampStates(21)).toEqual({ headlight: true, lock: false, load: true, fan: false, cloud: true })
    expect(lampStates(31)).toEqual({ headlight: true, lock: true, load: true, fan: true, cloud: true })
  })

  it('从车况字段合成离线灯位掩码', () => {
    expect(
      composeLampMask({ headlight: false, motorArmed: false, actuatorMode: 'IDLE', fanPct: 0, cloudLamp: false }),
    ).toBe(2)
    expect(
      composeLampMask({ headlight: true, motorArmed: true, actuatorMode: 'LOAD', fanPct: 13, cloudLamp: true }),
    ).toBe(1 + 4 + 8 + 16)
    expect(
      composeLampMask({ headlight: false, motorArmed: true, actuatorMode: 'ALARM', fanPct: 0, cloudLamp: false }),
    ).toBe(0)
  })
})

describe('离线兜底样例', () => {
  it('两辆车都带本机样例来源与本地时间戳', () => {
    const now = '2026-12-26T13:00:00.000Z'
    const trucks = offlineTrucks(now)
    expect(trucks.map((truck) => truck.truck_id)).toEqual(['DEMO-01', 'SIM-02'])
    for (const truck of trucks) {
      expect(truck.telemetry_source).toEqual({
        kind: 'local_sample',
        observed_at: now,
        reported_at: now,
        age_ms: 0,
      })
      expect(truck.online).toBe(false)
      expect(truck.telemetry.LampMask).toBe(
        composeLampMask({
          headlight: (truck.telemetry.LampMask & 1) !== 0,
          motorArmed: truck.telemetry.MotorArmed,
          actuatorMode: truck.telemetry.ActuatorMode,
          fanPct: truck.telemetry.FanPct,
          cloudLamp: (truck.telemetry.LampMask & 16) !== 0,
        }),
      )
    }
    expect(trucks[0]?.telemetry.Temp).toBe(23.4)
    expect(trucks[0]?.telemetry.Humi).toBe(56)
    expect(trucks[1]?.telemetry.Temp).toBe(32)
    expect(trucks[1]?.telemetry.FanPct).toBe(13)
    expect(sourceLabel('local_sample')).toBe('本机样例')
    expect(sourceLabel('iotda_shadow')).toBe('IoTDA 影子')
    expect(sourceLabel('sim')).toBe('孪生仿真')
  })
})

describe('WebSocket 报文解析', () => {
  it('解析合法 JSON 报文并忽略非法或未知类型', () => {
    const raw = JSON.stringify(hello(1, [makeTruck('DEMO-01')]))
    const parsed = parseWsMessage(raw)
    expect(parsed?.type).toBe('hello')
    expect(parseWsMessage('not json')).toBeNull()
    expect(parseWsMessage(JSON.stringify({ type: 'future.type', seq: 1, data: {} }))).toBeNull()
    expect(parseWsMessage(JSON.stringify({ type: 'fleet.update', seq: 'x', data: {} }))).toBeNull()
    expect(parseWsMessage(JSON.stringify({ type: 'alert', seq: 2, server_time: t(1), data: {} }))).toBeNull()
  })
})

describe('调度状态 reducer', () => {
  it('hello 建立在线状态、运行模式与车队', () => {
    const { state, resync } = applyWsMessage(
      initialDispatchState(),
      hello(1, [makeTruck('DEMO-01'), makeTruck('SIM-02')]),
    )
    expect(resync).toBe(false)
    expect(state.connection).toBe('online')
    expect(state.mode).toBe('mock')
    expect(state.serverTime).toBe(t(1))
    expect(state.trucks.map((truck) => truck.truck_id)).toEqual(['DEMO-01', 'SIM-02'])
    expect(state.lastSeq).toBe(1)
  })

  it('fleet.update 替换车队并合并车辆当前任务', () => {
    const task = makeTask()
    const first = applyWsMessage(initialDispatchState(), hello(1, [makeTruck('DEMO-01')])).state
    const updated = makeTruck('DEMO-01', {
      telemetry: { ...makeTruck('DEMO-01').telemetry, Temp: 35.5, LampMask: 8 },
      task,
    })
    const { state, resync } = applyWsMessage(first, {
      type: 'fleet.update',
      seq: 2,
      server_time: t(2),
      data: { trucks: [updated] },
    })
    expect(resync).toBe(false)
    expect(state.trucks[0]?.telemetry.Temp).toBe(35.5)
    expect(state.tasks.map((entry) => entry.task_id)).toEqual([task.task_id])
    expect(state.serverTime).toBe(t(2))
  })

  it('seq 跳号时要求重拉车队快照', () => {
    const base = applyWsMessage(initialDispatchState(), hello(1, [makeTruck('DEMO-01')])).state
    const next = applyWsMessage(base, {
      type: 'fleet.update',
      seq: 2,
      server_time: t(2),
      data: { trucks: [makeTruck('DEMO-01')] },
    })
    expect(next.resync).toBe(false)
    const gap = applyWsMessage(next.state, {
      type: 'fleet.update',
      seq: 4,
      server_time: t(3),
      data: { trucks: [makeTruck('DEMO-01')] },
    })
    expect(gap.resync).toBe(true)
    expect(gap.state.lastSeq).toBe(4)
    const after = applyWsMessage(gap.state, {
      type: 'camera.link',
      seq: 5,
      server_time: t(4),
      data: { truck_id: 'DEMO-01', cab_frame_id: 'cab-1', road_frame_id: 'road-1', captured_at: t(4) },
    })
    expect(after.resync).toBe(false)
    expect(after.state.lastSeq).toBe(5)
  })

  it('重连后的 hello 重置 seq 基线', () => {
    const base = applyWsMessage(initialDispatchState(), hello(40, [makeTruck('DEMO-01')])).state
    const reconnected = applyWsMessage(markOffline(base, base.serverTime!), hello(1, [makeTruck('DEMO-01'), makeTruck('SIM-02')]))
    expect(reconnected.resync).toBe(false)
    expect(reconnected.state.lastSeq).toBe(1)
    expect(reconnected.state.trucks).toHaveLength(2)
  })

  it('task.update 更新任务列表与车辆当前任务', () => {
    const base = applyWsMessage(initialDispatchState(), hello(1, [makeTruck('DEMO-01')])).state
    const withFirst = applyTaskList(base, [makeTask({ task_id: 't-old', created_at: t(0) })])
    const changed = makeTask({
      task_id: 't-new',
      status: 'HAULING',
      created_at: t(5),
      updated_at: t(6),
      history: [
        { status: 'TO_LOAD', at: t(5), event: 'dispatch' },
        { status: 'HAULING', at: t(6), event: 'loading done' },
      ],
    })
    const { state } = applyWsMessage(withFirst, {
      type: 'task.update',
      seq: 2,
      server_time: t(6),
      data: { task: changed },
    })
    expect(state.tasks.map((task) => task.task_id)).toEqual(['t-new', 't-old'])
    expect(state.trucks[0]?.task?.status).toBe('HAULING')
  })

  it('alert 写入时间轴、更新车辆 last_alert 并按 event_id 去重', () => {
    const base = applyWsMessage(initialDispatchState(), hello(1, [makeTruck('DEMO-01')])).state
    const alert = makeAlert()
    const once = applyWsMessage(base, {
      type: 'alert',
      seq: 2,
      server_time: t(11),
      data: alert,
    })
    expect(once.state.timeline).toHaveLength(1)
    expect(once.state.timeline[0]?.event_id).toBe(alert.event.event_id)
    expect(once.state.timeline[0]?.received_at).toBe(t(11))
    expect(once.state.timeline[0]?.task_status).toBe('SAFETY_HOLD')
    expect(once.state.trucks[0]?.last_alert?.event.event_id).toBe(alert.event.event_id)

    const twice = applyWsMessage(once.state, {
      type: 'alert',
      seq: 3,
      server_time: t(12),
      data: alert,
    })
    expect(twice.state.timeline).toHaveLength(1)
  })

  it('合并车队快照、任务列表与告警时间轴', () => {
    const base = applyWsMessage(initialDispatchState(), hello(1, [makeTruck('DEMO-01')])).state
    const snapshot = {
      server_time: t(2),
      mode: 'mock',
      trucks: [makeTruck('DEMO-01', { telemetry: { ...makeTruck('DEMO-01').telemetry, Temp: 30 } })],
    }
    const withFleet = applyFleetSnapshot(base, snapshot)
    expect(withFleet.trucks[0]?.telemetry.Temp).toBe(30)
    expect(withFleet.serverTime).toBe(t(2))

    const withTasks = applyTaskList(withFleet, [makeTask({ task_id: 't-1' })])
    expect(withTasks.tasks).toHaveLength(1)

    const entry = (id: string, receivedAt: string): TimelineEntry => ({
      ...makeAlert().event,
      event_id: id,
      received_at: receivedAt,
      task_status: 'SAFETY_HOLD',
      hold_triggered: true,
      commands: [],
    })
    const withTimeline = applyTimeline(withTasks, [entry('e1', t(10)), entry('e2', t(12))])
    expect(withTimeline.timeline.map((item) => item.event_id)).toEqual(['e2', 'e1'])
    const merged = applyTimeline(withTimeline, [entry('e1', t(10)), entry('e3', t(14))])
    expect(merged.timeline.map((item) => item.event_id)).toEqual(['e3', 'e2', 'e1'])
  })

  it('离线时清空在线任务与告警，用本机样例时间兜底', () => {
    const base = applyWsMessage(initialDispatchState(), hello(1, [makeTruck('DEMO-01')])).state
    const withAlert = applyWsMessage(base, {
      type: 'alert',
      seq: 2,
      server_time: t(11),
      data: makeAlert(),
    }).state
    const offline = markOffline(withAlert, '2026-12-26T14:00:00.000Z')
    expect(offline.connection).toBe('offline')
    expect(offline.mode).toBeNull()
    expect(offline.lastSeq).toBeNull()
    expect(offline.tasks).toEqual([])
    expect(offline.timeline).toEqual([])
    expect(offline.trucks.map((truck) => truck.truck_id)).toEqual(['DEMO-01', 'SIM-02'])
    expect(offline.trucks[0]?.telemetry_source).toEqual({
      kind: 'local_sample',
      observed_at: '2026-12-26T14:00:00.000Z',
      reported_at: '2026-12-26T14:00:00.000Z',
      age_ms: 0,
    })
  })
})


describe('2×2 画面源标签', () => {
  it('映射 frame_source、scene_mode 与 camera_facing 并兼容旧客户端', () => {
    expect(frameSourceLabel('camera')).toBe('相机')
    expect(frameSourceLabel('sample')).toBe('样例回放')
    expect(frameSourceLabel('twin')).toBe('孪生画面')
    expect(frameSourceLabel(null)).toBe('未知来源')
    expect(sceneModeLabel('reality')).toBe('现实')
    expect(sceneModeLabel('twin')).toBe('孪生')
    expect(cameraFacingLabel('front')).toBe('前摄')
    expect(cameraFacingLabel('rear')).toBe('后摄')

    expect(tabletSourceLabel({ frame_source: 'twin', scene_mode: 'twin', camera_facing: 'front' })).toBe('孪生 · 前摄')
    expect(tabletSourceLabel({ frame_source: 'camera', scene_mode: 'reality', camera_facing: 'rear' })).toBe('现实 · 后摄')
    // 旧客户端只上报 frame_source 时仍可显示
    expect(tabletSourceLabel({ frame_source: 'camera' })).toBe('相机')
    expect(tabletSourceLabel({ frame_source: null })).toBe('未知来源')
  })
})

describe('Mock 装卸停留倒计时', () => {
  it('用 server_time 校正本地流逝，归零后等待服务确认', () => {
    const server = '2026-12-26T12:00:00.000Z'
    const deadline = '2026-12-26T12:00:15.000Z'
    const anchor = Date.parse(server)
    expect(dwellRemainingMs(deadline, server, anchor, anchor + 14_999)).toBe(1)
    expect(dwellRemainingMs(deadline, server, anchor, anchor + 15_000)).toBe(0)
    expect(dwellRemainingMs(deadline, server, anchor, anchor + 20_000)).toBe(0)
    expect(dwellRemainingMs(null, server, anchor, anchor)).toBeNull()
    expect(dwellRemainingMs(deadline, null, anchor, anchor)).toBeNull()
    expect(dwellRemainingMs('invalid', server, anchor, anchor)).toBeNull()
  })
})

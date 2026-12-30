import { describe, expect, it } from 'vitest'
import { TwinApiError, createTwinApi } from '../api'

interface RecordedCall {
  url: string
  method: string
  headers: Record<string, string>
  body: unknown
}

function fakeServer(
  handler: (call: RecordedCall) => { status?: number; body: unknown; raw?: boolean },
) {
  const calls: RecordedCall[] = []
  const fetcher = async (input: string, init?: RequestInit) => {
    const call: RecordedCall = {
      url: input,
      method: init?.method ?? 'GET',
      headers: (init?.headers ?? {}) as Record<string, string>,
      body: typeof init?.body === 'string' ? JSON.parse(init.body) : undefined,
    }
    calls.push(call)
    const result = handler(call)
    const status = result.status ?? 200
    const text = result.raw ? String(result.body) : JSON.stringify(result.body)
    return new Response(text, {
      status,
      headers: { 'content-type': 'application/json; charset=utf-8' },
    })
  }
  return { calls, api: createTwinApi({ baseUrl: '/api/v1', fetcher: fetcher as typeof fetch }) }
}

describe('TwinApi 请求契约', () => {
  it('派发运石与巡检任务', async () => {
    const task = {
      task_id: 't-20261226-0007',
      truck_id: 'DEMO-01',
      task_type: 'HAUL',
      status: 'TO_LOAD',
      created_at: '2026-12-26T11:58:00.000Z',
      updated_at: '2026-12-26T11:58:00.000Z',
      held_from: null,
      duration_s: null,
      history: [],
    }
    const { api, calls } = fakeServer(() => ({ status: 200, body: task }))
    const result = await api.dispatchTask({ truck_id: 'DEMO-01', task_type: 'HAUL' })
    expect(result.task_id).toBe('t-20261226-0007')
    expect(calls[0]).toMatchObject({
      url: '/api/v1/tasks',
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: { truck_id: 'DEMO-01', task_type: 'HAUL' },
    })

    await api.dispatchTask({ truck_id: 'SIM-02', task_type: 'INSPECT', duration_s: 60 })
    expect(calls[1]?.body).toEqual({ truck_id: 'SIM-02', task_type: 'INSPECT', duration_s: 60 })
  })

  it('Mock 联演派单携带停留时长和预期模式头，普通派单不携带', async () => {
    const task = {
      task_id: 't-20261226-0008',
      truck_id: 'DEMO-01',
      task_type: 'HAUL',
      status: 'TO_LOAD',
      created_at: '2026-12-26T11:58:00.000Z',
      updated_at: '2026-12-26T11:58:00.000Z',
      held_from: null,
      duration_s: null,
      dwell_s: 15,
      dwell_until: null,
      history: [],
    }
    const { api, calls } = fakeServer(() => ({ status: 200, body: task }))
    await api.dispatchTask({ truck_id: 'DEMO-01', task_type: 'HAUL', mock_dwell_s: 15 })
    expect(calls[0]).toMatchObject({
      url: '/api/v1/tasks',
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-SmartMine-Expected-Mode': 'mock',
      },
      body: { truck_id: 'DEMO-01', task_type: 'HAUL', mock_dwell_s: 15 },
    })
    await api.dispatchTask({ truck_id: 'DEMO-01', task_type: 'HAUL' })
    expect(calls[1]?.headers).not.toHaveProperty('X-SmartMine-Expected-Mode')
    expect(calls[1]?.body).toEqual({ truck_id: 'DEMO-01', task_type: 'HAUL' })
  })

  it('上报围栏事件并带场景时间与位置', async () => {
    const response = {
      accepted: true,
      truck_id: 'DEMO-01',
      zones: ['RAMP_ZONE'],
      task_status: 'TO_LOAD',
      commands: [],
    }
    const { api, calls } = fakeServer(() => ({ body: response }))
    const event = {
      zone: 'RAMP_ZONE' as const,
      event: 'enter' as const,
      at: '2026-12-26T12:00:00.000Z',
      position: { x: 5, y: 0.07, z: 8.5 },
    }
    const result = await api.reportGeofence('DEMO-01', event, { expectedMode: 'mock' })
    expect(result.zones).toEqual(['RAMP_ZONE'])
    expect(calls[0]).toMatchObject({
      url: '/api/v1/trucks/DEMO-01/geofence-events',
      method: 'POST',
      headers: { 'X-SmartMine-Expected-Mode': 'mock' },
      body: event,
    })
  })

  it('控制代理原样带 SmartCockpit 服务号与参数', async () => {
    const response = {
      command_id: null,
      service_id: 'SmartCockpit',
      command_name: 'ActuatorAction',
      paras: { mode: 'LOAD', alarm: false },
      result_code: 0,
      response_paras: { mode: 'LOAD', alarm: false },
      completed_at: '2026-12-26T12:00:00.050Z',
    }
    const { api, calls } = fakeServer(() => ({ body: response }))
    const result = await api.controlProxy('DEMO-01', 'ActuatorAction', {
      mode: 'LOAD',
      alarm: false,
    })
    expect(result.result_code).toBe(0)
    expect(calls[0]).toMatchObject({
      url: '/api/v1/control-proxy',
      method: 'POST',
      body: {
        truck_id: 'DEMO-01',
        service_id: 'SmartCockpit',
        command_name: 'ActuatorAction',
        paras: { mode: 'LOAD', alarm: false },
      },
    })
  })

  it('复位与安全解除支持空请求体、操作员与备注', async () => {
    const task = { task_id: 't-1', status: 'IDLE' }
    const { api, calls } = fakeServer(() => ({ body: task }))
    await api.resetTask('t-1')
    await api.releaseTask('t-2', { operator: 'safety-01', note: '已确认' })
    expect(calls[0]).toMatchObject({
      url: '/api/v1/tasks/t-1/reset',
      method: 'POST',
      body: {},
    })
    expect(calls[1]).toMatchObject({
      url: '/api/v1/tasks/t-2/release',
      method: 'POST',
      body: { operator: 'safety-01', note: '已确认' },
    })
  })

  it('查询车队、任务、时间轴与遥测历史', async () => {
    const { api, calls } = fakeServer((call) => {
      if (call.url.includes('/fleet')) {
        return { body: { server_time: '2026-12-26T12:00:00.000Z', mode: 'mock', trucks: [] } }
      }
      if (call.url.includes('/telemetry')) {
        return { body: { truck_id: 'DEMO-01', interval_ms: 1000, samples: [] } }
      }
      if (call.url.includes('/events')) {
        return { body: { truck_id: 'DEMO-01', events: [] } }
      }
      return { body: { tasks: [] } }
    })
    const fleet = await api.fetchFleet()
    expect(fleet.mode).toBe('mock')
    const tasks = await api.fetchTasks()
    expect(tasks).toEqual([])
    const events = await api.fetchEvents('DEMO-01', 50)
    expect(events).toEqual([])
    const history = await api.fetchTelemetry('DEMO-01', 120)
    expect(history.interval_ms).toBe(1000)

    expect(calls.map((call) => `${call.method} ${call.url}`)).toEqual([
      'GET /api/v1/fleet',
      'GET /api/v1/tasks',
      'GET /api/v1/trucks/DEMO-01/events?limit=50',
      'GET /api/v1/trucks/DEMO-01/telemetry?limit=120',
    ])
  })
})

describe('TwinApi 错误映射', () => {
  it('把服务端错误包络映射为 TwinApiError', async () => {
    const { api } = fakeServer(() => ({
      status: 409,
      body: {
        error: {
          code: 'CONFLICT',
          message: '车辆已有未结束的任务',
          details: { truck_id: 'DEMO-01', status: 'SAFETY_HOLD' },
        },
      },
    }))
    await expect(api.dispatchTask({ truck_id: 'DEMO-01', task_type: 'HAUL' })).rejects.toMatchObject({
      name: 'TwinApiError',
      code: 'CONFLICT',
      status: 409,
      message: '车辆已有未结束的任务',
      details: { truck_id: 'DEMO-01', status: 'SAFETY_HOLD' },
    })
  })

  it('网络异常映射为 NETWORK_ERROR', async () => {
    const api = createTwinApi({
      baseUrl: '/api/v1',
      fetcher: (async () => {
        throw new TypeError('fetch failed')
      }) as unknown as typeof fetch,
    })
    const failure = await api.fetchFleet().catch((error: unknown) => error)
    expect(failure).toBeInstanceOf(TwinApiError)
    expect(failure).toMatchObject({ code: 'NETWORK_ERROR', status: 0 })
  })

  it('非 JSON 错误体与 200 非法响应分别映射为 HTTP_ERROR 与 INVALID_RESPONSE', async () => {
    const failing = fakeServer(() => ({ status: 500, body: 'boom', raw: true }))
    await expect(failing.api.fetchFleet()).rejects.toMatchObject({ code: 'HTTP_ERROR', status: 500 })

    const malformed = fakeServer(() => ({ status: 200, body: 'not json', raw: true }))
    await expect(malformed.api.fetchFleet()).rejects.toMatchObject({
      code: 'INVALID_RESPONSE',
      status: 200,
    })
  })
})

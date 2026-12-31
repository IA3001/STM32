import type {
  CommandName,
  FleetSnapshot,
  GeofenceEventRequest,
  GeofenceResponse,
  Task,
  TaskType,
  TelemetryHistory,
  TimelineEntry,
  TruckId,
} from '../contracts'

export interface HealthResponse {
  status: string
  mode: string
  version: string
  started_at: string
  server_time: string
  iotda_configured: boolean
  drive_pairing_enabled?: boolean
}

export interface ControlProxyResponse {
  command_id: string | null
  service_id: string
  command_name: CommandName
  paras: Record<string, unknown>
  result_code: number
  response_paras: Record<string, unknown>
  completed_at: string
  execution?: {
    delivery_status: 'accepted' | 'rejected'
    readback_status: 'simulated' | 'pending' | 'confirmed' | 'mismatch' | 'motion_not_observed' | 'not_applicable'
    physical_status: 'simulated' | 'unverified' | 'not_applicable'
    telemetry_source: string
    telemetry_observed_at: string
    telemetry_reported_at: string | null
    telemetry: Record<string, unknown>
  }
}

export interface DispatchTaskInput {
  truck_id: TruckId
  task_type: TaskType
  duration_s?: number
  objective?: {
    stops: Array<{
      zone: 'LOAD_ZONE' | 'DARK_ZONE' | 'RAMP_ZONE' | 'DUMP_ZONE'
      action: 'LOAD' | 'DUMP' | 'IDLE'
      dwell_s?: number
    }>
  }
}

export interface ReleaseTaskInput {
  operator?: string
  note?: string
}

export interface ResetTaskInput {
  operator?: string
}

export class TwinApiError extends Error {
  readonly code: string
  readonly status: number
  readonly details: Record<string, unknown>

  constructor(code: string, message: string, status: number, details: Record<string, unknown> = {}) {
    super(message)
    this.name = 'TwinApiError'
    this.code = code
    this.status = status
    this.details = details
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function errorEnvelope(value: unknown): { code: string; message: string; details?: Record<string, unknown> } | null {
  if (!isRecord(value) || !isRecord(value.error)) return null
  const { code, message, details } = value.error
  if (typeof code !== 'string' || typeof message !== 'string') return null
  return {
    code,
    message,
    details: isRecord(details) ? details : undefined,
  }
}

export type FetchLike = (input: string, init?: RequestInit) => Promise<Response>

export interface TwinApiOptions {
  baseUrl?: string
  fetcher?: FetchLike
}

export function createTwinApi(options: TwinApiOptions = {}) {
  const baseUrl = (options.baseUrl ?? '/api/v1').replace(/\/$/, '')
  const fetcher: FetchLike = options.fetcher ?? ((input, init) => fetch(input, init))

  async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
    let response: Response
    try {
      response = await fetcher(`${baseUrl}${path}`, init)
    } catch (cause) {
      throw new TwinApiError(
        'NETWORK_ERROR',
        init.signal?.reason?.name === 'TimeoutError' ? '等待孪生服务响应超时' : '无法连接孪生服务，请确认 twin-server 已启动',
        0,
        { cause: cause instanceof Error ? cause.message : String(cause) },
      )
    }

    let parsed = false
    let payload: unknown
    try {
      const text = await response.text()
      payload = text ? JSON.parse(text) : undefined
      parsed = true
    } catch {
      parsed = false
    }

    if (!response.ok) {
      const envelope = errorEnvelope(payload)
      if (envelope) {
        throw new TwinApiError(envelope.code, envelope.message, response.status, envelope.details ?? {})
      }
      throw new TwinApiError('HTTP_ERROR', `孪生服务请求失败（HTTP ${response.status}）`, response.status)
    }
    if (!parsed) {
      throw new TwinApiError('INVALID_RESPONSE', '孪生服务返回了无法解析的响应', response.status)
    }
    return payload as T
  }

  function post<T>(path: string, body: unknown, options: {
    expectedMode?: 'mock'
    signal?: AbortSignal
  } = {}): Promise<T> {
    const headers: Record<string, string> = { 'Content-Type': 'application/json' }
    if (options.expectedMode) headers['X-SmartMine-Expected-Mode'] = options.expectedMode
    return request<T>(path, { method: 'POST', headers, body: JSON.stringify(body), signal: options.signal })
  }

  const truckPath = (truckId: TruckId, suffix: string) =>
    `/trucks/${encodeURIComponent(truckId)}/${suffix}`

  return {
    fetchHealth(): Promise<HealthResponse> {
      return request<HealthResponse>('/health')
    },

    fetchFleet(): Promise<FleetSnapshot> {
      return request<FleetSnapshot>('/fleet')
    },

    async fetchTasks(truckId?: TruckId): Promise<Task[]> {
      const query = truckId ? `?truck_id=${encodeURIComponent(truckId)}` : ''
      const body = await request<{ tasks: Task[] }>(`/tasks${query}`)
      return body.tasks
    },

    async fetchEvents(truckId: TruckId, limit?: number): Promise<TimelineEntry[]> {
      const query = limit === undefined ? '' : `?limit=${limit}`
      const body = await request<{ truck_id: TruckId; events: TimelineEntry[] }>(
        truckPath(truckId, `events${query}`),
      )
      return body.events
    },

    fetchTelemetry(truckId: TruckId, limit?: number): Promise<TelemetryHistory> {
      const query = limit === undefined ? '' : `?limit=${limit}`
      return request<TelemetryHistory>(truckPath(truckId, `telemetry${query}`))
    },

    dispatchTask(input: DispatchTaskInput): Promise<Task> {
      return post<Task>('/tasks', input)
    },

    resetTask(taskId: string, body: ResetTaskInput = {}): Promise<Task> {
      return post<Task>(`/tasks/${encodeURIComponent(taskId)}/reset`, body)
    },

    releaseTask(taskId: string, body: ReleaseTaskInput = {}): Promise<Task> {
      return post<Task>(`/tasks/${encodeURIComponent(taskId)}/release`, body)
    },

    controlProxy(
      truckId: TruckId,
      commandName: CommandName,
      paras: Record<string, unknown>,
    ): Promise<ControlProxyResponse> {
      return post<ControlProxyResponse>('/control-proxy', {
        truck_id: truckId,
        service_id: 'SmartCockpit',
        command_name: commandName,
        paras,
      }, { signal: AbortSignal.timeout(25_000) })
    },

    simulateHelmetAlert(): Promise<unknown> {
      return post(truckPath('DEMO-01', 'events'), {
        event_id: crypto.randomUUID(),
        truck_id: 'DEMO-01',
        scenario: 'HELMET',
        event_type: 'NO_HELMET',
        severity: 'CRITICAL',
        label: 'head',
        frame_source: 'sample',
        occurred_at: new Date().toISOString(),
        debounce: { confirm_frames: 3, cooldown_ms: 3000, suppressed_count: 0 },
      }, { expectedMode: 'mock' })
    },

    reportGeofence(
      truckId: TruckId,
      event: GeofenceEventRequest,
      options?: { expectedMode: 'mock'; signal?: AbortSignal },
    ): Promise<GeofenceResponse> {
      return post<GeofenceResponse>(truckPath(truckId, 'geofence-events'), event, options)
    },
  }
}

export type TwinApi = ReturnType<typeof createTwinApi>

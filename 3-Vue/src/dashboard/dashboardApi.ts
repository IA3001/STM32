export type ServiceStatus = 'running' | 'stopped'
export type StreamName = 'stdout' | 'stderr'
export type DashboardEventType = 'start' | 'line' | 'end' | 'clear'

export interface DashboardAction { id: string; label: string }
export interface DashboardArtifact {
  path: string
  size: number
  sha256: string
  modified_at: number
}
export interface DashboardService {
  id: string
  label: string
  category: string
  status: ServiceStatus
  available: boolean
  availability_reason: string | null
  capabilities: string[]
  port: number | null
  pid: number | null
  last_action: string | null
  last_exit_code: number | null
  last_error: string | null
  mode: string
  mode_label: string
  source_label: string
  verification_label: string
  actions: DashboardAction[]
  artifacts: DashboardArtifact[]
}
export interface DashboardStatus { generated_at: number; services: DashboardService[] }
export interface DashboardEvent {
  service: string
  at: number
  seq?: number
  type: DashboardEventType
  action?: string
  pid?: number
  stream?: StreamName
  text?: string
  exitCode?: number
  signal?: string | null
  status?: string
}
export interface DashboardLogSnapshot { service: string; latest_seq: number; running: boolean; action: string | null }
export interface DashboardLogs extends DashboardLogSnapshot { events: DashboardEvent[] }

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(path, { cache: 'no-store', signal: AbortSignal.timeout(8000), ...init })
  const text = await response.text()
  let body: (T & { error?: string }) | null = null
  try { body = text ? JSON.parse(text) as T & { error?: string } : null } catch {
    throw new Error(`本地启动器返回了非 JSON 响应（HTTP ${response.status}）。`)
  }
  if (!response.ok) throw new Error(body?.error ?? `请求失败（${response.status}）`)
  if (!body) throw new Error(`本地启动器返回空响应（HTTP ${response.status}）。`)
  return body
}

export const readStatus = (includeArtifacts = false) => request<DashboardStatus>('/api/dashboard/status?artifacts=' + Number(includeArtifacts))
export const readLogs = (service: string, after?: number) => request<DashboardLogs>(
  `/api/dashboard/logs/${encodeURIComponent(service)}${after && after > 0 ? `?after=${after}` : ''}`,
)
export const runAction = (service: string, action: string, firmwareSha256?: string) => request<{ service: string; action: string; pid?: number; already_running?: boolean }>('/api/dashboard/actions', {
  method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ service, action, firmware_sha256: firmwareSha256 }),
})
export const warmupService = (service: string) => request<{ service: string; ready: boolean }>(`/api/dashboard/warmup/${encodeURIComponent(service)}`, { method: 'POST' })
export const clearLogs = (service: string) => request<{ ok: boolean }>(`/api/dashboard/logs/${encodeURIComponent(service)}/clear`, { method: 'POST' })

export function subscribeEvents(
  service: string,
  after: number,
  onEvent: (event: DashboardEvent) => void,
  onSnapshot: (snapshot: DashboardLogSnapshot) => void,
  onError: () => void,
) {
  const source = new EventSource(`/api/dashboard/events/${encodeURIComponent(service)}?after=${after}`)
  source.onmessage = message => {
    try { onEvent(JSON.parse(message.data) as DashboardEvent) } catch { onError() }
  }
  source.addEventListener('snapshot', message => {
    try { onSnapshot(JSON.parse(message.data) as DashboardLogSnapshot) } catch { onError() }
  })
  source.onerror = onError
  return () => source.close()
}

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
export interface DashboardLogs { service: string; events: DashboardEvent[]; latest_seq?: number; running: boolean; action: string | null }

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(path, { cache: 'no-store', ...init })
  const text = await response.text()
  let body: (T & { error?: string }) | null = null
  try { body = text ? JSON.parse(text) as T & { error?: string } : null } catch {
    throw new Error(`本地启动器返回了非 JSON 响应（HTTP ${response.status}）。`)
  }
  if (!response.ok) throw new Error(body?.error ?? `请求失败（${response.status}）`)
  if (!body) throw new Error(`本地启动器返回空响应（HTTP ${response.status}）。`)
  return body
}

export const readStatus = () => request<DashboardStatus>('/api/dashboard/status')
export const readLogs = (service: string) => request<DashboardLogs>(`/api/dashboard/logs/${encodeURIComponent(service)}`)
export const runAction = (service: string, action: string) => request<{ service: string; action: string; pid?: number }>('/api/dashboard/actions', {
  method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ service, action }),
})
export const warmupService = (service: string) => request<{ service: string; ready: boolean }>(`/api/dashboard/warmup/${encodeURIComponent(service)}`, { method: 'POST' })
export const clearLogs = (service: string) => request<{ ok: boolean }>(`/api/dashboard/logs/${encodeURIComponent(service)}/clear`, { method: 'POST' })

export function subscribeEvents(service: string, after: number, onEvent: (event: DashboardEvent) => void, onError: () => void) {
  const source = new EventSource(`/api/dashboard/events/${encodeURIComponent(service)}?after=${after}`)
  source.onmessage = message => {
    try { onEvent(JSON.parse(message.data) as DashboardEvent) } catch { onError() }
  }
  source.onerror = onError
  return () => source.close()
}

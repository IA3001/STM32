export type ServiceStatus = 'running' | 'stopped'

export interface DashboardAction {
  id: string
  label: string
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
  started_at: number | null
  last_action: string | null
  last_exit_code: number | null
  last_error: string | null
  log_path: string
  mode: string
  mode_label: string
  source_label: string
  verification_label: string
  actions: DashboardAction[]
  artifacts: DashboardArtifact[]
}

export interface DashboardArtifact {
  path: string
  size: number
  sha256: string
  modified_at: number
}

export interface DashboardStatus {
  generated_at: number
  services: DashboardService[]
}

export interface DashboardLogs {
  service: string
  lines: string[]
  path: string
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(path, { cache: 'no-store', ...init })
  const text = await response.text()
  const content = text.trim()
  if (!content) {
    throw new Error(`本地编排服务返回空响应（HTTP ${response.status}）。`)
  }

  let body: T & { error?: string }
  try {
    body = JSON.parse(content) as T & { error?: string }
  } catch {
    const preview = content.replace(/\s+/g, ' ').slice(0, 120)
    throw new Error(`本地编排服务返回了非 JSON 响应（HTTP ${response.status}）：${preview}`)
  }

  if (!response.ok) throw new Error(body.error ?? `请求失败（${response.status}）`)
  return body
}

export function readStatus() {
  return request<DashboardStatus>('/api/dashboard/status')
}

export function readLogs(service: string) {
  return request<DashboardLogs>(`/api/dashboard/logs/${encodeURIComponent(service)}`)
}

export function runAction(service: string, action: string) {
  return request<{ service: string; action: string }>('/api/dashboard/actions', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ service, action }),
  })
}

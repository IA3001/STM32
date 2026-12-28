import type { DashboardEvent, StreamName } from './dashboardApi'

export interface LogEntry { id: number; at: number; stream: StreamName; text: string }
export interface ModuleLogState {
  entries: LogEntry[]
  running: boolean
  action: string | null
  exitCode: number | null
  status: 'idle' | 'running' | 'success' | 'failed'
}
export const emptyModuleLog = (): ModuleLogState => ({ entries: [], running: false, action: null, exitCode: null, status: 'idle' })

export function reduceModuleLog(state: ModuleLogState, event: DashboardEvent): ModuleLogState {
  if (event.type === 'clear') return state.action ? { ...state, entries: [] } : emptyModuleLog()
  if (event.type === 'start') return { ...state, running: true, action: event.action ?? null, exitCode: null, status: 'running' }
  if (event.type === 'line' && event.stream && event.text !== undefined) {
    state.entries.push({ id: event.seq ?? state.entries.length, at: event.at, stream: event.stream, text: event.text })
    return state
  }
  if (event.type === 'end') {
    const exitCode = event.exitCode ?? -1
    const running = event.status === 'running'
    return { ...state, running, action: null, exitCode, status: exitCode === 0 ? 'success' : 'failed' }
  }
  return state
}

export function reduceEvents(events: DashboardEvent[]): ModuleLogState {
  return events.reduce(reduceModuleLog, emptyModuleLog())
}

import type { DashboardEvent, StreamName } from './dashboardApi'

export interface LogEntry { at: number; stream: StreamName; text: string }
export interface ModuleLogState {
  entries: LogEntry[]
  running: boolean
  action: string | null
  exitCode: number | null
  status: 'idle' | 'running' | 'success' | 'failed'
}
export const emptyModuleLog = (): ModuleLogState => ({ entries: [], running: false, action: null, exitCode: null, status: 'idle' })

export function reduceModuleLog(state: ModuleLogState, event: DashboardEvent): ModuleLogState {
  if (event.type === 'clear') return emptyModuleLog()
  if (event.type === 'start') return { ...state, running: true, action: event.action ?? null, exitCode: null, status: 'running' }
  if (event.type === 'line' && event.stream && event.text !== undefined) {
    return { ...state, entries: [...state.entries, { at: event.at, stream: event.stream, text: event.text }] }
  }
  if (event.type === 'end') {
    const exitCode = event.exitCode ?? -1
    const running = event.status === 'running'
    return { ...state, running, action: running ? state.action : null, exitCode, status: exitCode === 0 ? 'success' : 'failed' }
  }
  return state
}

export function reduceEvents(events: DashboardEvent[]): ModuleLogState {
  return events.reduce(reduceModuleLog, emptyModuleLog())
}

import type { AlertRecord, FleetSnapshot, Task, TimelineEntry, TruckId } from '../contracts'
import {
  applyFleetSnapshot,
  applyTaskList,
  applyTimeline,
  applyWsMessage,
  initialDispatchState,
  markOffline,
  parseWsMessage,
  type DispatchState,
} from './model'

export interface SocketLike {
  onmessage: ((event: MessageEvent<unknown>) => void) | null
  onerror: ((event: Event) => void) | null
  onclose: ((event: CloseEvent) => void) | null
  close(): void
}

export interface TwinSessionApi {
  fetchFleet(): Promise<FleetSnapshot>
  fetchTasks(): Promise<Task[]>
  fetchEvents(truckId: TruckId): Promise<TimelineEntry[]>
}

export interface TwinSessionOptions {
  api: TwinSessionApi
  wsUrl: string
  createSocket: (url: string) => SocketLike
  onState: (state: DispatchState) => void
  onAlert?: (alert: AlertRecord) => void
  now?: () => string
  reconnectDelayMs?: number
  schedule?: (callback: () => void, delayMs: number) => unknown
  cancelSchedule?: (handle: unknown) => void
}

export interface TwinSession {
  start(): void
  stop(): void
  getState(): DispatchState
}

/**
 * 孪生服务会话：WS 推送为主，收到 hello 后补拉任务列表与两车告警时间轴；
 * seq 跳号时重拉 /fleet；断线立即切换本机样例并定时重连。
 */
export function createTwinSession(options: TwinSessionOptions): TwinSession {
  const {
    api,
    wsUrl,
    createSocket,
    onState,
    onAlert,
    now = () => new Date().toISOString(),
    reconnectDelayMs = 3000,
    schedule = (callback, delayMs) => setTimeout(callback, delayMs),
    cancelSchedule = (handle) => clearTimeout(handle as ReturnType<typeof setTimeout>),
  } = options

  let state = initialDispatchState()
  let socket: SocketLike | null = null
  let stopped = false
  let reconnectHandle: unknown = null

  function setState(next: DispatchState) {
    state = next
    onState(state)
  }

  async function bootstrap(current: SocketLike) {
    const results = await Promise.allSettled([
      api.fetchTasks(),
      api.fetchEvents('DEMO-01'),
      api.fetchEvents('SIM-02'),
    ])
    if (socket !== current) return
    let next = state
    const [tasksResult, demoResult, simResult] = results
    if (tasksResult?.status === 'fulfilled') next = applyTaskList(next, [...tasksResult.value.filter((task) =>
      !next.tasks.some((known) => known.task_id === task.task_id)), ...next.tasks])
    const entries: TimelineEntry[] = []
    if (demoResult?.status === 'fulfilled') entries.push(...demoResult.value)
    if (simResult?.status === 'fulfilled') entries.push(...simResult.value)
    if (entries.length > 0) next = applyTimeline(next, entries)
    if (next !== state) setState(next)
  }

  async function resyncFleet(current: SocketLike, seq: number) {
    try {
      const snapshot = await api.fetchFleet()
      if (socket !== current || state.lastSeq !== seq ||
          (state.serverTime !== null && snapshot.server_time < state.serverTime)) return
      setState(applyFleetSnapshot(state, snapshot))
    } catch {
      // 重拉失败由下一次 WS 推送或断线重连兜底。
    }
  }

  function scheduleReconnect() {
    if (stopped || reconnectHandle !== null) return
    reconnectHandle = schedule(() => {
      reconnectHandle = null
      if (stopped) return
      connect()
    }, reconnectDelayMs)
  }

  function disconnect() {
    const current = socket
    socket = null
    if (current) {
      try {
        current.close()
      } catch {
        // 已关闭的连接忽略。
      }
    }
    if (stopped) return
    if (state.connection !== 'offline') setState(markOffline(state, now()))
    scheduleReconnect()
  }

  function handleMessage(current: SocketLike, raw: unknown) {
    const message = parseWsMessage(raw)
    if (!message) return
    const { state: next, resync } = applyWsMessage(state, message)
    if (next === state) return
    setState(next)
    if (message.type === 'hello') void bootstrap(current)
    if (message.type === 'alert') onAlert?.(message.data)
    if (resync) void resyncFleet(current, message.seq)
  }

  function connect() {
    if (stopped) return
    let current: SocketLike
    try {
      current = createSocket(wsUrl)
    } catch {
      disconnect()
      return
    }
    socket = current
    current.onmessage = (event) => {
      if (socket !== current) return
      handleMessage(current, event.data)
    }
    current.onerror = () => {
      if (socket === current) disconnect()
    }
    current.onclose = () => {
      if (socket === current) disconnect()
    }
  }

  return {
    start() {
      if (socket !== null || reconnectHandle !== null) return
      stopped = false
      if (state.connection !== 'connecting' || state.lastSeq !== null) setState(initialDispatchState())
      connect()
    },
    stop() {
      stopped = true
      if (reconnectHandle !== null) {
        cancelSchedule(reconnectHandle)
        reconnectHandle = null
      }
      const current = socket
      socket = null
      if (current) {
        try {
          current.close()
        } catch {
          // 已关闭的连接忽略。
        }
      }
    },
    getState() {
      return state
    },
  }
}

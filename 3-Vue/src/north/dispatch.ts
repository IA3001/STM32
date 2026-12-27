import map from './mine-map.json'
import type { TaskStatus, TruckId } from '../contracts'

// 北采区路网与调度规则改编自第三组 b281c13。仅使用本地演练时钟。
export type NodeId = keyof typeof map.nodes
export type Lane = 'MAIN' | 'BYPASS'
export const roads = map.roads as [NodeId, NodeId, number, number[][]][]
export const nodes = map.nodes

export function route(start: NodeId, end: NodeId, closed: Lane[]) {
  const queue = [{ node: start, seconds: 0, path: [start] }]
  const seen = new Set<NodeId>()
  while (queue.length) {
    const current = queue.sort((a,b) => a.seconds - b.seconds).shift()!
    if (current.node === end) return current
    if (seen.has(current.node)) continue
    seen.add(current.node)
    for (const [from, to, duration] of roads) {
      if (from !== current.node || closed.some(lane => lane === to)) continue
      queue.push({ node: to, seconds: current.seconds + duration, path: [...current.path, to] })
    }
  }
  return null
}

type Phase = TaskStatus | 'WAIT_DRIVER' | 'WAIT_ROUTE' | 'WAIT_UNLOAD' | 'RETURN'
interface Truck {
  id: TruckId
  home: NodeId
  node: NodeId
  next: NodeId | null
  phase: Phase
  progress: number
  clear: boolean
  job: number
}
const truck = (id: TruckId, home: NodeId): Truck => ({
  id, home, node: home, next: null, phase:'IDLE', progress:0, clear:false, job:0,
})
export function rehearsal() {
  return {
    trucks: [truck('DEMO-01','PARK'), truck('SIM-02','STAGING')],
    pending: 0, done: 0, issued: 0, closed: [] as Lane[],
  }
}
type State = ReturnType<typeof rehearsal>

export function release(car: Truck) {
  if (car.phase === 'WAIT_DRIVER' && car.clear) car.phase = 'HAULING'
}

function assign(s: State) {
  if (!s.pending || s.trucks.some(c => ['TO_LOAD','LOADING','WAIT_DRIVER'].includes(c.phase))) return
  const idle = s.trucks.filter(c => c.phase === 'IDLE')
  const eta = (c: Truck) => route(c.node, 'LOAD', s.closed)?.seconds ?? Infinity
  const car = idle.sort((a,b) => eta(a) - eta(b))[0]
  if (!car || !Number.isFinite(eta(car))) return
  car.phase = 'TO_LOAD'
  car.clear = false
  car.job = ++s.issued
  s.pending--
}

function advance(s: State, car: Truck, dt: number) {
  if (car.phase === 'WAIT_DRIVER' || car.phase === 'IDLE') return
  if (car.phase === 'LOADING' || car.phase === 'DUMPING') {
    car.progress += dt / 4
    if (car.progress < 1 - 1e-8) return
    if (car.phase === 'DUMPING') {
      car.phase = 'RETURN'
      s.done++
    } else car.phase = 'WAIT_DRIVER'
    car.progress = 0
    return
  }
  if (!car.next) {
    const goal = car.phase === 'RETURN' ? car.home : car.phase === 'TO_LOAD' ? 'LOAD'
      : car.node === 'LOAD' ? 'FORK' : 'UNLOAD'
    const to = route(car.node, goal, s.closed)?.path[1]
    if (!to) {
      car.phase = 'WAIT_ROUTE'
      return
    }
    if (to === 'UNLOAD' && s.trucks.some(c => c.next === 'UNLOAD' || c.phase === 'DUMPING')) {
      car.phase = 'WAIT_UNLOAD'
      return
    }
    if (car.phase === 'WAIT_UNLOAD' || car.phase === 'WAIT_ROUTE') car.phase = 'HAULING'
    car.next = to
  }
  // 已进入的路段允许驶完，在下一路口根据封路状态重新规划。
  const edge = roads.find(([a,b]) => a === car.node && b === car.next)!
  car.progress += dt / edge[2]
  if (car.progress < 1 - 1e-8) return
  car.node = car.next
  car.next = null
  car.progress = 0
  if (car.node === car.home) car.phase = 'IDLE'
  else if (car.node === 'LOAD') car.phase = 'LOADING'
  else if (car.node === 'UNLOAD') car.phase = 'DUMPING'
}

export function tick(s: State, seconds: number) {
  // 分步推进，倍速下也不能跳过装卸位占用和司机确认。
  for (let remaining = seconds; remaining > 1e-8; remaining -= 0.05) {
    assign(s)
    for (const car of s.trucks) advance(s, car, Math.min(0.05, remaining))
  }
}

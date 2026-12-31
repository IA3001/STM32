export interface RoadPoint {
  x: number
  z: number
}

export interface RoadRoute {
  goal: 'LOAD_ZONE' | 'DUMP_ZONE' | 'DARK_ZONE' | 'RAMP_ZONE'
  points: RoadPoint[]
}

export const ROAD_NODES = {
  WEST_NORTH: { x: 0, z: 8.5 },
  RAMP_ZONE: { x: 7.25, z: 8.5 },
  DARK_ZONE: { x: 19.5, z: 8.5 },
  EAST_NORTH: { x: 29.8, z: 8.5 },
  EAST_SOUTH: { x: 29.8, z: -11 },
  WEST_SOUTH: { x: 0, z: -11 },
  DUMP_ZONE: { x: 9.2, z: -11 },
  LOAD_ZONE: { x: 16.8, z: -11 },
} as const satisfies Record<string, RoadPoint>

const EDGES = [
  ['WEST_NORTH', 'RAMP_ZONE'],
  ['RAMP_ZONE', 'DARK_ZONE'],
  ['DARK_ZONE', 'EAST_NORTH'],
  ['EAST_NORTH', 'EAST_SOUTH'],
  ['EAST_SOUTH', 'LOAD_ZONE'],
  ['LOAD_ZONE', 'DUMP_ZONE'],
  ['DUMP_ZONE', 'WEST_SOUTH'],
  ['WEST_SOUTH', 'WEST_NORTH'],
] as const

function distance(a: RoadPoint, b: RoadPoint) {
  return Math.hypot(b.x - a.x, b.z - a.z)
}

function nearestNode(point: RoadPoint): keyof typeof ROAD_NODES {
  return (Object.keys(ROAD_NODES) as Array<keyof typeof ROAD_NODES>).reduce((best, name) =>
    distance(point, ROAD_NODES[name]) < distance(point, ROAD_NODES[best]) ? name : best,
  'WEST_NORTH')
}

function shortestNodes(
  start: keyof typeof ROAD_NODES,
  goal: keyof typeof ROAD_NODES,
): Array<keyof typeof ROAD_NODES> {
  const pending = new Set(Object.keys(ROAD_NODES) as Array<keyof typeof ROAD_NODES>)
  const costs: Record<string, number> = {}
  const previous: Record<string, string | undefined> = {}
  for (const name of pending) costs[name] = Number.POSITIVE_INFINITY
  costs[start] = 0
  while (pending.size) {
    const current = [...pending].reduce((best, name) => costs[name]! < costs[best]! ? name : best)
    pending.delete(current)
    if (current === goal || !Number.isFinite(costs[current])) break
    for (const [left, right] of EDGES) {
      if (current !== left && current !== right) continue
      const neighbor = current === left ? right : left
      const next = costs[current]! + distance(ROAD_NODES[current], ROAD_NODES[neighbor])
      if (next < costs[neighbor]!) {
        costs[neighbor] = next
        previous[neighbor] = current
      }
    }
  }
  const result: Array<keyof typeof ROAD_NODES> = []
  let cursor: string | undefined = goal
  while (cursor) {
    result.unshift(cursor as keyof typeof ROAD_NODES)
    cursor = previous[cursor]
  }
  return result
}

export function planRoadRoute(start: RoadPoint, goal: RoadRoute['goal']): RoadRoute {
  const startNode = nearestNode(start)
  const nodes = shortestNodes(startNode, goal)
  const points: RoadPoint[] = [{ ...start }]
  for (const node of nodes) {
    const point = ROAD_NODES[node]
    if (distance(points.at(-1)!, point) > 0.01) points.push({ ...point })
  }
  return { goal, points }
}

export function headingTo(from: RoadPoint, to: RoadPoint) {
  return Math.atan2(-(to.x - from.x), -(to.z - from.z))
}

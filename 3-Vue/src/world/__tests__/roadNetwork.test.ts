import { describe, expect, it } from 'vitest'
import { headingTo, planRoadRoute, ROAD_NODES } from '../roadNetwork'

describe('孪生道路网络', () => {
  it('从北侧道路到装料位只经过道路节点', () => {
    const route = planRoadRoute({ x: 1.7, z: 8.5 }, 'LOAD_ZONE')
    expect(route.points.at(-1)).toEqual(ROAD_NODES.LOAD_ZONE)
    expect(route.points.some(point => point.x === 0 && point.z === -11)).toBe(true)
  })

  it('道路拐角使用正交方向，90 度转弯有确定航向', () => {
    const heading = headingTo(ROAD_NODES.WEST_NORTH, ROAD_NODES.WEST_SOUTH)
    expect(heading).toBeCloseTo(0)
    expect(headingTo(ROAD_NODES.WEST_SOUTH, ROAD_NODES.LOAD_ZONE)).toBeCloseTo(-Math.PI / 2)
  })

  it('道路图包含装料到暗区、坡道、卸料的语义节点', () => {
    const load = planRoadRoute({ x: 16.8, z: -11 }, 'DARK_ZONE')
    const ramp = planRoadRoute(ROAD_NODES.DARK_ZONE, 'RAMP_ZONE')
    const dump = planRoadRoute(ROAD_NODES.RAMP_ZONE, 'DUMP_ZONE')
    expect(load.points.at(-1)).toEqual(ROAD_NODES.DARK_ZONE)
    expect(ramp.points.at(-1)).toEqual(ROAD_NODES.RAMP_ZONE)
    expect(dump.points.at(-1)).toEqual(ROAD_NODES.DUMP_ZONE)
  })
})

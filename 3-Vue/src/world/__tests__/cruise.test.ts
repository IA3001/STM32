import { describe, expect, it } from 'vitest'
import { zonesAt } from '../geofence'
import {
  CRUISE_BASE_SPEED,
  CruiseController,
  LOOP_LENGTH,
  STOP_POINTS,
  instructionForTask,
  pathDistanceForZone,
  samplePathPose,
} from '../cruise'

function run(
  controller: CruiseController,
  instruction: Parameters<CruiseController['step']>[1],
  seconds: number,
  dt = 0.1,
  speedLimitPct = 100,
) {
  let pose = controller.position
  const steps = Math.round(seconds / dt)
  for (let i = 0; i < steps; i += 1) {
    pose = controller.step(dt, instruction, speedLimitPct)
  }
  return pose
}

describe('矿区环路几何', () => {
  it('环路长 98.6 米，停车点落在对应围栏内', () => {
    expect(LOOP_LENGTH).toBeCloseTo(98.6, 5)
    expect(zonesAt(STOP_POINTS.LOAD_ZONE.x, STOP_POINTS.LOAD_ZONE.z)).toEqual(['LOAD_ZONE'])
    expect(zonesAt(STOP_POINTS.DUMP_ZONE.x, STOP_POINTS.DUMP_ZONE.z)).toEqual(['DUMP_ZONE'])
    expect(pathDistanceForZone('LOAD_ZONE')).toBeCloseTo(62.3, 5)
    expect(pathDistanceForZone('DUMP_ZONE')).toBeCloseTo(69.9, 5)
  })

  it('沿环路采样得到位置与朝向（车头局部 -Z）', () => {
    const east = samplePathPose(5)
    expect(east.x).toBeCloseTo(5, 5)
    expect(east.z).toBeCloseTo(8.5, 5)
    expect(east.heading).toBeCloseTo(-Math.PI / 2, 5)

    const south = samplePathPose(29.8 + 10)
    expect(south.x).toBeCloseTo(29.8, 5)
    expect(south.z).toBeCloseTo(8.5 - 10, 5)
    expect(south.heading).toBeCloseTo(0, 5)

    const west = samplePathPose(49.3 + 5)
    expect(west.x).toBeCloseTo(24.8, 5)
    expect(west.z).toBeCloseTo(-11, 5)
    expect(west.heading).toBeCloseTo(Math.PI / 2, 5)

    const north = samplePathPose(79.1 + 5)
    expect(north.x).toBeCloseTo(0, 5)
    expect(north.z).toBeCloseTo(-6, 5)
    expect(north.heading).toBeCloseTo(Math.PI, 5)
  })
})

describe('CruiseController', () => {
  it('patrol 模式按基础速度沿环路前进并绕圈', () => {
    const controller = new CruiseController({ x: 1.7, z: 8.5, heading: 0 })
    const pose = run(controller, { kind: 'patrol' }, 1)
    expect(pose.x).toBeCloseTo(1.7 + CRUISE_BASE_SPEED, 4)
    expect(pose.z).toBeCloseTo(8.5, 4)
    expect(pose.heading).toBeCloseTo(-Math.PI / 2, 5)

    const wrapped = samplePathPose(LOOP_LENGTH + 3)
    const nearStart = samplePathPose(3)
    expect(wrapped.x).toBeCloseTo(nearStart.x, 5)
    expect(wrapped.z).toBeCloseTo(nearStart.z, 5)
  })

  it('坡道限速 40% 时巡航速度按比例下降', () => {
    const full = new CruiseController({ x: 5, z: 8.5, heading: -Math.PI / 2 })
    const limited = new CruiseController({ x: 5, z: 8.5, heading: -Math.PI / 2 })
    const fastPose = run(full, { kind: 'patrol' }, 1, 0.1, 100)
    const slowPose = run(limited, { kind: 'patrol' }, 1, 0.1, 40)
    expect(fastPose.x - 5).toBeCloseTo(4, 4)
    expect(slowPose.x - 5).toBeCloseTo(1.6, 4)
  })

  it('hold 模式保持原地', () => {
    const controller = new CruiseController({ x: 5, z: 8.5, heading: -Math.PI / 2 })
    const pose = run(controller, { kind: 'hold' }, 1)
    expect(pose.x).toBeCloseTo(5, 5)
    expect(pose.z).toBeCloseTo(8.5, 5)
  })

  it('stop-at 从起点开往装料位并停在装料位内', () => {
    const controller = new CruiseController({ x: 1.7, z: 8.5, heading: 0 })
    const pose = run(controller, { kind: 'stop-at', zone: 'LOAD_ZONE' }, 40)
    expect(pose.x).toBeCloseTo(16.8, 4)
    expect(pose.z).toBeCloseTo(-11, 4)
    expect(zonesAt(pose.x, pose.z)).toEqual(['LOAD_ZONE'])

    const held = controller.step(0.1, { kind: 'stop-at', zone: 'LOAD_ZONE' })
    expect(held.x).toBeCloseTo(16.8, 4)
    expect(held.z).toBeCloseTo(-11, 4)
  })

  it('stop-at 从装料位继续开往卸料位', () => {
    const controller = new CruiseController({ x: 1.7, z: 8.5, heading: 0 })
    run(controller, { kind: 'stop-at', zone: 'LOAD_ZONE' }, 40)
    const pose = run(controller, { kind: 'stop-at', zone: 'DUMP_ZONE' }, 15)
    expect(pose.x).toBeCloseTo(9.2, 4)
    expect(pose.z).toBeCloseTo(-11, 4)
    expect(zonesAt(pose.x, pose.z)).toEqual(['DUMP_ZONE'])
  })

  it('已在目标围栏内时立即停住，不再绕圈', () => {
    const controller = new CruiseController({ x: 16, z: -11, heading: Math.PI / 2 })
    const pose = run(controller, { kind: 'stop-at', zone: 'LOAD_ZONE' }, 2)
    expect(pose.x).toBeCloseTo(16, 5)
    expect(pose.z).toBeCloseTo(-11, 5)
  })

  it('从卸料位出发的新运石任务会绕环路经坡道和暗区回到装料位', () => {
    const controller = new CruiseController({ x: 9.2, z: -11, heading: Math.PI / 2 })
    const visited: string[] = []
    let pose = controller.position
    for (let i = 0; i < 500; i += 1) {
      pose = controller.step(0.1, { kind: 'stop-at', zone: 'LOAD_ZONE' })
      const zones = zonesAt(pose.x, pose.z)
      for (const zone of zones) {
        if (visited.at(-1) !== zone) visited.push(zone)
      }
      if (Math.abs(pose.x - 16.8) < 0.02 && Math.abs(pose.z + 11) < 0.02) break
    }
    expect(pose.x).toBeCloseTo(16.8, 4)
    expect(pose.z).toBeCloseTo(-11, 4)
    expect(visited).toContain('RAMP_ZONE')
    expect(visited).toContain('DARK_ZONE')
    const rampIndex = visited.indexOf('RAMP_ZONE')
    const darkIndex = visited.indexOf('DARK_ZONE')
    expect(rampIndex).toBeGreaterThanOrEqual(0)
    expect(darkIndex).toBeGreaterThan(rampIndex)
  })

  it('sync 后从手动驾驶位置继续沿环路前进', () => {
    const controller = new CruiseController({ x: 1.7, z: 8.5, heading: 0 })
    controller.sync({ x: 29.8, z: -5, heading: 0 })
    const pose = controller.step(1, { kind: 'patrol' })
    expect(pose.x).toBeCloseTo(29.8, 4)
    expect(pose.z).toBeCloseTo(-9, 4)
  })
})

describe('instructionForTask', () => {
  it('按任务类型与状态决定巡航指令', () => {
    expect(instructionForTask(null)).toEqual({ kind: 'patrol' })
    expect(instructionForTask({ task_type: 'HAUL', status: 'TO_LOAD' })).toEqual({
      kind: 'stop-at',
      zone: 'LOAD_ZONE',
    })
    expect(instructionForTask({ task_type: 'HAUL', status: 'LOADING' })).toEqual({ kind: 'hold' })
    expect(instructionForTask({ task_type: 'HAUL', status: 'HAULING' })).toEqual({
      kind: 'stop-at',
      zone: 'DUMP_ZONE',
    })
    expect(instructionForTask({ task_type: 'HAUL', status: 'DUMPING' })).toEqual({ kind: 'hold' })
    expect(instructionForTask({ task_type: 'HAUL', status: 'COMPLETED' })).toEqual({ kind: 'hold' })
    expect(instructionForTask({ task_type: 'HAUL', status: 'SAFETY_HOLD' })).toEqual({ kind: 'hold' })
    expect(instructionForTask({ task_type: 'INSPECT', status: 'HAULING' })).toEqual({ kind: 'patrol' })
    expect(instructionForTask({ task_type: 'INSPECT', status: 'COMPLETED' })).toEqual({ kind: 'hold' })
  })
})

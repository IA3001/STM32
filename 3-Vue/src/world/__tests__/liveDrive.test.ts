import { describe, expect, it } from 'vitest'
import { stepLivePose } from '../liveDrive'

describe('实车回读位姿估算', () => {
  it('左右轮同速时沿车头方向前进', () => {
    const pose = stepLivePose({ x: 2, z: 3, heading: 0 }, { left: 50, right: 50 }, 1)
    expect(pose.x).toBeCloseTo(2)
    expect(pose.z).toBeCloseTo(1)
    expect(pose.heading).toBeCloseTo(0)
  })

  it('左右轮同速为负值时倒车', () => {
    const pose = stepLivePose({ x: 2, z: 3, heading: 0 }, { left: -25, right: -25 }, 1)
    expect(pose.x).toBeCloseTo(2)
    expect(pose.z).toBeCloseTo(4)
  })

  it('左右轮差值会改变朝向', () => {
    const pose = stepLivePose({ x: 0, z: 0, heading: 0 }, { left: 10, right: 50 }, 0.5)
    expect(pose.heading).toBeGreaterThan(0)
    expect(pose.z).toBeLessThan(0)
  })

  it('零轮速和非正时间保持原位', () => {
    const initial = { x: 2, z: 3, heading: 0.4 }
    expect(stepLivePose(initial, { left: 0, right: 0 }, 1)).toEqual(initial)
    expect(stepLivePose(initial, { left: 80, right: 80 }, 0)).toEqual(initial)
  })

  it('将异常轮速裁剪到百分比范围', () => {
    const pose = stepLivePose({ x: 0, z: 0, heading: 0 }, { left: 200, right: 200 }, 1)
    expect(pose.z).toBeCloseTo(-4)
  })
})

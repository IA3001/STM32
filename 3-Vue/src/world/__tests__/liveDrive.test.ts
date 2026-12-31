import { describe, expect, it } from 'vitest'
import { ProgramPoseTracker, stepLivePose } from '../liveDrive'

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

  it('只把规划位姿作为初始锚点，后续由连续轮速积分', () => {
    const tracker = new ProgramPoseTracker()
    const motion = {
      left: 50,
      right: 50,
      armed: true,
      safetyHold: false,
      route: { pose: { x: 2, z: 3, heading: 0 }, arrived: false },
    }
    expect(tracker.step(motion, 0)).toEqual({ x: 2, z: 3, heading: 0 })
    const first = tracker.step(motion, 0.25)!
    expect(first.z).toBeCloseTo(2.5)

    // A later server planning estimate must not teleport the visible truck.
    motion.route.pose = { x: 40, z: 40, heading: 1.5 }
    const second = tracker.step(motion, 0.25)!
    expect(second.z).toBeGreaterThan(2)
    expect(second.z).toBeLessThan(40)
    expect(second.x).toBeGreaterThan(2)
    expect(second.x).toBeLessThan(40)
  })

  it('在路口命令切换后以有限速度回到服务端路线位姿', () => {
    const tracker = new ProgramPoseTracker()
    const motion = {
      left: 30,
      right: 30,
      armed: true,
      safetyHold: false,
      route: { pose: { x: 0, z: 8.5, heading: Math.PI / 2 }, arrived: false },
    }
    tracker.step(motion, 0)

    // The previous command has carried the local estimate past the corner.
    const first = tracker.step(motion, 0.1)!
    motion.left = 45
    motion.right = -45
    motion.route.pose = { x: 0, z: 8.5, heading: 0 }
    const corrected = tracker.step(motion, 0.1)!

    expect(corrected.x).toBeGreaterThan(first.x - 1)
    expect(corrected.z).toBeGreaterThan(first.z - 1)
    expect(corrected.heading).toBeGreaterThan(0)
    expect(corrected.heading).toBeLessThan(Math.PI / 2)
  })
})

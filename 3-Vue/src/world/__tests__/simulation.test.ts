import { describe, expect, it } from 'vitest'
import { createSimulation, type MotionKey } from '../simulation'

function makeScene(workerAtDoor = false) {
  return {
    truck: { position: { x: 0, y: 0.07, z: 0 }, rotation: { y: 0 } },
    driver: { visible: true },
    worker: {
      position: { x: workerAtDoor ? -2.15 : -3.4, y: 0.07, z: workerAtDoor ? -1.03 : 9.8 },
      rotation: { y: 0 }, visible: true,
    },
    doorMarker: { position: { x: 0, y: 0, z: 0 }, visible: true },
    barriers: [],
  }
}

const keys = (...pressed: MotionKey[]) => new Set<MotionKey>(pressed)

function stepFor(
  simulation: ReturnType<typeof createSimulation>,
  seconds: number,
  pressed: ReadonlySet<MotionKey>,
  options?: { speedLimitPct?: number },
) {
  const dt = 0.1
  for (let i = 0; i < Math.round(seconds / dt); i += 1) {
    simulation.step(dt, pressed, options)
  }
}

function seatedSimulation() {
  const scene = makeScene(true)
  const simulation = createSimulation(scene)
  simulation.setActive(true)
  expect(simulation.status().interaction).toBe('board')
  expect(simulation.interact()).toBe(true)
  return { scene, simulation }
}

describe('矿区手动仿真（基线能力保留）', () => {
  it('未接管时忽略输入和交互', () => {
    const scene = makeScene()
    const simulation = createSimulation(scene)
    expect(simulation.status()).toEqual({ mode: 'observe', speedKmh: 0, interaction: 'approach' })
    expect(simulation.interact()).toBe(false)
    simulation.step(1, keys('forward'))
    expect(scene.worker.position.z).toBeCloseTo(9.8, 5)
  })

  it('接管后步行并在车门处上车、停车后下车', () => {
    const scene = makeScene()
    const simulation = createSimulation(scene)
    simulation.setActive(true)
    simulation.step(1, keys('forward'))
    expect(scene.worker.position.z).toBeCloseTo(9.8 - 3.4, 5)
    expect(simulation.status().mode).toBe('walk')

    Object.assign(scene.worker.position, { x: -2.15, z: -1.03 })
    simulation.step(0.05, new Set())
    expect(simulation.status().interaction).toBe('board')
    simulation.interact()
    expect(simulation.status().mode).toBe('drive')
    expect(scene.driver.visible).toBe(true)
    expect(scene.worker.visible).toBe(false)

    simulation.step(0.1, keys('forward'))
    expect(simulation.status().speedKmh).toBeGreaterThan(0)
    simulation.step(2, keys('brake'))
    expect(simulation.status().speedKmh).toBe(0)
    expect(simulation.status().interaction).toBe('exit')
    simulation.interact()
    expect(simulation.status().mode).toBe('walk')
    expect(scene.worker.visible).toBe(true)
  })

  it('手动驾驶默认最高前进车速 26 km/h、倒车 11 km/h', () => {
    const forward = seatedSimulation()
    stepFor(forward.simulation, 3, keys('forward'))
    expect(forward.simulation.status().speedKmh).toBe(26)

    const reverse = seatedSimulation()
    stepFor(reverse.simulation, 3, keys('back'))
    expect(reverse.simulation.status().speedKmh).toBe(11)
  })
})

describe('电子围栏限速对驾驶仿真的约束', () => {
  it('坡道 40% 限速把前进最高车速压到 11 km/h', () => {
    const { simulation } = seatedSimulation()
    stepFor(simulation, 3, keys('forward'), { speedLimitPct: 40 })
    expect(simulation.status().speedKmh).toBe(11)
  })

  it('驶入限速区后既有限速会减速到新的上限', () => {
    const { simulation } = seatedSimulation()
    stepFor(simulation, 3, keys('forward'))
    expect(simulation.status().speedKmh).toBe(26)
    stepFor(simulation, 2, keys('forward'), { speedLimitPct: 40 })
    expect(simulation.status().speedKmh).toBe(11)
  })

  it('40% 限速同样约束倒车速度', () => {
    const { simulation } = seatedSimulation()
    stepFor(simulation, 3, keys('back'), { speedLimitPct: 40 })
    expect(simulation.status().speedKmh).toBe(5)
  })
})

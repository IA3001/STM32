import { BoxGeometry, Group, Mesh, PerspectiveCamera, Vector3 } from 'three'
import { describe, expect, it, vi } from 'vitest'
import { bindLensZoom, createTrackingCamera } from '../cameras'

describe('tracking camera', () => {
  it('keeps the chosen orbit through a turn, then resets behind the current truck', () => {
    const { track, camera, orbit } = createTrackingCamera(null, [])
    const truck = new Group()
    track(truck, false)
    const offset = new Vector3(-4, 2, 1)
    camera.position.copy(orbit.target).add(offset)
    truck.position.set(20, 0, -11)
    truck.rotation.y = Math.PI / 2
    track(truck, false)
    expect(orbit.target.toArray()).toEqual([20, 1.3, -11])
    expect(camera.position.clone().sub(orbit.target).distanceTo(offset)).toBeLessThan(1e-8)
    track(truck, false, true)
    expect(camera.position.x).toBeCloseTo(28.4)
    expect(camera.position.z).toBeCloseTo(-11)
    expect(orbit.enablePan).toBe(false)
  })

  it('looks in from the left door on exit and reacquires the truck on boarding', () => {
    const { track, camera, orbit } = createTrackingCamera(null, [])
    const truck = new Group()
    const worker = new Group()
    worker.position.set(-2.15, 0, -1.03)
    track(truck, false)
    track(worker, true)
    expect(camera.position.x).toBeLessThan(worker.position.x)
    expect(orbit.target.y).toBeCloseTo(0.9)
    track(truck, false)
    expect(orbit.target.y).toBeCloseTo(1.3)
    expect(camera.position.z).toBeCloseTo(8.4)
  })

  it('cuts away only intervening scenery and restores it on movement or view change', () => {
    const wall = new Mesh(new BoxGeometry(8, 8, 0.5))
    wall.position.z = 4
    wall.updateMatrixWorld()
    const { track, restoreObstacles } = createTrackingCamera(null, [wall])
    const truck = new Group()
    track(truck, false)
    expect(wall.visible).toBe(false)
    truck.position.z = 6
    track(truck, false)
    expect(wall.visible).toBe(true)
    truck.position.z = 0
    track(truck, false)
    restoreObstacles()
    expect(wall.visible).toBe(true)
  })
})

describe('tablet cameras', () => {
  it('changes only the selected projection and keeps independent zoom levels', () => {
    const canvas = new EventTarget() as HTMLCanvasElement
    const onChange = vi.fn()
    const lens = bindLensZoom(canvas, onChange)
    const cabin = new PerspectiveCamera()
    const road = new PerspectiveCamera()
    cabin.position.set(1, 2, 3)
    cabin.lookAt(-1, 2, 0)
    const rotation = cabin.quaternion.clone()
    const projection = cabin.projectionMatrix.clone()
    lens.select(cabin)
    lens.setZoom(8)
    expect(cabin.zoom).toBe(4)
    expect(cabin.projectionMatrix.equals(projection)).toBe(false)
    expect(cabin.quaternion.equals(rotation)).toBe(true)
    expect(cabin.position.toArray()).toEqual([1, 2, 3])
    lens.select(road)
    expect(onChange).toHaveBeenLastCalledWith(1)
    lens.setZoom(0.5)
    expect(road.zoom).toBe(1)
    lens.select(cabin)
    expect(onChange).toHaveBeenLastCalledWith(4)
    lens.setZoom(1)
    expect(cabin.projectionMatrix.equals(projection)).toBe(true)
    lens.dispose()
  })

  it('supports pinching and stops applying gestures when leaving a tablet camera', () => {
    const canvas = new EventTarget() as HTMLCanvasElement
    const lens = bindLensZoom(canvas, vi.fn())
    const road = new PerspectiveCamera()
    function touch(type: string, span: number) {
      const targetTouches = [0, span].map(clientX => ({ clientX, clientY: 20 }))
      canvas.dispatchEvent(Object.assign(new Event(type), { targetTouches }))
    }
    lens.select(road)
    touch('touchstart', 50)
    touch('touchmove', 100)
    expect(road.zoom).toBe(2)
    lens.select()
    touch('touchmove', 150)
    expect(road.zoom).toBe(2)
    lens.dispose()
  })
})

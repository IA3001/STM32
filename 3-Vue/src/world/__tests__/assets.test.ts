import { Box3, BoxGeometry, Mesh, MeshBasicMaterial, Object3D } from 'three'
import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  normalizeTruckAsset,
  setTruckAssetLoader,
} from '../assets'
import { createTruck } from '../truck'

afterEach(() => {
  setTruckAssetLoader(null)
})

describe('TruckAssetLoader 钩子', () => {
  it('默认返回程序化车体并保留驾驶员与双虚拟镜头', () => {
    const truck = createTruck()
    expect(truck.truck.name).toBe('DEMO-01')
    expect(truck.body.getObjectByName('procedural-truck')?.children.length).toBeGreaterThan(10)
    expect(truck.driver.parent).toBe(truck.truck)
    expect(truck.cabin.parent).toBe(truck.truck)
    expect(truck.road.parent).toBe(truck.truck)
    expect(truck.truck.children).toContain(truck.cabin)
  })

  it('normalizeTruckAsset 按目标长度缩放、居中并把车底贴地', () => {
    const model = new Object3D()
    const mesh = new Mesh(new BoxGeometry(2, 1, 4), new MeshBasicMaterial())
    mesh.position.set(5, 2, 3)
    model.add(mesh)
    normalizeTruckAsset(model, { length: 4.5, height: 2.7 })
    const box = new Box3().setFromObject(model)
    expect(box.max.z - box.min.z).toBeCloseTo(4.5, 5)
    expect(box.max.y - box.min.y).toBeLessThanOrEqual(2.7 + 1e-6)
    expect(box.min.y).toBeCloseTo(0, 5)
    expect((box.min.x + box.max.x) / 2).toBeCloseTo(0, 5)
    expect((box.min.z + box.max.z) / 2).toBeCloseTo(0, 5)
  })

  it('注册外部加载器后异步替换程序化车体，并保留灯效挂点', async () => {
    const replacement = new Mesh(new BoxGeometry(2, 2, 4), new MeshBasicMaterial())
    replacement.name = 'blender-truck'
    const loader = vi.fn(async () => replacement)
    setTruckAssetLoader(loader)

    const truck = createTruck({ truckId: 'SIM-02', color: 0x4f8fbf })
    expect(loader).toHaveBeenCalledWith({ truckId: 'SIM-02', color: 0x4f8fbf, role: 'sim' })
    await Promise.resolve()
    await Promise.resolve()
    expect(truck.body.children).toContain(replacement)
    expect(truck.body.getObjectByName('procedural-truck')).toBeUndefined()
    expect(truck.lamps.headlight).toBeDefined()
    expect(truck.lamps.lock).toBeDefined()
  })

  it('加载器返回 null 时保留程序化车体', async () => {
    setTruckAssetLoader(async () => null)
    const truck = createTruck()
    await Promise.resolve()
    expect(truck.body.getObjectByName('procedural-truck')).toBeDefined()
  })

  it('程序化车体以局部 -Z 为车头并带有灯位与告警灯', () => {
    const body = createTruck().truck
    const headlight = body.getObjectByName('lamp-headlight')
    const alarm = body.getObjectByName('alarm-beacon')
    expect(headlight?.position.z).toBeLessThan(0)
    expect(alarm).toBeDefined()
  })
})

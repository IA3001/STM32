import {
  Box3, BoxGeometry, Color, EdgesGeometry, LineBasicMaterial, LineSegments, DirectionalLight, DoubleSide, Fog, Group, HemisphereLight,
  Mesh, MeshBasicMaterial, MeshStandardMaterial, PlaneGeometry, RingGeometry, Scene,
} from 'three'
import { createTruck } from './truck'
import { createWorker } from './worker'
import { GEOFENCE_ZONES, type GeofenceZone } from './geofence'

export function createMine() {
  const scene = new Scene()
  scene.background = new Color(0xb9cedb)
  scene.fog = new Fog(0xb9cedb, 62, 128)
  scene.add(new HemisphereLight(0xfffbf1, 0x818698, 1.85))
  const sun = new DirectionalLight(0xffedcc, 2.45)
  sun.position.set(-26, 40, 18)
  sun.castShadow = true
  sun.shadow.mapSize.set(2048, 2048)
  Object.assign(sun.shadow.camera, { left: -54, right: 54, top: 54, bottom: -54, far: 125 })
  sun.shadow.camera.updateProjectionMatrix()
  sun.shadow.normalBias = 0.045
  scene.add(sun)

  const terrain = new Group()
  const ground = new Mesh(new PlaneGeometry(156, 156), new MeshStandardMaterial({ color: 0xaa9074 }))
  ground.rotation.x = -Math.PI / 2
  terrain.add(ground)

  function block(color: number, width: number, height: number, depth: number, x: number, y: number, z: number) {
    const mesh = new Mesh(new BoxGeometry(width, height, depth), new MeshStandardMaterial({ color }))
    mesh.position.set(x, y, z)
    terrain.add(mesh)
    return mesh
  }

  const barriers: Box3[] = []
  function addBarrier(mesh: Mesh) {
    barriers.push(new Box3().setFromObject(mesh))
  }

  const asphalt = 0x444b52
  const marking = 0xeed097
  block(asphalt, 7.2, 0.06, 46, 0, 0.03, -9)
  block(asphalt, 33.5, 0.061, 7.2, 15.1, 0.03, -11)
  block(asphalt, 33.5, 0.061, 7.2, 15.1, 0.03, 8.5)
  block(asphalt, 7.2, 0.062, 23.1, 29.8, 0.03, -1.25)
  block(0x67665c, 18, 0.06, 6.7, 15, 0.031, -2.8)
  block(0x777064, 6.5, 0.09, 6.2, 7.25, 0.044, 8.5)
  block(0x303433, 11, 0.09, 6.2, 19.5, 0.044, 8.5)
  // 洞顶与两侧墙，保持洞口通行；屋顶高度与围栏同源。
  const tunnel = block(0x393c3d, 11, 0.48, 7.3, 19.5, 4.62, 8.5)
  for (const z of [5.15, 11.85]) addBarrier(block(0x454849, 11, 4.4, 0.48, 19.5, 2.2, z))
  block(0x65645c, 13, 0.055, 13, -9.5, 0.03, 4)
  for (const x of [-3.28, 3.28]) {
    block(marking, 0.1, 0.012, 19.4, x, 0.07, 3.65)
    block(marking, 0.1, 0.012, 16.8, x, 0.07, -23)
  }
  for (const z of [-29, -25, -21, -17, -5, -1, 3, 7, 11]) {
    block(marking, 0.13, 0.012, 1.55, 0, 0.07, z)
  }
  for (const z of [-14.28, -7.72]) {
    block(marking, 18.8, 0.012, 0.1, 13.1, 0.07, z)
  }
  for (const x of [5, 9, 13, 17, 21]) {
    block(marking, 1.55, 0.012, 0.13, x, 0.07, -11)
  }
  for (const x of [-15, -12, -9, -6]) {
    block(marking, 0.12, 0.012, 4.5, x, 0.07, 7)
  }

  addBarrier(block(0x404c49, 9.8, 3, 4, -11, 1.5, -3))
  block(0x65726a, 10.3, 0.2, 4.5, -11, 3.05, -3)
  for (const x of [-14, -11, -8]) {
    block(0x262e2d, 2.25, 2.3, 0.16, x, 1.15, -0.94)
  }
  addBarrier(block(0x82745e, 7, 0.2, 6, 25, 0.1, -17))
  addBarrier(block(0x897253, 6.4, 2, 5.2, 26, 1.05, -17))
  block(0x9c805c, 4.8, 1.3, 4.8, 26.5, 2.55, -17)

  for (const [x, z, width, depth, angle] of [
    [-25, -21, 18, 27, -0.18],
    [-13, -33, 17, 9, 0.13],
    [14, -28, 18, 14, -0.22],
    [32, -27, 19, 15, 0.3],
  ] as const) {
    const levels = [0x937959, 0xa68a67, 0xb69976]
    levels.forEach((color, level) => {
      const layer = block(color, width - level * 2.8, 2.3, depth - level * 2.8, x, 1.15 + 2.3 * level, z)
      layer.rotation.y = angle
      if (level === 0) addBarrier(layer)
    })
  }

  const obstacles: Mesh[] = []
  terrain.traverse(part => {
    if (part instanceof Mesh) {
      part.receiveShadow = true
      if (part.position.y > 0.1) {
        part.castShadow = true
        obstacles.push(part)
      }
    }
  })

  function drawFence(zone: GeofenceZone) {
    const geometry = new BoxGeometry(zone.maxX - zone.minX, zone.height, zone.maxZ - zone.minZ)
    const fill = new MeshBasicMaterial({ color: zone.color, transparent: true, opacity: 0.2, depthWrite: false, side: DoubleSide })
    const volume = new Mesh(geometry, fill)
    volume.position.set((zone.minX + zone.maxX) / 2, zone.height / 2 + 0.08, (zone.minZ + zone.maxZ) / 2)
    const edges = new LineSegments(new EdgesGeometry(geometry), new LineBasicMaterial({ color: zone.color }))
    volume.add(edges)
    terrain.add(volume)
    return { zone: zone.id, fill, volume }
  }
  const fences = GEOFENCE_ZONES.map(drawFence)
  const demo = createTruck()
  const secondary = createTruck({ truckId: 'SIM-02', color: 0x479ba9 })
  const { truck, driver, cabin, road } = demo
  secondary.driver.visible = true
  truck.position.set(1.7, 0.07, 8.5)
  const worker = createWorker()
  worker.position.set(-3.4, 0.07, 9.8)
  const doorMarker = new Mesh(
    new RingGeometry(0.36, 0.49, 24),
    new MeshBasicMaterial({ color: 0xf6ca58, side: DoubleSide }),
  )
  doorMarker.rotation.x = -Math.PI / 2
  scene.add(terrain, truck, secondary.truck, worker, doorMarker)
  return { scene, truck, driver, worker, doorMarker, barriers, obstacles, cabin, road, terrain, tunnel, fences, demo, secondary }
}

import {
  BoxGeometry, Color, ConeGeometry, GridHelper, HemisphereLight, Mesh, MeshStandardMaterial,
  PerspectiveCamera, Scene, Vector3, WebGLRenderer,
} from 'three'
import { OrbitControls } from 'three/addons/controls/OrbitControls.js'
import { disposeMeshes } from '../world/assets'
import { createTruck } from '../world/truck'
import type { createBench } from './vehicle'

export function mountBenchScene(host: HTMLElement) {
  const renderer = new WebGLRenderer({ antialias: true })
  renderer.setPixelRatio(Math.min(devicePixelRatio, 2))
  const scene = new Scene()
  scene.background = new Color(0x12222a)
  scene.add(new HemisphereLight(0xe2f1ff, 0x536879, 3.2))
  const camera = new PerspectiveCamera(43, 1, 0.1, 100)
  camera.position.set(8, 6, 10)
  const controls = new OrbitControls(camera, renderer.domElement)
  controls.target.set(0, 0.8, 0)
  controls.maxPolarAngle = Math.PI * 0.48
  controls.minDistance = 5
  controls.maxDistance = 24
  const previousTarget = new Vector3()
  controls.update()

  const rig = createTruck()
  scene.add(rig.truck)
  function marker(color: number, width: number, height: number, depth: number, x: number, z: number) {
    const mesh = new Mesh(new BoxGeometry(width, height, depth), new MeshStandardMaterial({ color }))
    mesh.position.set(x, height / 2 - 0.02, z)
    scene.add(mesh)
  }
  marker(0x263b45, 31, 0.02, 31, 0, 0)
  marker(0xeee5c9, 4.2, 0.03, 0.16, 0, -3.2)
  marker(0xbfc5bf, 2.4, 1.2, 0.15, 0, -7)
  marker(0xd7993c, 2, 0.03, 2, -4.2, -1)
  marker(0x5ec1a6, 2, 0.03, 2, 4.2, -1)
  const grid = new GridHelper(30, 30, 0x536773, 0x3c505c)
  grid.position.y = 0.001
  scene.add(grid)
  for (const x of [-2.4, 2.4]) {
    const cone = new Mesh(new ConeGeometry(0.23, 0.64, 12), new MeshStandardMaterial({ color: 0xff813b }))
    cone.position.set(x, 0.32, -3.2)
    scene.add(cone)
  }

  host.append(renderer.domElement)
  renderer.domElement.setAttribute('aria-label', '单车台架三维场景')
  const resize = new ResizeObserver(() => {
    const { clientWidth: width, clientHeight: height } = host
    if (!width || !height) return
    renderer.setSize(width, height, false)
    camera.aspect = width / height
    camera.updateProjectionMatrix()
  })
  resize.observe(host)
  return {
    draw(state: ReturnType<typeof createBench>, now: number) {
      const { x, z, heading } = state.pose
      rig.truck.position.set(x, 0.03, z)
      rig.truck.rotation.y = heading
      camera.position.x += x - previousTarget.x
      camera.position.z += z - previousTarget.z
      controls.target.x += x - previousTarget.x
      controls.target.z += z - previousTarget.z
      previousTarget.set(x, 0, z)
      const values = state.values
      rig.updateLamps(values.LampMask, values.SafetyHold, values.AmbientOn || !!values.BuzzerAlarmActive && values.SafetyHold, now)
      controls.update()
      renderer.render(scene, camera)
    },
    dispose() {
      resize.disconnect()
      controls.dispose()
      rig.dispose()
      rig.truck.removeFromParent()
      disposeMeshes(scene)
      grid.dispose()
      renderer.dispose()
      renderer.domElement.remove()
    },
  }
}

import * as T from 'three'
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js'
import { OrbitControls } from 'three/addons/controls/OrbitControls.js'
import landUrl from './models/mine.glb?url'
import truckUrl from './models/truck.glb?url'
import mapUrl from './mine-map.json?url'
import { roadIds } from './types'
import type { MineMap, MineNode, MineState, Point, RoadId } from './types'

export async function scene(root: HTMLDivElement, names: Record<MineNode, string>) {
  const loader = new GLTFLoader()
  const [land, model, mapResponse] = await Promise.all([
    loader.loadAsync(landUrl), loader.loadAsync(truckUrl), fetch(mapUrl),
  ])
  if (!mapResponse.ok) throw new Error('无法加载矿区道路')
  const map: MineMap = await mapResponse.json()

  const world = new T.Scene()
  const camera = new T.OrthographicCamera(-60, 60, 40, -40, 0.1, 600)
  const renderer = new T.WebGLRenderer({ antialias: true, alpha: true })
  root.append(renderer.domElement)
  const control = new OrbitControls(camera, renderer.domElement)
  control.enablePan = false
  control.maxPolarAngle = 1.38
  control.minZoom = 0.65
  control.maxZoom = 4

  const light = new T.DirectionalLight(0xfff3d9, 2.4)
  light.position.set(-25, 55, 28)
  world.add(land.scene, light, new T.HemisphereLight(0xe5f5ff, 0xa4b9d1, 1.8))
  const grid = new T.GridHelper(400, 80, 0x243849, 0x1b2c39)
  grid.position.y = -8
  world.add(grid)

  const vector = ([x, z]: Point, height = 0.24) => new T.Vector3(x, height, z)
  function mesh(geometry: T.BufferGeometry, color: number, parent: T.Object3D = world) {
    const item = new T.Mesh(geometry, new T.MeshBasicMaterial({ color }))
    parent.add(item)
    return item
  }

  const roads = new Map<string, T.CurvePath<T.Vector3>>()
  const paths: Partial<Record<RoadId, ReturnType<typeof mesh>[]>> = {}
  const bars: Partial<Record<RoadId, ReturnType<typeof mesh>>> = {}
  for (const [from, to, , via] of map.roads) {
    const points = [map.nodes[from], ...via, map.nodes[to]].map(point => vector(point))
    const curve = new T.CurvePath<T.Vector3>()
    roads.set(from + to, curve)
    points.slice(1).forEach((point, i) => curve.add(new T.LineCurve3(points[i], point)))
    const road = roadIds.find(id => id === from || id === to)
    if (!road) continue
    const line = mesh(new T.TubeGeometry(curve, 64, 0.145, 5, false),
      road === 'MAIN' ? 0x43f2d2 : 0xffbd59)
    const segments = paths[road] ??= []
    segments.push(line)
    if (from === 'FORK') {
      const bar = bars[road] = mesh(new T.BoxGeometry(0.62, 1.4, 4.7), 0xff5947)
      bar.position.copy(curve.getPoint(0.29))
      bar.position.y = 1
      bar.rotation.y = -Math.atan2(points[1].z - points[0].z, points[1].x - points[0].x)
    }
  }

  const labels: { element: HTMLSpanElement; position: T.Vector3 }[] = []
  function label(text: string, position: T.Vector3, color?: string) {
    const element = document.createElement('span')
    element.className = 'label'
    element.innerText = text
    if (color) element.style.color = color
    root.append(element)
    labels.push({ element, position })
    return element
  }
  for (const node of ['LOAD', 'FORK', 'UNLOAD', 'STAGING', 'PARK'] as const) {
    label(names[node], vector(map.nodes[node], node === 'LOAD' ? 9 : 4.7))
  }

  const trucks = [0, 1].map(index => {
    const car = model.scene.clone()
    const bed = new T.Group()
    world.add(car)
    bed.position.set(-2.8, 1.4, 0)
    car.add(bed)
    car.updateMatrixWorld(true)
    const parts: T.Object3D[] = []
    car.traverse(object => {
      if (object.name.startsWith('Bed')) parts.push(object)
      if (index && object instanceof T.Mesh && object.material instanceof T.MeshStandardMaterial &&
          object.material.name === 'ffae22') {
        const material = object.material.clone()
        material.color.setHex(0x439cff)
        object.material = material
      }
    })
    parts.forEach(part => bed.attach(part))
    const ore = mesh(new T.DodecahedronGeometry(1), 0x526272, bed)
    ore.scale.set(1.7, 0.85, 1.24)
    ore.position.set(1.9, 1, 0)
    const rim = mesh(new T.RingGeometry(3.35, 3.55, 48), index ? 0x66bcff : 0xffba57, car)
    rim.rotation.x = -Math.PI / 2
    rim.position.y = 0.08
    const position = new T.Vector3()
    const element = label('0' + (index + 1), position, index ? '#7dccff' : '#ffce65')
    return { car, bed, ore, position, element }
  })

  const worker = new T.Group()
  world.add(worker)
  mesh(new T.CylinderGeometry(0.42, 0.52, 1.9), 0xff6a23, worker).position.y = 1.2
  const helmet = mesh(new T.SphereGeometry(0.48), 0xffcf44, worker)
  helmet.position.y = 2.45
  let mode = 0
  let focus = 0
  let last: MineState | undefined

  function render() {
    camera.updateMatrixWorld()
    for (const { position, element } of labels) {
      const projected = position.clone().project(camera)
      element.style.left = (projected.x + 1) * 50 + '%'
      element.style.top = (1 - projected.y) * 50 + '%'
    }
    renderer.render(world, camera)
  }

  function view(nextMode: number, index: number) {
    mode = nextMode
    focus = index
    control.target.set(0, 0, 0)
    camera.position.set(mode === 1 ? 0 : 16, mode === 1 ? 150 : 107, mode === 1 ? 0.1 : 119)
    camera.zoom = mode === 2 ? 2.45 : 1
    camera.updateProjectionMatrix()
    control.update()
    if (last) draw(last)
  }

  function draw(state: MineState) {
    last = state
    for (const road of roadIds) {
      const closed = state.closed.includes(road)
      const color = closed ? 0xe76759 : road === 'MAIN' ? 0x43f2d2 : 0xffbd59
      paths[road]?.forEach(item => item.material.color.setHex(color))
      const bar = bars[road]
      if (bar) bar.visible = closed
    }
    worker.visible = false
    state.cars.forEach((vehicle, index) => {
      const { car, bed, ore, position, element } = trucks[index]
      const task = vehicle.task_id ? state.tasks[vehicle.task_id] : undefined
      const move = vehicle.move
      const route = move && roads.get(vehicle.node + move.to)
      if (move && route) {
        car.position.copy(route.getPoint(move.p))
        const tangent = route.getTangent(move.p)
        car.rotation.y = -Math.atan2(tangent.z, tangent.x)
      } else {
        car.position.copy(vector(map.nodes[vehicle.node]))
      }
      const phase = task?.phase
      const progress = move?.p ?? 0
      bed.rotation.z = phase === 'UNLOADING' ? 0.68 * Math.sin(Math.PI * progress) : 0
      ore.visible = !!task && phase !== 'TO_LOAD' && (phase !== 'LOADING' || progress > 0.55) &&
        (phase !== 'UNLOADING' || progress < 0.52)
      position.copy(car.position)
      position.y += 4
      position.x += 3.8
      element.style.display = route ? '' : 'none'
      if (task?.phase === 'WAIT_DRIVER') {
        worker.visible = true
        worker.position.set(-21, 0, task.departure_area_clear ? -6 : -10.4)
        helmet.material.color.setHex(task.ppe_result === 'WORN' ? 0xffdf31 : 0xcf835f)
      }
    })
    if (mode === 2) {
      const delta = trucks[focus].car.position.clone().sub(control.target)
      camera.position.add(delta)
      control.target.add(delta)
      control.update()
    }
    render()
  }

  function resize() {
    const { clientWidth: width, clientHeight: height } = root
    const scale = Math.max(119 / width, 76 / height)
    camera.left = -width * scale / 2
    camera.right = width * scale / 2
    camera.top = height * scale / 2
    camera.bottom = -height * scale / 2
    camera.updateProjectionMatrix()
    renderer.setSize(width, height)
    render()
  }

  control.addEventListener('change', render)
  window.addEventListener('resize', resize)
  resize()
  view(0, 0)

  function dispose() {
    window.removeEventListener('resize', resize)
    control.removeEventListener('change', render)
    control.dispose()
    renderer.dispose()
    renderer.domElement.remove()
    labels.forEach(({ element }) => element.remove())
  }

  return { view, draw, dispose }
}

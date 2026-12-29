import { Mesh, MeshBasicMaterial, Raycaster, RingGeometry, Vector2, Vector3, type Camera, type Object3D } from 'three'
import type { TruckId, ZoneId } from '../contracts'
import type { createMine } from './mine'

export type MapItem = TruckId | ZoneId | 'worker'

// OrbitControls captures the pointer, so even a drag ending on its starting point can emit a click.
export function tapGesture() {
  let start: PointerEvent | undefined
  function move(event: PointerEvent) {
    if (!start || start.pointerId !== event.pointerId) return
    if (Math.hypot(event.clientX - start.clientX, event.clientY - start.clientY) > 6) start = undefined
  }
  return {
    down(event: PointerEvent) {
      start = event.isPrimary && event.button === 0 ? event : undefined
    },
    move,
    cancel() { start = undefined },
    up(event: PointerEvent) {
      move(event)
      const tapped = start?.pointerId === event.pointerId
      start = undefined
      return tapped
    },
  }
}

export function bindMap(
  canvas: HTMLCanvasElement,
  mine: ReturnType<typeof createMine>,
  camera: Camera,
  labels: Map<MapItem, HTMLElement>,
  inspect: (item: MapItem | null) => void,
) {
  const objects = new Map<MapItem, Object3D>([
    ['DEMO-01', mine.demo.truck], ['SIM-02', mine.secondary.truck], ['worker', mine.worker],
  ])
  for (const fence of mine.fences) objects.set(fence.zone, fence.volume)
  const targets = new Map(Array.from(objects, ([id, object]) => [object, id]))
  targets.set(mine.tunnel, 'DARK_ZONE')
  const ray = new Raycaster()
  const pointer = new Vector2()
  const gesture = tapGesture()
  const ring = new Mesh(new RingGeometry(0.93, 1, 64), new MeshBasicMaterial({ color: 0xffca55 }))
  ring.rotation.x = -Math.PI / 2
  mine.scene.add(ring)
  let active: MapItem = 'DEMO-01'
  let enabled = true

  function hit(event: PointerEvent) {
    const rect = canvas.getBoundingClientRect()
    pointer.set(2 * (event.clientX - rect.left) / rect.width - 1, 1 - 2 * (event.clientY - rect.top) / rect.height)
    ray.setFromCamera(pointer, camera)
    // Transparent fence walls cannot block a truck inside. Opaque terrain can.
    let fence: MapItem | null = null
    for (const { object } of ray.intersectObjects(mine.scene.children)) {
      if (!(object instanceof Mesh) || object === ring) continue
      let id: MapItem | undefined
      let visible = true
      for (let node: Object3D | null = object; node; node = node.parent) {
        if (!node.visible) visible = false
        id ??= targets.get(node)
      }
      if (!visible) continue
      if (id && mine.fences.some(entry => entry.volume === object)) {
        fence ??= id
        continue
      }
      return id ?? fence
    }
    return fence
  }

  function move(event: PointerEvent) {
    gesture.move(event)
    if (!enabled || event.pointerType === 'touch') return
    canvas.style.cursor = event.buttons ? 'grabbing' : hit(event) ? 'pointer' : 'grab'
  }

  function up(event: PointerEvent) {
    if (!enabled) return
    canvas.style.cursor = 'grab'
    if (gesture.up(event)) inspect(hit(event))
  }

  canvas.addEventListener('pointerdown', gesture.down)
  canvas.addEventListener('pointermove', move)
  canvas.addEventListener('pointerup', up)
  canvas.addEventListener('pointercancel', gesture.cancel)
  canvas.addEventListener('wheel', gesture.cancel)

  const point = new Vector3()
  const occupied: { x: number; y: number; width: number; height: number }[] = []
  function update() {
    if (!enabled) return
    const width = canvas.clientWidth
    const height = canvas.clientHeight
    occupied.length = 0
    // Reserve the projected bodies before placing worker and zone labels near moving trucks.
    for (const { truck } of [mine.demo, mine.secondary]) {
      point.copy(truck.position)
      point.y += 1.4
      point.project(camera)
      if (Math.abs(point.z) >= 1) continue
      occupied.push({ x: (point.x + 1) * width / 2, y: (1 - point.y) * height / 2, width: 60, height: 48 })
    }
    for (const [id, object] of objects) {
      const person = id === 'worker'
      const zone = object instanceof Mesh
      if (active === id) {
        ring.visible = object.visible && !zone
        ring.material.color.setHex(id === 'SIM-02' ? 0x6ae5eb : 0xffca55)
        ring.position.set(object.position.x, 0.14, object.position.z)
        ring.scale.setScalar(person ? 1 : 3.1)
      }
      const label = labels.get(id)
      if (!label) continue
      point.copy(object.position)
      const below = id === 'DARK_ZONE' || id === 'RAMP_ZONE'
      point.y = below ? 0 : zone ? object.position.y * 2 : person ? 1.8 : 3.4
      point.project(camera)
      const hidden = !object.visible || Math.abs(point.z) >= 1 || Math.abs(point.x) >= 1 || Math.abs(point.y) >= 1
      if (label.hidden !== hidden) label.hidden = hidden
      if (hidden) continue
      const labelWidth = label.offsetWidth
      const x = Math.max(labelWidth / 2, Math.min(width - labelWidth / 2, (point.x + 1) * width / 2))
      const anchor = (1 - point.y) * height / 2
      const direction = below ? 1 : -1
      let y = anchor + direction * (below ? 44 : 30)
      // Process the nearest row first so shifting a label never pushes it back into a prior row.
      occupied.sort((a, b) => direction * (a.y - b.y))
      for (const other of occupied) {
        if (Math.abs(other.x - x) >= (labelWidth + other.width) / 2 + 4) continue
        const spacing = other.height / 2 + 20
        if (Math.abs(y - other.y) < spacing) y = other.y + direction * spacing
      }
      label.style.setProperty('--stem', Math.round(Math.abs(y - anchor) - 16) + 'px')
      occupied.push({ x, y, width: labelWidth, height: 30 })
      label.style.transform = `translate(${Math.round(x)}px, ${Math.round(y)}px) translate(-50%, -50%)`
    }
  }

  return {
    update,
    position(id: MapItem) { return objects.get(id)?.position },
    highlight(id: MapItem) { active = id },
    enable(next: boolean) {
      enabled = next
      gesture.cancel()
      canvas.style.cursor = enabled ? 'grab' : ''
      ring.visible = false
    },
    dispose() {
      canvas.removeEventListener('pointerdown', gesture.down)
      canvas.removeEventListener('pointermove', move)
      canvas.removeEventListener('pointerup', up)
      canvas.removeEventListener('pointercancel', gesture.cancel)
      canvas.removeEventListener('wheel', gesture.cancel)
    },
  }
}

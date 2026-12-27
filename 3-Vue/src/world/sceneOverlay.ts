import { BoxGeometry, Group, Mesh, MeshBasicMaterial, RingGeometry } from 'three'
import type { TimelineEntry, Truck, TruckId } from '../contracts'
import { sourceLabel } from '../dispatch/model'
import { createSceneLabel } from './sceneLabel'
import { disposeMeshes } from './assets'
import type { ScenePosition } from './geofence'

export function createTruckLabel(id: TruckId, color: string) {
  const label = createSceneLabel(color)
  label.sprite.position.set(0, 3.95, 0)
  return {
    ...label,
    show(truck: Truck | undefined) {
      const source = truck?.telemetry_source
      const stamp = source?.reported_at ?? source?.observed_at
      label.update(id, source && stamp ? `${sourceLabel(source.kind)} · ${stamp.slice(11, 19)} UTC` : '等待数据')
    },
  }
}

export function createAlertMarker(event: TimelineEntry, position: ScenePosition) {
  const group = new Group()
  const material = new MeshBasicMaterial({ color: 0xff3d50, transparent: true, opacity: 0.85, depthWrite: false })
  const ring = new Mesh(new RingGeometry(1.35, 1.62, 32), material)
  ring.rotation.x = -Math.PI / 2
  const post = new Mesh(new BoxGeometry(0.09, 4, 0.09), material)
  post.position.y = 2
  const label = createSceneLabel('#ff6476', 7.1)
  label.update(`${event.truck_id} · ${event.severity}`, event.event_type)
  label.sprite.position.y = 4.5
  group.position.set(position.x, 0.17, position.z)
  group.add(ring, post, label.sprite)
  return {
    group,
    pulse(time: number, selected: boolean) {
      material.opacity = selected ? 0.75 + 0.25 * Math.sin(time / 190) : 0.4
      ring.scale.setScalar(selected ? 1.2 + 0.2 * Math.sin(time / 350) : 1)
      label.sprite.visible = selected
    },
    dispose() {
      group.removeFromParent()
      disposeMeshes(group)
      label.dispose()
    },
  }
}

import { BoxGeometry, CylinderGeometry, Group, Mesh, MeshStandardMaterial, PerspectiveCamera, SpotLight, Vector3 } from 'three'

import { animateRig, findRig } from '../fleet/rig'
import type { MiningTruck } from '../fleet/truck.mjs'
import type { Sample } from '../fleet/telemetry'
import type { TruckId } from '../contracts'
import { lampStates } from '../dispatch/model'
import { disposeMeshes, loadTruckAsset, normalizeTruckAsset } from './assets'

export function createTruck({ truckId = 'DEMO-01', color = 0xe6a32d }: { truckId?: TruckId; color?: number } = {}) {
  const truck = new Group()
  truck.name = truckId
  const body = new Group()
  const procedural = new Group()
  procedural.name = 'procedural-truck'
  body.add(procedural)
  truck.add(body)

  function box(color: number, width: number, height: number, depth: number, x: number, y: number, z: number) {
    const part = new Mesh(new BoxGeometry(width, height, depth), new MeshStandardMaterial({ color }))
    part.position.set(x, y, z)
    procedural.add(part)
  }

  const orange = color
  const dark = 0x2d3234
  box(dark, 2.2, 0.38, 4.5, 0, 0.72, 0)
  box(orange, 2.25, 0.57, 1.45, 0, 1.22, -1.43)
  box(orange, 2.26, 0.16, 1.45, 0, 2.66, -1.43)
  for (const x of [-1, 1]) {
    box(orange, 0.13, 1.08, 0.13, x, 2.04, -2.05)
    box(orange, 0.13, 1.08, 0.13, x, 2.04, -0.8)
    box(0x956013, 0.12, 0.68, 2.62, x, 1.81, 0.75)

    for (const z of [-1.37, 0.64, 1.54]) {
      const tire = new Mesh(new CylinderGeometry(0.57, 0.57, 0.37, 16), new MeshStandardMaterial({ color: dark }))
      tire.rotation.z = Math.PI / 2
      tire.position.set(x * 1.1, 0.57, z)
      procedural.add(tire)
    }
  }
  box(orange, 2.13, 0.29, 2.68, 0, 1.45, 0.75)
  box(orange, 2.14, 0.69, 0.15, 0, 1.82, 2.02)
  box(dark, 1.89, 0.2, 0.34, 0, 1.67, -1.94)
  box(dark, 0.48, 0.23, 0.45, -0.4, 1.68, -1.03)

  const driver = new Group()
  driver.name = '示例驾驶员'
  driver.position.set(-0.4, 0, -1.03)
  const torso = new Mesh(new BoxGeometry(0.48, 0.52, 0.27), new MeshStandardMaterial({ color: 0x326367 }))
  torso.position.y = 2
  const head = new Mesh(new BoxGeometry(0.25, 0.28, 0.25), new MeshStandardMaterial({ color: 0xc0855e }))
  head.position.y = 2.39
  const helmet = new Mesh(new BoxGeometry(0.31, 0.1, 0.31), new MeshStandardMaterial({ color: 0xf5cb56 }))
  helmet.position.y = 2.54
  driver.add(torso, head, helmet)
  truck.add(driver)

  const cabin = new PerspectiveCamera(64, 1, 0.04, 150)
  cabin.position.set(0.54, 2.48, -1.91)
  cabin.lookAt(-0.45, 2.21, -0.94)
  const road = new PerspectiveCamera(66, 1, 0.04, 150)
  road.position.set(0, 2.34, -2.24)
  road.lookAt(0, 1.33, -15)
  truck.add(cabin, road)
  function indicator(name: string, color: number, x: number, y: number, z: number, width = 0.25) {
    const lamp = new Mesh(new BoxGeometry(width, 0.16, 0.12), new MeshStandardMaterial({ color, emissive: color, emissiveIntensity: 0 }))
    lamp.name = name
    lamp.position.set(x, y, z)
    truck.add(lamp)
    return lamp
  }

  const lamps = {
    headlight: [indicator('lamp-headlight', 0xffefb5, -0.75, 1.21, -2.21, 0.35),
      indicator('lamp-headlight-right', 0xffefb5, 0.75, 1.21, -2.21, 0.35)],
    lock: [indicator('lamp-lock', 0xff4850, -0.81, 2.79, -1.44)],
    load: [indicator('lamp-load', 0xffb443, -0.28, 2.79, -1.44)],
    fan: [indicator('lamp-fan', 0x61e8ae, 0.28, 2.79, -1.44)],
    cloud: [indicator('lamp-cloud', 0x53b8ff, 0.81, 2.79, -1.44)],
  }
  const beacon = indicator('alarm-beacon', 0xff182b, 0, 3.1, -1.34, 0.55)
  const beam = new SpotLight(0xffedba, 0, 16, 0.5, 0.45)
  beam.position.set(0, 1.25, -2.25)
  beam.target.position.set(0, 0, -10)
  truck.add(beam, beam.target)
  const ambient = indicator('ambient-strip', 0xb783ff, 0, 0.8, 2.24, 1.35)

  truck.traverse(part => { if (part instanceof Mesh) part.castShadow = true })
  let disposed = false
  let rig: MiningTruck | undefined
  const last = truck.position.clone()
  void loadTruckAsset({ truckId, color, role: truckId === 'DEMO-01' ? 'real' : 'sim' })?.then((model) => {
    if (!model) return
    if (disposed) {
      disposeMeshes(model)
      return
    }
    normalizeTruckAsset(model)
    body.remove(procedural)
    disposeMeshes(procedural)
    model.traverse(part => { if (part instanceof Mesh) part.castShadow = true })
    body.add(model)
    rig = findRig(model)
    if (rig) {
      // The new cab is offset towards the left, above the service platform.
      const k = model.scale.x
      driver.scale.setScalar(0.44)
      for (const part of [torso, helmet, head]) {
        part.material.emissive.copy(part.material.color).multiplyScalar(0.32)
      }
      driver.position.set(-1.68 * k, 5.36 * k - 2.39 * 0.44, -3.2 * k + model.position.z)
      cabin.position.set(-0.72 * k, 5.63 * k, -4.22 * k + model.position.z)
      cabin.lookAt(truck.localToWorld(new Vector3(-1.68 * k, 5.14 * k, -3.18 * k + model.position.z)))
      road.position.set(0, 5.28 * k, -6.76 * k)
      road.lookAt(truck.localToWorld(new Vector3(0, 0.9, -15)))
      lamps.headlight.forEach(lamp => { lamp.visible = false })
      const status = [...lamps.lock, ...lamps.load, ...lamps.fan, ...lamps.cloud]
      status.forEach((lamp, i) => lamp.position.set((i - 1.5) * 0.42, 3.42 * k, -5.93 * k))
      ambient.visible = false
      beacon.position.set(0, 6.85 * k, -3.3 * k)
    }
  }).catch((error: unknown) => console.warn('矿卡模型加载失败，继续使用程序化车体', error))

  return {
    truck, body, driver, cabin, road, lamps,
    updateRig(sample: Sample | undefined, dt: number) {
      if (rig) {
        const dx = truck.position.x - last.x
        const dz = truck.position.z - last.z
        const distance = -dx * Math.sin(truck.rotation.y) - dz * Math.cos(truck.rotation.y)
        animateRig(rig, sample, dt, Math.abs(distance) < 2 ? distance : 0)
      }
      last.copy(truck.position)
    },
    updateLamps(mask: number, hold: boolean, ambientOn: boolean, timeMs: number) {
      const states = lampStates(mask)
      for (const key of Object.keys(lamps) as Array<keyof typeof lamps>) {
        for (const lamp of lamps[key]) lamp.material.emissiveIntensity = states[key] ? 2.8 : 0
      }
      if (rig) {
        rig.light.emissive.setHex(states.headlight ? 0xfff6df : 0)
        rig.light.emissiveIntensity = 4
        rig.beacon.emissiveIntensity = hold && timeMs % 700 < 350 ? 5 : 0.3
      }
      beam.intensity = states.headlight ? 44 : 0
      ambient.material.emissiveIntensity = ambientOn ? 2 : 0
      beacon.visible = hold && timeMs % 700 < 350
      beacon.material.emissiveIntensity = beacon.visible ? 4 : 0
    },
    dispose() {
      disposed = true
      disposeMeshes(truck)
    },
  }
}

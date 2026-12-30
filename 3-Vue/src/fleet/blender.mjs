import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js'
import modelUrl from '../../models/MK-01.glb?url'
import { batch, group } from './geometry.mjs'
import { bindRig, digits, truck } from './truck.mjs'

let modelBytes
async function download() {
  const response = await fetch(modelUrl, { signal: AbortSignal.timeout(12000) })
  if (!response.ok) throw new Error('MK-01 HTTP ' + response.status)
  return response.arrayBuffer()
}

// Share the download, but parse separately so disposal and material changes stay local.
export async function loadTruck(number, color) {
  try {
    modelBytes ??= download()
    const { scene } = await new GLTFLoader().parseAsync(await modelBytes, '')
    function node(name) {
      const object = scene.getObjectByName(name)
      if (!object) throw new Error('Missing MK-01 node ' + name)
      return object
    }
    const root = node('MK01')
    const materials = new Map()
    root.traverse((object) => {
      if (!object.isMesh) return
      object.castShadow = object.receiveShadow = true
      materials.set(object.material.name, object.material)
    })
    function material(name) {
      if (!materials.has(name)) throw new Error('Missing MK-01 material ' + name)
      return materials.get(name)
    }
    material('MineYellow').color.setHex(color)
    material('Ochre').color.setHex(color).multiplyScalar(0.6)
    const plates = group(node('Body'), 'FleetNumber')
    for (const side of [-1, 1])
      digits(plates, material('Markings'), number, 1.532, 4.654, side * 3.19, 0.953, side)
    batch(plates)
    root.name = 'MK0' + number
    root.userData.modelSource = 'MK-01.glb'
    return bindRig({
      root, bed: node('DumpPivot'), cargo: node('Ore'),
      wheels: Array.from({ length: 6 }, (_, i) => node('Axle_' + i)),
      doors: [node('CabDoor_R'), node('CabDoor_L')],
      lifts: [-1, 1].map(s => [node('Hoist_' + s), node('Piston_' + s), node('LiftPin_' + s)]),
      light: material('Headlamp'), beacon: material('Beacon'), strip: material('LightStrip'),
    })
  } catch (error) {
    modelBytes = undefined
    console.warn('矿车 GLB 加载失败，使用原有程序模型', error)
    return truck(number, color)
  }
}

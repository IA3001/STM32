import { BoxGeometry, Group, Mesh, MeshStandardMaterial } from 'three'

export function createWorker() {
  const worker = new Group()
  worker.name = '矿区作业员'
  const uniform = new MeshStandardMaterial({ color: 0x326367 })
  const trousers = new MeshStandardMaterial({ color: 0x253239 })
  const vest = new MeshStandardMaterial({ color: 0xf5a537 })
  const skin = new MeshStandardMaterial({ color: 0xc0855e })

  function part(material: MeshStandardMaterial, size: [number, number, number], x: number, y: number, z = 0) {
    const mesh = new Mesh(new BoxGeometry(...size), material)
    mesh.position.set(x, y, z)
    mesh.castShadow = true
    worker.add(mesh)
  }

  part(uniform, [0.48, 0.56, 0.29], 0, 1.06)
  part(vest, [0.38, 0.12, 0.31], 0, 1.07)
  part(skin, [0.25, 0.27, 0.25], 0, 1.47)
  part(vest, [0.32, 0.12, 0.33], 0, 1.63)
  part(skin, [0.09, 0.07, 0.06], 0, 1.45, -0.13)
  for (const side of [-1, 1]) {
    part(trousers, [0.17, 0.72, 0.19], side * 0.12, 0.41)
    part(trousers, [0.19, 0.12, 0.3], side * 0.12, 0.06, -0.05)
    part(uniform, [0.13, 0.52, 0.16], side * 0.31, 1)
  }
  return worker
}

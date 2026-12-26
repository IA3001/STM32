import { BoxGeometry, CylinderGeometry, Group, Mesh, MeshStandardMaterial, PerspectiveCamera } from 'three'

export function createTruck() {
  const truck = new Group()
  truck.name = 'DEMO-01'

  function box(color: number, width: number, height: number, depth: number, x: number, y: number, z: number) {
    const part = new Mesh(new BoxGeometry(width, height, depth), new MeshStandardMaterial({ color }))
    part.position.set(x, y, z)
    truck.add(part)
  }

  const orange = 0xe6a32d
  const dark = 0x2d3234
  box(dark, 2.2, 0.38, 4.5, 0, 0.72, 0)
  box(orange, 2.25, 0.57, 1.45, 0, 1.22, -1.43)
  box(orange, 2.26, 0.16, 1.45, 0, 2.66, -1.43)
  for (const x of [-1, 1]) {
    box(orange, 0.13, 1.08, 0.13, x, 2.04, -2.05)
    box(orange, 0.13, 1.08, 0.13, x, 2.04, -0.8)
    box(0x956013, 0.12, 0.68, 2.62, x, 1.81, 0.75)
    box(0xf7e6a4, 0.35, 0.17, 0.08, x * 0.75, 1.21, -2.19)

    for (const z of [-1.37, 0.64, 1.54]) {
      const tire = new Mesh(new CylinderGeometry(0.57, 0.57, 0.37, 16), new MeshStandardMaterial({ color: dark }))
      tire.rotation.z = Math.PI / 2
      tire.position.set(x * 1.1, 0.57, z)
      truck.add(tire)
    }
  }
  box(orange, 2.13, 0.29, 2.68, 0, 1.45, 0.75)
  box(orange, 2.14, 0.69, 0.15, 0, 1.82, 2.02)
  box(dark, 1.89, 0.2, 0.34, 0, 1.67, -1.94)
  box(dark, 0.48, 0.23, 0.45, -0.4, 1.68, -1.03)

  const driver = new Group()
  driver.name = '示例驾驶员'
  driver.position.set(-0.4, 0, -1.03)
  const body = new Mesh(new BoxGeometry(0.48, 0.52, 0.27), new MeshStandardMaterial({ color: 0x326367 }))
  body.position.y = 2
  const head = new Mesh(new BoxGeometry(0.25, 0.28, 0.25), new MeshStandardMaterial({ color: 0xc0855e }))
  head.position.y = 2.39
  const helmet = new Mesh(new BoxGeometry(0.31, 0.1, 0.31), new MeshStandardMaterial({ color: 0xf5cb56 }))
  helmet.position.y = 2.54
  driver.add(body, head, helmet)
  truck.add(driver)

  const cabin = new PerspectiveCamera(64, 1, 0.04, 150)
  cabin.position.set(0.54, 2.48, -1.91)
  cabin.lookAt(-0.45, 2.21, -0.94)
  const road = new PerspectiveCamera(66, 1, 0.04, 150)
  road.position.set(0, 2.34, -2.24)
  road.lookAt(0, 1.33, -15)
  truck.add(cabin, road)
  return { truck, driver, cabin, road }
}

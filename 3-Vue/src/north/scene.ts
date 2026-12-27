import * as T from 'three'
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js'
import { OrbitControls } from 'three/addons/controls/OrbitControls.js'
import { disposeMeshes } from '../world/assets'
import { createTruckLabel } from '../world/sceneOverlay'
import { nodes, roads, type rehearsal } from './dispatch'
import truckUrl from './truck.glb?url'
import mineUrl from './mine.glb?url'

export async function createNorthScene(root: HTMLElement) {
  const loader = new GLTFLoader()
  const [terrain, truck] = await Promise.all([loader.loadAsync(mineUrl), loader.loadAsync(truckUrl)])
  const scene = new T.Scene()
  const renderer = new T.WebGLRenderer({ antialias:true, alpha:true })
  root.append(renderer.domElement)
  const camera = new T.OrthographicCamera(-60,60,40,-40,0.1,600)
  camera.position.set(16,110,103)
  const controls = new OrbitControls(camera,renderer.domElement)
  controls.enablePan = false
  controls.maxPolarAngle = 1.35
  controls.minZoom = 0.7
  controls.maxZoom = 4
  controls.update()
  const light = new T.DirectionalLight(0xfff3d9,2.4)
  light.position.set(-25,55,28)
  scene.add(terrain.scene, light, new T.HemisphereLight(0xe5f5ff,0xa4b9d1,1.8))
  const vec = (p:number[]) => new T.Vector3(p[0],0.24,p[1])
  const paths = roads.map(([from,to,,via]) => {
    const points = [nodes[from],...via,nodes[to]].map(vec)
    const curve = new T.CurvePath<T.Vector3>()
    for (let i=1;i<points.length;i++) curve.add(new T.LineCurve3(points[i-1]!,points[i]!))
    const lane = [from,to].find(k => k === 'MAIN' || k === 'BYPASS')
    const material = new T.MeshBasicMaterial()
    if (lane) scene.add(new T.Mesh(new T.TubeGeometry(curve,64,0.17,6,false),material))
    return {from,to,lane,curve,material}
  })
  const cars = (['DEMO-01','SIM-02'] as const).map((id,i) => {
    const model = truck.scene.clone()
    const bed = new T.Group()
    bed.position.set(-2.8,1.4,0)
    model.add(bed)
    const parts:T.Object3D[] = []
    model.traverse(o => {
      if (o.name.startsWith('Bed')) parts.push(o)
      if (i && o instanceof T.Mesh && o.material.name === 'ffae22') {
        o.material = o.material.clone()
        o.material.color.setHex(0x439cff)
      }
    })
    parts.forEach(part => bed.attach(part))
    const ore = new T.Mesh(new T.DodecahedronGeometry(1),new T.MeshStandardMaterial({color:0x536373}))
    ore.scale.set(1.7,0.85,1.24)
    ore.position.set(1.9,1,0)
    bed.add(ore)
    const tag = createTruckLabel(id,i ? '#73beff' : '#ffbf57')
    tag.update(id, '离线演练')
    tag.sprite.position.y = 6
    scene.add(model,tag.sprite)
    return {model,bed,ore,tag}
  })
  const resize = new ResizeObserver(() => {
    const w = root.clientWidth, h = root.clientHeight
    if (!w || !h) return
    const k = Math.max(114/w,69/h)
    Object.assign(camera,{left:-w*k/2,right:w*k/2,top:h*k/2,bottom:-h*k/2})
    camera.updateProjectionMatrix()
    renderer.setSize(w,h)
  })
  resize.observe(root)
  return {
    draw(s:ReturnType<typeof rehearsal>) {
      for (const {material,lane} of paths) {
        if (lane) material.color.setHex(s.closed.includes(lane) ? 0xff514a : lane === 'MAIN' ? 0x43f2d2 : 0xffbd59)
      }
      s.trucks.forEach((c,i) => {
        const {model,bed,ore,tag} = cars[i]!
        const path = paths.find(r => r.from === c.node && r.to === c.next)
        model.position.copy(path ? path.curve.getPoint(c.progress) : vec(nodes[c.node]))
        if (path) {
          const dir = path.curve.getTangent(c.progress)
          model.rotation.y = -Math.atan2(dir.z, dir.x)
        }
        tag.sprite.position.copy(model.position).y += 6
        bed.rotation.z = c.phase === 'DUMPING' ? 0.68*Math.sin(Math.PI*c.progress) : 0
        ore.visible = ['HAULING','WAIT_ROUTE','WAIT_UNLOAD','WAIT_DRIVER'].includes(c.phase)
          || (c.phase === 'LOADING' && c.progress > 0.55) || (c.phase === 'DUMPING' && c.progress < 0.52)
      })
      renderer.render(scene,camera)
    },
    dispose() {
      resize.disconnect()
      controls.dispose()
      cars.forEach(c => c.tag.dispose())
      disposeMeshes(scene)
      renderer.dispose()
      renderer.domElement.remove()
    },
  }
}

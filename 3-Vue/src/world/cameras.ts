import { MathUtils, PerspectiveCamera, Raycaster, Vector3, type Mesh, type Object3D } from 'three'
import { OrbitControls } from 'three/addons/controls/OrbitControls.js'

export function createTrackingCamera(canvas: HTMLCanvasElement | null, obstacles: Mesh[]) {
  const camera = new PerspectiveCamera(54, 1, 0.1, 180)
  const orbit = new OrbitControls(camera, canvas)
  orbit.enabled = false
  orbit.enablePan = false
  orbit.maxPolarAngle = Math.PI / 2
  orbit.maxDistance = 55
  const up = new Vector3(0, 1, 0)
  let target: Object3D | undefined
  const sightline = new Raycaster()
  const hidden = new Set<Mesh>()

  function restoreObstacles() {
    for (const mesh of hidden) mesh.visible = true
    hidden.clear()
  }

  function track(subject: Object3D, walking: boolean, reset = false) {
    // Keep the orbit in world space when the subject moves or changes heading.
    if (reset || subject !== target) {
      target = subject
      orbit.minDistance = walking ? 1.6 : 3.4
      // The worker steps out through the left door, facing the same way as the truck.
      if (walking) camera.position.set(-4.2, 3.2, 3.5)
      else camera.position.set(0, 3.5, 8.4)
      camera.position.applyAxisAngle(up, subject.rotation.y)
    } else {
      camera.position.sub(orbit.target)
    }
    orbit.target.copy(subject.position)
    orbit.target.y += walking ? 0.9 : 1.3
    camera.position.add(orbit.target)
    orbit.update()

    // Cut away only solid scenery between the camera and the tracked subject.
    restoreObstacles()
    sightline.ray.origin.copy(camera.position)
    sightline.ray.direction.subVectors(orbit.target, camera.position).normalize()
    sightline.far = orbit.getDistance()
    for (const { object } of sightline.intersectObjects<Mesh>(obstacles, false)) {
      hidden.add(object)
      object.visible = false
    }
  }

  return { camera, orbit, track, restoreObstacles }
}

export const MAX_LENS_ZOOM = 4

export function bindLensZoom(canvas: HTMLCanvasElement, onChange: (zoom: number | null) => void) {
  let lens: PerspectiveCamera | undefined
  let lastSpan = 0

  function setZoom(value: number) {
    if (!lens) return
    lens.zoom = MathUtils.clamp(value, 1, MAX_LENS_ZOOM)
    lens.updateProjectionMatrix()
    onChange(lens.zoom)
  }

  function wheel(event: WheelEvent) {
    if (!lens) return
    event.preventDefault()
    const unit = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? canvas.clientHeight : 1
    const delta = MathUtils.clamp(event.deltaY * unit, -150, 150)
    setZoom(lens.zoom * Math.exp(-delta * 0.002))
  }

  function pinch(event: TouchEvent) {
    const [first, second] = event.targetTouches
    if (!lens || !first || !second || event.targetTouches.length !== 2) {
      lastSpan = 0
      return
    }
    const span = Math.hypot(first.clientX - second.clientX, first.clientY - second.clientY)
    if (event.type === 'touchmove' && lastSpan && span) setZoom(lens.zoom * span / lastSpan)
    lastSpan = span
  }

  canvas.addEventListener('wheel', wheel, { passive: false })
  canvas.addEventListener('touchstart', pinch, { passive: true })
  canvas.addEventListener('touchmove', pinch, { passive: true })

  return {
    select(camera?: PerspectiveCamera) {
      lastSpan = 0
      lens = camera
      onChange(lens?.zoom ?? null)
    },
    setZoom,
    dispose() {
      canvas.removeEventListener('wheel', wheel)
      canvas.removeEventListener('touchstart', pinch)
      canvas.removeEventListener('touchmove', pinch)
    },
  }
}

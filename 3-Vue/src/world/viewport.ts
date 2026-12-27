import { LineSegments, PerspectiveCamera, Vector3, WebGLRenderer } from 'three'
import { OrbitControls } from 'three/addons/controls/OrbitControls.js'
import type { GeofenceEventRequest } from '../contracts'
import { disposeMeshes } from './assets'
import { createFleetScene, type SceneStatus } from './fleetScene'
import { createMine } from './mine'
import { createSimulation, type MotionKey, type SimulationStatus } from './simulation'

export type WorldView = 'overview' | 'follow' | 'cabin' | 'road'

const motionKeys = {
  KeyW: 'forward', ArrowUp: 'forward',
  KeyS: 'back', ArrowDown: 'back',
  KeyA: 'left', ArrowLeft: 'left',
  KeyD: 'right', ArrowRight: 'right',
  Space: 'brake',
} as const satisfies Record<string, MotionKey>

export function mountViewport(
  host: HTMLElement,
  onStatus: (status: SimulationStatus) => void,
  onRelease: () => void,
  onSceneStatus: (status: SceneStatus) => void,
  reportGeofence: (event: GeofenceEventRequest) => Promise<unknown>,
) {
  const renderer = new WebGLRenderer({ antialias: true })
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2))
  const canvas = renderer.domElement
  canvas.setAttribute('aria-label', '矿区三维场景')
  canvas.setAttribute('aria-describedby', 'world-keyboard')
  canvas.tabIndex = 0
  host.append(canvas)

  const mine = createMine()
  const { scene, truck, cabin, road } = mine
  const simulation = createSimulation(mine)
  const fleet = createFleetScene(mine, reportGeofence, onSceneStatus)
  let cruiseSpeed: number | null = null
  const overview = new PerspectiveCamera(46, 1, 0.1, 180)
  overview.position.set(35, 39, 42)
  const controls = new OrbitControls(overview, renderer.domElement)
  controls.target.set(12, 0, 0)
  controls.minDistance = 9
  controls.maxDistance = 93
  controls.maxPolarAngle = Math.PI * 0.48
  controls.enableDamping = true
  controls.update()
  controls.saveState()

  const follow = new PerspectiveCamera(54, 1, 0.1, 180)
  const cameras = { overview, follow, cabin, road }
  let camera = overview
  let lastFrame = 0
  let previousStatus: SimulationStatus | undefined
  const pressed = new Map<string, MotionKey>()
  const held = new Set<MotionKey>()
  const followOffset = new Vector3()
  const followTarget = new Vector3()
  const up = new Vector3(0, 1, 0)

  function reportStatus() {
    const status = simulation.status()
    if (cruiseSpeed !== null) status.speedKmh = cruiseSpeed
    if (
      previousStatus?.mode === status.mode &&
      previousStatus.speedKmh === status.speedKmh &&
      previousStatus.interaction === status.interaction
    ) return
    previousStatus = status
    onStatus(status)
  }

  function updateFollow(blend: number) {
    const subject = simulation.subject
    if (subject === truck) {
      followOffset.set(0, 4.8, 8.4).applyAxisAngle(up, truck.rotation.y)
      followTarget.set(0, 1.2, -2.2).applyAxisAngle(up, truck.rotation.y)
    } else {
      followOffset.set(0, 3.7, 5.7)
      followTarget.set(0, 0.9, -0.45)
    }
    follow.position.lerp(followOffset.add(subject.position), blend)
    follow.lookAt(followTarget.add(subject.position))
  }

  function setView(view: WorldView) {
    camera = cameras[view]
    controls.enabled = view === 'overview'
    if (view === 'follow') updateFollow(1)
  }

  function clearInput() {
    pressed.clear()
    simulation.stop()
    reportStatus()
  }

  function interact() {
    if (simulation.interact()) {
      pressed.clear()
      if (camera === follow) updateFollow(1)
      reportStatus()
    }
  }

  function onKeyDown(event: KeyboardEvent) {
    if (previousStatus?.mode === 'observe' || event.altKey || event.ctrlKey || event.metaKey) return
    if (event.code === 'Escape') {
      event.preventDefault()
      if (!event.repeat) onRelease()
      return
    }
    if (event.code === 'KeyE') {
      event.preventDefault()
      if (!event.repeat) interact()
      return
    }
    const key = motionKeys[event.code as keyof typeof motionKeys]
    if (!key) return
    event.preventDefault()
    if (!event.repeat) pressed.set(event.code, key)
  }

  function onKeyUp(event: KeyboardEvent) {
    pressed.delete(event.code)
  }

  canvas.addEventListener('keydown', onKeyDown)
  canvas.addEventListener('keyup', onKeyUp)
  canvas.addEventListener('blur', clearInput)
  window.addEventListener('blur', clearInput)
  document.addEventListener('visibilitychange', clearInput)

  const resize = new ResizeObserver(() => {
    const { clientWidth: width, clientHeight: height } = host
    if (!width || !height) return
    renderer.setSize(width, height, false)
    for (const view of Object.values(cameras)) {
      view.aspect = width / height
      view.updateProjectionMatrix()
    }
  })
  resize.observe(host)

  reportStatus()
  renderer.setAnimationLoop((now) => {
    const dt = lastFrame ? Math.min((now - lastFrame) / 1000, 0.05) : 0
    lastFrame = now
    held.clear()
    for (const key of pressed.values()) held.add(key)
    const status = simulation.status()
    simulation.step(dt, held, { speedLimitPct: fleet.speedLimitPct, hold: fleet.held })
    cruiseSpeed = fleet.step(dt, now, status.mode !== 'observe' || simulation.seated)
    reportStatus()
    if (controls.enabled) controls.update()
    if (camera === follow) updateFollow(1 - Math.exp(-8 * dt))
    renderer.render(scene, camera)
  })

  return {
    setView,
    setFleet: fleet.setFleet,
    setCruise: fleet.setCruise,
    position: fleet.position,
    markAlert: fleet.markAlert,
    focusAlert(eventId: string) {
      const target = fleet.selectAlert(eventId)
      if (!target) return false
      overview.position.add(target.clone().sub(controls.target))
      controls.target.copy(target)
      setView('overview')
      return true
    },
    setActive(active: boolean) {
      pressed.clear()
      simulation.setActive(active)
      reportStatus()
    },
    focus() {
      canvas.focus({ preventScroll: true })
    },
    interact,
    resetOverview() {
      controls.reset()
    },
    dispose() {
      resize.disconnect()
      renderer.setAnimationLoop(null)
      canvas.removeEventListener('keydown', onKeyDown)
      canvas.removeEventListener('keyup', onKeyUp)
      canvas.removeEventListener('blur', clearInput)
      window.removeEventListener('blur', clearInput)
      document.removeEventListener('visibilitychange', clearInput)
      controls.dispose()
      fleet.dispose()
      for (const label of mine.labels) label.dispose()
      for (const rig of [mine.demo, mine.secondary]) {
        rig.dispose()
        rig.truck.removeFromParent()
      }
      disposeMeshes(scene)
      scene.traverse((object) => {
        if (!(object instanceof LineSegments)) return
        object.geometry.dispose()
        const materials = Array.isArray(object.material) ? object.material : [object.material]
        for (const material of materials) material.dispose()
      })
      renderer.dispose()
      canvas.remove()
    },
  }
}

import { PCFSoftShadowMap, LineSegments, PerspectiveCamera, WebGLRenderer } from 'three'
import { OrbitControls } from 'three/addons/controls/OrbitControls.js'
import type { GeofenceEventRequest, Truck, TruckId } from '../contracts'
import { disposeMeshes } from './assets'
import { bindLensZoom, createTrackingCamera } from './cameras'
import { createMineDriving, type DrivingView, type MineConnection } from './driving'
import { createFleetScene, type SceneStatus } from './fleetScene'
import type { LiveWheelMotion } from './liveDrive'
import { bindMap, type MapItem } from './mapInteraction'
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
  onDriving: (view: DrivingView) => void,
  reportGeofence: (event: GeofenceEventRequest) => Promise<unknown>,
  labels: Map<MapItem, HTMLElement>,
  inspect: (item: MapItem | null) => void,
  onLensZoom: (zoom: number | null) => void,
) {
  const renderer = new WebGLRenderer({ antialias: true })
  renderer.shadowMap.enabled = true
  renderer.shadowMap.type = PCFSoftShadowMap
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2))
  const canvas = renderer.domElement
  canvas.setAttribute('aria-label', '矿区三维场景')
  canvas.setAttribute('aria-describedby', 'world-keyboard')
  canvas.tabIndex = 0
  host.append(canvas)

  const mine = createMine()
  const { scene } = mine
  const driving = createMineDriving()
  let selected: TruckId = 'DEMO-01'
  let rig = mine.demo
  let simulation = createSimulation(mine)
  let lastDriving = ''
  const fleet = createFleetScene(mine, reportGeofence, onSceneStatus)
  let cruiseSpeed: number | null = null
  const overview = new PerspectiveCamera(46, 1, 0.1, 180)
  overview.position.set(32, 40, 41)
  const controls = new OrbitControls(overview, renderer.domElement)
  controls.target.set(11, 0, -1)
  controls.minDistance = 9
  controls.maxDistance = 93
  controls.maxPolarAngle = Math.PI * 0.48
  controls.enableDamping = true
  controls.update()
  controls.saveState()

  const map = bindMap(canvas, mine, overview, labels, inspect)
  const follow = createTrackingCamera(canvas, mine.obstacles)
  const lens = bindLensZoom(canvas, onLensZoom)
  let currentView: WorldView = 'overview'
  let camera = overview
  let lastFrame = 0
  let previousStatus: SimulationStatus | undefined
  const pressed = new Map<string, MotionKey>()
  const held = new Set<MotionKey>()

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

  function updateFollow(reset = false) {
    const walking = simulation.status().mode === 'walk'
    follow.track(walking ? mine.worker : rig.truck, walking, reset)
  }

  function setView(view: WorldView) {
    currentView = view
    camera = view === 'overview' ? overview : view === 'follow' ? follow.camera : rig[view]
    controls.enabled = view === 'overview'
    follow.orbit.enabled = view === 'follow'
    map.enable(controls.enabled)
    lens.select(view === 'cabin' || view === 'road' ? camera : undefined)
    if (follow.orbit.enabled) updateFollow()
    else follow.restoreObstacles()
  }

  function clearInput() {
    pressed.clear()
    simulation.stop()
    reportStatus()
  }

  function publishDriving(now = performance.now()) {
    const next = driving.inspect(now)
    if (next[selected].source !== 'manual' && simulation.status().mode !== 'observe') {
      pressed.clear()
      simulation.endDriving()
      cruiseSpeed = null
      reportStatus()
    }
    const key = JSON.stringify(next)
    if (key === lastDriving) return
    lastDriving = key
    onDriving(next)
  }

  function releaseOnFocusLoss() {
    clearInput()
    driving.release(selected, 'focus')
    publishDriving()
  }

  function onCanvasBlur(event: FocusEvent) {
    if (event.relatedTarget instanceof HTMLElement && event.relatedTarget.closest('[data-drive-ui]')) {
      clearInput()
      return
    }
    releaseOnFocusLoss()
  }

  function onVisibility() {
    if (document.hidden) releaseOnFocusLoss()
  }

  function interact() {
    if (simulation.interact()) {
      pressed.clear()
      reportStatus()
    }
  }

  function onKeyDown(event: KeyboardEvent) {
    publishDriving()
    if (driving.source(selected) !== 'manual' || event.altKey || event.ctrlKey || event.metaKey) return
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
  canvas.addEventListener('blur', onCanvasBlur)
  window.addEventListener('blur', releaseOnFocusLoss)
  document.addEventListener('visibilitychange', onVisibility)

  const resize = new ResizeObserver(() => {
    const { clientWidth: width, clientHeight: height } = host
    if (!width || !height) return
    renderer.setSize(width, height, false)
    for (const view of [overview, follow.camera, mine.demo.cabin, mine.demo.road, mine.secondary.cabin, mine.secondary.road]) {
      view.aspect = width / height
      if (view === overview) view.fov = Math.min(78, 46 / Math.min(1, view.aspect))
      view.updateProjectionMatrix()
    }
  })
  resize.observe(host)

  reportStatus()
  renderer.setAnimationLoop((now) => {
    const dt = lastFrame ? Math.min((now - lastFrame) / 1000, 0.05) : 0
    lastFrame = now
    publishDriving(now)
    held.clear()
    for (const key of pressed.values()) held.add(key)
    if (driving.source(selected) === 'manual') {
      simulation.step(dt, held, { speedLimitPct: fleet.speedLimitPct(selected) })
    }
    cruiseSpeed = fleet.step(dt, now, driving.source, selected)
    mine.demo.driver.visible = driving.source('DEMO-01') === 'automatic' || selected === 'DEMO-01' && simulation.seated
    mine.secondary.driver.visible = driving.source('SIM-02') === 'automatic' || selected === 'SIM-02' && simulation.seated
    reportStatus()
    if (controls.enabled) {
      controls.update()
      overview.updateMatrixWorld()
      map.update()
    }
    if (follow.orbit.enabled) updateFollow()
    renderer.render(scene, camera)
  })

  return {
    setView,
    highlight: map.highlight,
    center(id: MapItem) {
      const position = map.position(id)
      if (!position) return
      overview.position.sub(controls.target).setLength(26).add(position)
      controls.target.copy(position)
      controls.update()
    },
    zoom(factor: number) {
      if (currentView === 'cabin' || currentView === 'road') {
        lens.setZoom(camera.zoom * factor)
        return
      }
      const orbit = controls.enabled ? controls : follow.orbit
      camera.position.sub(orbit.target).divideScalar(factor).add(orbit.target)
      orbit.update()
    },
    setFleet(trucks: Truck[], connection: MineConnection) {
      driving.setFleet(connection, trucks)
      fleet.setFleet(trucks, connection)
      publishDriving()
    },
    setLiveMotion(motion: (LiveWheelMotion & { armed: boolean; safetyHold: boolean }) | null) {
      fleet.setLiveMotion(motion)
    },
    selectTruck(id: TruckId) {
      if (id === selected) return
      driving.release(selected, 'released')
      publishDriving()
      selected = id
      rig = id === 'DEMO-01' ? mine.demo : mine.secondary
      simulation = createSimulation({ ...mine, truck: rig.truck, driver: rig.driver })
      cruiseSpeed = null
      setView(currentView)
      reportStatus()
    },
    takeControl() {
      if (!driving.take(selected, performance.now())) return false
      pressed.clear()
      cruiseSpeed = null
      simulation.beginDriving()
      publishDriving()
      reportStatus()
      return true
    },
    releaseControl() {
      driving.release(selected, 'released')
      publishDriving()
    },
    resumeAutomatic() {
      driving.resume(selected)
      publishDriving()
    },
    pauseAutomatic() {
      driving.pause(selected, 'operator')
      publishDriving()
    },
    leave() {
      driving.leave()
      clearInput()
      publishDriving()
    },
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
    focus() {
      canvas.focus({ preventScroll: true })
    },
    interact,
    resetView() {
      if (controls.enabled) controls.reset()
      else if (follow.orbit.enabled) updateFollow(true)
      else lens.setZoom(1)
    },
    dispose() {
      resize.disconnect()
      renderer.setAnimationLoop(null)
      canvas.removeEventListener('keydown', onKeyDown)
      canvas.removeEventListener('keyup', onKeyUp)
      canvas.removeEventListener('blur', onCanvasBlur)
      window.removeEventListener('blur', releaseOnFocusLoss)
      document.removeEventListener('visibilitychange', onVisibility)
      controls.dispose()
      follow.orbit.dispose()
      lens.dispose()
      fleet.dispose()
      map.dispose()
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

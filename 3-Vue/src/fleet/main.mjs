import * as T from 'three'
import { mountTwin } from './bridge'
import { TRUCK_IDS } from '../contracts'
import { OrbitControls } from 'three/addons/controls/OrbitControls.js'
import { RoomEnvironment } from 'three/addons/environments/RoomEnvironment.js'
import { loadTruck } from './blender.mjs'
import { V, pi, group, mesh, b, rod, mat, batch, rng } from './geometry.mjs'
import { landscape, route, station } from './mine.mjs'

const standalone = new URLSearchParams(location.search).get('demo') === '1'
const $ = (s) => document.querySelector(s),
  el = (id) => $('#' + id),
  txt = (id, v) => {
    if (el(id).textContent !== String(v)) el(id).textContent = v
  }
document.body.classList.toggle('twin', !standalone)
el('toggleSource').href = standalone ? './fleet.html' : './fleet.html?demo=1'
txt('toggleSource', standalone ? '连接孪生' : '独立演示')
if (!standalone) {
  const buttons = $('.fleet').children
  buttons[2].remove()
  TRUCK_IDS.forEach((id, i) => (buttons[i].lastChild.textContent = id))
}
const twin = standalone ? null : mountTwin($('.online'))
const icons = {
  power: 'M12 2v10 M6.3 5a9 9 0 1 0 11.4 0',
  light: 'M8 5a7 7 0 0 0 0 14h2V5H8 M14 6h7 M14 10h8 M14 14h8 M14 18h7',
  door: 'M4 20V10l7-7h9v17H4 M6 10h11V6h-5 M14 14h3',
  tip: 'M2 5l13 6 6-4-1 7h-5L2 8z M3 18h18 M5 16v4 M18 16v4 M9 15l3-3',
  rock: 'M2 16l4-9 7-4 6 4 3 10-9 4z M6 7l7 5 6-5 M13 12v9',
  plus: 'M4 12h16 M12 4v16',
  minus: 'M4 12h16',
  brake: 'M5 4a11 11 0 0 0 0 16 M19 4a11 11 0 0 1 0 16 M12 5a7 7 0 1 0 .01 0 M10 15V9h2.5a2 2 0 0 1 0 4H10',
  dial: 'M3 19a10 10 0 1 1 18 0H3z M12 15l4-6 M6 13h1 M12 6v1 M18 13h-1',
  sliders: 'M3 6h4m4 0h10 M3 12h10m4 0h4 M3 18h4m4 0h10 M7 4h4v4H7z M13 10h4v4h-4z M7 16h4v4H7z',
  expand: 'M3 9V3h6 M15 3h6v6 M21 15v6h-6 M9 21H3v-6',
  map: 'M3 5l6-2 6 2 6-2v16l-6 2-6-2-6 2z M9 3v16 M15 5v16',
  back: 'M19 12H4 M11 5l-7 7 7 7',
  rotate: 'M20 5v6h-6 M20 11a8 8 0 1 0-1 6',
}
let icon = (k) => '<svg viewBox="0 0 24 24"><path d="' + icons[k] + '"/></svg>'
document
  .querySelectorAll('[data-icon]')
  .forEach((o) => o.insertAdjacentHTML('afterbegin', icon(o.dataset.icon)))
const pos = (v, r) => [
  100 + r * Math.sin((((v / 60) * 246 - 123) * pi) / 180),
  100 - r * Math.cos((((v / 60) * 246 - 123) * pi) / 180),
]
let s =
  '<path d="M' +
  pos(0, 95) +
  'A95 95 0 1 1 ' +
  pos(60, 95) +
  '" stroke="#324758" stroke-width="5"/><path id="arc" stroke="#ffbb27" stroke-width="5"/>'
for (let i = 0; i <= 60; i++) {
  let [x, y] = pos(i, 67)
  s +=
    '<path stroke="' +
    (i >= 51 ? '#ff8b55' : i % 5 ? '#607786' : '#d7e2eb') +
    '" d="M' +
    pos(i, 87) +
    'L' +
    pos(i, i % 5 ? 84 : 78) +
    '"/>'
  if (i % 10 === 0)
    s +=
      '<text x="' +
      x +
      '" y="' +
      (y + 4) +
      '" text-anchor="middle" fill="#adbfcc" font-size="12" font-family="Arial">' +
      i +
      '</text>'
}
el('dial').innerHTML = s
let renderer
try {
  renderer = new T.WebGLRenderer({
    antialias: true,
    powerPreference: 'high-performance',
    preserveDrawingBuffer: false,
  })
} catch (e) {
  txt('loading', '请使用支持 WebGL 2 的浏览器并启用硬件加速')
  throw e
}
el('stage').append(renderer.domElement)
renderer.shadowMap.enabled = true
renderer.shadowMap.type = T.PCFSoftShadowMap
renderer.toneMapping = T.ACESFilmicToneMapping
renderer.toneMappingExposure = 1.05
const scene = new T.Scene(),
  camera = new T.PerspectiveCamera(33, 1, 1.65, 1100),
  orbit = new OrbitControls(camera, renderer.domElement)
orbit.enablePan = false
orbit.enableDamping = true
orbit.dampingFactor = 0.085
orbit.maxPolarAngle = pi * 0.498
let pm = new T.PMREMGenerator(renderer),
  rm = new RoomEnvironment()
scene.environment = pm.fromScene(rm, 0.04).texture
pm.dispose()
rm.dispose()
let sun = new T.DirectionalLight(0xffefd7, 3.35),
  rim = new T.DirectionalLight(0xc8e7ff, 3.45),
  fill = new T.HemisphereLight(0xc9e5ff, 0xd7b799, 1.15)
sun.position.set(-11, 18, 8)
rim.position.set(6, 7, -9)
scene.add(sun, rim, fill, sun.target)
sun.castShadow = true
sun.shadow.mapSize.set(1536, 1536)
sun.shadow.normalBias = 0.018
sun.shadow.bias = -0.00015
const studio = group(scene, 'Showroom'),
  mine = landscape()
scene.add(mine)
const sky = new T.Mesh(
  new T.SphereGeometry(640, 48, 32),
  new T.ShaderMaterial({
    side: T.BackSide,
    depthWrite: false,
    uniforms: { day: { value: 0 } },
    vertexShader:
      'varying vec3 v; void main(){v=position;gl_Position=projectionMatrix*modelViewMatrix*vec4(position,1.);}',
    fragmentShader: `varying vec3 v;uniform float day;
void main(){
vec3 n=normalize(v);float h=max(0.,n.y);
vec3 sun=normalize(vec3(-.6,.38,-.6));
vec3 color=mix(mix(vec3(.009,.021,.042),vec3(.001,.005,.012),smoothstep(.0,.44,h)),mix(vec3(.98,.87,.71),vec3(.04,.31,.73),smoothstep(.0,.65,h)),day);
color+=pow(max(0.,dot(n,sun)),33.)*vec3(.86,.64,.41)*day;
gl_FragColor=vec4(color,1.);
#include <tonemapping_fragment>
#include <colorspace_fragment>
}`,
  }),
)
scene.add(sky)

const floor = mat(0x0b1625, 0.12, 0.87),
  deck = mat(0x243341, 0.26, 0.56),
  line = mat(0x758993, 0.37, 0.45),
  gold = mat(0xf8b116, 0.32, 0.37, 0xf39003),
  cool = mat(0x9abdc9, 0.3, 0.47, 0x537989)
let ground = mesh(studio, new T.CircleGeometry(140, 110), floor, 0, -0.173, 0)
ground.rotation.x = -pi / 2
ground.castShadow = false
rod(studio, floor, [0, -0.17, 0], [0, -0.041, 0], 8.74, 160)
rod(studio, deck, [0, -0.048, 0], [0, 0.002, 0], 8.54, 160)
function ring(r, w, m, angle = 0, len = 2 * pi) {
  let o = mesh(studio, new T.RingGeometry(r, r + w, 180, 1, angle, len), m, 0, r < 8.55 ? 0.009 : -0.036, 0)
  o.rotation.x = -pi / 2
  o.castShadow = false
}
ring(8.06, 0.023, line)
ring(8.449, 0.067, cool)
ring(8.647, 0.035, gold)
ring(7.5, 0.018, line)
for (let i = 0; i < 4; i++) ring(8.026, 0.092, gold, (i * pi) / 2 - 0.229, 0.458)
for (let i = 0; i < 160; i++) {
  let a = (i * pi) / 80,
    o = b(
      studio,
      i % 10 ? line : gold,
      8.255 * Math.sin(a),
      0.008,
      8.255 * Math.cos(a),
      i % 10 ? 0.021 : 0.045,
      0.009,
      i % 10 ? 0.089 : 0.218,
    )
  o.rotation.y = a
  o.castShadow = false
}

function shadow() {
  let c = document.createElement('canvas')
  c.width = c.height = 128
  let ctx = c.getContext('2d')
  let g = ctx.createRadialGradient(64, 64, 0, 64, 64, 64)
  g.addColorStop(0, 'rgba(0,0,0,.98)')
  g.addColorStop(0.59, 'rgba(0,0,0,.72)')
  g.addColorStop(1, 'rgba(0,0,0,0)')
  ctx.fillStyle = g
  ctx.fillRect(0, 0, 128, 128)
  return new T.MeshBasicMaterial({ map: new T.CanvasTexture(c), transparent: true, depthWrite: false })
}
let ao = shadow()
const colors = [0xffac0a, 0x0799b6, 0xda4926].slice(0, standalone ? 3 : 2),
  trucks = await Promise.all(colors.map((color, i) => loadTruck(i + 1, color))),
  fleet = trucks.map((t, i) => {
    scene.add(t.root)
    for (let [x, z, w, d] of [
      [0, 0, 16.5, 8.66],
      [-3.12, 2.25, 3, 2.64],
      [-3.12, -2.25, 3, 2.64],
      [3.17, 1.86, 3.9, 3.63],
      [3.17, -1.86, 3.9, 3.63],
    ]) {
      let sh = mesh(t.root, new T.PlaneGeometry(w, d), ao, x, 0.014, z)
      sh.rotation.x = -pi / 2
      sh.castShadow = sh.receiveShadow = false
    }
    let rain = new T.InstancedMesh(new T.DodecahedronGeometry(1, 0), mat(0x766050), 72)
    rain.castShadow = true
    rain.frustumCulled = false
    rain.visible = false
    t.root.add(rain)
    let lamps = [1, -1].map((s) => {
      let l = new T.SpotLight(0xfff5dc, 0, 28, 0.39, 0.51, 1.5)
      l.position.set(-6.15, 2.655, 2.12 * s)
      l.target.position.set(-15, 0, 2.43 * s)
      t.root.add(l, l.target)
      return l
    })
    let tag = document.createElement('button')
    tag.className = 'tag'
    tag.style.setProperty('--key', ['#ffc130', '#57eaff', '#ff8064'][i])
    tag.onclick = () => choose(i)
    el('tags').append(tag)
    return {
      ...t,
      rain,
      spill: 5,
      lamps,
      tag,
      id: standalone ? 'MK-0' + (i + 1) : TRUCK_IDS[i],
      index: i,
      speed: [0, 19, 24][i],
      goal: [0, 19, 24][i],
      distance: [0, 132, 285][i],
      mileage: 0,
      engine: i > 0,
      lights: false,
      door: false,
      tip: false,
      payload: i !== 1,
      amount: i === 1 ? 0 : 1,
      open: 0,
      angle: 0,
      msg: '车辆就绪',
      time: clock(),
    }
  })
function clock() {
  return new Date().toTimeString().slice(0, 8)
}
let active = 0,
  mode = false,
  view = 0,
  g = fleet[0],
  spin = false,
  moving = false,
  toast,
  baseDistance
const focus = V(),
  eye = V(),
  oldPoint = V()
function resize() {
  let W = innerWidth,
    H = innerHeight
  renderer.setPixelRatio(Math.min(1.6, devicePixelRatio))
  renderer.setSize(W, H)
  camera.aspect = W / H
  camera.updateProjectionMatrix()
  let r =
    W <= 610
      ? 0.93
      : W <= 820
        ? 0.78
        : Math.min(0.639, 1 - ((parseFloat(getComputedStyle($('.right')).width) + 26) * 2) / W)
  baseDistance = 1.74 * Math.max(15.34 / ((r * W) / H), 9.2 / (W <= 610 ? 0.58 : H <= 570 ? 0.55 : 0.66))
  if (!mode) align(true)
}
function align(snap = false) {
  let point = g.root.position.clone(),
    offset = V(-0.73, 0.304, 0.84).normalize(),
    dist = baseDistance
  let narrow = innerWidth <= 610,
    compact = innerWidth <= 820 || innerHeight <= 570
  point.y = 3.155
  if (!mode) {
    if (view === 1) offset = V(-1, 0.132, 0.001).normalize()
    if (view === 2) offset = V(0, 0.14, 1).normalize()
    if (view === 3) offset = V(-0.013, 0.999, 0.01).normalize()
    if (view === 1) dist *= 0.839
    if (compact) point.y -= narrow ? 1.52 : 1.04
    if (g.tip) {
      point.y += 3.26
      dist *= 1.37
    }
    orbit.minDistance = 10.4
    orbit.maxDistance = 68
  } else {
    orbit.minDistance = 12
    orbit.maxDistance = 680
    if (view === 0) {
      point.set(innerWidth > 820 ? 21 : 0, 0, 0)
      offset = V(-0.074, 1.34, 1).normalize()
      dist = Math.max(246, (innerWidth > 820 ? 334 : 235) / camera.aspect)
    }
    if (view === 1) {
      point.y = 3.25
      offset = V(0.77, 0.42, 0.78).normalize().applyQuaternion(g.root.quaternion)
      dist = Math.max(26.5, 21 / camera.aspect)
    }
    if (view === 2) {
      point.set(-46, 5.4, 23)
      offset = V(0.49, 0.43, 1).normalize()
      dist = 56
    }
    if (view === 3) {
      point.set(16, 9, 0)
      offset = V(0.5, 0.53, 1).normalize()
      dist = 79
    }
  }
  focus.copy(point)
  eye.copy(point).addScaledVector(offset, dist)
  moving = !snap
  if (snap) {
    orbit.target.copy(focus)
    camera.position.copy(eye)
    orbit.update()
  }
  oldPoint.copy(g.root.position)
}
orbit.addEventListener('start', () => {
  moving = false
  spin = false
  spinStyle()
})
function spinStyle() {
  let o = el('spin')
  if (o) o.classList.toggle('active', spin)
}
function setView(i, snap = false) {
  view = i
  spin = false
  $('.views').innerHTML =
    (mode ? ['矿区全景', '跟车', '装载区', '破碎站'] : ['主视角', '正面', '侧面', '俯视'])
      .map((v, j) => '<button class="' + (j === i ? 'active' : '') + '">' + v + '</button>')
      .join('') +
    '<button id="spin" aria-label="自动环绕" title="自动环绕">' +
    icon('rotate') +
    '</button>'
  Array.from($('.views').children)
    .slice(0, 4)
    .forEach((o, j) => (o.onclick = () => setView(j)))
  el('spin').onclick = () => {
    spin = !spin
    spinStyle()
  }
  align(snap)
}
function switchMode() {
  mine.visible = mode
  studio.visible = !mode
  sky.material.uniforms.day.value = +mode
  scene.environmentIntensity = mode ? 0.47 : 0.59
  rim.intensity = mode ? 0.45 : 2.22
  sun.intensity = mode ? 2.45 : 3.5
  fill.intensity = mode ? 0.93 : 0.83
  scene.fog = mode ? new T.FogExp2(0xf3ddc0, 0.00148) : new T.Fog(0x0a1828, 30, 68)
  document.body.classList.toggle('mine', mode)
  el('mode').innerHTML = mode ? icon('back') + '返回座舱' : icon('map') + '矿区调度'
  let R = mode ? 117 : 11
  Object.assign(sun.shadow.camera, {
    left: -R,
    right: R,
    top: R,
    bottom: -R,
    near: 0.5,
    far: mode ? 510 : 75,
  })
  sun.shadow.camera.updateProjectionMatrix()
  sun.shadow.normalBias = mode ? 0.086 : 0.015
  sun.position.set(-11, 18, 8).multiplyScalar(mode ? 11 : 1)
  arrange()
  setView(0, true)
}
function arrange() {
  fleet.forEach((v, i) => {
    v.root.visible = mode || active === i
    if (mode) station(v.root, v.distance)
    else {
      v.root.position.set(0, 0, 0)
      v.root.rotation.y = 0
    }
  })
}
function choose(i) {
  active = i
  g = fleet[i]
  twin?.select(i)
  Array.from($('.fleet').children).forEach((o, j) => o.classList.toggle('active', i === j))
  arrange()
  setView(mode ? 1 : 0, !mode)
  refresh()
}
Array.from($('.fleet').children).forEach((o, j) => (o.onclick = () => choose(j)))
el('mode').onclick = () => {
  mode = !mode
  switchMode()
}
el('clean').onclick = () => document.body.classList.toggle('clean')
addEventListener('keydown', (e) => {
  if (e.key.toLowerCase() === 'h') el('clean').click()
  if (e.key === 'Escape') document.body.classList.remove('clean')
})
renderer.domElement.ondblclick = () => setView(mode ? view : 0)
function note(v, msg, popup = false) {
  v.time = clock()
  v.msg = msg
  if (popup && v === g) {
    clearTimeout(toast)
    txt('notice', msg)
    el('notice').style.opacity = 1
    toast = setTimeout(() => (el('notice').style.opacity = 0), 2100)
  }
}
function click(id) {
  if (twin) return
  let v = g,
    drive = v.speed > 0.01 || v.goal > 0,
    fail = (m) => note(v, m, true)
  if (['door', 'tip', 'payload'].includes(id) && drive) return fail('请先驻车制动')
  if (id === 'payload' && (v.angle > 0.01 || v.tip)) return fail('请先放平货斗')
  if (id === 'engine' && v.engine && (v.angle > 0.01 || v.tip)) return fail('请先放平货斗')
  if (id === 'faster') {
    if (v.door || v.open > 0.01) return fail('请先关闭驾驶室门')
    if (v.tip || v.angle > 0.01) return fail('请先放平货斗')
    v.engine = true
    v.goal = Math.min(60, v.goal + 5)
    note(v, '目标 ' + v.goal + ' km/h')
  } else if (id === 'slower') {
    v.goal = Math.max(0, v.goal - 5)
    note(v, '目标 ' + v.goal + ' km/h')
  } else if (id === 'stop') {
    v.goal = 0
    note(v, '驻车制动', true)
  } else {
    v[id] = !v[id]
    if (id === 'tip') {
      if (v.tip) v.engine = true
      if (!mode) align()
    }
    if (!v.engine) v.goal = 0
    let msg = {
      engine: ['发动机关闭', '发动机启动'],
      tip: ['货斗下降', '货斗举升'],
      door: ['车门关闭', '车门开启'],
      lights: ['前照灯关闭', '前照灯开启'],
      payload: ['矿石已移除', '矿石已装载'],
    }
    note(v, msg[id][+v[id]])
  }
  refresh()
}
let switches = ['engine', 'lights', 'door', 'tip', 'payload']
for (let id of [...switches, 'slower', 'faster', 'stop']) el(id).onclick = () => click(id)
function refresh() {
  if (twin) {
    txt('series', g.id)
    el('caption').style.opacity = g.tip || g.angle > 0.07 || orbit.getDistance() < baseDistance * 0.78 ? 0 : 1
    $('time').textContent = clock()
    return
  }
  for (let id of switches) {
    el(id).classList.toggle('on', g[id])
    el(id).setAttribute('aria-pressed', String(g[id]))
  }
  for (let id of ['id', 'ctrl', 'series']) txt(id, g.id)
  el('caption').style.opacity = g.tip || g.angle > 0.07 || orbit.getDistance() < baseDistance * 0.78 ? 0 : 1
  txt('gear', g.speed > 0.01 ? 'D　行驶' : g.engine ? 'P　怠速' : 'P　驻车')
  txt('angle', Math.round((g.angle * 180) / pi) + '°')
  txt('load', Math.round(g.amount * 48))
  el('mass').style.width = g.amount * 80 + '%'
  txt('speed', Math.round(g.speed))
  txt('km', (g.mileage * 0.001).toFixed(2))
  el('arc').setAttribute(
    'd',
    'M' + pos(0, 95) + 'A95 95 0 ' + (g.speed > 43.9025 ? 1 : 0) + ' 1 ' + pos(Math.max(0.45, g.speed), 95),
  )
  if (el('log').textContent !== g.time + g.msg) el('log').innerHTML = '<span>' + g.time + '</span>' + g.msg
  $('time').textContent = clock()
}
const pebble = new T.Object3D()
function discharge(v, dt) {
  v.spill += dt
  v.rain.visible = v.spill < 2.8
  if (!v.rain.visible) return
  let random = rng(404)
  for (let j = 0; j < v.rain.count; j++) {
    let t = v.spill - random() * 0.98,
      z = (random() - 0.5) * 4.15,
      k = 0.152 + random() * 0.283
    let angle = Math.max(0.598, v.angle - Math.max(0, t) * 0.27)
    let pt = V(2.27, 1.45, z)
      .applyAxisAngle(V(0, 0, 1), -angle)
      .add(v.bed.position)
    let impact = (Math.sqrt(4 + 19.62 * (pt.y - k)) - 2) / 9.81
    let air = Math.max(0, t - impact)
    pebble.position.set(
      pt.x + (1.85 + random()) * Math.min(t, impact) + air * 0.356,
      Math.max(k, pt.y - 2 * t - 4.905 * t * t) + Math.max(0, air * 1.52 - 4.905 * air * air),
      z * (1 + 0.18 * t),
    )
    pebble.scale.setScalar(t < 0 ? 0 : k * Math.min(1, Math.max(0, (2.7 - v.spill) * 1.95)))
    pebble.rotation.set(t * 4, 7 * t, random() * pi)
    pebble.updateMatrix()
    v.rain.setMatrixAt(j, pebble.matrix)
  }
  v.rain.instanceMatrix.needsUpdate = true
}
function toward(x, y, d) {
  return Math.abs(y - x) <= d ? y : x + Math.sign(y - x) * d
}
function tickTwin(v, dt, time) {
  const r = twin.sample(v.index)
  const t = r?.ready ? r.truck.telemetry : null
  const before = v.tip
  if (r?.ready && v.wasLive !== r.live) {
    v.wasLive = r.live
    v.angle = 0
    v.pose(0, 0)
    v.payload = false
    v.amount = 0
    v.spill = 5
    v.cargo.visible = false
    v.distance = v.index === 0 ? 0 : 132
    if (mode) station(v.root, v.distance)
  }
  v.tip = r?.ready && !r.hold ? r.dump : v.angle > 0.04
  if (v === g && before !== v.tip && !mode) align()
  const disabled = !t || r.hold
  v.speed = disabled ? 0 : r.output
  // This route is for simulated vehicles only. Live devices have no GPS in this contract.
  const dx = v.speed * 0.05 * dt
  if (mode && !disabled && !r.live) {
    v.distance = (v.distance + dx + route.getLength()) % route.getLength()
    station(v.root, v.distance)
  }
  v.wheels.forEach((w) => (w.rotation.z += dx / 1.49))
  if (!disabled) {
    v.angle = toward(v.angle, v.tip ? 0.85 : 0, 0.42 * dt)
    if (r.load || r.truck.task?.status === 'HAULING') v.payload = true
    if (r.truck.task?.status === 'COMPLETED') v.payload = false
    if (v.tip && v.angle > 0.56 && v.payload) {
      v.payload = false
      v.spill = 0
    }
    discharge(v, dt)
    v.amount = toward(v.amount, v.payload ? 1 : 0, dt * 1.25)
    v.cargo.visible = v.amount > 0.01
    v.cargo.scale.y = v.amount
    v.cargo.position.y = -3.23 + 3.51 * (1 - v.amount)
    v.pose(v.angle, 0)
  } else v.rain.visible = false
  v.light.emissive.setHex(r?.lights ? 0xfff6df : 0)
  v.light.emissiveIntensity = 5
  v.lamps.forEach((l) => {
    l.intensity = r?.lights ? 730 : 0
  })
  v.strip.emissive.setHex(t?.AmbientOn ? 0x844cff : 0)
  v.strip.emissiveIntensity = 2
  v.beacon.emissiveIntensity = r?.hold ? 3 + Math.sin(time * 8) * 2.8 : 0.2
}
if (twin)
  for (const v of fleet) {
    v.payload = false
    v.amount = 0
    v.cargo.visible = false
    v.goal = 0
    v.speed = 0
  }
function tick(v, dt, time) {
  if (twin) {
    tickTwin(v, dt, time)
    return
  }
  if (!mode && v !== g) return
  let limit = v.goal
  if (mode)
    for (let other of fleet) {
      if (other === v) continue
      let dist = (other.distance - v.distance + route.getLength()) % route.getLength()
      if (dist < 45) limit = Math.min(limit, Math.max(0, (dist - 18) * 1.59))
    }
  v.speed = toward(v.speed, limit, dt * (v.goal === 0 ? 22 : limit < v.speed ? 15 : 6))
  let dx = (v.speed / 3.6) * dt
  v.mileage += dx
  if (mode) {
    v.distance = (v.distance + dx) % route.getLength()
    station(v.root, v.distance)
  }
  v.wheels.forEach((w) => (w.rotation.z += dx / 1.49))
  v.angle = toward(v.angle, v.tip ? 0.85 : 0, 0.314 * dt)
  v.open = toward(v.open, v.door ? 1.18 : 0, 1.62 * dt)
  v.pose(v.angle, v.open)
  if (v.payload && v.angle > 0.598) {
    v.payload = false
    v.spill = 0
    note(v, '正在卸料')
  }
  discharge(v, dt)
  if (v.amount > 0 && !v.payload && v.spill < 2 && v.amount <= dt * 1.25) note(v, '已完成卸料')
  v.amount = toward(v.amount, v.payload ? 1 : 0, dt * 1.25)
  v.cargo.visible = v.amount > 0.01
  v.cargo.scale.set(1, v.amount, 1)
  v.cargo.position.y = -3.23 + 3.51 * (1 - v.amount)
  v.cargo.position.x = -4.31 + (v.angle > 0.51 ? (1 - v.amount) * 1.84 : 0)
  v.light.emissive.setHex(v.lights ? 0xfff6df : 0x080c10)
  v.light.emissiveIntensity = v.lights ? 6 : 1
  v.lamps.forEach((l) => {
    l.intensity = v.lights ? 730 : 0
  })
  v.beacon.emissiveIntensity = v.engine ? 1.2 + Math.sin(time * 7) * 1.14 : 0.25
}
function tags() {
  fleet.forEach((v, i) => {
    if (!mode) {
      v.tag.style.display = 'none'
      return
    }
    let p = v.root.position.clone()
    p.y += v.angle > 0.2 ? 12 : 7.8
    p.project(camera)
    v.tag.style.display =
      Math.abs(p.x) < 0.95 && p.y < 0.85 && p.y > -0.84 && p.z < 1 && p.z > 0 ? 'flex' : 'none'
    v.tag.style.left = (p.x + 1) * 50 + '%'
    v.tag.style.top = 'calc(' + (1 - p.y) * 50 + '% - 19px)'
    let str =
      '<span>' +
      v.id +
      '</span>' +
      Math.round(v.speed) +
      ' km/h' +
      (i === active ? '　' + Math.round(48 * v.amount) + ' t' : '')
    if (twin) {
      const r = twin.sample(i)
      str =
        '<span>' +
        v.id +
        '</span>' +
        (r?.ready ? (r.hold ? '安全联锁' : '油门 ' + r.truck.telemetry.SpeedPct + '%') : '等待数据')
    }
    if (v.tag.innerHTML !== str) v.tag.innerHTML = str
  })
}
let prev = 0,
  last = 0
function animate(t) {
  let dt = Math.min(0.39, (t - prev) * 0.001)
  prev = t
  fleet.forEach((v) => tick(v, dt, t * 0.001))
  if (mode && view === 1) {
    let delta = g.root.position.clone().sub(oldPoint)
    camera.position.add(delta)
    orbit.target.add(delta)
    eye.add(delta)
    focus.add(delta)
    oldPoint.copy(g.root.position)
  }
  if (moving) {
    let a = 1 - Math.exp(-5.4 * dt)
    orbit.target.lerp(focus, a)
    camera.position.lerp(eye, a)
    if (camera.position.distanceTo(eye) < 0.035) moving = false
  }
  orbit.autoRotate = spin && !moving
  orbit.autoRotateSpeed = 1.43
  orbit.update(dt)
  if (t - last > 75) {
    refresh()
    last = t
  }
  if (!mode) {
    scene.fog.near = orbit.getDistance() + 6
    scene.fog.far = orbit.getDistance() + 45
  }
  renderer.render(scene, camera)
  tags()
  requestAnimationFrame(animate)
}
resize()
switchMode()
refresh()
addEventListener('resize', resize)
el('loading').remove()
requestAnimationFrame(animate)

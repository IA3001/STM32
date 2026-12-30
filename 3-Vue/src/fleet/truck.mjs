import * as T from 'three'
import { V, pi, group, mesh, b, rod, poly, mat, batch, chain, rng } from './geometry.mjs'
let tyre = mat(0x171a20, 0.03, 0.87),
  tread = mat(0x25282c, 0.02, 0.86),
  black = mat(0x0d151c),
  frame = mat(0x303d48, 0.59, 0.46),
  iron = mat(0x626e76, 0.64, 0.42),
  satin = mat(0xb7c1c6, 0.7, 0.27),
  white = mat(0xf6f1db),
  glass = mat(0x123348, 0.48, 0.17),
  red = mat(0xf0351c, 0.2, 0.4, 0x821000),
  rail = mat(0xffba18, 0.3, 0.44),
  reflect = mat(0xfeefcc, 0.25, 0.3, 0xbaa46b)
const signs = [-1, 1]
function wheel() {
  let g = group(null, 'Tire')
  function disc(m, z, r, h, n = 48) {
    rod(g, m, [0, 0, z - h / 2], [0, 0, z + h / 2], r, n)
  }
  let profile = [
    [0.66, -0.49],
    [0.99, -0.502],
    [1.23, -0.47],
    [1.37, -0.35],
    [1.407, -0.26],
    [1.407, 0.26],
    [1.37, 0.35],
    [1.23, 0.47],
    [0.99, 0.502],
    [0.66, 0.49],
    [0.66, -0.49],
  ]
  mesh(
    g,
    new T.LatheGeometry(
      profile.map((p) => new T.Vector2(...p)),
      64,
    ),
    tyre,
  ).rotation.x = pi / 2
  for (let j = 0; j < 36; j++) {
    let a = (j * pi) / 18
    for (let s of signs) {
      let t = a + s * 0.016
      let o = b(g, tread, Math.sin(t) * 1.413, Math.cos(t) * 1.413, s * 0.201, 0.153, 0.149, 0.444)
      o.rotation.order = 'ZXY'
      o.rotation.z = -t
      o.rotation.y = s * 0.37
      let l = b(g, tread, Math.sin(t) * 1.32, Math.cos(t) * 1.32, s * 0.394, 0.145, 0.12, 0.17)
      l.rotation.order = 'ZXY'
      l.rotation.z = -t
      l.rotation.x = s * 0.78
    }
  }
  for (let r of [0.781, 0.852, 1.14, 1.18])
    mesh(g, new T.TorusGeometry(r, 0.012, 5, 48), tread, 0, 0, r > 1 ? 0.483 : 0.501)
  disc(iron, 0, 0.722, 0.98)
  disc(black, 0.49, 0.635, 0.028)
  disc(frame, 0.51, 0.506, 0.055)
  disc(iron, 0.54, 0.38, 0.16)
  disc(rail, 0.642, 0.309, 0.077)
  disc(frame, 0.686, 0.198, 0.018)
  for (let j = 0; j < 12; j++) {
    let a = (j * pi) / 6,
      x = 0.45 * Math.sin(a),
      y = 0.45 * Math.cos(a)
    rod(g, satin, [x, y, 0.52], [x, y, 0.59], 0.044, 6)
  }
  return batch(g)
}
let tire
export function digits(p, m, n, x, y, z, size, s) {
  let patterns = ['abcdef', 'bc', 'abged', 'abgcd']
  for (let [i, c] of ('0' + n).split('').entries()) {
    for (let key of patterns[+c]) {
      let h = 'agd'.includes(key),
        dx = h ? 0 : 'bc'.includes(key) ? 0.24 : -0.24,
        dy = h ? 0.5 - 'agd'.indexOf(key) * 0.5 : 'fb'.includes(key) ? 0.25 : -0.25
      b(
        p,
        m,
        x + s * ((i - 0.5) * 0.8 + dx) * size,
        y + dy * size,
        z,
        (h ? 0.55 : 0.132) * size,
        (h ? 0.134 : 0.49) * size,
        0.024,
      )
    }
  }
}
export function truck(n = 1, color = 0xffac0a) {
  let strip = mat(0x48555c)
  let root = group(null, 'MK0' + n),
    base = group(root, 'Chassis'),
    wheels = [],
    doors = [],
    lifts = []
  let paint = mat(color, 0.23, 0.42),
    edge = mat(new T.Color(color).multiplyScalar(0.6), 0.32, 0.52),
    light = mat(0xdfedfa, 0.24, 0.14),
    beacon = mat(0xff7b05, 0.05, 0.22, 0xae2a00)
  let a = b.bind(null, base),
    r = rod.bind(null, base)
  for (let s of signs) {
    a(frame, 4.995, 1.993, s * 0.79, 0.158, 0.58, 1.17, 0.063)
    for (let i = 0; i < 3; i++)
      a(i === 2 ? beacon : red, 5.103, 2.025, s * (0.432 + i * 0.329), 0.092, 0.284, 0.265, 0.027)
    for (let j = 0; j < 4; j++)
      a(j % 2 ? white : red, 4.914, 1.342, s * (1.412 + j * 0.405), 0.05, 0.136, 0.383)
  }
  for (let s of signs) a(strip, -0.411, 1.67, s * 2.462, 1.376, 0.082, 0.026)
  a(frame, 0.24, 1.91, 0, 9.95, 0.89, 2.52, 0.1)
  a(black, 0.25, 2.6, 0, 8.52, 0.51, 2.36)
  for (let x of [-3.12, 3.17]) {
    r(frame, [x, 1.487, -2.3], [x, 1.487, 2.3], 0.38, 20)
    r(iron, [x, 1.487, -0.62], [x, 1.487, 0.62], 0.68, 16)
    for (let s of signs) {
      for (let z of x > 0 ? [1.32, 2.365] : [2.26]) {
        let hub = group(root, 'Axle_' + wheels.length, x, 1.487, s * z),
          o = (tire ??= wheel()).clone()
        if (s < 0) o.rotation.y = pi
        hub.add(o)
        wheels.push(hub)
      }
      r(iron, [x, 1.56, s * 1.35], [x + 0.24, 3.26, s * 1.35], 0.2, 12)
    }
  }
  for (let s of signs) {
    a(edge, 0.06, 2.8, s * 1.1, 8.6, 0.38, 0.23)
    a(frame, -0.45, 1.91, s * 1.71, 1.95, 1.52, 1.37, 0.12)
    a(iron, -0.31, 1.95, s * 2.39, 1.56, 1.21, 0.11, 0.05)
    for (let x of [-0.89, 0.2]) a(black, x, 1.91, s * 2.39, 0.102, 1.5, 0.15)
    a(rail, -0.4, 2.22, s * 2.457, 0.58, 0.12, 0.023)
    a(black, -1.47, 2.08, s * 2.12, 0.12, 2.07, 1.41).rotation.z = 0.082
    a(tyre, 4.83, 1.94, s * 2.02, 0.105, 2.1, 1.91).rotation.z = 0.1
    a(frame, 4.87, 1.342, s * 2.03, 0.064, 0.216, 1.73)
    r(edge, [4.31, 2.81, s * 0.99], [4.31, 3.43, s * 0.99], 0.38, 16)
    r(satin, [4.31, 3.23, s * 0.88], [4.31, 3.23, s * 1.38], 0.19, 16)
  }
  // Radiator, service deck and bumper
  a(paint, -3.69, 3.407, 0, 4.22, 0.47, 5.75, 0.074)
  a(frame, -3.68, 3.667, 0, 4.28, 0.105, 5.83)
  a(edge, -4.98, 2.36, 0, 1.66, 1.94, 3.42, 0.09)
  a(black, -5.85, 2.51, 0, 0.18, 2.09, 3.35, 0.065)
  for (let i = 0; i < 16; i++) a(frame, -5.959, 1.67 + i * 0.111, 0, 0.081, 0.05, 3.16)
  for (let z of [-1.52, -0.83, 0, 0.83, 1.52]) a(tyre, -6.011, 2.525, z, 0.035, 1.84, 0.052)
  a(black, -6.03, 2.98, 0, 0.08, 0.428, 1.61)
  for (let z of [-0.33, 0, 0.33]) a(rail, -6.08, 2.98, z, 0.02, 0.242, 0.185).rotation.x = 0.52
  a(frame, -5.84, 1.281, 0, 0.56, 0.67, 5.37, 0.085)
  a(paint, -6.105, 1.387, 0, 0.12, 0.356, 5.18, 0.03)
  for (let s of signs) {
    a(paint, -5.335, 2.638, s * 2.263, 1.056, 1.41, 1.231, 0.09)
    a(black, -5.893, 2.674, s * 2.284, 0.135, 0.616, 1.082, 0.04)
    for (let i = 0; i < 2; i++) {
      let z = (2.056 + i * 0.45) * s
      a(satin, -5.961, 2.692, z, 0.08, 0.39, 0.39, 0.042)
      a(light, -6.008, 2.694, z, 0.053, 0.31, 0.32, 0.034)
    }
    a(beacon, -5.934, 3.139, s * 2.32, 0.088, 0.115, 0.553)
    a(black, -6.179, 1.383, s * 1.316, 0.11, 0.378, 0.451)
    r(iron, [-6.24, 1.364, s * 1.47], [-6.24, 1.364, s * 1.18], 0.099)
    for (let i = 0; i < 4; i++)
      a(black, -6.17, 1.376, s * (1.665 + i * 0.24), 0.03, 0.355, 0.12).rotation.x = -s * 0.49
    for (let i = 0; i < 3; i++) a(white, -4.391 + i * 0.38, 3.411, s * 2.883, 0.25, 0.123, 0.02)
    // side deck railings
    for (let x of [-5.66, -4.97, -4.473]) r(rail, [x, 3.717, s * 2.823], [x, 4.779, s * 2.823], 0.038)
    for (let h of [4.23, 4.76]) r(rail, [-5.66, h, s * 2.823], [-4.473, h, s * 2.823], 0.04)
    for (let z of [1.01, 1.92, 2.81]) r(rail, [-5.66, 3.67, s * z], [-5.66, 4.77, s * z], 0.038)
    for (let h of [4.21, 4.76]) r(rail, [-5.66, h, s * 1.01], [-5.66, h, s * 2.83], 0.04)
    r(frame, [-4.93, 3.7, s * 2.61], [-4.93, 5.24, s * 2.61], 0.033)
    a(black, -4.923, 5.29, s * 2.62, 0.24, 0.085, 0.24)
    r(beacon, [-4.923, 5.3, s * 2.62], [-4.923, 5.52, s * 2.62], 0.102, 12, 0.083)
  }
  for (let s of signs) {
    chain(
      base,
      rail,
      [
        [-6.61, 0.64, s * 0.485],
        [-6.61, 1.06, s * 0.485],
        [-6.159, 3.8, s * 0.485],
        [-6.159, 4.6, s * 0.485],
        [-5.65, 4.6, s * 0.485],
        [-5.65, 3.69, s * 0.485],
      ],
      0.052,
    )
  }
  for (let i = 0; i < 10; i++)
    a(iron, -6.598 + Math.max(0, i - 1) * 0.056, 0.735 + i * 0.319, 0, 0.257, 0.069, 1.06)
  a(paint, -5.13, 3.941, 0, 0.624, 0.437, 1.34, 0.04)
  // Offset cab
  a(paint, -3.327, 3.911, 1.489, 2.516, 0.439, 2.115, 0.067)
  a(black, -3.29, 4.104, 1.49, 2.41, 0.148, 2.046)
  a(frame, -2.16, 5.219, 1.49, 0.18, 1.57, 2.046)
  for (let z of [0.494, 2.48]) a(black, -2.45, 5.184, z, 0.622, 1.546, 0.095)
  a(black, -3.29, 5.946, 1.49, 2.46, 0.126, 2.046)
  a(tyre, -3.16, 4.63, 1.678, 0.803, 0.23, 0.787, 0.085)
  a(frame, -2.79, 4.974, 1.678, 0.22, 0.964, 0.787, 0.081).rotation.z = -0.131
  a(tyre, -2.72, 5.531, 1.678, 0.203, 0.342, 0.473, 0.082)
  a(black, -4.24, 4.601, 1.494, 0.598, 0.353, 1.934, 0.068)
  r(frame, [-4.18, 4.547, 1.672], [-3.876, 4.93, 1.672], 0.051)
  mesh(base, new T.TorusGeometry(0.24, 0.027, 6, 24), black, -3.876, 4.93, 1.672).rotation.y = 1.04
  a(black, -4.484, 4.37, 1.489, 0.108, 0.532, 2.017)
  a(glass, -4.497, 5.237, 1.487, 0.05, 1.285, 1.826, 0.025)
  a(frame, -4.542, 5.227, 1.13, 0.027, 1.33, 0.047)
  r(black, [-4.56, 4.6, 0.72], [-4.56, 4.934, 2.16], 0.021)
  a(paint, -3.32, 6.019, 1.49, 2.669, 0.157, 2.205, 0.038)
  for (let z of [0.63, 2.335]) a(light, -4.667, 6.011, z, 0.034, 0.084, 0.307)
  for (let s of signs) {
    let z = 1.49 + s * 1.049
    let door = group(root, 'CabDoor_' + (s > 0 ? 'L' : 'R'), -4.326, 4.012, z)
    doors.push(door)
    b(door, black, 0.801, 0.945, 0, 1.626, 1.908, 0.078, 0.028)
    b(door, glass, 0.8, 1.197, s * 0.047, 1.455, 1.263, 0.043, 0.018)
    b(door, paint, 0.8, 0.295, s * 0.056, 1.575, 0.517, 0.077, 0.023)
    b(door, black, 1.408, 0.429, s * 0.104, 0.24, 0.068, 0.046)
    a(glass, -2.407, 5.23, z, 0.398, 1.238, 0.039)
    a(frame, -4.442, 5.19, z, 0.086, 1.55, 0.085)
    batch(door)
  }
  chain(
    base,
    black,
    [
      [-4.39, 5.79, 2.534],
      [-4.602, 5.79, 3.021],
      [-4.61, 5.173, 3.021],
    ],
    0.036,
  )
  a(black, -4.643, 5.369, 3.021, 0.17, 0.497, 0.279, 0.05)
  a(satin, -4.545, 5.376, 3.021, 0.038, 0.431, 0.223)
  a(paint, -3.36, 4.22, -1.19, 2.631, 1.091, 2.763, 0.093)
  a(frame, -3.3, 4.795, -1.19, 2.755, 0.13, 2.807, 0.041)
  for (let i = 0; i < 8; i++) a(black, -4.692, 4.09, -2.152 + 0.273 * i, 0.044, 0.538, 0.135)
  for (let i = 0; i < 9; i++) a(frame, -4.28 + i * 0.241, 4.213, -2.58, 0.116, 0.643, 0.051)
  for (let z of [-1.965, -0.81]) {
    r(iron, [-2.85, 4.8, z], [-2.85, 5.78, z], 0.234, 16)
    r(black, [-2.85, 5.78, z], [-2.85, 6.06, z], 0.16, 16)
    r(frame, [-2.85, 6.06, z], [-2.56, 6.134, z], 0.161, 16)
  }
  batch(base)
  // dump body expressed in hinge space
  let bed = group(root, 'DumpPivot', 4.31, 3.23),
    box = group(bed, 'Body', -4.31, -3.23)
  let f = b.bind(null, box)
  poly(
    box,
    edge,
    [
      [-1.53, 3.02],
      [4.417, 3.02],
      [6.62, 4.041],
      [6.55, 4.339],
      [4.35, 3.42],
      [-1.57, 3.42],
    ],
    0,
    5.56,
    0.023,
  )
  poly(
    box,
    iron,
    [
      [-1.43, 3.42],
      [4.35, 3.42],
      [6.56, 4.34],
      [6.52, 4.427],
      [4.323, 3.51],
      [-1.43, 3.51],
    ],
    0,
    5.321,
  )
  poly(
    box,
    paint,
    [
      [-1.51, 3.31],
      [-2.249, 6.174],
      [-1.979, 6.174],
      [-1.249, 3.31],
    ],
    0,
    5.467,
    0.032,
  )
  poly(
    box,
    paint,
    [
      [-2.058, 6.117],
      [-4.878, 6.31],
      [-4.932, 6.477],
      [-2.135, 6.443],
    ],
    0,
    5.685,
    0.038,
  )
  for (let z of [-2.57, -1.3, 0, 1.3, 2.57]) f(edge, -3.56, 6.483, z, 2.754, 0.119, 0.097)
  for (let s of signs) {
    let z = s * 2.797
    poly(
      box,
      paint,
      [
        [-1.57, 3.112],
        [4.39, 3.112],
        [6.576, 4.126],
        [6.576, 5.611],
        [-2.17, 6.169],
      ],
      z,
      0.172,
      0.037,
    )
    poly(
      box,
      edge,
      [
        [-1.46, 3.403],
        [4.32, 3.403],
        [6.45, 4.33],
        [6.45, 5.343],
        [-1.893, 5.843],
      ],
      s * 2.89,
      0.029,
    )
    for (let i = 0; i < 7; i++) {
      let x = -1.42 + i * 1.192,
        x2 = x + 1.132,
        h = 5.781 - (x + 1.42) * 0.061
      let y = 3.463 + Math.max(0, x - 4.226) * 0.439,
        y2 = 3.463 + Math.max(0, x2 - 4.226) * 0.439
      poly(
        box,
        paint,
        [
          [x, y],
          [x2, y2],
          [x2 - 0.345, h - 0.069],
          [x - 0.345, h],
        ],
        s * 2.924,
        0.054,
        0.014,
      )
    }
    for (let x of [-1.514, -0.322, 0.87, 2.062, 3.254, 4.446, 5.638]) {
      let y = 3.25 + Math.max(0, x - 4.19) * 0.435,
        h = 5.965 - (x + 1.4) * 0.06
      poly(
        box,
        paint,
        [
          [x - 0.09, y],
          [x + 0.096, y],
          [x - 0.289, h],
          [x - 0.53, h],
        ],
        s * 2.981,
        0.236,
        0.024,
      )
    }
    poly(
      box,
      paint,
      [
        [-2.27, 5.878],
        [6.686, 5.314],
        [6.686, 5.664],
        [-2.31, 6.243],
      ],
      s * 2.938,
      0.416,
      0.032,
    )
    f(paint, 1.405, 3.263, s * 2.922, 6.132, 0.27, 0.374, 0.022)
    f(paint, 5.456, 3.722, s * 2.928, 2.485, 0.262, 0.376, 0.02).rotation.z = 0.417
    f(paint, 6.529, 4.824, s * 2.933, 0.243, 1.336, 0.407, 0.031)
    f(red, 6.675, 4.732, s * 2.933, 0.061, 0.423, 0.244)
    for (let i = 0; i < 9; i++) {
      let x = -1.747 + i * 0.991
      f(i % 2 ? white : red, x, 6.019 - (x + 1.747) * 0.064, s * 3.153, 0.594, 0.095, 0.023).rotation.z =
        -0.064
    }
    f(black, 1.531, 4.654, s * 3.128, 2.073, 1.383, 0.097, 0.06)
    digits(box, white, n, 1.532, 4.654, s * 3.19, 0.953, s)
    for (let x of [-1.335, 4.292, 5.17])
      f(black, x, 3.239 + Math.max(0, x - 4.4) * 0.44, s * 3.12, 0.281, 0.11, 0.033)
  }
  batch(box)
  let cargo = group(bed, 'Ore', -4.31, -3.23),
    random = rng(43)
  let rocks = [0x675044, 0x50403a, 0x766350, 0x594e44, 0x846d58].map((x) => mat(x)),
    geo = new T.DodecahedronGeometry(1, 0)
  b(cargo, rocks[1], 1.904, 4.493, 0, 6.614, 2, 4.99)
  for (let j = 0; j < 130; j++) {
    let x = random() * 6.55 - 1.11,
      z = random() * 4.435 - 2.22
    let h = 6.286 - 0.054 * (x - 1.6) ** 2 - 0.148 * z * z
    let stone = mesh(cargo, geo, rocks[j % 5], x, h - 0.309 + random() * 0.337, z)
    stone.rotation.set(random(), random(), random())
    stone.scale.setScalar(0.412 + random() * 0.306)
  }
  batch(cargo)
  for (let s of signs) {
    let h = group(root, 'Hoist_' + s, 0.47, 1.914, s * 1.518),
      p = group(h, 'Piston_' + s)
    rod(h, edge, [0, 0, 0], [0, 1.47, 0], 0.204, 16)
    rod(h, iron, [0, 1.364, 0], [0, 1.531, 0], 0.227, 16)
    rod(p, satin, [0, 0, 0], [0, 1, 0], 0.134, 16)
    lifts.push([h, p])
  }
  return bindRig({ root, strip, bed, cargo, wheels, doors, lifts, light, beacon })
}

export function bindRig({ root, strip, bed, cargo, wheels, doors, lifts, light, beacon }) {
  function pose(angle, open) {
    bed.rotation.z = -angle
    doors.forEach((g, i) => (g.rotation.y = (i === 1 ? -1 : 0) * open))
    for (let [h, p, pin] of lifts) {
      let d = pin ? pin.position.clone() : V(-5.372, 0.021, 0)
      d.applyQuaternion(bed.quaternion).add(bed.position).sub(h.position)
      d.z = 0
      h.rotation.z = Math.atan2(-d.x, d.y)
      p.scale.y = d.length()
    }
  }
  pose(0, 0)
  return { root, strip, bed, cargo, wheels, doors, lifts, pose, light, beacon }
}

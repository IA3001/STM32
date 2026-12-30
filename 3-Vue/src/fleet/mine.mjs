import * as T from 'three'
import { V, pi, group, mesh, b, rod, poly, mat, batch, chain, rng } from './geometry.mjs'
export let route = new T.CatmullRomCurve3(
  [
    [-9, 42],
    [-58, 42],
    [-87, 28],
    [-91, 3],
    [-81, -29],
    [-52, -43],
    [-14, -36],
    [31, -44],
    [70, -35],
    [88, -11],
    [85, 26],
    [63, 41],
    [30, 42],
  ].map(([x, z]) => V(x, 0, z)),
  true,
)
route.arcLengthDivisions = 1200
export function station(root, distance) {
  let v = (1 + ((distance / route.getLength()) % 1)) % 1,
    pt = route.getPointAt(v),
    tan = route.getTangentAt(v)
  root.position.copy(pt)
  root.position.y = 0.095
  root.rotation.y = Math.atan2(tan.z, -tan.x)
}
export function landscape() {
  const scene = group(null, 'OpenPit'),
    p = group(scene, 'Quarry'),
    q = group(scene, 'Processing_Plant'),
    rand = rng(286),
    two = [-1, 1]
  const steel = mat(0x46525b),
    dark = mat(0x283039),
    sand = mat(0xbd976c),
    road = mat(0x706967),
    cream = mat(0xfaf0d5),
    yellow = mat(0xffad0c),
    orange = mat(0xe66513),
    blue = mat(0x266383),
    glass = mat(0x164155, 0.4, 0.24),
    gravel = [0x554943, 0x645950, 0x9c7d61, 0xaf9076, 0xc3a17c].map((c) => mat(c))
  b(p, sand, 0, -0.565, 0, 490, 1.1, 490)
  // Benched quarry faces
  let count = 124,
    verts = [],
    colors = []
  function point(i, t, h) {
    let a = (i * 2 * pi) / count,
      rough = Math.sin(6 * a) * 6 + Math.cos(11 * a) * 4 + Math.sin(3 * a) * 8
    return [(125 + rough + t) * Math.cos(a), h, (82 + rough + t) * Math.sin(a)]
  }
  function tri(a, b, c, co) {
    verts.push(...a, ...b, ...c)
    for (let i = 0; i < 3; i++) colors.push(...co.toArray())
  }
  let prev = []
  for (let j = 0; j < 13; j++) {
    let cur = []
    for (let i = 0; i < count; i++) {
      let h =
        j === 12 ? 65 + Math.cos(i * 0.51) * 16 + rand() * 19 : Math.ceil(j / 2) * 8.7 + rand() * 0.75 - 1
      let t = j === 12 ? 140 : Math.floor(j / 2) * 16.4 + (j % 2) * 5.5 + rand() * 3.5
      cur.push(point(i, t, h))
    }
    if (j)
      for (let i = 0; i < count; i++) {
        let l = (i + 1) % count,
          co = new T.Color(
            j === 12 ? 0x91857b : j % 2 ? [0x986e52, 0xa27b5e, 0x896d58][j % 3] : 0xd4ad80,
          ).multiplyScalar(0.79 + 0.31 * rand())
        tri(prev[i], cur[i], cur[l], co)
        tri(prev[i], cur[l], prev[l], co.multiplyScalar(0.84 + 0.23 * rand()))
      }
    prev = cur
  }
  let geo = new T.BufferGeometry()
  geo.setAttribute('position', new T.Float32BufferAttribute(verts, 3))
  geo.setAttribute('color', new T.Float32BufferAttribute(colors, 3))
  geo.computeVertexNormals()
  let mm = new T.MeshStandardMaterial({ vertexColors: true, side: T.DoubleSide, flatShading: true })
  mesh(scene, geo, mm)
  // continuous roadway with shoulders, edge stripes and wheel tracks
  let path = group(scene, 'Haul_Road'),
    L = route.getLength()
  function on(t, x) {
    let s = route.getPointAt(t),
      a = route.getTangentAt(t)
    return s.add(V(-a.z, 0, a.x).multiplyScalar(x))
  }
  function band(x, w, y, m, skip = 0) {
    let pts = []
    for (let i = 0; i < 240; i++) {
      if (skip && i % skip) continue
      let t = i / 240,
        u = (i + 1) / 240
      let [a, c, d, e] = [on(t, x - w), on(t, x + w), on(u, x + w), on(u, x - w)].map((s) => [s.x, y, s.z])
      pts.push(...a, ...c, ...d, ...d, ...e, ...a)
    }
    let g = new T.BufferGeometry()
    g.setAttribute('position', new T.Float32BufferAttribute(pts, 3))
    g.computeVertexNormals()
    mesh(path, g, m).castShadow = false
  }
  band(0, 10, 0.018, gravel[3])
  band(0, 8.7, 0.083, road)
  let worn = mat(0x67615f)
  for (let s of two) {
    band(s * 7.82, 0.122, 0.098, cream)
    band(s * 2.186, 0.97, 0.089, worn)
    band(s * 6.86, 0.129, 0.099, yellow, 4)
    for (let j = 0; j < 76; j++) {
      let pt = on(j / 76, s * 9.24)
      b(p, cream, pt.x, 0.578, pt.z, 0.233, 1.144, 0.233)
      b(p, orange, pt.x, 0.911, pt.z, 0.25, 0.32, 0.25)
      if (j % 8 === 0 && s === 1) {
        rod(p, steel, [pt.x, 0, pt.z], [pt.x, 9, pt.z], 0.117)
        let e = on(j / 76, 6.927)
        rod(p, steel, [pt.x, 8.7, pt.z], [e.x, 9.283, e.z], 0.097)
        b(p, dark, e.x, 9.3, e.z, 1.122, 0.245, 1.23)
        b(p, cream, e.x, 9.161, e.z, 0.968, 0.051, 1)
      }
    }
  }
  let rock = new T.DodecahedronGeometry(1, 0)
  for (let j = 0; j < 680; j++) {
    let s = on(rand(), (rand() < 0.5 ? 1 : -1) * (10.53 + rand() * 9.22)),
      k = 0.108 + rand() ** 3 * 1.62
    let o = mesh(p, rock, gravel[j % 5], s.x, 0.033, s.z)
    o.scale.set(k * 1.34, k * 0.891, k)
    o.rotation.y = rand() * 6
  }
  function heap(x, z, h) {
    rod(p, gravel[1], [x, 0, z], [x, h, z], h * 1.42, 16, 1.56)
    for (let j = 0; j < 135; j++) {
      let a = rand() * pi * 2,
        d = rand() * h * 1.36,
        k = rand() * 1.353 + 0.63
      let o = mesh(p, rock, gravel[j % 3], x + d * Math.cos(a), h - 0.683 * d, z + d * Math.sin(a))
      o.scale.set(k * 1.41, k, k)
      o.rotation.y = rand() * 5
    }
  }
  heap(-44, -5, 13)
  heap(-21, -7, 9)
  heap(52, -5, 10)
  heap(43, -16, 7)
  // crusher tower and trussed conveyor
  for (let x of [6, 17])
    for (let z of [-8, 3]) {
      b(q, steel, x, 9, z, 0.691, 18, 0.691)
      for (let h of [0, 7]) rod(q, steel, [x, h, z], [x === 6 ? 17 : 6, h + 7, z], 0.18, 6)
    }
  for (let h of [7, 14, 20]) {
    b(q, steel, 11.5, h, -2.5, 15, 0.598, 15)
    for (let s of two) {
      b(q, yellow, 11.5, h + 1.6, -2.5 + s * 7.39, 15, 0.16, 0.15)
      b(q, yellow, 11.5 + s * 7.39, h + 1.6, -2.5, 0.15, 0.16, 15)
      for (let i = -7; i <= 7; i += 2) {
        b(q, yellow, 11.5 + i, h + 0.87, -2.5 + s * 7.39, 0.103, 1.57, 0.108)
        b(q, yellow, 11.5 + s * 7.39, h + 0.87, -2.5 + i, 0.103, 1.57, 0.108)
      }
    }
  }
  b(q, blue, 11.5, 17, -2.5, 12, 5.9, 12)
  b(q, glass, 11.5, 18, -2.5, 12.13, 1.56, 12.13)
  rod(q, orange, [11.5, 20, -2.5], [11.5, 25, -2.5], 3, 8, 7.63)
  rod(q, dark, [11.5, 25, -2.5], [11.5, 25.13, -2.5], 6.99, 8)
  rod(q, steel, [11.5, 6, -2.5], [11.5, 13.88, -2.5], 2.65, 8, 5.691)
  function belt(a, c) {
    let start = V(...a),
      d = V(...c).sub(start),
      len = d.length(),
      side = V(-d.z, 0, d.x).normalize()
    let pos = (u, z, h) =>
      start
        .clone()
        .addScaledVector(d, u)
        .addScaledVector(side, z)
        .add(V(0, h, 0))
        .toArray()
    for (let s of two) {
      for (let y of [0, 1.742]) rod(q, yellow, pos(0, s * 1.57, y), pos(1, s * 1.57, y), 0.156, 6)
      let N = Math.ceil(len / 2)
      for (let j = 0; j < N; j++)
        rod(
          q,
          steel,
          pos(j / N, s * 1.57, (j % 2) * 1.742),
          pos((j + 1) / N, s * 1.57, ((j + 1) % 2) * 1.742),
          0.112,
          6,
        )
      for (let j = 1; j <= 4; j++) {
        let v = pos(j / 5, s * 1.57, 0)
        rod(q, steel, v, [v[0], 0, v[2]], 0.2)
      }
    }
    for (let i = -2; i <= 2; i++) rod(q, dark, pos(0, i * 0.541, 0.522), pos(1, i * 0.541, 0.522), 0.366, 6)
  }
  belt([-53, 2, -7], [10, 14, -7])
  belt([12, 6, -2], [55, 15, -2])
  for (let x of [26, 33]) {
    rod(q, cream, [x, 1, -9], [x, 17, -9], 3.02, 24)
    rod(q, orange, [x, 13, -9], [x, 14.74, -9], 3.06, 24)
    rod(q, steel, [x, 17, -9], [x, 18.43, -9], 3.1, 24, 0.25)
  }
  // Dispatch station
  for (let i = 0; i < 2; i++) {
    b(q, cream, 35, 2.2 + i * 4.31, 17, 22, 4.282, 9)
    b(q, blue, 35, 4.224 + i * 4.31, 17, 23, 0.482, 10)
    for (let j = 0; j < 7; j++) b(q, glass, 26 + j * 3, 2.283 + i * 4.31, 21.57, 2.516, 1.876, 0.125)
  }
  for (let i = 0; i < 3; i++) b(q, i === 1 ? orange : blue, 53, 1.739, 12 + 4.13 * i, 10, 3.478, 3.83)
  // Crawler excavator at loading bay
  let ex = group(scene, 'Excavator', -55, 0.003, 21)
  ex.rotation.y = -0.83
  for (let s of two) {
    b(ex, dark, 0, 1.14, s * 2.741, 10, 2.263, 1.788, 0.51)
    for (let i = 0; i < 16; i++) b(ex, steel, -4.67 + i * 0.621, 2.257, s * 2.741, 0.411, 0.167, 1.94)
    for (let x = -4; x <= 4; x += 2) rod(ex, steel, [x, 1.127, s * 3.59], [x, 1.127, s * 3.719], 0.804, 12)
  }
  rod(ex, steel, [0, 2, 0], [0, 3.3, 0], 3.041, 20)
  b(ex, yellow, -1.45, 4.498, 0, 9.4, 2.958, 7.18, 0.332)
  b(ex, dark, 1.08, 7.14, 2.035, 3.521, 3.7, 2.625, 0.154)
  b(ex, glass, 1.08, 7.57, 2.035, 3.575, 2.4, 2.702, 0.112)
  b(ex, yellow, 1.08, 9.05, 2.035, 3.826, 0.253, 2.903)
  for (let j = 0; j < 7; j++) b(ex, dark, -5.368 + j * 0.503, 4.711, 3.601, 0.207, 1.478, 0.073)
  poly(
    ex,
    yellow,
    [
      [1, 4],
      [4, 4],
      [9, 13],
      [15, 15],
      [15, 16.57],
      [8, 15.4],
    ],
    0,
    1.59,
    0.07,
  )
  poly(
    ex,
    yellow,
    [
      [13.87, 16.86],
      [15.917, 17.386],
      [18.073, 7.863],
      [16.65, 8.18],
    ],
    0,
    1.23,
    0.04,
  )
  for (let s of two) {
    rod(ex, steel, [3.32, 4.1, s * 1.133], [6.676, 8.4, s * 1.133], 0.384)
    rod(ex, cream, [6.676, 8.4, s * 1.133], [9.18, 13.746, s * 1.133], 0.214)
  }
  rod(ex, steel, [7, 14, 0], [12, 16.969, 0], 0.334)
  rod(ex, cream, [12, 16.969, 0], [15.7, 17, 0], 0.216)
  poly(
    ex,
    steel,
    [
      [17, 9],
      [18.8, 8.8],
      [19.1, 5.9],
      [16.4, 5.214],
      [13.318, 6.3],
      [16.725, 6.98],
    ],
    0,
    4.28,
    0.116,
  )
  batch(ex)
  batch(q)
  batch(p)
  return scene
}

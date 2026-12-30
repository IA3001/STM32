import * as T from 'three'
import { mergeGeometries } from 'three/addons/utils/BufferGeometryUtils.js'
import { RoundedBoxGeometry } from 'three/addons/geometries/RoundedBoxGeometry.js'
export const V = (...v) => new T.Vector3(...v),
  pi = Math.PI
export function mat(color, metalness = 0.1, roughness = 0.69, glow = 0) {
  return new T.MeshStandardMaterial({ color, roughness, metalness, emissive: glow })
}
export function group(p, name, x = 0, y = 0, z = 0) {
  let g = new T.Group()
  g.name = name
  g.position.set(x, y, z)
  if (p) p.add(g)
  return g
}
export function mesh(p, g, m, x = 0, y = 0, z = 0) {
  let o = new T.Mesh(g, m)
  o.position.set(x, y, z)
  o.castShadow = o.receiveShadow = true
  p.add(o)
  return o
}
const boxG = new T.BoxGeometry(),
  cyls = {}
export function b(p, m, x, y, z, w, h, d, r = 0) {
  let o = mesh(p, r ? new RoundedBoxGeometry(w, h, d, 1, r) : boxG, m, x, y, z)
  if (!r) o.scale.set(w, h, d)
  return o
}
export function rod(p, m, a, e, r, n = 10, r2 = r) {
  let d = V(...e).sub(V(...a)),
    c = V(...a).addScaledVector(d, 0.5)
  let k = n + '_' + r2 / r
  let g = (cyls[k] ??= new T.CylinderGeometry(r2 / r, 1, 1, n))
  let o = mesh(p, g, m, ...c.toArray())
  o.scale.set(r, d.length(), r)
  o.quaternion.setFromUnitVectors(V(0, 1, 0), d.normalize())
  return o
}
export function poly(p, m, points, z, w, r = 0) {
  let s = new T.Shape(points.map(([x, y]) => new T.Vector2(x, y)))
  let g = new T.ExtrudeGeometry(s, {
    depth: w,
    bevelEnabled: !!r,
    bevelSize: r,
    bevelThickness: r,
    bevelSegments: 1,
  })
  return mesh(p, g, m, 0, 0, z - w / 2)
}
export function chain(p, m, points, r, n = 8) {
  for (let i = 1; i < points.length; i++) rod(p, m, points[i - 1], points[i], r, n)
}
export function batch(p) {
  let dict = new Map()
  for (let o of [...p.children]) {
    if (!o.isMesh) continue
    o.updateMatrix()
    let g = o.geometry.index ? o.geometry.toNonIndexed() : o.geometry.clone()
    g.deleteAttribute('uv')
    g.applyMatrix4(o.matrix)
    if (!dict.has(o.material)) dict.set(o.material, [])
    dict.get(o.material).push(g)
    p.remove(o)
  }
  for (let [m, gs] of dict) {
    let g = mergeGeometries(gs)
    mesh(p, g, m)
  }
  return p
}
export function rng(seed) {
  return () => (seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0) / 4294967296
}

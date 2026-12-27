import { Box3, Mesh, Vector3, type Object3D } from 'three'
import type { TruckId } from '../contracts'

/** Return a distinct, owned model per truck, oriented with its nose along local -Z. */
export type TruckAssetLoader = (request: {
  truckId: TruckId
  color: number
  role: 'real' | 'sim'
}) => Promise<Object3D | null>

let assetLoader: TruckAssetLoader | null = null

export function setTruckAssetLoader(loader: TruckAssetLoader | null) {
  assetLoader = loader
}

export function loadTruckAsset(request: Parameters<TruckAssetLoader>[0]) {
  return assetLoader?.(request)
}

export function normalizeTruckAsset(model: Object3D, size = { length: 4.5, height: 2.7 }) {
  const box = new Box3().setFromObject(model)
  if (box.isEmpty()) return
  const dimensions = box.getSize(new Vector3())
  const scale = Math.min(size.length / dimensions.z, size.height / dimensions.y)
  if (!Number.isFinite(scale)) return
  model.scale.multiplyScalar(scale)
  box.setFromObject(model)
  const center = box.getCenter(new Vector3())
  model.position.sub(center.setY(box.min.y))
}

export function disposeMeshes(root: Object3D) {
  root.traverse((object) => {
    if (!(object instanceof Mesh)) return
    object.geometry.dispose()
    const materials = Array.isArray(object.material) ? object.material : [object.material]
    for (const material of materials) material.dispose()
  })
}

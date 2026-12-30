import type { Group, MeshStandardMaterial } from 'three'

export interface MiningTruck {
  root: Group
  cargo: Group
  wheels: Group[]
  bed: Group
  doors: Group[]
  light: MeshStandardMaterial
  beacon: MeshStandardMaterial
  strip: MeshStandardMaterial
  pose: (liftRadians: number, doorRadians: number) => void
}

export function truck(number?: number, color?: number): MiningTruck

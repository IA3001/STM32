import { CanvasTexture, Sprite, SpriteMaterial, SRGBColorSpace } from 'three'

export function createSceneLabel(color: string, width = 6.8, height = 1.75) {
  const canvas = document.createElement('canvas')
  canvas.width = 512
  canvas.height = 128
  const ctx = canvas.getContext('2d')
  const texture = new CanvasTexture(canvas)
  texture.colorSpace = SRGBColorSpace
  const material = new SpriteMaterial({ map: texture, depthWrite: false })
  const sprite = new Sprite(material)
  sprite.scale.set(width, height, 1)
  let previous = ''
  return {
    sprite,
    update(title: string, detail = '') {
      const key = `${title}\n${detail}`
      if (!ctx || key === previous) return
      previous = key
      ctx.clearRect(0, 0, 512, 128)
      ctx.fillStyle = '#142122ee'
      ctx.fillRect(0, 0, 512, 128)
      ctx.fillStyle = color
      ctx.fillRect(0, 0, 8, 128)
      ctx.font = 'bold 38px system-ui, sans-serif'
      ctx.fillText(title, 25, detail ? 53 : 79, 465)
      if (detail) {
        ctx.fillStyle = '#e2ebea'
        ctx.font = '27px system-ui, sans-serif'
        ctx.fillText(detail, 25, 100, 465)
      }
      texture.needsUpdate = true
    },
    dispose() {
      texture.dispose()
      material.dispose()
    },
  }
}

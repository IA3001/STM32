import { createApp } from 'vue'
import App from './world/WorldPage.vue'

import { Mesh } from 'three'
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js'
import { setTruckAssetLoader } from './world/assets'
import truckUrl from './north/truck.glb?url'

// 北采区模型车头沿 +X，主矿区沿 -Z。只替换仿真辅车，保留主车驾驶舱。
setTruckAssetLoader(async ({ role, color }) => {
  if (role !== 'sim') return null
  const { scene } = await new GLTFLoader().loadAsync(truckUrl)
  scene.rotation.y = Math.PI / 2
  scene.traverse(part => {
    if (part instanceof Mesh && part.material.name === 'ffae22') part.material.color.setHex(color)
  })
  return scene
})

createApp(App).mount('#app')

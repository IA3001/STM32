import { createApp } from 'vue'
import App from './world/WorldPage.vue'

import { Mesh } from 'three'
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js'
import { setTruckAssetLoader } from './world/assets'
import truckUrl from './world/assets/truck-sim.glb?url'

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

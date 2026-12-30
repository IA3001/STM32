import { createApp } from 'vue'
import App from './world/WorldPage.vue'
import { setTruckAssetLoader } from './world/assets'
import { loadMiningTruck } from './fleet/rig'

setTruckAssetLoader(loadMiningTruck)
createApp(App).mount('#app')

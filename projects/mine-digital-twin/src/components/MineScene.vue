<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';
import mapJson from '../../public/mine-map.json';
import { MineScene } from '../scene/MineScene';
import type { CameraPreset } from '../scene/MineScene';
import type { MineMap, MineState } from '../domain/engine';
const props = defineProps<{ state: MineState; selectedVehicleId: string }>();
const host = ref<HTMLElement | null>(null);
let instance: MineScene | null = null;
onMounted(() => {
  if (!host.value) return;
  instance = new MineScene(host.value, mapJson as unknown as MineMap);
  instance.update(props.state, props.selectedVehicleId);
});
watch(() => [props.state, props.selectedVehicleId] as const, () => {
  instance?.update(props.state, props.selectedVehicleId);
}, { deep: false });
function setCameraPreset(preset: CameraPreset) {
  instance?.setCameraPreset(preset);
}
async function loadTruckModel(url: string) {
  await instance?.loadTruckModel(url);
}
defineExpose({ setCameraPreset, loadTruckModel });
onBeforeUnmount(() => {
  instance?.dispose();
  instance = null;
});
</script>
<template>
  <div ref="host" class="scene-host" data-scene-ready="false" aria-label="智慧矿卡三维数字孪生场景"></div>
</template>

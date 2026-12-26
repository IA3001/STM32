<script setup lang="ts">
import { computed, ref } from 'vue'
import { sampleReadings } from './telemetry'

const sampleIndex = ref<0 | 1>(0)
const reading = computed(() => sampleReadings[sampleIndex.value])

function showNextSample() {
  sampleIndex.value = sampleIndex.value === 0 ? 1 : 0
}
</script>

<template>
  <main>
    <header>
      <h1>矿卡车况</h1>
      <p>数据来源 · 本地样例</p>
    </header>

    <dl aria-live="polite">
      <div>
        <dt>设备 ID</dt>
        <dd>{{ reading.deviceId }}</dd>
      </div>
      <div>
        <dt>采样时间（UTC）</dt>
        <dd><time :datetime="reading.sampledAt">{{ reading.sampledAt }}</time></dd>
      </div>
      <div>
        <dt>温度</dt>
        <dd>{{ reading.temperatureC }} °C</dd>
      </div>
      <div>
        <dt>相对湿度</dt>
        <dd>{{ reading.relativeHumidityPct }} %</dd>
      </div>
    </dl>

    <button type="button" @click="showNextSample">切换样例</button>
  </main>
</template>

<style>
body {
  margin: 0;
  background: #eef2f5;
  color: #172a38;
  font-family: system-ui, sans-serif;
}

main {
  max-width: 42rem;
  margin: 0 auto;
  padding: clamp(1.25rem, 6vw, 4rem) 1.25rem;
}

h1 {
  margin: 0;
  font-size: clamp(2rem, 6vw, 3rem);
}

p,
dt {
  color: #435b6a;
}

dl {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 16rem), 1fr));
  gap: 0.75rem;
  margin: 1.5rem 0;
}

dl > div {
  padding: 1rem;
  background: #fff;
  border: 1px solid #d6e0e5;
  border-radius: 0.5rem;
}

dd {
  margin: 0.4rem 0 0;
  overflow-wrap: anywhere;
  font-size: 1.125rem;
  font-weight: 650;
  font-variant-numeric: tabular-nums;
}

button {
  min-height: 2.75rem;
  padding: 0.5rem 1rem;
  border: 0;
  border-radius: 0.4rem;
  background: #135966;
  color: #fff;
  font: inherit;
  cursor: pointer;
}

button:hover {
  background: #0d4651;
}
</style>

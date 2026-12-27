<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, shallowRef } from 'vue'
import { createTwinApi } from '../dispatch/api'
import { offlineTelemetryRows, telemetryRowsFromFleet } from './view'

const api = createTwinApi()
const online = ref(false)
const mode = ref('')
const offlineRows = offlineTelemetryRows()
const rows = shallowRef<ReturnType<typeof telemetryRowsFromFleet>>([])
const sampleIndex = ref(0)
let stopped = false
let timer: ReturnType<typeof setTimeout> | undefined
const visibleRows = computed(() => online.value ? rows.value : offlineRows.slice(sampleIndex.value, sampleIndex.value + 1))

async function refresh() {
  try {
    const fleet = await api.fetchFleet()
    if (stopped) return
    rows.value = telemetryRowsFromFleet(fleet.trucks)
    mode.value = fleet.mode
    online.value = true
  } catch {
    online.value = false
  } finally {
    if (!stopped) timer = setTimeout(refresh, 1500)
  }
}

onMounted(refresh)
onUnmounted(() => {
  stopped = true
  clearTimeout(timer)
})
</script>

<template>
  <main>
    <header>
      <a href="./">返回矿区调度</a>
      <h1>矿卡车况</h1>
      <p role="status">{{ online ? `实时车队 · ${mode}` : '离线 · 本机样例' }}</p>
    </header>
    <section v-for="reading in visibleRows" :key="reading.key">
      <h2>{{ reading.truckId }} · {{ reading.sourceLabel }}</h2>
      <dl>
        <div><dt>设备 ID</dt><dd>{{ reading.deviceId }}</dd></div>
        <div><dt>{{ reading.reportedAt ? '上报时间（UTC）' : '观测时间（UTC）' }}</dt><dd><time :datetime="reading.sampledAt">{{ reading.sampledAt }}</time></dd></div>
        <div><dt>温度</dt><dd>{{ reading.temperatureC ?? '—' }} °C</dd></div>
        <div><dt>相对湿度</dt><dd>{{ reading.relativeHumidityPct ?? '—' }} %</dd></div>
        <template v-if="online">
          <div><dt>光照 / 风扇</dt><dd>{{ reading.lightPct ?? '—' }} % / {{ reading.fanPct ?? '—' }} %</dd></div>
          <div><dt>动力 / 输出</dt><dd>{{ reading.motorArmed == null ? '—' : reading.motorArmed ? '使能' : '锁定' }} / {{ reading.speedPct ?? '—' }} %</dd></div>
          <div><dt>安全锁</dt><dd>{{ reading.safetyHold == null ? '—' : reading.safetyHold ? '联锁' : '无联锁' }}</dd></div>
        </template>
      </dl>
    </section>
    <button v-if="!online" type="button" @click="sampleIndex = (sampleIndex + 1) % offlineRows.length">切换样例</button>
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

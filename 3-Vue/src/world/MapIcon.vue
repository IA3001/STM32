<script setup lang="ts">
const paths = {
  mine: 'M2 19 10 4l3.5 6L16 6l7 13H2Zm5-9 3 2 2-2 2 2 1-2',
  map: 'm2 5 6-2 8 3 6-2v15l-6 2-8-3-6 2V5Zm6-2v15m8-12v15',
  play: 'M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2Zm5 4 6 4-6 4Z',
  pulse: 'M2 12h5l3-8 4 16 3-8h5',
  layers: 'm2 7 10-5 10 5-10 5L2 7Zm0 5 10 5 10-5M2 17l10 5 10-5',
  truck: 'M2 5h13v8H6L2 5Zm13 3h4l3 5v4h-2m-4 0H9m-4 0H3v-3m16-6v5h3M9 17a2 2 0 1 1-4 0 2 2 0 1 1 4 0Zm11 0a2 2 0 1 1-4 0 2 2 0 1 1 4 0Z',
  worker: 'M4 12a8 8 0 0 1 5-7m6 0a8 8 0 0 1 5 7M2 13h20M10 9 9 3h6l-1 6m4 5a6 6 0 0 1-12 0',
  load: 'M3 13v7h18v-7M12 3v12m-5-5 5 5 5-5',
  dump: 'M3 13v7h18v-7M12 15V3M7 8l5-5 5 5',
  dark: 'M3 20V11a9 9 0 1 1 18 0v9h-4v-9a5 5 0 1 0-10 0v9H3Zm9-3v4',
  ramp: 'M2 19h20V6L2 19Zm2-9 8-6m-5 0h5v5',
  overview: 'M8 3H3v5m13-5h5v5M3 16v5h5m13-5v5h-5M7 12l5-4 5 4-5 4-5-4Z',
  follow: 'M12 2v4m0 12v4M2 12h4m12 0h4m2 0a8 8 0 1 1-16 0 8 8 0 0 1 16 0Zm-6 0a2 2 0 1 1-4 0 2 2 0 0 1 4 0Z',
  cabin: 'M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0ZM3 10h18M4 12l5 2 2 7m9-9-5 2-2 7m-1-9v1',
  road: 'M8 3 3 21M16 3l5 18M12 3v3m0 4v4m0 4v3',
  reset: 'M3 5v6h6M3 11a9 9 0 1 1 2 7',
  plus: 'M5 12h14M12 5v14',
  minus: 'M5 12h14',
  eye: 'M2 12Q12 -3 22 12Q12 27 2 12ZM15 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0Z',
  eyeOff: 'm3 3 18 18M9 5q7-2 13 7l-3 4M6 7l-4 5q6 9 14 7m-6-9a3 3 0 0 0 4 4',
  close: 'm6 6 12 12M6 18 18 6',
  down: 'm6 9 6 6 6-6',
  info: 'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0Zm-9-4v.3M11 12h1v4h1',
  dispatch: 'M3 11 21 3l-8 18-2-8-8-2Zm8 2L21 3',
  bell: 'M3 17h18l-2-4v-3a7 7 0 0 0-14 0v3l-2 4Zm7 3q2 3 4 0M12 2v1',
  temperature: 'M9 14V5a3 3 0 1 1 6 0v9a5 5 0 1 1-6 0Zm3-6v10m6-12h2m-2 4h1',
  humidity: 'M12 2C10 6 5 10 5 14a7 7 0 1 0 14 0c0-4-5-8-7-12Zm-3 12q0 3 3 3',
  sun: 'M17 12a5 5 0 1 1-10 0 5 5 0 1 1 10 0ZM12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5M17.5 17.5 19 19M5 19l1.5-1.5M17.5 6.5 19 5',
  fan: 'M14 12a2 2 0 1 1-4 0 2 2 0 0 1 4 0ZM11 10C5 2 15 0 16 5q0 2-3 5m1 1c8-6 10 4 5 5q-2 0-5-3m-1 1c6 8-4 10-5 5q0-2 3-5m-1-1C2 19 0 9 5 8q2 0 5 3',
  shield: 'm12 2 8 3v6q0 7-8 11-8-4-8-11V5Zm-4 9 3 3 5-5',
  lock: 'M5 10h14v11H5ZM8 10V7a4 4 0 1 1 8 0v3m-4 5v2',
  locate: 'M20 10q0 5-8 12Q4 15 4 10a8 8 0 1 1 16 0Zm-5 0a3 3 0 1 1-6 0 3 3 0 1 1 6 0Z',
  gauge: 'M4 19a10 10 0 1 1 16 0H4ZM12 15l5-6m-5-4v2m-7 5h2m0-5 1 1',
  mouse: 'M5 9a7 7 0 0 1 14 0v6a7 7 0 1 1-14 0V9Zm7-3v4',
}
defineProps<{ name: keyof typeof paths }>()
</script>

<template>
  <svg aria-hidden="true" viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor"
    stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
    <path :d="paths[name]" />
  </svg>
</template>

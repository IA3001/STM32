<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from 'vue'
import MapIcon from './MapIcon.vue'

const props = defineProps<{ truckId: string; panelId: string }>()
const pin = ref('')
const error = ref('')
const busy = ref(false)
let pending: AbortController | undefined
let timer: ReturnType<typeof setTimeout> | undefined

function hide() {
  pending?.abort()
  pending = undefined
  clearTimeout(timer)
  pin.value = ''
  busy.value = false
  error.value = ''
}

async function toggle() {
  if (pin.value || busy.value) return hide()
  const request = new AbortController()
  pending = request
  busy.value = true
  error.value = ''
  timer = setTimeout(() => request.abort(), 5500)
  try {
    const response = await fetch(`/api/v1/trucks/${encodeURIComponent(props.truckId)}/drive-pin`, {
      headers: { 'X-Drive-Panel': props.panelId },
      cache: 'no-store',
      redirect: 'error',
      signal: request.signal,
    })
    const data = await response.json()
    if (pending !== request) return
    if (!response.ok || typeof data.pin !== 'string' || !/^[0-9]{4}$/.test(data.pin)) {
      error.value = data.error?.message ?? '暂时无法读取驾驶码'
      return
    }
    pin.value = data.pin
  } catch {
    if (pending === request) error.value = '读取驾驶码失败，请重试'
  } finally {
    if (pending === request) {
      pending = undefined
      busy.value = false
      clearTimeout(timer)
      timer = setTimeout(hide, 15000)
    }
  }
}

watch(() => [props.truckId, props.panelId], hide)
onMounted(() => {
  window.addEventListener('blur', hide)
  window.addEventListener('pagehide', hide)
  document.addEventListener('visibilitychange', hide)
})
onUnmounted(() => {
  hide()
  window.removeEventListener('blur', hide)
  window.removeEventListener('pagehide', hide)
  document.removeEventListener('visibilitychange', hide)
})
</script>

<template>
  <div class="tablet-pin">
    <span>平板驾驶码</span>
    <strong>{{ pin || (busy ? '…' : '••••') }}</strong>
    <button type="button" :aria-label="pin ? '隐藏平板驾驶码' : '查看平板驾驶码'"
      :title="pin ? '隐藏驾驶码' : '显示 15 秒'" :aria-pressed="!!pin" @click="toggle">
      <MapIcon :name="pin ? 'eyeOff' : 'eye'" />
    </button>
  </div>
  <p v-if="error" role="status">{{ error }}</p>
</template>

<style scoped>
.tablet-pin {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 8px 0;
  padding: 3px 4px 3px 10px;
  background: #0b131dcc;
  border: 1px solid var(--line);
  border-radius: 8px;
}
.tablet-pin span { font-size: 13px; color: var(--muted); }
.tablet-pin strong { margin-left: auto; font: 600 18px monospace; letter-spacing: 3px; }
.tablet-pin button { width: 36px; min-height: 36px; padding: 0; color: var(--accent); }
.tablet-pin button:hover { background: #ffc34f18; border-radius: 6px; }
</style>

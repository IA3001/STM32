<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'

const props = defineProps<{ truckId: string }>()
type DriveState = {
  role: 'dispatcher' | 'local' | 'safety'
  owner: 'none' | 'local' | 'dispatcher'
  lease_id: string | null
  renew_after_ms?: number | null
  request_id: string | null
  MotorArmed: boolean
  SafetyHold: boolean
  left: number
  right: number
  status: string
}
type Action = Record<string, number | string>

const token = ref('')
const state = ref<DriveState>()
const message = ref('')
const busy = ref(false)
const loggedIn = ref(false)
const ownerLabels = { none: '停车锁定', local: '现场驾驶员', dispatcher: '大屏调度员' }
const canDrive = computed(() => state.value?.lease_id && state.value.role === 'dispatcher' && !state.value.SafetyHold)
const directions = [
  { label: '前进', throttle: 30, steer: 0 },
  { label: '后退', throttle: -30, steer: 0 },
  { label: '左转', throttle: 0, steer: -30 },
  { label: '右转', throttle: 0, steer: 30 },
]
let timer: ReturnType<typeof setTimeout> | undefined
let refreshInFlight: Promise<void> | undefined
let generation = 0
let visible = true
let disposed = false

function endpoint() {
  return `/api/v1/trucks/${encodeURIComponent(props.truckId)}/drive-control`
}

async function exchange(body?: Action, keepalive = false): Promise<DriveState> {
  const response = await fetch(endpoint(), {
    method: body ? 'POST' : 'GET',
    headers: { Authorization: `Bearer ${token.value.trim()}`, 'Content-Type': 'application/json' },
    body: body ? JSON.stringify(body) : undefined,
    cache: 'no-store',
    redirect: 'error',
    keepalive,
    signal: keepalive ? undefined : AbortSignal.timeout(5500),
  })
  const data = await response.json()
  if (!response.ok) throw new Error(data.error?.message ?? '实车控制请求失败')
  return data as DriveState
}

function schedule() {
  clearTimeout(timer)
  if (loggedIn.value && visible && !disposed && !busy.value && !refreshInFlight) {
    const interval = state.value?.lease_id ? state.value.renew_after_ms ?? 250 : 650
    timer = setTimeout(refresh, interval)
  }
}

function refresh() {
  if (!loggedIn.value || !visible || disposed || busy.value || refreshInFlight) return
  const lease = state.value?.lease_id
  refreshInFlight = update(lease ? { action: 'renew', lease_id: lease } : undefined).finally(() => {
    refreshInFlight = undefined
    schedule()
  })
}

async function submit(body: Action) {
  if (busy.value || !loggedIn.value || !visible || disposed) return
  if (body.action === 'motion' && refreshInFlight) {
    // A movement click needs a fresh input after the current renewal.
    message.value = '正在同步车端状态，请再点一次'
    return
  }
  const current = generation
  busy.value = true
  clearTimeout(timer)
  try {
    if (refreshInFlight) await refreshInFlight
    if (current !== generation || !loggedIn.value || !visible || disposed) return
    if (body.action === 'request' && (state.value?.owner !== 'local' || state.value.request_id)) return
    if (body.lease_id && body.lease_id !== state.value?.lease_id) return
    await update(body)
  } finally {
    busy.value = false
    schedule()
  }
}

async function update(body?: Action) {
  const current = generation
  try {
    const next = await exchange(body)
    if (current !== generation) return
    if (next.role === 'local') throw new Error('请在车机上使用现场驾驶员凭据')
    state.value = next
    if (next.status === 'parking_unconfirmed') message.value = '停车待确认'
    else if (body && body.action !== 'renew') message.value = ''
  } catch (cause) {
    if (current !== generation) return
    const error = cause instanceof Error ? cause.message : '请求失败'
    if (error === '该车的控制操作正在处理') {
      if (body && body.action !== 'renew') message.value = error
      return
    }
    const hadLease = !!state.value?.lease_id
    state.value = undefined
    loggedIn.value = false
    message.value = hadLease ? `${error} · 停车待确认` : error
    if (hadLease) void stop()
  }
}

function login() {
  if (loggedIn.value) return
  if (!token.value.trim() || location.protocol !== 'https:') {
    message.value = '实车控制需要 HTTPS 和调度员凭据'
    return
  }
  loggedIn.value = true
  visible = !document.hidden && document.hasFocus()
  void refresh()
}

function requestHandoff() {
  void submit({ action: 'request', request_id: crypto.randomUUID() })
}

function driveAction(action: string, extra: Action = {}) {
  const lease = state.value?.lease_id
  if (!lease) return
  void submit({ action, lease_id: lease, ...extra })
}

async function stop() {
  generation += 1
  state.value = undefined
  message.value = '停车待确认'
  try {
    const parked = await exchange({ action: 'stop' }, true)
    if (!disposed && visible) state.value = parked
    message.value = parked.status === 'parking_unconfirmed' ? '停车待确认' : '车端已停车锁定'
  } catch {
    message.value = '停车待确认 · 请联系现场'
  }
}

function loseFocus() {
  if (!visible) return
  visible = false
  clearTimeout(timer)
  if (state.value?.lease_id) void stop()
  else generation += 1
}

function regainFocus() {
  visible = !document.hidden && document.hasFocus()
  if (visible) schedule()
}

function visibilityChanged() {
  if (document.hidden) loseFocus()
  else regainFocus()
}

onMounted(() => {
  window.addEventListener('blur', loseFocus)
  window.addEventListener('focus', regainFocus)
  window.addEventListener('pagehide', loseFocus)
  document.addEventListener('visibilitychange', visibilityChanged)
})
onUnmounted(() => {
  loseFocus()
  disposed = true
  clearTimeout(timer)
  window.removeEventListener('blur', loseFocus)
  window.removeEventListener('focus', regainFocus)
  window.removeEventListener('pagehide', loseFocus)
  document.removeEventListener('visibilitychange', visibilityChanged)
})
</script>

<template>
  <section aria-labelledby="field-drive-heading">
    <h2 id="field-drive-heading">实车接管 · {{ truckId }}</h2>
    <form v-if="!state" class="driver-login" @submit.prevent="login">
      <label for="driver-token">操作员凭据</label>
      <input id="driver-token" v-model="token" type="password" autocomplete="off" :disabled="loggedIn" />
      <button type="submit" :disabled="loggedIn">连接驾控</button>
    </form>
    <template v-else>
      <p role="status">
        {{ state.status === 'parking_unconfirmed' ? '停车待确认' : ownerLabels[state.owner] }}
        · {{ state.SafetyHold ? '安全联锁' : state.MotorArmed ? '动力已解锁' : '动力已锁定' }}
        · 左 {{ state.left }}% / 右 {{ state.right }}%
      </p>
      <p v-if="state.request_id && !canDrive">已请求，等待现场驾驶员确认</p>
      <div class="view-buttons">
        <button v-if="state.role === 'dispatcher' && state.owner === 'local'" type="button"
          :disabled="busy || !!state.request_id" @click="requestHandoff">请求接管</button>
        <button v-if="canDrive" type="button" :disabled="busy || state.MotorArmed"
          @click="driveAction('arm')">解锁动力</button>
        <button v-if="canDrive" type="button" :disabled="busy" @click="driveAction('release')">交还控制权</button>
        <button v-if="state.role === 'safety' && state.SafetyHold" type="button" :disabled="busy"
          @click="submit({ action: 'clear_hold' })">解除安全联锁</button>
        <button type="button" @click="stop">停车并锁定</button>
      </div>
      <div v-if="canDrive && state.MotorArmed" class="view-buttons">
        <button v-for="direction in directions" :key="direction.label" type="button" :disabled="busy"
          @click="driveAction('motion', { throttle: direction.throttle, steer: direction.steer, duration_ms: 300 })">
          {{ direction.label }} 300 ms
        </button>
      </div>
    </template>
    <p v-if="message" role="status">{{ message }}</p>
  </section>
</template>

<style scoped>
.driver-login { display: grid; gap: .5rem; }
.driver-login input { min-width: 0; font: inherit; color: inherit; background: transparent; border: 1px solid currentColor; border-radius: .2rem; padding: .4rem; }
</style>

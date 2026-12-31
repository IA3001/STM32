<script setup lang="ts">
import DrivePin from './DrivePin.vue'
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'

const props = defineProps<{ truckId: string; pairing: boolean; mapPin: HTMLElement | null; visible: boolean }>()
type DriveState = {
  operator: string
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
type DriveRequestError = Error & { status?: number; code?: string }

const emit = defineEmits<{
  pinned: [active: boolean]
  login: []
  motion: [{ left: number; right: number; armed: boolean; safetyHold: boolean }]
}>()
const passwordInput = ref<HTMLInputElement>()

async function openLogin() {
  emit('login')
  await nextTick()
  passwordInput.value?.focus()
}
const accessCode = ref('')
let panelId = location.protocol === 'https:' ? crypto.randomUUID() : ''
const stopping = ref(false)
const state = ref<DriveState>()
const message = ref('')
const busy = ref(false)
const loggedIn = ref(false)
const disconnected = ref(false)
// Keep the active handoff and stop controls in view while inspecting the map.
const pinned = computed(() => busy.value || stopping.value || !!state.value?.lease_id ||
  !!state.value?.request_id || state.value?.status === 'parking_unconfirmed')
watch(pinned, value => emit('pinned', value), { flush: 'sync' })

const ownerLabels = { none: '无人持有', local: '现场驾驶员', dispatcher: '大屏调度员' }
const canDrive = computed(() => {
  const current = state.value
  return current?.lease_id && current.owner === 'dispatcher' && current.role === 'dispatcher'
    && current.status !== 'parking_unconfirmed' && !current.SafetyHold
})
const directions = [
  { label: '前进', throttle: 30, steer: 0 },
  { label: '后退', throttle: -30, steer: 0 },
  { label: '左转', throttle: 0, steer: -30 },
  { label: '右转', throttle: 0, steer: 30 },
]
let timer: ReturnType<typeof setTimeout> | undefined
let refreshInFlight: Promise<void> | undefined
let generation = 0
let visible = !document.hidden && document.hasFocus()
let disposed = false
let motionTimer: ReturnType<typeof setInterval> | undefined
let activeMotion: { throttle: number; steer: number } | undefined

function endpoint(resource = 'drive-control') {
  return `/api/v1/trucks/${encodeURIComponent(props.truckId)}/${resource}`
}

async function exchange(body?: Action, keepalive = false, panel = panelId): Promise<DriveState> {
  const response = await fetch(endpoint(), {
    method: body ? 'POST' : 'GET',
    headers: { 'X-Drive-Panel': panel, 'Content-Type': 'application/json' },
    body: body ? JSON.stringify(body) : undefined,
    cache: 'no-store',
    redirect: 'error',
    keepalive,
    signal: AbortSignal.timeout(5500),
  })
  const data = await response.json()
  if (!response.ok) {
    const error = new Error(data.error?.message ?? '实车控制请求失败') as DriveRequestError
    error.status = response.status
    error.code = data.error?.code
    throw error
  }
  if (!['none', 'local', 'dispatcher'].includes(data.owner)
    || !['local', 'dispatcher', 'safety'].includes(data.role)
    || typeof data.MotorArmed !== 'boolean' || typeof data.SafetyHold !== 'boolean'
    || !Number.isInteger(data.left) || !Number.isInteger(data.right)) {
    throw new Error('车端状态不完整，请重新读取')
  }
  return data as DriveState
}

function schedule() {
  clearTimeout(timer)
  if (!disconnected.value && loggedIn.value && visible && !disposed && !busy.value && !stopping.value && !refreshInFlight) {
    const interval = state.value?.lease_id ? state.value.renew_after_ms ?? 250 : 650
    timer = setTimeout(refresh, interval)
  }
}

function publishMotion(next: DriveState) {
  emit('motion', {
    left: next.left,
    right: next.right,
    armed: next.MotorArmed,
    safetyHold: next.SafetyHold,
  })
}

function clearMotionTimer() {
  if (motionTimer !== undefined) {
    clearInterval(motionTimer)
    motionTimer = undefined
  }
  activeMotion = undefined
}

function startMotion(direction: { throttle: number; steer: number }) {
  if (!canDrive.value || busy.value || stopping.value) return
  clearMotionTimer()
  activeMotion = direction
  driveAction('motion', { throttle: direction.throttle, steer: direction.steer })
  motionTimer = setInterval(() => {
    if (!activeMotion || !canDrive.value || busy.value || stopping.value) return
    driveAction('motion', { throttle: activeMotion.throttle, steer: activeMotion.steer })
  }, 220)
}

function stopMotion() {
  if (!activeMotion) return
  clearMotionTimer()
  if (canDrive.value) driveAction('motion', { throttle: 0, steer: 0 })
}

function refresh() {
  if (!loggedIn.value || !visible || disposed || busy.value || stopping.value || refreshInFlight) return
  const lease = state.value?.lease_id
  refreshInFlight = update(lease ? { action: 'renew', lease_id: lease } : undefined).finally(() => {
    refreshInFlight = undefined
    schedule()
  })
}

async function submit(body: Action) {
  if (busy.value || stopping.value || !loggedIn.value || !visible || disposed) return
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

function withdrawOnExit(requestId: string, panel: string) {
  void exchange({ action: 'cancel_request', request_id: requestId }, true, panel).catch(() => {
    if (!disposed) message.value = '撤回未确认，请核对驾驶方'
  })
}

async function update(body?: Action) {
  const current = generation
  const panel = panelId
  try {
    const next = await exchange(body)
    if (current !== generation) {
      if (body?.action === 'request' && next.request_id) withdrawOnExit(next.request_id, panel)
      return
    }
    if (next.role === 'local') throw new Error('现场驾驶员请在平板输入驾驶码')
    state.value = next
    disconnected.value = false
    publishMotion(next)
    if (next.status === 'parking_unconfirmed') message.value = '停车待确认'
    else if (body?.action === 'release') message.value = '已交还，车端已停车锁定'
    else if (message.value === '停车待确认' || body && body.action !== 'renew') message.value = ''
  } catch (cause) {
    if (current !== generation) return
    const error = cause instanceof Error ? cause.message : '请求失败'
    const requestError = cause as DriveRequestError
    if (body?.action === 'renew' && requestError.status === 409 && requestError.code === 'CONFLICT') {
      // Another panel or the dispatch loop may be renewing the same lease.
      // Keep the current authority and let the normal refresh timer retry.
      return
    }
    if (error === '该车的控制操作正在处理') {
      if (body && body.action !== 'renew') message.value = error
      return
    }
    const stateBeforeLoginExpiry = state.value ? '驾控会话已失效，请重新输入驾驶码' : ''
    const hadLease = !!state.value?.lease_id
    const pending = state.value?.request_id
    if (pending && body?.action !== 'cancel_request') withdrawOnExit(pending, panel)
    state.value = undefined
    emit('motion', { left: 0, right: 0, armed: false, safetyHold: false })
    if (panelId) panelId = crypto.randomUUID()
    const requiresLogin = error === '请登录驾控' || error === '请先输入驾驶码' || error === '缺少有效的驾控凭据' || error === '缺少有效的驾控登录凭据' || error === '大屏凭据错误'
    loggedIn.value = !requiresLogin
    disconnected.value = !requiresLogin
    message.value = loggedIn.value ? error : stateBeforeLoginExpiry
    if (hadLease) void stop()
  }
}

async function changeSession(login: boolean) {
  if (busy.value || stopping.value || state.value?.lease_id || state.value?.request_id) return
  if (location.protocol !== 'https:') {
    message.value = '实车接管需要 HTTPS'
    return
  }
  busy.value = true
  generation += 1
  clearTimeout(timer)
  try {
    const headers = new Headers({ 'X-Drive-Panel': panelId })
    if (login) headers.set('Authorization', `Bearer ${accessCode.value.trim()}`)
    accessCode.value = ''
    const response = await fetch(endpoint('drive-session'), {
      method: login ? 'POST' : 'DELETE',
      headers,
      cache: 'no-store',
      redirect: 'error',
      signal: AbortSignal.timeout(5500),
    })
    if (!response.ok) {
      const data = await response.json()
      throw new Error(response.status === 401 ? '大屏凭据错误' : data.error?.message ?? '驾控服务不可用')
    }
    state.value = undefined
    loggedIn.value = login
    disconnected.value = false
    message.value = ''
    emit('motion', { left: 0, right: 0, armed: false, safetyHold: false })
  } catch (cause) {
    message.value = cause instanceof Error ? cause.message : '驾控服务不可用'
  } finally {
    busy.value = false
    refresh()
  }
}

function requestHandoff() {
  void submit({ action: 'request', request_id: crypto.randomUUID() })
}

function claimDispatcher() {
  void submit({ action: 'claim_dispatcher' })
}

function driveAction(action: string, extra: Action = {}) {
  const lease = state.value?.lease_id
  if (!lease) return
  void submit({ action, lease_id: lease, ...extra })
}

async function stop() {
  clearMotionTimer()
  emit('motion', { left: 0, right: 0, armed: false, safetyHold: false })
  if (stopping.value) return
  stopping.value = true
  clearTimeout(timer)
  const current = ++generation
  state.value = undefined
  message.value = '停车待确认'
  try {
    const parked = await exchange({ action: 'stop' }, true)
    if (current !== generation || disposed || !visible) return
    state.value = parked
    loggedIn.value = true
    disconnected.value = false
    message.value = parked.status === 'parking_unconfirmed' ? '停车待确认' : '车端已停车锁定'
  } catch {
    if (current !== generation) return
    disconnected.value = loggedIn.value
    message.value = '停车待确认 · 请联系现场'
  } finally {
    stopping.value = false
    schedule()
  }
}

function loseFocus() {
  if (!visible) return
  visible = false
  clearMotionTimer()
  emit('motion', { left: 0, right: 0, armed: false, safetyHold: false })
  clearTimeout(timer)
  if (state.value?.lease_id) void stop()
  else {
    if (state.value?.request_id) withdrawOnExit(state.value.request_id, panelId)
    generation += 1
  }
  // A pending approval must not give a backgrounded page driving authority on return.
  if (panelId) panelId = crypto.randomUUID()
  state.value = undefined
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
  if (location.protocol === 'https:' || props.pairing) {
    loggedIn.value = true
    refresh()
  }
  window.addEventListener('focus', regainFocus)
  window.addEventListener('pagehide', loseFocus)
  document.addEventListener('visibilitychange', visibilityChanged)
})
onUnmounted(() => {
  loseFocus()
  disposed = true
  emit('pinned', false)
  clearMotionTimer()
  clearTimeout(timer)
  window.removeEventListener('focus', regainFocus)
  window.removeEventListener('pagehide', loseFocus)
  document.removeEventListener('visibilitychange', visibilityChanged)
})
</script>

<template>
  <section aria-labelledby="field-drive-heading">
    <h2 id="field-drive-heading">实车台架 · {{ truckId }}</h2>
    <div v-if="pairing && visible" class="tablet-pin-panel" aria-label="平板驾驶码">
      <DrivePin :truck-id="truckId" :panel-id="panelId" />
    </div>
    <p>自动驾驶不可用 · 支持现场驾驶或大屏遥控</p>
    <p v-if="stopping" role="status">正在核对车端停车状态</p>
    <form v-else-if="!loggedIn && !pairing" class="driver-login" @submit.prevent="changeSession(true)">
      <label for="driver-token">驾控凭据</label>
      <input ref="passwordInput" id="driver-token" v-model="accessCode" type="password" autocomplete="off" :disabled="busy" />
      <button type="submit" :disabled="busy || !accessCode.trim()">进入驾控</button>
    </form>
    <div v-else-if="disconnected" class="view-buttons">
      <button type="button" @click="disconnected = false; refresh()">重新读取车况</button>
      <button type="button" @click="stop">停车并锁定</button>
      <button type="button" :disabled="busy" @click="changeSession(false)">退出驾控</button>
    </div>
    <p v-else-if="!state">正在同步车端状态…</p>
    <template v-else>
      <div class="operator">
        <span>{{ state.operator }} · {{ state.role === 'safety' ? '安全员' : '调度员' }}</span>
        <button v-if="!state.lease_id && !state.request_id" type="button" :disabled="busy"
          @click="changeSession(false)">退出驾控</button>
      </div>
      <p role="status">
        驾驶权 · {{ state.status === 'parking_unconfirmed' ? '停车待确认' : ownerLabels[state.owner] }}
        {{ canDrive ? '（本窗口）' : '' }}
      </p>
      <p>{{ state.SafetyHold ? '安全联锁' : state.MotorArmed ? '动力已解锁' : '动力已锁定' }}
        · 左轮 {{ state.left }}% / 右轮 {{ state.right }}%</p>
      <p class="keyboard">孪生位置按左右轮回读估算，仅用于动作同步</p>
      <p v-if="state.owner === 'none' && !state.SafetyHold && (state.status === 'none' || state.status === 'parking_unconfirmed')">
        {{ state.status === 'parking_unconfirmed' ? '车辆停车回读尚未确认，确认后才能取得控制权。' : state.role === 'dispatcher' ? '车辆已停车锁定，调度员可直接取得远程控制权。' : '现场人员可在平板取得驾驶权。' }}
      </p>
      <p v-if="state.request_id && !canDrive">已请求，等待现场驾驶员确认</p>
      <div class="view-buttons">
        <button v-if="state.request_id" type="button" :disabled="busy"
          @click="submit({ action: 'cancel_request', request_id: state.request_id })">撤回申请</button>
        <button v-else-if="state.role === 'dispatcher' && state.owner === 'none' && (state.status === 'none' || state.status === 'parking_unconfirmed')"
          type="button" :disabled="busy || state.SafetyHold || state.status === 'parking_unconfirmed'"
          :title="state.status === 'parking_unconfirmed' ? '等待车辆确认已停车' : undefined"
          @click="claimDispatcher">{{ state.status === 'parking_unconfirmed' ? '取得远程控制权（等待停车确认）' : '取得远程控制权' }}</button>
        <button v-else-if="state.role === 'dispatcher' && state.owner === 'local'" type="button"
          :disabled="busy || state.status !== 'local' || state.SafetyHold" @click="requestHandoff">请求接管</button>
        <button v-if="canDrive" type="button" :disabled="busy || state.MotorArmed"
          @click="driveAction('arm')">解锁动力</button>
        <button v-if="canDrive" type="button" :disabled="busy" @click="driveAction('release')">交还控制权</button>
        <button v-if="state.role === 'safety' && state.SafetyHold" type="button" :disabled="busy"
          @click="submit({ action: 'clear_hold' })">解除安全联锁</button>
        <button class="park" type="button" @click="stop">停车并锁定</button>
      </div>
      <div v-if="canDrive && state.MotorArmed" class="view-buttons">
        <button v-for="direction in directions" :key="direction.label" type="button" :disabled="busy"
          @pointerdown="startMotion(direction)" @pointerup="stopMotion" @pointercancel="stopMotion"
          @pointerleave="stopMotion" @keydown.space.prevent="startMotion(direction)" @keyup.space.prevent="stopMotion">
          按住{{ direction.label }}
        </button>
      </div>
    </template>
    <Teleport v-if="pairing && mapPin && !visible" :to="mapPin">
      <DrivePin :truck-id="truckId" :panel-id="panelId" />
    </Teleport>
    <p v-if="message" role="status">{{ message }}</p>
  </section>
</template>

<style scoped>
.operator { display: flex; align-items: center; justify-content: space-between; gap: .5rem; }
.park { border-color: #ff9a87; color: #ffb8ab; }
.driver-login { display: grid; gap: .5rem; }
.driver-login input { min-width: 0; font: inherit; color: inherit; background: transparent; border: 1px solid currentColor; border-radius: .2rem; padding: .4rem; }
.tablet-pin-panel { margin: .5rem 0; }
</style>

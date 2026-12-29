<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { formatBuzzerState, formatFirmwareReceipt, formatTransmission, readBenchStatus, sendCanCommand, sendHoldRequest } from './benchApi'
import type { ActuatorMode, AmbientState, BenchStatus, CanCommand, CommandResult, CommandStatus, HoldStatus, Mode } from './benchApi'

type LogStatus = CommandStatus | 'cancelled'

interface LogEntry {
  id: number
  recordedAt: Date
  command: string
  frame: CommandResult['frame'] | null
  receipt: string
  transmission: string
  status: LogStatus
  error: string | null
}

interface DriveGesture {
  mode: Mode
  direction: 1 | -1
  input: number | string
  id?: string
  released: boolean
  lockAfterParking: boolean
  releaseRequest?: Promise<HoldStatus | null>
}

const pageSize = 50
const historyLimit = 2000
const localTime = new Intl.DateTimeFormat('zh-CN', {
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  fractionalSecondDigits: 3,
  hourCycle: 'h23',
})

const statusLabels: Record<LogStatus, string> = {
  simulated: '虚拟执行',
  adapter_accepted: '适配器已受理',
  firmware_confirmed: '固件已确认',
  confirmation_failed: '未获固件确认（执行未知）',
  error: '命令未获确认',
  cancelled: '已结束（未启动）',
}

const mode = ref<Mode>('virtual')
const benches = ref<Record<Mode, BenchStatus | null>>({ virtual: null, hardware: null })
const busy = ref(false)
const error = ref('')
const history = ref<Record<Mode, LogEntry[]>>({ virtual: [], hardware: [] })
const search = ref('')
const resultFilter = ref<LogStatus | 'all'>('all')
const page = ref(1)
const logScroll = ref<HTMLElement | null>(null)
let nextLogId = 0

const selected = computed(() => benches.value[mode.value])
const ambient = computed(() => selected.value?.ambient_light)
const buzzerState = computed(() => formatBuzzerState(selected.value))
const buzzerPending = ref(false)
const throttle = ref<number | ''>(0)
const steer = ref<number | ''>(0)
const ttl = ref<number | ''>(5)
const actuatorMode = ref<ActuatorMode>('IDLE')
const alarm = ref(false)
const speedLimit = ref<number | ''>(100)
const inRange = (value: number | '', min: number, max: number): value is number =>
  typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max
const parkLabel = '停车并解锁'
const lockLabel = '停车并锁定'
const applyDriveLabel = '解锁并应用设置'
const motionValid = computed(() => inRange(throttle.value, -100, 100)
  && inRange(steer.value, -100, 100) && inRange(ttl.value, 1, 20))
const drive = shallowRef<DriveGesture | null>(null)
const holdMessage = ref('')
const blocked = computed(() => busy.value || drive.value !== null)
const canHold = computed(() => !blocked.value && selected.value?.hold_available === true
  && (mode.value === 'hardware' || selected.value.armed === true)
  && inRange(throttle.value, -100, 100) && throttle.value !== 0 && inRange(steer.value, -100, 100))
const modeHistory = computed(() => history.value[mode.value])
const filteredHistory = computed(() => {
  const query = search.value.trim().toLowerCase()
  return modeHistory.value.filter((entry) => {
    if (resultFilter.value !== 'all' && entry.status !== resultFilter.value) return false
    if (!query) return true
    const frame = entry.frame ? `${entry.frame.id}#${entry.frame.data}` : ''
    return `${entry.command} ${frame} ${statusLabels[entry.status]} ${entry.error ?? ''}`
      .toLowerCase()
      .includes(query)
  })
})
const pageCount = computed(() => Math.max(1, Math.ceil(filteredHistory.value.length / pageSize)))
const pageRows = computed(() => {
  const start = (page.value - 1) * pageSize
  return filteredHistory.value.slice(start, start + pageSize)
})

function showPage(next: number) {
  page.value = next
  void nextTick(() => {
    if (logScroll.value) logScroll.value.scrollTop = 0
  })
}

watch([mode, search, resultFilter], () => showPage(1))
watch(pageCount, (count) => {
  if (page.value > count) showPage(count)
})

function addLog(target: Mode, entry: Omit<LogEntry, 'id' | 'recordedAt'>) {
  const entries = history.value[target]
  entries.unshift({ ...entry, id: ++nextLogId, recordedAt: new Date() })
  if (entries.length > historyLimit) entries.pop()
}

onMounted(async () => {
  window.addEventListener('blur', releaseDrive)
  window.addEventListener('pagehide', releaseDrive)
  document.addEventListener('visibilitychange', releaseWhenHidden)
  try {
    benches.value = await readBenchStatus()
  } catch {
    error.value = '无法连接 CAN 测试工具。请运行 CAN 模拟器的启动脚本。'
  }
})

onBeforeUnmount(() => {
  releaseDrive()
  window.removeEventListener('blur', releaseDrive)
  window.removeEventListener('pagehide', releaseDrive)
  document.removeEventListener('visibilitychange', releaseWhenHidden)
})

function selectMode(next: Mode) {
  mode.value = next
  error.value = ''
  holdMessage.value = ''
}

function setAmbient(state: AmbientState) {
  void submit({ kind: 'ambient', state }, state === 'on' ? '开灯' : '关灯')
}

async function setBuzzer(enabled: boolean) {
  buzzerPending.value = true
  try {
    await submit({ kind: 'buzzer', enabled }, enabled ? '开启蜂鸣器' : '关闭蜂鸣器')
  } finally {
    buzzerPending.value = false
  }
}

function lockMotor() {
  if (drive.value) {
    drive.value.lockAfterParking = true
    releaseDrive()
    return
  }
  void submit({ kind: 'motion', armed: false, throttle: 0, steer: 0, ttl_100ms: 1 }, lockLabel)
}

function stopMotor() {
  if (drive.value) {
    releaseDrive()
    return
  }
  void submit({ kind: 'motion', armed: true, throttle: 0, steer: 0, ttl_100ms: 1 }, parkLabel)
}

function releaseWhenHidden() {
  if (document.hidden) releaseDrive()
}

function requestParking(gesture: DriveGesture) {
  if (gesture.id && !gesture.releaseRequest) {
    gesture.releaseRequest = sendHoldRequest(gesture.mode, { action: 'release', id: gesture.id }).catch(() => null)
  }
  return gesture.releaseRequest
}

function releaseDrive() {
  const gesture = drive.value
  if (!gesture || gesture.released) return
  gesture.released = true
  holdMessage.value = '正在停车，等待回读…'
  void requestParking(gesture)
}

function startPointer(event: PointerEvent, direction: 1 | -1) {
  if (!canHold.value || event.button !== 0 || !event.isPrimary) return
  const button = event.currentTarget as HTMLButtonElement
  button.setPointerCapture(event.pointerId)
  beginDrive(direction, event.pointerId)
}

function startKey(event: KeyboardEvent, direction: 1 | -1) {
  if (event.key !== ' ' && event.key !== 'Enter') return
  event.preventDefault()
  if (!event.repeat && canHold.value) beginDrive(direction, event.key)
}

function releaseInput(input: number | string) {
  if (drive.value?.input === input) releaseDrive()
}

function beginDrive(direction: 1 | -1, input: number | string) {
  if (!canHold.value || typeof throttle.value !== 'number' || typeof steer.value !== 'number') return
  const gesture: DriveGesture = { mode: mode.value, direction, input, released: false, lockAfterParking: false }
  drive.value = gesture
  error.value = ''
  holdMessage.value = '正在建立长按控制…'
  void runDrive(gesture, Math.abs(throttle.value) * direction, steer.value)
}

const waitForHoldPoll = () => new Promise<void>((resolve) => window.setTimeout(resolve, 80))
const holdEnded = (phase: HoldStatus['phase']) => phase === 'stopped' || phase === 'error'

async function runDrive(gesture: DriveGesture, speed: number, turn: number) {
  const command = gesture.direction === 1 ? '按住前进' : '按住后退'
  let result: HoldStatus | undefined
  let failure = ''
  try {
    result = await sendHoldRequest(gesture.mode, { action: 'start', throttle: speed, steer: turn })
    const id = gesture.id = result.id
    while (!gesture.released && !holdEnded(result.phase) && result.phase !== 'parking') {
      try {
        result = await sendHoldRequest(gesture.mode, { action: 'renew', id })
      } catch {
        releaseDrive()
        break
      }
      if (!gesture.released && result.phase === 'holding') {
        holdMessage.value = gesture.mode === 'virtual'
          ? `虚拟设备 · ${command}`
          : `STM32 已回读 ${result.confirmed} 条动力帧`
      }
      if (!gesture.released && result.phase !== 'parking' && !holdEnded(result.phase)) await waitForHoldPoll()
    }
    if (!holdEnded(result.phase)) {
      holdMessage.value = '正在停车，等待回读…'
      result = await requestParking(gesture) ?? result
      const deadline = performance.now() + 2200
      while (!holdEnded(result.phase) && performance.now() < deadline) {
        await waitForHoldPoll()
        result = await sendHoldRequest(gesture.mode, { action: 'status', id })
      }
    }
    failure = result.error ?? (holdEnded(result.phase) ? '' : '停车回读超时，请确认实物状态。')
  } catch (cause) {
    failure = gesture.id ? '连接中断，续发已停止，停车回读未确认。'
      : cause instanceof Error ? cause.message : '无法开始长按控制。'
    void requestParking(gesture)
  } finally {
    const parked = !!result?.parked
    const receipt = parked ? result?.firmware ?? null : null
    holdMessage.value = failure ? '' : parked ? '已停车' : '长按已结束'
    error.value = failure
    addLog(gesture.mode, {
      command, frame: null, error: failure || null, receipt: formatFirmwareReceipt(receipt),
      status: failure ? (result?.sent ? 'confirmation_failed' : 'error')
        : !parked ? 'cancelled' : gesture.mode === 'virtual' ? 'simulated' : 'firmware_confirmed',
      transmission: gesture.mode === 'hardware' && result?.sent
        ? `适配器受理 ${result.sent} 条动力帧 · STM32 回读 ${result.confirmed} 条`
        : '',
    })
    drive.value = null
    if (gesture.lockAfterParking) {
      lockMotor()
    } else {
      try {
        benches.value = await readBenchStatus()
      } catch {
        error.value ||= '无法刷新 CAN 状态。'
      }
    }
  }
}

function testMotion() {
  if (!inRange(throttle.value, -100, 100) || !inRange(steer.value, -100, 100) || !inRange(ttl.value, 1, 20)) return
  void submit({ kind: 'motion', armed: true, throttle: throttle.value, steer: steer.value, ttl_100ms: ttl.value }, applyDriveLabel)
}

function setActuator() {
  if (!inRange(speedLimit.value, 20, 100)) return
  void submit({ kind: 'actuator', actuator_mode: actuatorMode.value, alarm: alarm.value, speed_limit_pct: speedLimit.value }, `执行器 ${actuatorMode.value}`)
}

async function submit(request: CanCommand, command: string) {
  if (blocked.value || !selected.value) return
  const commandMode = mode.value
  busy.value = true
  error.value = ''
  try {
    const result = await sendCanCommand(commandMode, request)
    addLog(commandMode, { command, frame: result.frame, status: result.status, error: result.error,
      receipt: formatFirmwareReceipt(result.firmware), transmission: formatTransmission(result) })
    const commandBench = benches.value[commandMode]
    if (request.kind === 'buzzer' && commandBench) {
      Object.assign(commandBench, {
        buzzer_enabled: result.buzzer_enabled,
        buzzer_active: result.buzzer_active,
        buzzer_alarm_active: result.buzzer_alarm_active,
      })
    }
    error.value = result.error ?? ''
  } catch (cause) {
    const message = cause instanceof Error ? cause.message : '无法执行 CAN 命令。'
    error.value = message
    addLog(commandMode, { command, frame: null, status: 'error', error: message, receipt: '',
      transmission: commandMode === 'hardware' ? '发送状态未知' : '' })
  } finally {
    try {
      benches.value = await readBenchStatus()
    } catch {
      if (request.kind !== 'buzzer') benches.value[commandMode] = null
      error.value ||= '无法刷新 CAN 状态，请重新加载页面。'
    }
    busy.value = false
  }
}
</script>

<template>
  <main class="bench">
    <header class="heading">
      <h1>矿卡 CAN 测试工具</h1>
    </header>
    <div class="workspace">
      <aside class="panel control-panel" aria-label="CAN 操作">
        <section aria-labelledby="mode-title">
          <h2 id="mode-title">设备模式</h2>
          <div class="button-row" role="group" aria-labelledby="mode-title">
            <button type="button" :aria-pressed="mode === 'virtual'" :disabled="blocked || !benches.virtual" @click="selectMode('virtual')">虚拟设备</button>
            <button type="button" :aria-pressed="mode === 'hardware'" :disabled="blocked || !benches.hardware" @click="selectMode('hardware')">真实设备</button>
          </div>
          <p v-if="benches.virtual && !benches.hardware" class="state">启用真实设备需要在本机配置 CAN 适配器。</p>
        </section>
        <section aria-labelledby="ambient-title">
          <h2 id="ambient-title">氛围灯</h2>
          <p class="state" aria-live="polite">{{ ambient === 'on' ? '流水灯开启' : ambient === 'off' ? '已关闭' : '状态未确认' }}</p>
          <div class="button-row" role="group" aria-labelledby="ambient-title">
            <button type="button" :disabled="blocked || !selected" @click="setAmbient('off')">关灯</button>
            <button type="button" class="primary" :disabled="blocked || !selected" @click="setAmbient('on')">开灯</button>
          </div>
        </section>
        <section aria-labelledby="buzzer-title">
          <h2 id="buzzer-title">蜂鸣器</h2>
          <p class="state" aria-live="polite">
            <template v-if="buzzerPending">正在确认… · </template>{{ mode === 'virtual' ? '模拟' : '上次回读' }} · {{ buzzerState }}
          </p>
          <div class="button-row" role="group" aria-labelledby="buzzer-title">
            <button type="button" class="primary" :disabled="blocked || !selected" title="按固件节奏循环鸣响" @click="setBuzzer(true)">开启蜂鸣器</button>
            <button type="button" :disabled="blocked || !selected" title="结束手动鸣响请求" @click="setBuzzer(false)">关闭蜂鸣器</button>
          </div>
        </section>
        <section aria-labelledby="motion-title">
          <h2 id="motion-title">动力 · 1ABCDE02</h2>
          <p v-if="mode === 'virtual' && selected && !drive" class="state">
            {{ selected.armed ? '动力已解锁' : '动力已锁定' }} · 速度设定 {{ selected.throttle }}% · 转向 {{ selected.steer }}%
          </p>
          <p class="state">先点「停车并解锁」，再设置速度并按住方向按钮。松手停车，保持当前动力锁状态。</p>
          <p class="state">长按取速度的绝对值，单次发送按正负区分方向。现场急停请使用物理断电。</p>
          <form @submit.prevent="testMotion">
            <div class="control-fields">
              <label>速度设定（%）<input v-model.number="throttle" type="number" min="-100" max="100" step="1" required /></label>
              <label>转向（%）<input v-model.number="steer" type="number" min="-100" max="100" step="1" required /></label>
              <label>单次持续时间（× 100 毫秒）<input v-model.number="ttl" type="number" min="1" max="20" step="1" required /></label>
            </div>
            <div class="button-row" role="group" aria-label="按住控制方向">
              <button v-for="direction in ([1, -1] as const)" :key="direction" type="button" class="primary hold-button"
                :aria-pressed="drive?.direction === direction" :disabled="!canHold && drive?.direction !== direction"
                @pointerdown="startPointer($event, direction)" @pointerup="releaseInput($event.pointerId)"
                @pointercancel="releaseInput($event.pointerId)" @lostpointercapture="releaseInput($event.pointerId)"
                @keydown="startKey($event, direction)" @keyup="releaseInput($event.key)"
                @blur="drive?.direction === direction && releaseDrive()"
                @contextmenu.prevent>
                {{ direction === 1 ? '按住前进' : '按住后退' }}
              </button>
            </div>
            <p v-if="holdMessage" class="state">{{ holdMessage }}</p>
            <p v-if="selected && !selected.hold_available" class="state">长按控制需要 CAN 服务支持，并为真实设备配置 STM32 串口回读。</p>
            <div class="button-row">
              <button type="button" :disabled="busy || !selected" @click="stopMotor">{{ drive ? '停车' : parkLabel }}</button>
              <button type="button" :disabled="busy || !selected" @click="lockMotor">{{ lockLabel }}</button>
              <button type="submit" class="primary" :disabled="blocked || !selected || !motionValid">{{ applyDriveLabel }}</button>
            </div>
          </form>
        </section>
        <section aria-labelledby="actuator-title">
          <h2 id="actuator-title">执行器 · 1ABCDE03</h2>
          <p v-if="mode === 'virtual' && selected" class="state" aria-live="polite">
            {{ selected.actuator_mode }} · 执行器鸣响请求{{ selected.alarm ? '开启' : '关闭' }} · 限速 {{ selected.speed_limit_pct }}%
          </p>
          <p class="state">ALARM 锁定动力；切出 ALARM 后须重新解锁。</p>
          <form @submit.prevent="setActuator">
            <div class="control-fields">
              <label>动作<select v-model="actuatorMode">
                <option value="IDLE">IDLE 待机</option>
                <option value="LOAD">LOAD 装料</option>
                <option value="DUMP">DUMP 卸料</option>
                <option value="ALARM">ALARM 告警</option>
              </select></label>
              <label>限速 %<input v-model.number="speedLimit" type="number" min="20" max="100" step="1" required /></label>
              <label class="alarm-toggle"><input v-model="alarm" type="checkbox" /> 随执行器命令鸣响</label>
            </div>
            <button type="submit" class="primary actuator-submit" :disabled="blocked || !selected || !inRange(speedLimit, 20, 100)">下发动作与限速</button>
          </form>
        </section>
        <p v-if="mode === 'hardware'" class="state">面板不显示实时车况。适配器受理不等于执行；串口确认只表示固件接受了帧。</p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
      </aside>

      <section class="panel log-panel" aria-labelledby="history-title">
        <header class="log-header">
          <div class="log-heading">
            <h2 id="history-title">报文记录</h2>
            <p class="log-count" aria-live="polite">
              {{ mode === 'virtual' ? '虚拟设备' : '真实设备' }} · {{ filteredHistory.length }} / {{ modeHistory.length }} 条
            </p>
          </div>
          <div class="filters">
            <label class="search-field">
              <span>搜索报文</span>
              <input v-model="search" type="search" placeholder="命令、帧 ID、数据或错误" />
            </label>
            <label>
              <span>执行结果</span>
              <select v-model="resultFilter">
                <option value="all">全部结果</option>
                <option v-for="(label, status) in statusLabels" :key="status" :value="status">{{ label }}</option>
              </select>
            </label>
          </div>
        </header>

        <div ref="logScroll" class="table-wrap" role="region" aria-label="报文日志表格" tabindex="0">
          <table aria-labelledby="history-title">
            <thead>
              <tr>
                <th scope="col" class="time-column">时间</th>
                <th scope="col" class="command-column">命令</th>
                <th scope="col" class="id-column">帧 ID</th>
                <th scope="col" class="data-column">数据</th>
                <th scope="col">结果</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="entry in pageRows" :key="entry.id">
                <td><time :datetime="entry.recordedAt.toISOString()">{{ localTime.format(entry.recordedAt) }}</time></td>
                <td>{{ entry.command }}</td>
                <td><code>{{ entry.frame?.id ?? '—' }}</code></td>
                <td><code>{{ entry.frame?.data ?? '—' }}</code></td>
                <td class="result-cell">
                  <span class="result" :data-status="entry.status">{{ statusLabels[entry.status] }}</span>
                  <p v-if="entry.transmission" class="entry-receipt">{{ entry.transmission }}</p>
                  <p v-if="entry.receipt" class="entry-receipt"><code>{{ entry.receipt }}</code></p>
                  <p v-if="entry.error" class="entry-error">{{ entry.error }}</p>
                </td>
              </tr>
              <tr v-if="!pageRows.length">
                <td class="empty" colspan="5">{{ modeHistory.length ? '没有符合条件的报文' : busy ? '正在发送…' : '等待发送命令' }}</td>
              </tr>
            </tbody>
          </table>
        </div>

        <footer v-if="modeHistory.length" class="log-footer">
          <span>最新记录在前 · 每页 {{ pageSize }} 条</span>
          <nav class="pagination" aria-label="报文分页">
            <button type="button" :disabled="page === 1" @click="showPage(page - 1)">上一页</button>
            <span aria-live="polite">{{ page }} / {{ pageCount }}</span>
            <button type="button" :disabled="page === pageCount" @click="showPage(page + 1)">下一页</button>
          </nav>
        </footer>
      </section>
    </div>
  </main>
</template>

<style>
:root {
  color-scheme: light;
  font-family: Inter, "Microsoft YaHei UI", system-ui, sans-serif;
  color: #142833;
  background: #edf3f2;
}

body { margin: 0; }

.bench {
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: 1.25rem;
  height: 100dvh;
  min-height: 25rem;
  max-width: 100rem;
  margin: 0 auto;
  padding: clamp(1rem, 3vw, 2rem);
}

h1, h2, p { margin: 0; }
h1 { font-size: clamp(1.45rem, 3vw, 2rem); }
h2 { font-size: 1.05rem; }

.workspace {
  display: grid;
  grid-template-columns: 19rem minmax(0, 1fr);
  gap: 1rem;
  flex: 1;
  min-height: 0;
}

.panel {
  background: white;
  border: 1px solid #d3e1df;
  border-radius: 0.65rem;
}

.control-panel {
  min-height: 0;
  overflow-y: auto;
  padding: 1.1rem;
}

.control-fields { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0.55rem; margin-top: 0.65rem; }
.control-fields label { display: grid; gap: 0.2rem; font-size: 0.82rem; }
.control-fields input[type='number'], .control-fields select { width: 100%; padding: 0.25rem; }
.control-fields .alarm-toggle { display: flex; grid-column: 1 / -1; align-items: center; }
.alarm-toggle input { min-height: auto; }
.actuator-submit { width: 100%; margin-top: 0.5rem; }

.control-panel section + section { border-top: 1px solid #d3e1df; margin-top: 1rem; padding-top: 1rem; }
.state { margin-top: 0.4rem; color: #48616b; font-size: 0.9rem; }
.button-row { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0.5rem; margin-top: 0.75rem; }

button, input, select {
  box-sizing: border-box;
  min-height: 2.75rem;
  border: 1px solid #abbebc;
  border-radius: 0.4rem;
  background: white;
  color: inherit;
  font: inherit;
}

button {
  padding: 0.5rem 0.65rem;
  font-size: 0.875rem;
  cursor: pointer;
}

button[aria-pressed="true"] { background: #dbe8e7; border-color: #73a39e; color: #134e4a; }
button[aria-pressed="true"]:last-child { background: #fdeac0; border-color: #c78e39; color: #753c04; }
button.primary { border-color: #075e55; background: #075e55; color: white; }
.hold-button { touch-action: none; user-select: none; }
.hold-button.primary[aria-pressed="true"] { border-color: #087a70; background: #dbe8e7; color: #134e4a; }
button:disabled { opacity: 0.55; cursor: default; }
button:hover:not(:disabled) { filter: brightness(0.93); }
:focus-visible { outline: 2px solid #087a70; outline-offset: 2px; }
.error, .entry-error { color: #8f302a; overflow-wrap: anywhere; }
.error { margin-top: 1rem; font-size: 0.875rem; }

.log-panel {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}

.log-header { display: grid; gap: 0.9rem; padding: 1rem 1.1rem; }
.log-heading, .log-footer { display: flex; align-items: center; justify-content: space-between; gap: 0.5rem 1rem; flex-wrap: wrap; }
.log-count, .log-footer { color: #48616b; font-size: 0.82rem; font-variant-numeric: tabular-nums; }
.filters { display: flex; flex-wrap: wrap; gap: 0.75rem; }
.filters label { display: grid; gap: 0.35rem; color: #48616b; font-size: 0.82rem; }
.search-field { flex: 1 1 13rem; min-width: 0; }
.filters input, .filters select { min-width: 0; padding: 0.45rem 0.65rem; color: #142833; font-size: 0.9rem; }

.table-wrap {
  flex: 1 1 auto;
  min-height: 0;
  overflow: auto;
  overscroll-behavior: contain;
  border-top: 1px solid #d3e1df;
  border-radius: 0 0 0.6rem 0.6rem;
}

.table-wrap:focus-visible { outline-offset: -2px; }
table { width: 100%; border-collapse: separate; border-spacing: 0; white-space: nowrap; font-size: 0.875rem; }
td, th { border-bottom: 1px solid #e0e9e8; padding: 0.65rem 0.85rem; text-align: left; }
td { vertical-align: top; }
th { position: sticky; top: 0; z-index: 1; background: #edf3f2; color: #48616b; font-weight: 600; }
tbody tr:nth-child(even) { background: #f7faf9; }
tbody tr:hover { background: #edf6f4; }
code, time { font-family: "IBM Plex Mono", Consolas, monospace; }
.time-column { min-width: 7rem; }
.command-column { min-width: 3rem; }
.id-column { min-width: 5rem; }
.data-column { min-width: 4rem; }
.result-cell { width: 100%; }
.result { display: inline-block; padding: 0.15rem 0.45rem; border-radius: 0.35rem; background: #e9efee; color: #324c55; font-size: 0.8rem; }
.result[data-status="firmware_confirmed"] { background: #ddf3e8; color: #165c40; }
.result[data-status="adapter_accepted"] { background: #e2eff8; color: #245677; }
.result[data-status="confirmation_failed"] { background: #fdeac0; color: #753c04; }
.result[data-status="error"] { background: #fbe9e6; color: #8f302a; }
.entry-receipt, .entry-error { max-width: 28rem; margin-top: 0.3rem; white-space: normal; }
.entry-receipt { color: #48616b; font-size: 0.8rem; }
td.empty { padding: 2rem 1rem; border-bottom: 0; color: #48616b; text-align: center; }
.log-footer { border-top: 1px solid #d3e1df; padding: 0.6rem 1rem; }
.pagination { display: flex; align-items: center; gap: 0.65rem; }
.pagination button { min-height: 2.15rem; font-size: 0.82rem; }

@media (max-width: 54rem) {
  .bench { height: auto; min-height: 100dvh; }
  .workspace { grid-template-columns: minmax(0, 1fr); }
  .log-panel { min-height: 22rem; height: 65dvh; }
}
</style>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, useTemplateRef } from 'vue'
import type { ActuatorMode, EdgePolicy } from '../contracts'
import { lampStates } from '../dispatch/model'
import { mountBenchScene } from './scene'
import { applyBenchCommand, benchEnvironment, createBench, stepBench, stopBench } from './vehicle'

const host = useTemplateRef('host')
const state = ref(createBench(performance.now()))
const formatTime = (time: number) => new Date(performance.timeOrigin + time).toLocaleTimeString('zh-CN', { hour12: false })
const log = ref<{ label: string; command: string; status: string; code: number; at: number; output: string }[]>([])
const sceneError = ref(false)
const values = computed(() => state.value.values)
const lamps = computed(() => lampStates(values.value.LampMask))
const onOff = (value?: boolean) => value ? '开启' : '关闭'
let scene: ReturnType<typeof mountBenchScene> | undefined
let frame = 0
let last = performance.now()

function send(label: string, command: Parameters<typeof applyBenchCommand>[1]) {
  const now = performance.now()
  const receipt = applyBenchCommand(state.value, command, now)
  const output = {
    CarEnable: 'MotorArmed=' + values.value.MotorArmed,
    VehicleMotion: 'SpeedPct=' + values.value.SpeedPct + '%',
    AmbientStrip: 'AmbientOn=' + values.value.AmbientOn,
    ActuatorAction: 'ActuatorMode=' + values.value.ActuatorMode + ' · SafetyHold=' + values.value.SafetyHold,
    BuzzerControl: 'BuzzerActive=' + values.value.BuzzerActive,
    EdgePolicy: '限速 ' + state.value.policy.speed_limit_pct + '% · LampMask=' + values.value.LampMask + ' · FanPct=' + values.value.FanPct + '%',
  }[command.name]
  log.value = [{ label, command: command.name, status: receipt.text, code: receipt.code, at: now, output }, ...log.value].slice(0, 6)
}

function motion(label: string, throttle: number, steer: number) {
  send(label, { name: 'VehicleMotion', paras: { throttle, steer, duration_ms: throttle ? 500 : 100 } })
}

function action(label: string, mode: ActuatorMode) {
  send(label, { name: 'ActuatorAction', paras: { mode, alarm: mode === 'ALARM' } })
}

function setPolicy(update: Partial<EdgePolicy>) {
  send('更新策略', { name: 'EdgePolicy', paras: { ...state.value.policy, ...update } })
}

function limit(event: Event) {
  setPolicy({ speed_limit_pct: Number((event.target as HTMLInputElement).value) })
}

function setEnvironment(light: number, temperature: number) {
  benchEnvironment(state.value, light, temperature, performance.now())
}

function reset() {
  state.value = createBench(performance.now())
  log.value = []
}

function clearInput() {
  if (state.value.motion.until) stopBench(state.value, performance.now(), '离开操作页面，输出归零')
}

function onVisibility() {
  if (document.hidden) clearInput()
}

onMounted(() => {
  try {
    if (host.value) scene = mountBenchScene(host.value)
  } catch {
    sceneError.value = true
  }
  function draw(now: number) {
    stepBench(state.value, last, now)
    last = now
    scene?.draw(state.value, now)
    frame = requestAnimationFrame(draw)
  }
  frame = requestAnimationFrame(draw)
  window.addEventListener('blur', clearInput)
  window.addEventListener('pagehide', clearInput)
  document.addEventListener('visibilitychange', onVisibility)
})

onUnmounted(() => {
  clearInput()
  cancelAnimationFrame(frame)
  scene?.dispose()
  window.removeEventListener('blur', clearInput)
  window.removeEventListener('pagehide', clearInput)
  document.removeEventListener('visibilitychange', onVisibility)
})
</script>

<template>
  <header class="bench-header">
    <a class="brand" href="./">智慧矿卡</a>
    <nav aria-label="大屏工作区">
      <a href="./bench.html" aria-current="page">单车台架</a>
      <a href="./north.html">北采区演练</a>
      <a href="./">开放矿区</a>
    </nav>
  </header>
  <main>
    <div class="heading">
      <div><h1>单车台架</h1><p>目标车辆 BENCH-01 · 浏览器仿真</p></div>
      <span class="source">离线仿真</span>
    </div>
    <div class="bench-layout">
      <section class="bench-view" aria-label="台架场景">
        <div ref="host" class="scene"></div>
        <p v-if="sceneError" class="scene-overlay" role="alert">三维场景未加载，控制和读数仍可操作</p>
        <p v-else class="scene-overlay">拖动旋转 · 滚轮缩放</p>
        <div class="speed"><strong>{{ state.speedKmh.toFixed(1) }}</strong> km/h</div>
        <button class="reset" type="button" @click="reset">复位仿真</button>
      </section>
      <aside aria-label="台架控制和读数">
        <section class="readback">
          <h2>当前车况</h2>
          <p class="timestamp">浏览器仿真回读 · {{ formatTime(state.observedAt) }}</p>
          <dl>
            <div><dt>动力</dt><dd>{{ values.MotorArmed ? '已解锁' : '已锁定' }}</dd></div>
            <div><dt>输出 SpeedPct</dt><dd>{{ values.SpeedPct }}%</dd></div>
            <div><dt>安全联锁</dt><dd :class="{ warning: values.SafetyHold }">{{ values.SafetyHold ? '已锁存' : '已解除' }}</dd></div>
            <div><dt>装卸模式</dt><dd>{{ values.ActuatorMode }}</dd></div>
            <div><dt>氛围灯 / 前照灯</dt><dd>{{ onOff(values.AmbientOn) }} / {{ onOff(lamps.headlight) }}</dd></div>
            <div><dt>蜂鸣器 / 风扇</dt><dd>{{ values.BuzzerActive ? '鸣响' : '静音' }} / {{ values.FanPct }}%</dd></div>
          </dl>
          <p v-if="state.stopReason" class="timestamp" role="status">{{ state.stopReason }}</p>
        </section>
        <section>
          <h2>动力</h2>
          <div class="buttons">
            <button type="button" @click="send('解锁动力', { name: 'CarEnable', paras: { armed: true } })">解锁动力</button>
            <button type="button" @click="motion('前进', 60, 0)">前进</button>
            <button type="button" @click="motion('倒车', -60, 0)">倒车</button>
            <button type="button" @click="motion('左转', 60, -80)">左转</button>
            <button type="button" @click="motion('右转', 60, 80)">右转</button>
            <button type="button" @click="motion('停车', 0, 0)">停车</button>
            <button type="button" class="danger" @click="send('急停锁定', { name: 'CarEnable', paras: { armed: false } })">急停锁定</button>
          </div>
        </section>
        <section>
          <h2>灯光</h2>
          <button type="button" :aria-pressed="values.AmbientOn" @click="send('氛围灯', { name: 'AmbientStrip', paras: { on: !values.AmbientOn } })">{{ values.AmbientOn ? '关闭氛围灯' : '开启氛围灯' }}</button>
        </section>
        <section>
          <h2>装卸与告警</h2>
          <div class="buttons">
            <button type="button" @click="action('装料', 'LOAD')">装料</button>
            <button type="button" @click="action('卸料', 'DUMP')">卸料</button>
            <button type="button" class="danger" @click="action('告警联锁', 'ALARM')">告警联锁</button>
            <button type="button" @click="action('解除联锁 / 待命', 'IDLE')">{{ values.SafetyHold ? '解除联锁' : '结束装卸' }}</button>
            <button type="button" :aria-pressed="values.BuzzerEnabled" @click="send('蜂鸣器', { name: 'BuzzerControl', paras: { enabled: !values.BuzzerEnabled } })">{{ values.BuzzerEnabled ? '关闭蜂鸣器' : '开启蜂鸣器' }}</button>
          </div>
        </section>
        <section>
          <h2>边缘策略</h2>
          <div class="buttons">
            <button type="button" :aria-pressed="state.policy.auto_headlight" @click="setPolicy({ auto_headlight: !state.policy.auto_headlight })">自动前照灯</button>
            <button type="button" :aria-pressed="state.policy.auto_fan" @click="setPolicy({ auto_fan: !state.policy.auto_fan })">自动风扇</button>
            <button type="button" :aria-pressed="values.LightPct < 30" @click="setEnvironment(values.LightPct < 30 ? 65 : 10, values.Temp)">低照度</button>
            <button type="button" :aria-pressed="values.Temp >= 38" @click="setEnvironment(values.LightPct, values.Temp >= 38 ? 32 : 42)">高温</button>
          </div>
          <label>限速 {{ state.policy.speed_limit_pct }}% <input type="range" min="20" max="100" step="5" :value="state.policy.speed_limit_pct" @change="limit"></label>
          <p class="timestamp">光照 {{ values.LightPct }}% · 温度 {{ values.Temp }} °C</p>
        </section>
        <section>
          <h2>最近操作</h2>
          <p v-if="!log.length" class="timestamp">等待操作</p>
          <ol aria-live="polite">
            <li v-for="entry in log" :key="entry.at">
              <div><strong>{{ entry.label }}</strong> <time>{{ formatTime(entry.at) }}</time></div>
              <div :class="{ warning: entry.code !== 0 }">{{ entry.command }} · {{ entry.code ? '拒绝 ' + entry.code + ' · ' : '' }}{{ entry.status }}</div>
              <div class="timestamp">{{ entry.output }}</div>
            </li>
          </ol>
        </section>
      </aside>
    </div>
  </main>
</template>

<style>
* { box-sizing: border-box }
body { margin: 0; background: #0c171e; color: #edf4f8; font: 15px/1.5 "Instrument Sans", "Microsoft YaHei", sans-serif }
.bench-header { display: flex; align-items: center; justify-content: space-between; gap: 16px; padding: 12px clamp(16px, 4vw, 52px); border-bottom: 1px solid #29414d }
.bench-header a { color: #b7c9d2; text-decoration: none; padding: 6px 8px }
.bench-header .brand { color: #f1fafc; font-weight: 700 }
.bench-header nav, .buttons { display: flex; flex-wrap: wrap; gap: 6px }
.bench-header a[aria-current], .source { color: #7fe4d3 }
main { max-width: 1600px; margin: auto; padding: 20px clamp(16px, 4vw, 52px) }
.heading { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px }
h1 { font-size: 28px; margin: 0 }
h2 { font-size: 15px; margin: 0 0 8px }
p { margin: 4px 0 }
.heading p, dt, .timestamp, time { color: #a8bdc9; font-size: 12px }
.bench-layout { display: grid; grid-template-columns: minmax(0, 1fr) minmax(320px, 385px); gap: 16px; align-items: start }
.bench-view { height: clamp(440px, 74vh, 800px); position: sticky; top: 12px; overflow: hidden; background: #152630; border: 1px solid #29414d; border-radius: 10px }
.scene, .scene canvas { position: absolute; width: 100%; height: 100%; inset: 0 }
.scene canvas { touch-action: none }
.scene-overlay, .speed, .reset { position: absolute; padding: 7px 10px; background: #12232dea; border-radius: 6px }
.scene-overlay { top: 10px; left: 12px }
.speed { bottom: 12px; left: 12px }
.speed strong { font-size: 25px; font-variant-numeric: tabular-nums }
.reset { bottom: 12px; right: 12px }
aside { background: #142630; border: 1px solid #29414d; border-radius: 10px }
aside section { padding: 12px 14px; border-bottom: 1px solid #29414d }
aside section:last-child { border-bottom: 0 }
dl { margin: 8px 0; display: grid; grid-template-columns: 1fr 1fr; gap: 6px }
dd { margin: 0; font-variant-numeric: tabular-nums }
button { background: #203844; border: 1px solid #38535f; color: inherit; padding: 5px 8px; border-radius: 5px; font: inherit; cursor: pointer }
button:hover, button[aria-pressed=true] { background: #2c535a; border-color: #6bbeb3 }
.warning, .danger { color: #ffb2a7 }
.danger { border-color: #82514e }
label { display: flex; align-items: center; gap: 10px; margin-top: 8px }
input { accent-color: #7fe4d3 }
ol { list-style: none; padding: 0; margin: 0 }
li { padding: 6px 0; border-top: 1px solid #29414d; font-size: 12px }
time { float: right }
@media (max-width: 820px) {
  .bench-layout { grid-template-columns: 1fr }
  .bench-view { position: relative; top: 0; height: 48vh; min-height: 240px }
}
</style>

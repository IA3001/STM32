<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { release, rehearsal, route, tick, type Lane } from './dispatch'
import { createNorthScene } from './scene'
import { startNorthScript, stepNorthScript } from './script'

const state = ref(rehearsal())
const root = ref<HTMLElement>()
const mode = ref(new URLSearchParams(location.search).get('mode') === 'manual' ? 'manual' : 'script')
const script = ref<ReturnType<typeof startNorthScript>>()
const speed = ref(mode.value === 'manual' ? 1 : 4)
const paused = ref(false)
const completed = computed(() => script.value?.stage === '演练完成')
const elapsed = ref(0)
const error = ref(false)
const lanes: Lane[] = ['MAIN', 'BYPASS']
const phases: Record<string,string> = {
  IDLE: '待命', TO_LOAD: '前往装料', LOADING: '正在装料', WAIT_DRIVER: '等待司机确认',
  HAULING: '重载运输', WAIT_ROUTE: '路口等待', WAIT_UNLOAD: '等待卸料位', DUMPING: '正在卸料', RETURN: '空车返场',
}
const best = computed(() => route('FORK','UNLOAD',state.value.closed))
let view: Awaited<ReturnType<typeof createNorthScene>> | undefined
let frame = 0
let stopped = false
let last = 0

function reset() {
  script.value = undefined
  state.value = rehearsal()
  elapsed.value = 0
  speed.value = mode.value === 'manual' ? 1 : 4
  paused.value = false
}

function setMode(next: 'script' | 'manual') {
  if (next === mode.value) return
  mode.value = next
  reset()
}

function start() {
  elapsed.value = 0
  paused.value = false
  script.value = startNorthScript()
  state.value = script.value.mine
}

function run(now: number) {
  const dt = last ? Math.min(0.25, (now - last) / 1000) * speed.value : 0
  last = now
  if (!paused.value) {
    if (mode.value === 'manual') {
      elapsed.value += dt
      tick(state.value, dt)
    } else if (script.value && !completed.value) {
      elapsed.value = stepNorthScript(script.value, dt)
    }
  }
  view?.draw(state.value)
  frame = requestAnimationFrame(run)
}

function leave() {
  cancelAnimationFrame(frame)
  reset()
}

function restore(event: PageTransitionEvent) {
  if (!event.persisted || stopped) return
  last = 0
  frame = requestAnimationFrame(run)
}

onMounted(async () => {
  window.addEventListener('pagehide', leave)
  window.addEventListener('pageshow', restore)
  frame = requestAnimationFrame(run)
  try {
    view = await createNorthScene(root.value!)
    if (stopped) return view.dispose()
  } catch {
    error.value = true
  }
})
onUnmounted(() => {
  stopped = true
  leave()
  window.removeEventListener('pagehide', leave)
  window.removeEventListener('pageshow', restore)
  view?.dispose()
})
</script>

<template>
  <header>
    <a href="./">← 开放矿区</a>
    <h1>{{ mode === 'manual' ? '手动演练' : '脚本演练' }} · 北采区</h1>
    <span>离线仿真</span>
    <span>本地时钟 {{ Math.floor(elapsed) }} s</span>
  </header>
  <main>
    <section ref="root" class="map">
      <div class="hint">{{ error ? '三维场景未加载，仍可演练调度' : '拖动旋转 · 滚轮缩放' }}</div>
      <div class="toolbar">
        <button v-if="mode === 'script'" class="primary" :disabled="!!script && !completed" @click="start">{{ completed ? '重新开始' : '开始演练' }}</button>
        <button :disabled="mode === 'script' && (!script || completed)" @click="paused = !paused">{{ paused ? '继续' : '暂停' }}</button>
        <button v-for="n in [1, 4, 8]" :key="n" :aria-pressed="speed === n" @click="speed = n">{{ n }}×</button>
        <button @click="reset">重置</button>
      </div>
    </section>
    <aside>
      <nav aria-label="北采区演练方式">
        <button :aria-pressed="mode === 'script'" @click="setMode('script')">脚本演练</button>
        <button :aria-pressed="mode === 'manual'" @click="setMode('manual')">手动演练</button>
      </nav>
      <section v-if="mode === 'script'" class="script-summary">
        <h2>封路绕行运石</h2>
        <p>目标车辆 {{ script?.truckId ?? 'DEMO-01' }} · 北采区演练</p>
        <div class="row">
          <strong role="status">{{ script?.stage ?? '等待开始' }}</strong>
          <span v-if="paused && script">已暂停</span>
        </div>
        <ol v-if="script" aria-label="脚本触发事件">
          <li v-for="event in [...script.events].reverse()" :key="event.stage">
            <time>{{ event.at.toFixed(1) }} s</time> {{ event.stage }}
          </li>
        </ol>
      </section>
      <h2>运石队列</h2>
      <div class="row">
        <span>待派 {{ state.pending }}　已卸 {{ state.done }}</span>
        <button v-if="mode === 'manual'" class="primary" @click="state.pending++">＋ 新增任务</button>
      </div>
      <p>按最早到达时间派车。装料位和卸料位各容纳一辆车。</p>
      <h2>岔路口 → 卸料区</h2>
      <label v-for="lane in lanes" :key="lane">
        <i :class="lane"></i>{{ lane === 'MAIN' ? '主路' : '绕行' }}
        <span>{{ route('FORK','UNLOAD',lanes.filter(l => l !== lane))?.seconds }} s</span>
        <input v-model="state.closed" :disabled="mode === 'script'" type="checkbox" :value="lane">封闭
      </label>
      <p>{{ best ? '建议' + (best.path[1] === 'MAIN' ? '走主路' : '绕行') + ' · ' + best.seconds + ' 秒' : '双路封闭 · 在岔路口等待' }}，在途车辆驶完当前路段。</p>
      <article v-for="car in state.trucks" :key="car.id">
        <div class="row"><b>{{ car.id }}</b><span>{{ phases[car.phase] }}</span></div>
        <progress :value="car.progress" max="1" />
        <small v-if="car.phase !== 'IDLE'">任务 {{ car.job }} · {{ car.node }} {{ car.next ? '→ '+car.next : '' }}</small>
        <small v-else>至装料区 {{ route(car.home,'LOAD',[])?.seconds }} 秒</small>
        <template v-if="mode === 'manual' && car.phase === 'WAIT_DRIVER'">
          <label><input v-model="car.clear" type="checkbox">已确认人员撤离、通道清空</label>
          <button class="primary" :disabled="!car.clear" @click="release(car)">司机确认发车</button>
        </template>
      </article>
    </aside>
  </main>
</template>

<style>
* {box-sizing:border-box}
body {margin:0;background:#0a151c;color:#eef6fb;font:15px/1.55 system-ui,sans-serif}
header,.row,.toolbar,label {display:flex;align-items:center;gap:12px}
header {padding:16px 24px;background:#12242e;flex-wrap:wrap}
h1 {font-size:21px;margin:0 auto 0 12px}
a,b,header span {color:#7fe4d3;text-decoration:none}
main {display:grid;grid-template-columns:1fr 345px;min-height:calc(100dvh - 66px)}
.map {position:relative;min-width:0;background:radial-gradient(ellipse,#294751,#0c1921)}
.map canvas {position:absolute;inset:0;touch-action:none}
.hint,.toolbar {position:absolute;z-index:1;left:20px;background:#0a151cdb;border-radius:10px;padding:9px 12px}
.hint {top:18px;font-size:13px;color:#bbcfda;pointer-events:none}
.toolbar {bottom:20px;gap:5px}
aside {padding:22px;background:#10212a}
aside nav {display:flex;gap:6px;margin-bottom:14px}
.script-summary {border:1px solid #35505a;padding:11px 12px;border-radius:8px;margin-bottom:16px}
.script-summary p {margin:0 0 6px}
.script-summary ol {list-style:none;margin:8px 0 0;padding:0;max-height:160px;overflow:auto}
.script-summary li {font-size:12px;line-height:1.8}
.script-summary time {display:inline-block;min-width:52px;color:#a7beca;font-variant-numeric:tabular-nums}
.toolbar {flex-wrap:wrap;right:20px;width:max-content;max-width:calc(100% - 24px)}
h2 {font-size:16px;margin:0 0 12px}
.row {justify-content:space-between}
p,small {color:#a7beca;font-size:13px}
p {margin:10px 0 24px}
article {border-top:1px solid #35505a;padding:18px 0}
label {padding:8px 0;cursor:pointer}
label span {margin-right:auto}
i {width:18px;height:4px;background:#43f2d2}
i.BYPASS {background:#ffbd59}
button {padding:9px 13px;background:#233b48;border:none;border-radius:6px;color:white;font:inherit;cursor:pointer}
button:hover {background:#3c5664}
.primary,button[aria-pressed=true] {background:#7fe4d3;color:#0a2024;font-weight:600}
button:disabled {opacity:.4;cursor:default}
progress,input {accent-color:#61dfc9}
progress {width:100%;height:8px}
@media(max-width:800px){main{display:block}.map{height:54vh}h1{font-size:17px}.toolbar{left:4px;padding:5px}}
</style>

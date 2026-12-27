<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { release, rehearsal, route, tick, type Lane } from './dispatch'
import { createNorthScene } from './scene'

const state = ref(rehearsal())
const root = ref<HTMLElement>()
const speed = ref(1)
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
function reset() {
  state.value = rehearsal()
  elapsed.value = 0
  speed.value = 1
}
onMounted(async () => {
  try {
    view = await createNorthScene(root.value!)
    if (stopped) return view.dispose()
  } catch {
    error.value = true
  }
  let last = performance.now()
  function run(now:number) {
    const dt = Math.min(0.25,(now-last)/1000)*speed.value
    last = now
    elapsed.value += dt
    tick(state.value,dt)
    view?.draw(state.value)
    frame = requestAnimationFrame(run)
  }
  frame = requestAnimationFrame(run)
})
onUnmounted(() => {
  stopped = true
  cancelAnimationFrame(frame)
  view?.dispose()
})
</script>

<template>
  <header>
    <a href="./">← 矿区仿真</a>
    <h1>北采区调度演练</h1>
    <span>离线仿真 · {{ Math.floor(elapsed) }} s</span>
  </header>
  <main>
    <section ref="root" class="map">
      <div class="hint">{{ error ? '三维场景未加载，仍可演练调度' : '拖动旋转 · 滚轮缩放' }}</div>
      <div class="toolbar">
        <button v-for="n in [0,1,4,8]" :key="n" :aria-pressed="speed === n" @click="speed=n">{{ n ? n+'×' : '暂停' }}</button>
        <button @click="reset">重置</button>
      </div>
    </section>
    <aside>
      <h2>运石队列</h2>
      <div class="row">
        <span>待派 {{ state.pending }}　已卸 {{ state.done }}</span>
        <button class="primary" @click="state.pending++">＋ 新增任务</button>
      </div>
      <p>按最早到达时间派车。装料位和卸料位各容纳一辆车。</p>
      <h2>岔路口 → 卸料区</h2>
      <label v-for="lane in lanes" :key="lane">
        <i :class="lane"></i>{{ lane === 'MAIN' ? '主路' : '绕行' }}
        <span>{{ route('FORK','UNLOAD',lanes.filter(l => l !== lane))?.seconds }} s</span>
        <input v-model="state.closed" type="checkbox" :value="lane">封闭
      </label>
      <p>{{ best ? '建议' + (best.path[1] === 'MAIN' ? '走主路' : '绕行') + ' · ' + best.seconds + ' 秒' : '双路封闭 · 在岔路口等待' }}，在途车辆驶完当前路段。</p>
      <article v-for="car in state.trucks" :key="car.id">
        <div class="row"><b>{{ car.id }}</b><span>{{ phases[car.phase] }}</span></div>
        <progress :value="car.progress" max="1" />
        <small v-if="car.phase !== 'IDLE'">任务 {{ car.job }} · {{ car.node }} {{ car.next ? '→ '+car.next : '' }}</small>
        <small v-else>至装料区 {{ route(car.home,'LOAD',[])?.seconds }} 秒</small>
        <template v-if="car.phase === 'WAIT_DRIVER'">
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

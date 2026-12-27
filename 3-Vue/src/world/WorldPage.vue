<script setup lang="ts">
import { onMounted, onUnmounted, ref, useTemplateRef } from 'vue'
import type { SimulationStatus } from './simulation'
import { mountViewport, type WorldView } from './viewport'
import { zoneById } from './geofence'
import type { SceneStatus } from './fleetScene'
import './world.css'

const views = [
  { id: 'overview', label: '全局视角' },
  { id: 'follow', label: '跟随视角' },
  { id: 'cabin', label: '驾驶舱镜头' },
  { id: 'road', label: '前方道路镜头' },
] as const
const modeLabels = { observe: '观察中', walk: '步行中', drive: '驾驶中' }
const interactionHints = {
  approach: '走到矿卡左侧的黄色圆环。',
  board: '可以上车，按 E 或点击「上车」。',
  stop: '松开油门或按空格，停车后可以下车。',
  blocked: '左侧出口被挡住，请将车移到空地。',
  exit: '可以下车，按 E 或点击「下车」。',
}

const configuredCanUrl = import.meta.env.VITE_CAN_BENCH_URL?.trim()
const canBenchUrl = configuredCanUrl && /^https?:\/\//i.test(configuredCanUrl) && URL.canParse(configuredCanUrl)
  ? new URL(configuredCanUrl).href
  : undefined

const host = useTemplateRef('host')
const controlButton = useTemplateRef('controlButton')
const view = ref<WorldView>('overview')
const error = ref('')
const cruiseEnabled = ref(false)
const sceneStatus = ref<SceneStatus>({ zones: [], speedLimitPct: 100, cruising: false })
const status = ref<SimulationStatus>({ mode: 'observe', speedKmh: 0, interaction: 'approach' })
let viewport: ReturnType<typeof mountViewport> | undefined

onMounted(() => {
  if (!host.value) return
  try {
    viewport = mountViewport(host.value, (next) => { status.value = next }, releaseControl,
      (next) => { sceneStatus.value = next }, async () => undefined)
  } catch (cause) {
    console.error('启动矿区场景失败', cause)
    error.value = '无法启动 3D 场景，请检查浏览器的 WebGL 2 支持与图形加速设置。'
  }
})

onUnmounted(() => viewport?.dispose())

function selectView(next: WorldView) {
  viewport?.setView(next)
  view.value = next
  if (status.value.mode !== 'observe') viewport?.focus()
}

function releaseControl() {
  viewport?.setActive(false)
  selectView('overview')
  controlButton.value?.focus({ preventScroll: true })
}

function toggleControl() {
  if (status.value.mode === 'observe') {
    viewport?.setActive(true)
    selectView('follow')
  } else {
    releaseControl()
  }
}

function setCruise(on: boolean) {
  cruiseEnabled.value = on
  viewport?.setCruise(on)
}

function interact() {
  viewport?.interact()
  viewport?.focus()
}
</script>

<template>
  <header class="topbar">
    <a class="brand" href="./" aria-label="智慧矿卡首页">
      <span class="brand-icon" aria-hidden="true">▦</span>
      智慧矿卡
    </a>
    <nav aria-label="项目模块">
      <a href="./" aria-current="page">矿区仿真</a>
      <a href="./telemetry.html">车况样例</a>
      <a v-if="canBenchUrl" :href="canBenchUrl">CAN 台架</a>
    </nav>
  </header>

  <main class="world">
    <div class="world-heading">
      <h1>矿区仿真</h1>
      <span class="local-status"><span aria-hidden="true"></span>本地场景</span>
    </div>

    <div class="world-layout">
      <section class="viewport" aria-label="场景视口">
        <div ref="host" class="viewport-canvas"></div>
        <p v-if="error" class="viewport-error" role="alert">{{ error }}</p>
        <div v-else class="viewport-hint">
          <template v-if="view === 'overview'">拖动旋转 · 滚轮缩放 · 右键平移</template>
          <template v-else-if="view === 'follow'">跟随 {{ status.mode === 'drive' ? 'DEMO-01' : '当前角色' }}</template>
          <template v-else>DEMO-01 · {{ view === 'cabin' ? '驾驶舱镜头' : '前方道路镜头' }}</template>
        </div>
      </section>
      <aside class="controls" aria-label="场景控制">
        <div class="vehicle">
          <div>
            <div class="vehicle-label">示例矿卡</div>
            <p class="vehicle-id">DEMO-01</p>
          </div>
          <div class="vehicle-speed" aria-label="当前车速">
            <strong>{{ status.speedKmh }}</strong> <span>km/h</span>
          </div>
        </div>
        <section aria-labelledby="control-heading">
          <div class="control-heading">
            <h2 id="control-heading">人员与车辆</h2>
            <span role="status">{{ modeLabels[status.mode] }}</span>
          </div>
          <button ref="controlButton" type="button" class="take-control" :disabled="!!error" @click="toggleControl">
            {{ status.mode === 'observe' ? '接管作业员' : '退出接管' }}
          </button>
          <div v-if="status.mode !== 'observe'" class="interaction">
            <button
              type="button"
              :disabled="status.interaction !== 'board' && status.interaction !== 'exit'"
              aria-describedby="interaction-hint"
              @click="interact"
            >
              {{ status.mode === 'drive' ? '下车' : '上车' }}
            </button>
            <p id="interaction-hint">{{ interactionHints[status.interaction] }}</p>
          </div>
          <p id="world-keyboard" class="keyboard">
            <template v-if="status.mode === 'walk'">W A S D / 方向键移动 · E 上车 · Esc 退出接管</template>
            <template v-else-if="status.mode === 'drive'">W 前进 · S 倒车 · A / D 转向 · 空格刹车 · E 下车 · Esc 退出接管</template>
            <template v-else>接管后使用键盘在矿区步行或驾驶。</template>
          </p>
        </section>
        <section aria-labelledby="cruise-heading">
          <h2 id="cruise-heading">场景巡航与电子围栏</h2>
          <button type="button" :aria-pressed="cruiseEnabled" :disabled="!!error" @click="setCruise(!cruiseEnabled)">
            {{ cruiseEnabled ? '暂停场景巡航' : '启动场景巡航' }}
          </button>
          <p class="keyboard">场景限速 {{ sceneStatus.speedLimitPct }}% · {{ sceneStatus.zones.map((id) => zoneById(id)?.label).join(' / ') || '围栏外' }}</p>
        </section>
        <section aria-labelledby="camera-heading">
          <h2 id="camera-heading">观察视角</h2>
          <div class="view-buttons">
            <button
              v-for="item in views"
              :key="item.id"
              type="button"
              :aria-pressed="view === item.id"
              :disabled="!!error || (item.id === 'follow' && status.mode === 'observe')"
              @click="selectView(item.id)"
            >
              {{ item.label }}
            </button>
          </div>
          <button
            class="reset"
            type="button"
            :disabled="!!error || view !== 'overview'"
            @click="viewport?.resetOverview()"
          >
            重置全局视角
          </button>
        </section>
      </aside>
    </div>
  </main>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import {
  AlertTriangle, Ban, BatteryCharging, Camera, CheckCircle2, Lightbulb,
  Maximize2, Plus, Radio, RotateCcw, Route, Settings2,
  ShieldAlert, Thermometer, Truck, Users, Wifi, WifiOff, X
} from 'lucide-vue-next';
import mapJson from '../public/mine-map.json';
import MineScene from './components/MineScene.vue';
import { shortestPath } from './domain/engine';
import type { MineMap } from './domain/engine';
import { useMineController } from './composables/useMineController';
import { DEFAULT_TRUCK_MODEL, type CameraPreset } from './scene/MineScene';
const map = mapJson as unknown as MineMap;
const sceneRef = ref<InstanceType<typeof MineScene> | null>(null);
const settingsOpen = ref(false);
const bridgeInput = ref('');
const modelUrl = ref(localStorage.getItem('mineTruckModelUrl') || '');
const activeCamera = ref<CameraPreset>('overview');
const {
  state, serverOnline, selectedVehicleId, notice, noticeTone, speedMultiplier,
  bridgeUrl, androidEndpoints, showNotice, startTask, confirmSelectedDriver,
  toggleLaneOccupied, toggleMainRoad, setSpeed, toggleLamp, injectHelmet, resetDemo, saveBridgeUrl
} = useMineController();
const phaseLabels: Record<string, string> = {
  IDLE: '空闲待命', TO_LOAD: '前往装载区', LOADING: '正在装载', WAIT_DRIVER: '等待司机确认',
  HAULING: '运输途中', WAIT_ROUTE: '等待道路恢复', UNLOADING: '正在卸料', DONE: '任务完成'
};
const phaseSteps = [
  { label: '派车前往装载区', phases: ['TO_LOAD'] },
  { label: '装载矿石', phases: ['LOADING'] },
  { label: '司机确认通道与发车', phases: ['WAIT_DRIVER'] },
  { label: '按路线运输 / 必要绕行', phases: ['HAULING', 'WAIT_ROUTE'] },
  { label: '到达卸料区并卸料', phases: ['UNLOADING'] },
  { label: '本趟作业完成', phases: ['DONE'] }
];
const selectedVehicle = computed(() => state.value.vehicles.find((v) => v.id === selectedVehicleId.value) || state.value.vehicles[0]);
const physicalVehicle = computed(() => state.value.vehicles.find((v) => v.kind === 'physical') || state.value.vehicles[0]);
const mainRoadClosed = computed(() => state.value.closedRoadIds.includes('fork-main'));
const laneLocked = computed(() => state.value.lane.occupied);
const routeEstimate = computed(() => shortestPath(map, 'FORK', 'UNLOAD', state.value.closedRoadIds));
const canConfirm = computed(() => selectedVehicle.value.phase === 'WAIT_DRIVER' && !laneLocked.value);
const confirmTitle = computed(() => {
  if (selectedVehicle.value.phase !== 'WAIT_DRIVER') return '车辆需先完成装载并进入等待确认阶段';
  if (laneLocked.value) return '车道仍被占用，通道清空后才能确认发车';
  return '确认当前车道可通行并发车';
});
const activeStepIndex = computed(() => phaseSteps.findIndex((s) => s.phases.includes(selectedVehicle.value.phase)));
const helmetView = computed(() => {
  const h = state.value.helmet;
  const stale = Boolean(h.receivedAt && Date.now() - h.receivedAt > 12000);
  const sourceLabel = h.source === 'camera_live' ? `实机 HMI · ${h.deviceId || 'PAD'}` : h.source === 'test_fixture' ? '测试注入 test_fixture' : '尚无设备上报';
  if (stale) return { title: '回报已超时', detail: '最后一条结果已超过 12 秒未刷新', sourceLabel, tone: 'warn', stale };
  if (h.source === 'none') return { title: '等待 HMI 识别回报', detail: 'Android 局域网地址配置后自动接收', sourceLabel, tone: 'muted', stale };
  if (h.verdict === 'SUSPECTED_NO_HELMET') return { title: '疑似未佩戴头盔', detail: `helmet ${h.helmetCount} · head ${h.headCount} · 请安全员复核`, sourceLabel, tone: 'danger', stale };
  if (h.verdict === 'WORN') return { title: '已佩戴头盔', detail: `helmet ${h.helmetCount} · 置信度 ${Math.round(h.confidence * 100)}%`, sourceLabel, tone: 'ok', stale };
  if (h.verdict === 'NO_TARGET') return { title: '检查区暂无目标', detail: '人员离开检查区或当前画面无稳定框', sourceLabel, tone: 'muted', stale };
  return { title: '识别结果不确定', detail: '多人、遮挡或检测证据冲突', sourceLabel, tone: 'warn', stale };
});
const helmetWarningActive = computed(() => helmetView.value.tone === 'danger' && !helmetView.value.stale);
function stepClass(index: number) {
  if (selectedVehicle.value.phase === 'IDLE') return 'todo';
  if (index === activeStepIndex.value) return 'current';
  if (selectedVehicle.value.phase === 'DONE' || index < activeStepIndex.value) return 'done';
  return 'todo';
}
function formatClock(ts?: number | null) {
  if (!ts) return '--:--:--';
  return new Date(ts).toLocaleTimeString('zh-CN', { hour12: false });
}
function setCamera(preset: CameraPreset) {
  activeCamera.value = preset;
  sceneRef.value?.setCameraPreset(preset);
}
function openSettings() {
  bridgeInput.value = bridgeUrl.value;
  settingsOpen.value = true;
}
async function saveSettings() {
  const saved = await saveBridgeUrl(bridgeInput.value);
  if (modelUrl.value.trim()) {
    localStorage.setItem('mineTruckModelUrl', modelUrl.value.trim());
    try {
      await sceneRef.value?.loadTruckModel(modelUrl.value.trim());
      showNotice('已加载自定义矿卡 GLB', 'success');
    } catch {
      showNotice('矿卡 GLB 加载失败，保留当前车模', 'warn');
    }
  } else {
    localStorage.removeItem('mineTruckModelUrl');
    await sceneRef.value?.loadTruckModel(DEFAULT_TRUCK_MODEL).catch(() => {
      showNotice('默认矿卡 GLB 暂时不可达，保留当前车模', 'warn');
    });
  }
  if (saved || !serverOnline.value) settingsOpen.value = false;
}
async function toggleFullscreen() {
  try {
    if (document.fullscreenElement) await document.exitFullscreen();
    else await document.documentElement.requestFullscreen();
  } catch {
    showNotice('浏览器未允许全屏切换', 'warn');
  }
}
onMounted(() => {
  const custom = modelUrl.value.trim();
  sceneRef.value?.loadTruckModel(custom || DEFAULT_TRUCK_MODEL).catch(async () => {
    if (custom) {
      showNotice('自定义矿卡 GLB 暂时不可达，正在加载默认矿卡', 'warn');
      await sceneRef.value?.loadTruckModel(DEFAULT_TRUCK_MODEL).catch(() => {
        showNotice('默认矿卡 GLB 暂时不可达，当前使用内置车模', 'warn');
      });
    } else {
      showNotice('默认矿卡 GLB 暂时不可达，当前使用内置车模', 'warn');
    }
  });
});
</script>
<template>
  <div class="app-shell">
    <header class="topbar">
      <div class="brand-block">
        <div class="brand-mark"><Truck :size="22" :stroke-width="2.2" /></div>
        <div>
          <div class="brand-title">智慧矿卡 · 数字孪生指挥中心</div>
          <div class="brand-subtitle">有人驾驶运石演示 · 自有 Vue3 + Three.js 工程</div>
        </div>
      </div>
      <div class="top-status">
        <span class="status-chip" :class="serverOnline ? 'ok' : 'warn'">
          <Wifi v-if="serverOnline" :size="14" /><WifiOff v-else :size="14" />
          {{ serverOnline ? '调度服务在线' : '浏览器本地仿真' }}
        </span>
        <span class="status-chip" :class="state.bridge?.connected ? 'ok' : ''">
          <Radio :size="14" />{{ state.bridge?.connected ? 'IoTDA 实体数据在线' : physicalVehicle.lampSource === 'iotda' ? 'IoTDA 最近回报' : 'IoTDA 未接桥接' }}
        </span>
        <span class="status-chip neutral">局域网 {{ androidEndpoints[0] || '启动 server 后显示' }}</span>
      </div>
      <div class="top-actions">
        <div class="segmented speed-segment" aria-label="仿真倍速">
          <button v-for="s in [1, 2, 4]" :key="s" :class="{ active: speedMultiplier === s }" :aria-pressed="speedMultiplier === s" @click="setSpeed(s)">{{ s }}×</button>
        </div>
        <button class="icon-btn" title="全屏显示" aria-label="全屏显示" @click="toggleFullscreen"><Maximize2 :size="17" /></button>
        <button class="icon-btn" title="连接与模型设置" aria-label="连接与模型设置" @click="openSettings"><Settings2 :size="18" /></button>
      </div>
    </header>
    <main class="viewport">
      <div class="scene-canvas-wrap">
        <MineScene ref="sceneRef" :state="state" :selected-vehicle-id="selectedVehicleId" />
      </div>
      <div class="scene-legend">
        <span><i class="legend-dot amber"></i>实体映射车 TRUCK-01</span>
        <span><i class="legend-dot green"></i>仿真车 SIM-02</span>
        <span class="muted-text">位置与派车：仿真路网</span>
      </div>
      <div v-if="laneLocked || helmetWarningActive" class="scene-alerts">
        <div v-if="laneLocked" class="alert-pill danger"><Ban :size="16" />车道被占用 · 发车锁定</div>
        <div v-if="helmetWarningActive" class="alert-pill warn"><ShieldAlert :size="16" />疑似无帽提醒 · 待复核（{{ helmetView.sourceLabel }}）</div>
      </div>
      <Transition name="fade">
        <div v-if="notice" class="toast-banner" :class="noticeTone" role="status">
          <span>{{ notice }}</span>
          <button class="icon-btn tiny" aria-label="关闭提示" @click="notice = ''"><X :size="14" /></button>
        </div>
      </Transition>
      <aside class="hud-panel hud-left" aria-label="任务与场景控制">
        <div class="panel-heading">
          <div><span class="eyebrow">DISPATCH</span><h2>运石任务调度</h2></div>
          <button class="icon-btn small" title="重置演示场景" aria-label="重置演示场景" @click="resetDemo"><RotateCcw :size="15" /></button>
        </div>
        <button class="btn btn-primary full-width" @click="startTask"><Plus :size="17" />创建运石任务</button>
        <div class="section-label">车队 <span>{{ state.vehicles.length }} 辆</span></div>
        <div class="vehicle-list">
          <button v-for="v in state.vehicles" :key="v.id" class="vehicle-row" :class="{ selected: v.id === selectedVehicleId }" @click="selectedVehicleId = v.id">
            <span class="vehicle-dot" :class="v.kind"></span>
            <span class="vehicle-main">
              <strong>{{ v.id }}</strong>
              <small>{{ v.kind === 'physical' ? '实体映射' : '纯仿真' }} · {{ v.reason }}</small>
            </span>
            <span class="vehicle-phase">{{ phaseLabels[v.phase] || v.phase }}</span>
          </button>
        </div>
        <div class="section-label">选中车辆作业阶段 <span>{{ phaseLabels[selectedVehicle.phase] }}</span></div>
        <ol class="phase-timeline">
          <li v-for="(step, i) in phaseSteps" :key="step.label" :class="stepClass(i)">
            <span class="step-dot"><CheckCircle2 v-if="stepClass(i) === 'done'" :size="12" /></span>
            <span>{{ step.label }}</span>
          </li>
        </ol>
        <div class="section-label">路况与场景触发</div>
        <div class="scenario-controls">
          <button class="btn btn-outline" :class="{ active: laneLocked }" :aria-pressed="laneLocked" @click="toggleLaneOccupied">
            <Users :size="16" />{{ laneLocked ? '解除车道占道' : '模拟人员占道' }}
          </button>
          <button class="btn btn-outline" :class="{ active: mainRoadClosed }" :aria-pressed="mainRoadClosed" @click="toggleMainRoad">
            <Ban :size="16" />{{ mainRoadClosed ? '恢复矿区主路' : '模拟主路封闭' }}
          </button>
        </div>
        <div class="fixture-row">
          <span>测试注入</span>
          <button @click="injectHelmet('SUSPECTED_NO_HELMET')">无帽</button>
          <button @click="injectHelmet('WORN')">戴帽</button>
          <button @click="injectHelmet('NO_TARGET')">清空</button>
        </div>
      </aside>
      <aside class="hud-panel hud-right" aria-label="实体车状态与安全回报">
        <div class="panel-heading">
          <div><span class="eyebrow">PHYSICAL TRUCK</span><h2>IoTDA 实体车状态</h2></div>
          <span class="source-tag" :class="physicalVehicle.lampSource === 'iotda' ? 'live' : 'sim'">{{ physicalVehicle.lampSource === 'iotda' ? 'IoTDA' : '仿真源' }}</span>
        </div>
        <div class="lamp-control-row">
          <div class="lamp-symbol" :class="{ on: physicalVehicle.lampOn }"><Lightbulb :size="24" /></div>
          <div class="lamp-copy">
            <strong>{{ physicalVehicle.lampOn ? '车灯回报：亮' : '车灯回报：灭' }}</strong>
            <small>{{ physicalVehicle.lampPending ? '命令已发，等待 lampSt' : `lampSt = ${physicalVehicle.lampOn ? 'ON' : 'OFF'}` }}</small>
          </div>
          <button class="btn btn-outline compact" :disabled="physicalVehicle.lampPending" @click="toggleLamp">{{ physicalVehicle.lampOn ? '关灯' : '开灯' }}</button>
        </div>
        <div class="telemetry-grid">
          <div><span><Thermometer :size="13" />温度</span><strong>{{ Number(physicalVehicle.temp).toFixed(1) }}°C</strong></div>
          <div><span>湿度</span><strong>{{ Number(physicalVehicle.humi).toFixed(0) }}%</strong></div>
          <div><span><BatteryCharging :size="13" />电量</span><strong>{{ physicalVehicle.battery }}%</strong></div>
          <div><span>回报源</span><strong>{{ physicalVehicle.telemetrySource === 'iotda' ? 'IoTDA' : '仿真' }}</strong></div>
        </div>
        <div class="last-report-line">最近回报：{{ formatClock(physicalVehicle.lastReportAt) }} · 位置来自虚拟路网</div>
        <div class="panel-divider"></div>
        <div class="helmet-head">
          <div><span class="eyebrow">HMI HELMET EVENT</span><h3>头盔识别回报</h3></div>
          <ShieldAlert :size="20" :class="'icon-' + helmetView.tone" />
        </div>
        <div class="helmet-summary" :class="'tone-' + helmetView.tone">
          <strong>{{ helmetView.title }}</strong>
          <span>{{ helmetView.detail }}</span>
          <div class="helmet-meta"><span class="source-tag" :class="helmetView.sourceLabel.includes('实机') ? 'live' : ''">{{ helmetView.sourceLabel }}</span><span>{{ formatClock(state.helmet.receivedAt) }}</span></div>
          <div class="confidence-track"><span :style="{ width: Math.round(state.helmet.confidence * 100) + '%' }"></span></div>
        </div>
        <div class="panel-divider"></div>
        <div class="section-label">调度事件 <span>最新 {{ Math.min(4, state.logs.length) }} 条</span></div>
        <ul class="event-log">
          <li v-for="log in state.logs.slice(0, 4)" :key="log.id" :class="log.level">
            <span class="log-time">{{ formatClock(log.time).slice(0, 5) }}</span>
            <span>{{ log.text }}</span>
          </li>
        </ul>
      </aside>
      <div class="bottom-dock">
        <div class="route-strip">
          <Route :size="17" />
          <strong>岔口 → 卸料：{{ routeEstimate ? `${routeEstimate.seconds} 秒建议` : '暂无可达道路' }}</strong>
          <span :class="mainRoadClosed ? 'text-danger' : 'text-ok'">{{ mainRoadClosed ? '主路封闭 · 建议绕行' : '主路开放' }}</span>
          <span class="muted-text">装卸位：{{ state.loadingBy ? `${state.loadingBy} 占用` : '空闲' }}</span>
        </div>
        <div class="action-strip">
          <button class="btn btn-confirm" :disabled="!canConfirm" :title="confirmTitle" @click="confirmSelectedDriver">
            <AlertTriangle v-if="laneLocked && selectedVehicle.phase === 'WAIT_DRIVER'" :size="16" />
            <CheckCircle2 v-else :size="16" />
            {{ laneLocked && selectedVehicle.phase === 'WAIT_DRIVER' ? '等待车道清空' : selectedVehicle.phase === 'WAIT_DRIVER' ? '司机确认发车' : `当前：${phaseLabels[selectedVehicle.phase]}` }}
          </button>
          <div class="segmented camera-segment" aria-label="三维视角">
            <button :class="{ active: activeCamera === 'overview' }" @click="setCamera('overview')">总览</button>
            <button :class="{ active: activeCamera === 'loading' }" @click="setCamera('loading')">装载区</button>
            <button :class="{ active: activeCamera === 'junction' }" @click="setCamera('junction')">岔路口</button>
            <button :class="{ active: activeCamera === 'follow' }" @click="setCamera('follow')"><Camera :size="13" />跟车</button>
          </div>
        </div>
      </div>
    </main>
    <Teleport to="body">
      <div v-if="settingsOpen" class="modal-backdrop" @click.self="settingsOpen = false">
        <section class="modal-panel" role="dialog" aria-modal="true" aria-labelledby="settings-title">
          <div class="panel-heading">
            <div><span class="eyebrow">INTEGRATION</span><h2 id="settings-title">连接与模型设置</h2></div>
            <button class="icon-btn" aria-label="关闭设置" @click="settingsOpen = false"><X :size="18" /></button>
          </div>
          <label class="field-label">IoTDA 本地桥接地址
            <input v-model="bridgeInput" type="url" placeholder="http://127.0.0.1:8899（留空则使用仿真车灯）" />
          </label>
          <p class="field-note">桥接接口约定：GET /shadow 返回 lampSt、Temp、Humi 等属性；POST /command 接收 SmartCockpit.Light 命令。令牌保存在桥接侧，不放进网页。</p>
          <label class="field-label">自定义矿卡 GLB 地址（可选）
            <input v-model="modelUrl" type="text" placeholder="/models/mine-truck.glb" />
          </label>
          <div class="lan-box">
            <span class="field-title">Android 局域网调度地址</span>
            <template v-if="androidEndpoints.length">
              <code v-for="url in androidEndpoints" :key="url">{{ url }}</code>
            </template>
            <span v-else class="field-note">启动 npm run demo 后显示本机局域网 IP</span>
          </div>
          <div class="modal-actions">
            <button class="btn btn-outline" @click="settingsOpen = false">取消</button>
            <button class="btn btn-primary" @click="saveSettings">保存并应用</button>
          </div>
        </section>
      </div>
    </Teleport>
  </div>
</template>

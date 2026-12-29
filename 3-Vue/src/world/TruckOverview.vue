<script setup lang="ts">
import { computed } from 'vue'
import type { Truck } from '../contracts'
import { sourceLabel, tabletSourceLabel, taskStatusLabel, taskTypeLabel } from '../dispatch/model'
import type { SceneStatus } from './fleetScene'
import { zoneById } from './geofence'
import MapIcon from './MapIcon.vue'
import TruckPortrait from './TruckPortrait.vue'

const props = defineProps<{
  truck: Truck
  scene: SceneStatus
  speed: number
  live: boolean
  connected: boolean
  driving: string
}>()
const data = computed(() => props.truck.telemetry)
const source = computed(() => props.truck.telemetry_source)
const stamp = computed(() => source.value.reported_at ?? source.value.observed_at)
const held = computed(() => data.value.SafetyHold || props.truck.task?.status === 'SAFETY_HOLD')
const metrics = [
  { icon: 'temperature', label: '温度', key: 'Temp', unit: '°C' },
  { icon: 'humidity', label: '湿度', key: 'Humi', unit: '%' },
  { icon: 'sun', label: '光照', key: 'LightPct', unit: '%' },
  { icon: 'fan', label: '风扇', key: 'FanPct', unit: '%' },
] as const
const actions = { IDLE: '待命', LOAD: '装料', DUMP: '卸料', ALARM: '报警' }
</script>

<template>
  <section class="overview" aria-label="车辆详情">
    <div class="portrait" :class="{ secondary: truck.truck_id === 'SIM-02' }">
      <TruckPortrait />
      <h2>{{ truck.truck_id }}</h2>
      <div class="vehicle-state">
        <span class="dot" :class="{ connected: connected && truck.online }"></span>
        {{ source.kind === 'local_sample' ? '样例' : connected && truck.online ? '在线' : '离线' }}
        · {{ truck.kind === 'real' ? '实车映射' : '仿真辅车' }}
      </div>
      <div class="vehicle-speed">
        <strong>{{ live ? data.SpeedPct ?? '—' : speed }}</strong>
        {{ live ? '% 动力输出' : 'km/h 场景速度' }}
      </div>
    </div>
    <div class="source-line">
      <span>{{ sourceLabel(source.kind) }}</span>
      <time :datetime="stamp" :title="stamp">{{ new Date(stamp).toLocaleTimeString('zh-CN', { hour12: false }) }} 更新</time>
    </div>

    <div class="section-title"><MapIcon name="pulse" />环境监测</div>
    <div class="metrics">
      <div v-for="metric in metrics" :key="metric.key">
        <MapIcon :name="metric.icon" />
        <span>{{ metric.label }}</span>
        <strong>{{ data[metric.key] ?? '—' }} <small>{{ metric.unit }}</small></strong>
      </div>
    </div>

    <div class="section-title"><MapIcon name="truck" />运行状态</div>
    <dl class="readings">
      <dt>当前任务</dt>
      <dd>{{ truck.task ? taskTypeLabel(truck.task.task_type) + ' · ' + taskStatusLabel(truck.task.status) : '暂无任务' }}</dd>
      <template v-if="!live">
        <dt>仿真驾驶</dt><dd>{{ driving }}</dd>
        <dt>动力输出</dt><dd>{{ data.SpeedPct ?? '—' }}%</dd>
      </template>
      <dt>动力状态</dt>
      <dd><MapIcon v-if="data.MotorArmed === false" name="lock" />{{ data.MotorArmed == null ? '—' : data.MotorArmed ? '已解锁' : '已锁定' }}</dd>
      <dt>安全联锁</dt>
      <dd :class="{ danger: held, safe: !held && data.SafetyHold === false }">
        <MapIcon name="shield" />{{ held ? '联锁中' : data.SafetyHold === false ? '无联锁' : '待确认' }}
      </dd>
      <dt>执行动作</dt><dd>{{ actions[data.ActuatorMode] ?? '—' }}</dd>
      <dt>车机画面</dt><dd>{{ tabletSourceLabel(truck.tablet) }} {{ truck.tablet.scenario }}</dd>
    </dl>
    <div class="section-title"><MapIcon name="locate" />电子围栏</div>
    <dl class="readings">
      <template v-if="!live">
        <dt>场景位置</dt><dd>{{ scene.zones.map(id => zoneById(id)?.label).join(' / ') || '围栏外' }}</dd>
        <dt>场景限速</dt><dd>{{ scene.speedLimitPct }}%</dd>
      </template>
      <dt>服务端围栏</dt><dd>{{ truck.zones.map(id => zoneById(id)?.label ?? id).join(' / ') || '无' }}</dd>
      <dt>服务端限速</dt><dd>{{ truck.policy.speed_limit_pct }}%</dd>
    </dl>
    <slot />
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { CommandName, TruckId } from '../contracts'
import type { TwinApi } from '../dispatch/api'
import { taskStatusLabel } from '../dispatch/model'
import type { Sample } from './telemetry'

const props = defineProps<{ id: TruckId; sample?: Sample; mode: string | null; api: TwinApi }>()
const reading = computed(() => (props.sample?.ready ? props.sample : null))
const values = computed(() => reading.value?.truck.telemetry)
const busy = ref(false)
const message = ref('')
let generation = 0
let pending: { on: boolean; after: number } | undefined
const state = computed(() =>
  reading.value?.hold
    ? '安全联锁'
    : !values.value
      ? '等待数据'
      : { IDLE: '待命', LOAD: '装料', DUMP: '卸料', ALARM: '告警' }[values.value.ActuatorMode],
)
const stamp = computed(() =>
  reading.value ? new Date(reading.value.time).toLocaleTimeString('zh-CN', { hour12: false }) : '—',
)
watch(
  () => [props.id, props.mode, props.sample?.ready] as const,
  (now, old) => {
    if (now.every((v, i) => v === old[i])) return
    generation++
    pending = undefined
    message.value = ''
    busy.value = false
  },
)
watch(reading, (r) => {
  if (!pending || !r?.live || Date.parse(r.time) <= pending.after) return
  message.value =
    r.truck.telemetry.AmbientOn === pending.on ? '新影子与灯带命令一致' : '新影子与灯带命令不一致'
  pending = undefined
})
async function send(name: CommandName, paras: Record<string, unknown>) {
  const r = reading.value
  if (!r || busy.value) return
  const mock = props.mode === 'mock'
  if (!mock && (!r.live || name !== 'AmbientStrip')) return
  if (
    !mock &&
    !window.confirm('将向 DEMO-01 下发实车氛围灯' + (paras.on ? '开启' : '关闭') + '命令，确认继续？')
  )
    return
  const seq = ++generation
  busy.value = true
  pending = undefined
  message.value = '等待服务回执…'
  try {
    const reply = await props.api.controlProxy(props.id, name, paras, mock ? 'mock' : 'live')
    if (seq !== generation) return
    if (reply.result_code !== 0 || reply.execution?.delivery_status !== 'accepted')
      throw Error('未取得成功回执')
    if (mock) message.value = '模拟命令已接收'
    else {
      pending = { on: paras.on === true, after: Date.parse(reply.completed_at) }
      message.value = '命令已接收，等待新影子'
    }
  } catch (e) {
    if (seq === generation) message.value = e instanceof Error ? e.message : '命令失败'
  } finally {
    if (seq === generation) busy.value = false
  }
}
function motion(throttle: number) {
  return send('VehicleMotion', { throttle, steer: 0, duration_ms: 1800 })
}
function actuator(mode: 'IDLE' | 'LOAD' | 'DUMP') {
  return send('ActuatorAction', { mode, alarm: false })
}
</script>
<template>
  <section class="panel left measures">
    <div class="heading">
      车辆遥测<small>{{ id }}</small>
    </div>
    <div class="percent">{{ values?.SpeedPct ?? '—' }}<i>% 油门</i></div>
    <div class="bar"><div :style="{ width: Math.abs(values?.SpeedPct ?? 0) + '%' }"></div></div>
    <div class="data">
      动力许可<strong>{{ values ? (values.MotorArmed ? '已解锁' : '已锁定') : '—' }}</strong>
    </div>
    <div class="data">
      环境温度<strong>{{ values?.Temp ?? '—' }}<i>°C</i></strong>
    </div>
    <div class="data">
      相对湿度<strong>{{ values?.Humi ?? '—' }}<i>%</i></strong>
    </div>
    <div class="data">
      风扇输出<strong>{{ values?.FanPct ?? '—' }}<i>%</i></strong>
    </div>
    <div class="data">
      前照灯<strong>{{ reading ? (reading.lights ? '开启' : '关闭') : '—' }}</strong>
    </div>
    <div class="data">
      氛围灯带<strong>{{ values ? (values.AmbientOn ? '开启' : '关闭') : '—' }}</strong>
    </div>
    <div class="rule"></div>
    <div class="data">
      {{ reading?.live ? '影子上报' : '服务采样' }}<strong>{{ stamp }}</strong>
    </div>
    <div class="note">
      {{
        reading?.live
          ? 'STM32 经 IoTDA · 含命令展示值'
          : reading
            ? '孪生服务 · 模拟数据'
            : '无有效采样，已停止动画'
      }}
    </div>
  </section>
  <section class="panel right twin-controls">
    <div class="heading">
      孪生联动<small>{{ id }}</small>
    </div>
    <div class="rule"></div>
    <div class="data">
      调度任务<strong>{{ reading ? taskStatusLabel(reading.truck.task?.status) : '—' }}</strong>
    </div>
    <div class="data">
      执行状态<strong :class="{ warn: reading?.hold }" id="actuator">{{ state }}</strong>
    </div>
    <div v-if="reading" class="data">
      车机<strong>{{ reading.truck.tablet?.online ? '在线' : '离线' }}</strong>
    </div>
    <div class="rule"></div>
    <div v-if="!reading" class="note warn">
      {{ sample && !sample.ready ? sample.reason : '正在连接' }}，自动等待最新数据
    </div>
    <template v-else>
      <div v-if="mode === 'mock'" class="note">Mock 控制 · 仅作用于模拟车</div>
      <div v-if="mode === 'mock'" class="controls">
        <button :disabled="busy || reading.hold" @click="send('CarEnable', { armed: !values?.MotorArmed })">
          {{ values?.MotorArmed ? '锁定动力' : '解锁动力' }}
        </button>
        <button :disabled="busy" @click="send('AmbientStrip', { on: !values?.AmbientOn })">切换灯带</button>
        <button
          :disabled="busy || reading.hold || !values?.MotorArmed || values.ActuatorMode !== 'IDLE'"
          @click="motion(35)"
        >
          点动前进
        </button>
        <button :disabled="busy || !values?.MotorArmed" @click="motion(0)">停止点动</button>
        <button :disabled="busy || reading.hold || values?.SpeedPct !== 0" @click="actuator('LOAD')">
          装料
        </button>
        <button :disabled="busy || reading.hold || values?.SpeedPct !== 0" @click="actuator('DUMP')">
          卸料
        </button>
        <button :disabled="busy || reading.hold" class="wide" @click="actuator('IDLE')">结束装卸</button>
      </div>
      <template v-else-if="reading.live">
        <button
          class="stop"
          :disabled="busy || reading.hold"
          @click="send('AmbientStrip', { on: !values?.AmbientOn })"
        >
          切换实车氛围灯
        </button>
        <a href="./#drive">进入原有实车驾控</a>
      </template>
    </template>
    <p class="note" role="status">{{ message }}</p>
    <a href="./telemetry.html">实时车况 ↗</a>
  </section>
  <div class="legend">
    {{ id }} · {{ reading ? (reading.live ? '实车影子，位置未接入' : '模拟位置') : '等待有效数据' }} ·
    轮转与装卸仅作示意
  </div>
</template>
<style scoped>
.percent {
  font: 600 44px Arial;
  margin: 20px 0 6px;
}
.percent i {
  font: 14px 'Microsoft YaHei';
  color: var(--muted);
  margin-left: 7px;
}
.note {
  font-size: 12px;
  line-height: 1.55;
  color: #b8cbdc;
  overflow-wrap: anywhere;
}
.warn {
  color: #ffad6e;
}
.controls {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 7px;
  margin: 12px 0;
}
.controls button {
  font-size: 13px;
  border: 1px solid #ffffff27;
  background: #23384a;
  padding: 9px 0;
  border-radius: 6px;
}
.controls button:hover:enabled {
  color: var(--gold);
  border-color: #ffc343;
}
.controls button:disabled,
.stop:disabled {
  opacity: 0.42;
  cursor: default;
}
.wide {
  grid-column: span 2;
}
a {
  display: block;
  color: var(--gold);
  text-decoration: none;
  font-size: 13px;
  margin-top: 12px;
}
.legend {
  position: absolute;
  bottom: 89px;
  left: 50%;
  transform: translateX(-50%);
  white-space: nowrap;
  color: #e3edf2;
  background: #101e2ad9;
  padding: 6px 12px;
  border-radius: 8px;
  font-size: 12px;
}
@media (max-height: 740px) {
  .panel {
    padding: 10px 12px;
  }
  .rule {
    margin: 6px 0;
  }
  .controls {
    gap: 4px;
    margin: 6px 0;
  }
  .controls button {
    padding: 6px 0;
  }
  .legend {
    bottom: 68px;
  }
}
@media (max-width: 820px), (max-height: 570px) {
  .twin-controls {
    display: block;
    max-height: 135px;
    overflow: auto;
  }
  .controls {
    display: flex;
    flex-wrap: wrap;
  }
  .controls button {
    padding: 6px;
  }
  .twin-controls .data {
    display: inline-flex;
    gap: 8px;
    margin-right: 12px;
  }
  .legend {
    display: none;
  }
  .twin-controls a {
    display: inline;
    margin-right: 10px;
  }
  .note {
    margin: 3px 0;
  }
}
</style>

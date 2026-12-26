<script setup lang="ts">
import { useDashboard } from './dashboard'
import { lightValues, roadIds, simulationRates } from './types'

const {
  mapElement,
  s,
  focus,
  view,
  toast,
  error,
  device,
  cloudError,
  lightMessage,
  canSetLight,
  check,
  busy,
  done,
  vehicleFields,
  names,
  ppe,
  clock,
  phase,
  cam,
  follow,
  reset,
  setLight,
  post,
} = useDashboard()
</script>

<template>
  <main>
    <header>
      <svg width="42" height="36" viewBox="0 0 42 36">
        <path fill="#48e4c4" d="M0 32L18 2l6 10-12 20zm17 0l12-20 13 20H32l-3-6-4 6z" />
      </svg>
      <h1>智慧矿卡 <b>调度指挥中心</b></h1>
      <span class="chip">北采区 / 01</span><i></i>
      <span :class="error ? 'red' : 'a'">●　{{ error ? '服务断开' : '仿真在线' }}</span
      ><strong>{{ clock(s.clock) }}</strong>
      <div class="seg">
        <button v-for="r in simulationRates" :class="{ on: r == s.rate }" @click="post('rate', r)">
          {{ r ? r + '×' : '暂停' }}
        </button>
      </div>
      <button @click="reset">重置</button>
    </header>
    <div id="space">
      <div id="map" ref="mapElement"></div>
      <div class="top">
        <div v-for="(n, j) in [busy, s.queue.length, done]">
          <small>{{ ['作业车辆', '等待派车', '已完成趟次'][j] }}</small
          ><em>{{ String(n).padStart(2, '0') }}</em
          ><small v-if="!j"> / 02</small>
        </div>
        <i></i>
        <div class="seg">
          <button
            v-for="(v, j) in ['全景', '俯视', '跟车']"
            :class="{ on: view === j }"
            @click="cam(j)"
          >
            {{ v }}
          </button>
        </div>
      </div>
      <div class="bottom">
        <div class="legend">
          <span>━━　主路</span><span>━━　绕行路</span><i></i>仿真位置　·　拖动旋转　滚轮缩放
        </div>
        <div class="fleet">
          <article
            v-for="(c, j) in s.cars"
            :key="c.vehicle_id"
            :class="{ selected: j === focus }"
            @click="follow(j)"
          >
            <div>
              <b><span :style="{ color: j ? '#64b5ff' : '#ffb54d' }">◆</span>　{{ c.vehicle_id }}</b
              ><i></i><span class="a">{{ phase(c) }}</span>
            </div>
            <p>
              {{ c.task_id || '暂无任务' }}　·　{{ names[c.node] }}
              {{ c.move && c.move.to != c.node ? ' → ' + names[c.move.to] : '' }}
            </p>
            <div class="track"><div :style="{ width: (c.move?.p || 0) * 100 + '%' }"></div></div>
          </article>
        </div>
      </div>
    </div>
    <aside>
      <section v-if="device || cloudError" class="vehicle">
        <h2>
          实车车况<i></i><small>{{ cloudError ? '连接异常' : 'IoTDA' }}</small>
        </h2>
        <p v-if="device?.deviceId" class="vehicle-status">设备 {{ device.deviceId }}</p>
        <p class="vehicle-status" v-if="cloudError" role="status">{{ cloudError }}</p>
        <template v-else-if="device">
          <p class="vehicle-status">
            {{ device.sampleTime ? '上报时间 ' + device.sampleTime : '等待设备首次上报' }}
          </p>
          <dl>
            <div v-for="[key, label, unit] in vehicleFields" :key="key">
              <dt>{{ label }}</dt>
              <dd>
                {{ device.properties[key] == null ? '—' : device.properties[key] + ' ' + unit }}
              </dd>
            </div>
          </dl>
        </template>
        <div class="row" v-if="device">
          <button
            v-for="value in lightValues"
            :key="value"
            :disabled="!canSetLight"
            @click="setLight(value)"
          >
            {{ value === 'ON' ? '打开车灯' : '关闭车灯' }}
          </button>
        </div>
        <p v-if="lightMessage" class="vehicle-status" role="status">{{ lightMessage }}</p>
      </section>
      <section>
        <h2>运输任务<i></i><button class="primary" @click="post('tasks')">＋ 新建运单</button></h2>
        <p>
          装载位　<b>{{ s.load || '空闲' }}</b
          ><i></i>卸料位　<b>{{ s.unload || '空闲' }}</b>
        </p>
        <div class="hint" v-if="s.queue.length">
          {{ s.queue[0] }} 等 {{ s.queue.length }} 单排队 · {{ s.reason }}
        </div>
        <div class="hint" v-else>
          {{ busy ? '装载区 → 分岔口 → 卸料区' : '新建运单后，系统按预计到达时间派车' }}
        </div>
      </section>
      <section>
        <h2>
          路网管制<i></i
          ><span :class="s.path ? 'a' : 'red'">{{
            s.path
              ? (s.path[1][1] == 'MAIN' ? '主路' : '绕行') + ' · ' + s.path[0] + ' s'
              : '双路封闭'
          }}</span>
        </h2>
        <div class="row">
          <button
            v-for="(r, j) in roadIds"
            :class="{ red: s.closed.includes(r) }"
            @click="post('road', r)"
          >
            {{ s.closed.includes(r) ? '开放' : '封闭' }}{{ j ? '绕行路' : '主路' }}
          </button>
        </div>
      </section>
      <section>
        <h2>
          发车检查<i></i><small>{{ check ? check.vehicle_id : '等待装载' }}</small>
        </h2>
        <p>
          防护提示 · {{ s.source == 'android_camera' ? '平板上报' : '测试输入' }}<i></i
          ><span :class="check?.ppe_result == 'WORN' ? 'a' : 'warm'">{{
            check ? ppe[check.ppe_result] : '—'
          }}</span>
        </p>
        <div class="row">
          <button
            v-for="(v, k) in ppe"
            :disabled="!check"
            :class="{ on: check?.ppe_result === k }"
            @click="post('vision-events', k)"
          >
            {{ v }}
          </button>
        </div>
        <p>
          发车通道<i></i
          ><span :class="check?.departure_area_clear ? 'a' : 'warm'">{{
            check?.departure_area_clear == null
              ? '未确认'
              : check.departure_area_clear
                ? '已清空'
                : '行人占道'
          }}</span>
        </p>
        <div class="row">
          <button :disabled="!check" @click="post('lane', false)">行人占道</button
          ><button :disabled="!check" @click="post('lane', true)">清空通道</button
          ><button :disabled="!check" class="primary" @click="post('approve')">司机确认</button>
        </div>
      </section>
      <section class="logs">
        <h2>调度记录<i></i><small>最近 100 条</small></h2>
        <div>
          <p v-for="l in s.log">
            <time>{{ clock(l[0]) }}</time
            >{{ l[1] }}
          </p>
        </div>
      </section>
    </aside>
    <div id="toast" v-if="toast">{{ toast }}</div>
  </main>
</template>

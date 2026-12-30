import { createApp, h, ref, shallowRef } from 'vue'
import { TRUCK_IDS } from '../contracts'
import { createTwinApi } from '../dispatch/api'
import { createTwinSession } from '../dispatch/session'
import { initialDispatchState } from '../dispatch/model'
import { twinSample, type Sample } from './telemetry'
import TwinPanel from './TwinPanel.vue'

export function mountTwin(status: HTMLElement) {
  const api = createTwinApi()
  const index = ref(0)
  const state = shallowRef(initialDispatchState())
  const samples = shallowRef<Sample[]>([])
  let updated = -Infinity
  function update() {
    const current = state.value
    const online = current.connection === 'online'
    const elapsed = performance.now() - updated
    samples.value = TRUCK_IDS.map((id) =>
      twinSample(
        online ? current.trucks.find((t) => t.truck_id === id) : undefined,
        current.mode,
        current.serverTime,
        elapsed,
      ),
    )
    const item = samples.value[index.value]
    status.textContent = !online
      ? current.connection === 'offline'
        ? '已断开 · 重连中'
        : '连接中'
      : !item?.ready
        ? (item?.reason ?? '等待数据')
        : item.live
          ? 'IoTDA · 影子'
          : current.mode === 'mock'
            ? '孪生 · Mock'
            : '孪生 · 仿真车'
    status.classList.toggle('down', !item?.ready)
  }
  const session = createTwinSession({
    api,
    wsUrl: new URL('/api/v1/ws', location.href).href.replace(/^http/, 'ws'),
    createSocket: (url) => new WebSocket(url),
    onState(next) {
      if (next.trucks !== state.value.trucks || next.connection !== 'online') updated = performance.now()
      state.value = next
      update()
    },
  })
  const app = createApp({
    render() {
      return h(TwinPanel, {
        id: TRUCK_IDS[index.value]!,
        sample: samples.value[index.value],
        mode: state.value.mode,
        api,
      })
    },
  })
  app.mount('#twin')
  let lastRestart = performance.now()
  let suspended = false
  const timer = setInterval(() => {
    if (suspended) return
    update()
    // Some proxies keep a dead socket open without delivering a close event.
    const now = performance.now()
    if (state.value.connection !== 'offline' && now - Math.max(updated, lastRestart) > 8000) {
      session.stop()
      lastRestart = now
      session.start()
    }
  }, 200)
  session.start()
  function hide() {
    suspended = true
    session.stop()
    updated = -Infinity
    state.value = initialDispatchState()
    update()
  }
  function show(e: PageTransitionEvent) {
    if (e.persisted) {
      suspended = false
      lastRestart = performance.now()
      session.start()
    }
  }
  window.addEventListener('pagehide', hide)
  window.addEventListener('pageshow', show)
  if (import.meta.hot)
    import.meta.hot.dispose(() => {
      window.removeEventListener('pagehide', hide)
      window.removeEventListener('pageshow', show)
      clearInterval(timer)
      session.stop()
      app.unmount()
    })
  return {
    select(i: number) {
      index.value = i
      update()
    },
    sample(i: number) {
      return samples.value[i]
    },
  }
}

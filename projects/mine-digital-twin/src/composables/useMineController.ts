import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import mapJson from '../../public/mine-map.json';
import {
  confirmDriver as engineConfirmDriver,
  createSimulation,
  createTask as engineCreateTask,
  recordHelmetEvent as engineRecordHelmetEvent,
  setLaneOccupied as engineSetLaneOccupied,
  stepSimulation,
  toggleRoads as engineToggleRoads
} from '../domain/engine';
import type { ActionResult, MineMap, MineState } from '../domain/engine';
const map = mapJson as unknown as MineMap;
export type NoticeTone = 'info' | 'warn' | 'success';
export function useMineController() {
  let localState = createSimulation(map);
  const state = ref<MineState>(structuredClone(localState));
  const serverOnline = ref(false);
  const selectedVehicleId = ref('TRUCK-01');
  const notice = ref('');
  const noticeTone = ref<NoticeTone>('info');
  const bridgeUrl = ref('');
  const androidEndpoints = ref<string[]>([]);
  let noticeTimer: ReturnType<typeof setTimeout> | null = null;
  let pollTimer: ReturnType<typeof setInterval> | null = null;
  let localTimer: ReturnType<typeof setInterval> | null = null;
  let polling = false;
  const speedMultiplier = computed(() => state.value.speedMultiplier || 1);
  function showNotice(text: string, tone: NoticeTone = 'info') {
    notice.value = text;
    noticeTone.value = tone;
    if (noticeTimer) clearTimeout(noticeTimer);
    noticeTimer = setTimeout(() => { notice.value = ''; }, 6000);
  }
  function publishLocal() {
    state.value = structuredClone(localState);
  }
  async function poll() {
    if (polling) return;
    polling = true;
    try {
      const res = await fetch('/api/mine/state', { signal: AbortSignal.timeout(2800) });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const next = (await res.json()) as MineState;
      if (!Array.isArray(next.vehicles)) throw new Error('状态格式不匹配');
      serverOnline.value = true;
      localState = structuredClone(next);
      state.value = next;
    } catch {
      serverOnline.value = false;
    } finally {
      polling = false;
    }
  }
  async function loadConfig() {
    if (!serverOnline.value) return;
    try {
      const res = await fetch('/api/mine/config', { signal: AbortSignal.timeout(3000) });
      if (!res.ok) return;
      const data = await res.json();
      bridgeUrl.value = data.bridgeUrl || '';
      androidEndpoints.value = Array.isArray(data.androidEndpoints) ? data.androidEndpoints : [];
    } catch {
      androidEndpoints.value = [];
    }
  }
  async function postAction(path: string, body: Record<string, unknown>, localFn: () => ActionResult): Promise<ActionResult> {
    if (!serverOnline.value) {
      const result = localFn();
      publishLocal();
      if (result.reason) showNotice(result.reason, result.ok ? 'info' : 'warn');
      return result;
    }
    try {
      const res = await fetch(path, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body)
      });
      const json = (await res.json()) as ActionResult;
      if (!res.ok || json.ok === false) {
        showNotice(json.reason || `请求失败 HTTP ${res.status}`, 'warn');
        return json;
      }
      await poll();
      return json;
    } catch {
      serverOnline.value = false;
      const result = localFn();
      publishLocal();
      showNotice('调度服务连接中断，已切换浏览器本地仿真', 'warn');
      return result;
    }
  }
  async function startTask() {
    const result = await postAction('/api/mine/tasks', {}, () => engineCreateTask(localState, map));
    if (result.ok && typeof result.vehicleId === 'string') {
      selectedVehicleId.value = result.vehicleId;
      showNotice(`已派 ${result.vehicleId}：${result.reason || ''}`, 'success');
    }
    return result;
  }
  async function confirmSelectedDriver() {
    return postAction('/api/mine/driver-confirm', { vehicleId: selectedVehicleId.value }, () => engineConfirmDriver(localState, map, selectedVehicleId.value));
  }
  async function toggleLaneOccupied() {
    const next = !state.value.lane.occupied;
    return postAction('/api/mine/lane', { occupied: next, kind: 'pedestrian' }, () => engineSetLaneOccupied(localState, next, 'pedestrian'));
  }
  async function toggleMainRoad() {
    const closed = !state.value.closedRoadIds.includes('fork-main');
    const ids = ['fork-main', 'main-unload'];
    return postAction('/api/mine/roads/toggle', { roadIds: ids, closed }, () => engineToggleRoads(localState, map, ids, closed));
  }
  async function setSpeed(value: number) {
    if (!serverOnline.value) {
      localState.speedMultiplier = value;
      publishLocal();
      return;
    }
    await postAction('/api/mine/speed', { value }, () => ({ ok: true }));
    state.value.speedMultiplier = value;
  }
  async function toggleLamp() {
    const physical = state.value.vehicles.find((v) => v.kind === 'physical') || state.value.vehicles[0];
    const desired = !physical.lampOn;
    return postAction('/api/mine/lamp', { vehicleId: physical.id, on: desired }, () => {
      const localPhysical = localState.vehicles.find((v) => v.kind === 'physical') || localState.vehicles[0];
      localPhysical.lampOn = desired;
      localPhysical.lampSource = 'simulation';
      return { ok: true, reason: `仿真车灯已${desired ? '点亮' : '熄灭'}（未配置 IoTDA 桥接）` };
    });
  }
  async function injectHelmet(verdict: 'WORN' | 'SUSPECTED_NO_HELMET' | 'NO_TARGET') {
    const payload = {
      deviceId: 'SCENE-TEST', verdict, source: 'test_fixture',
      helmetCount: verdict === 'WORN' ? 1 : 0,
      headCount: verdict === 'SUSPECTED_NO_HELMET' ? 1 : 0,
      confidence: 0.94
    };
    return postAction('/api/mine/helmet-events', payload, () => engineRecordHelmetEvent(localState, payload));
  }
  async function resetDemo() {
    const result = await postAction('/api/mine/reset', {}, () => {
      localState = createSimulation(map);
      return { ok: true, reason: '演示场景已重置' };
    });
    selectedVehicleId.value = 'TRUCK-01';
    if (result.ok) showNotice('演示场景已重置', 'success');
  }
  async function saveBridgeUrl(url: string) {
    bridgeUrl.value = url.trim();
    if (!serverOnline.value) {
      showNotice('保存桥接地址需先启动本地调度服务（npm run demo）', 'warn');
      return false;
    }
    const result = await postAction('/api/mine/config', { bridgeUrl: bridgeUrl.value }, () => ({ ok: true }));
    if (result.ok) {
      await loadConfig();
      showNotice(bridgeUrl.value ? '已保存 IoTDA 桥接地址' : '已清除桥接地址，车灯使用仿真源', 'success');
    }
    return result.ok;
  }
  onMounted(() => {
    void poll().then(loadConfig);
    pollTimer = setInterval(poll, 900);
    localTimer = setInterval(() => {
      if (serverOnline.value) return;
      stepSimulation(localState, map, 0.25 * localState.speedMultiplier);
      publishLocal();
    }, 250);
  });
  onBeforeUnmount(() => {
    if (pollTimer) clearInterval(pollTimer);
    if (localTimer) clearInterval(localTimer);
    if (noticeTimer) clearTimeout(noticeTimer);
  });
  return {
    state, serverOnline, selectedVehicleId, notice, noticeTone, speedMultiplier,
    bridgeUrl, androidEndpoints, showNotice, startTask, confirmSelectedDriver,
    toggleLaneOccupied, toggleMainRoad, setSpeed, toggleLamp, injectHelmet, resetDemo, saveBridgeUrl
  };
}

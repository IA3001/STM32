const VALID_VERDICTS = new Set(['WORN', 'SUSPECTED_NO_HELMET', 'UNKNOWN', 'NO_TARGET']);
const ACTIVE_PHASES = new Set(['TO_LOAD', 'LOADING', 'WAIT_DRIVER', 'HAULING', 'WAIT_ROUTE', 'UNLOADING']);
export function createSimulation(map) {
  const state = {
    schemaVersion: 1,
    revision: 1,
    updatedAt: Date.now(),
    speedMultiplier: 1,
    closedRoadIds: [],
    lane: { occupied: false, kind: 'none' },
    bridge: { configured: false, connected: false, lastError: '' },
    loadingBy: null,
    unloadingBy: null,
    helmet: {
      verdict: 'NO_TARGET', source: 'none', confidence: 0,
      helmetCount: 0, headCount: 0, deviceId: null, receivedAt: null
    },
    vehicles: [
      createVehicle('TRUCK-01', '01 号矿卡', 'physical', 'STAGE_A', map, 86),
      createVehicle('SIM-02', '02 号仿真车', 'simulated', 'STAGE_B', map, 92)
    ],
    logs: []
  };
  addLog(state, 'info', '本地调度场景已就绪');
  return state;
}
function createVehicle(id, label, kind, nodeId, map, battery) {
  const position = [...nodePosition(map, nodeId)];
  return {
    id, label, kind, node: nodeId, position, heading: 0,
    phase: 'IDLE', phaseElapsed: 0, reason: '待命',
    segment: null, routeRoadIds: [], routeVersion: 0, driverConfirmed: false,
    job: null, lampOn: false, lampSource: 'simulation', lampPending: false,
    telemetrySource: 'simulation', lastReportAt: null, online: true,
    battery, temp: kind === 'physical' ? 26.4 : 25.1, humi: 42, lumi: 680, speed: 0
  };
}
export function shortestPath(map, fromId, toId, closedRoadIds = []) {
  const closed = new Set(closedRoadIds);
  if (fromId === toId) return { nodes: [fromId], roadIds: [], seconds: 0 };
  const distances = new Map(map.nodes.map((n) => [n.id, Infinity]));
  const previous = new Map();
  const unvisited = new Set(map.nodes.map((n) => n.id));
  distances.set(fromId, 0);
  while (unvisited.size) {
    let current = null;
    let best = Infinity;
    for (const id of unvisited) {
      const d = distances.get(id) ?? Infinity;
      if (d < best || (d === best && current !== null && id < current)) {
        current = id;
        best = d;
      }
    }
    if (current === null || best === Infinity) break;
    unvisited.delete(current);
    if (current === toId) break;
    for (const road of map.roads) {
      if (road.from !== current || closed.has(road.id)) continue;
      const next = best + road.seconds;
      if (next < (distances.get(road.to) ?? Infinity)) {
        distances.set(road.to, next);
        previous.set(road.to, { from: current, roadId: road.id });
      }
    }
  }
  const total = distances.get(toId) ?? Infinity;
  if (!Number.isFinite(total)) return null;
  const roadIds = [];
  let cursor = toId;
  while (cursor !== fromId) {
    const step = previous.get(cursor);
    if (!step) return null;
    roadIds.unshift(step.roadId);
    cursor = step.from;
  }
  const nodes = [fromId];
  for (const roadId of roadIds) nodes.push(findRoad(map, roadId).to);
  return { nodes, roadIds, seconds: total };
}
export function createTask(state, map, payload = {}) {
  const candidates = [];
  for (const vehicle of state.vehicles) {
    if (vehicle.job && ACTIVE_PHASES.has(vehicle.phase)) continue;
    if (!vehicle.online) continue;
    const path = shortestPath(map, vehicle.node, 'LOAD', state.closedRoadIds);
    if (path) candidates.push({ vehicle, path });
  }
  if (!candidates.length) {
    return { ok: false, status: 409, reason: '没有可到达装载区的空闲车辆' };
  }
  candidates.sort((a, b) => a.path.seconds - b.path.seconds || a.vehicle.id.localeCompare(b.vehicle.id));
  const chosen = candidates[0];
  const v = chosen.vehicle;
  const now = Date.now();
  const candidateEtas = {};
  for (const c of candidates) candidateEtas[c.vehicle.id] = c.path.seconds;
  v.phase = chosen.path.seconds > 0 ? 'TO_LOAD' : 'LOADING';
  v.phaseElapsed = 0;
  v.driverConfirmed = false;
  v.segment = null;
  v.routeRoadIds = [];
  v.job = {
    id: `TASK-${new Date(now).toISOString().replace(/[-:TZ.]/g, '').slice(0, 14)}-${state.revision + 1}`,
    fromNode: 'LOAD',
    toNode: 'UNLOAD',
    status: v.phase,
    createdAt: now,
    reason: `预计 ${chosen.path.seconds} 秒到装载区`
  };
  state.lastSelection = candidateEtas;
  if (v.phase === 'TO_LOAD') {
    planVehicleRoute(v, map, state.closedRoadIds, 'LOAD');
  } else {
    beginLoading(state, v);
  }
  syncJob(v);
  addLog(state, 'info', `派车 ${v.id}：候选到达时间 ${JSON.stringify(candidateEtas)}`);
  bump(state);
  return { ok: true, reason: v.job.reason, vehicleId: v.id, candidates: candidateEtas };
}
export function confirmDriver(state, map, vehicleId) {
  const v = findVehicle(state, vehicleId);
  if (!v) return { ok: false, status: 404, reason: '车辆不存在' };
  if (v.phase !== 'WAIT_DRIVER') return { ok: false, status: 409, reason: '当前不在发车确认阶段' };
  if (state.lane.occupied) {
    addLog(state, 'warn', `${v.id} 发车被拒绝：车道占用`);
    bump(state);
    return { ok: false, status: 409, reason: '车道仍有人员或障碍，不能发车' };
  }
  v.driverConfirmed = true;
  const path = shortestPath(map, v.node, 'UNLOAD', state.closedRoadIds);
  if (!path) {
    v.phase = 'WAIT_ROUTE';
    v.phaseElapsed = 0;
    v.routeRoadIds = [];
    v.reason = '前往卸料区的道路全部封闭，原地等待';
    syncJob(v);
    addLog(state, 'warn', `${v.id} 暂无可通道路，原地等待恢复`);
    bump(state);
    return { ok: true, reason: v.reason };
  }
  beginHauling(v, map, state.closedRoadIds);
  addLog(state, 'info', `${v.id} 司机确认发车：${v.reason}`);
  bump(state);
  return { ok: true, reason: v.reason };
}
export function setLaneOccupied(state, occupied, kind = 'pedestrian') {
  state.lane.occupied = Boolean(occupied);
  state.lane.kind = occupied ? kind : 'none';
  for (const v of state.vehicles) {
    if (v.phase !== 'WAIT_DRIVER') continue;
    v.reason = occupied ? '车道被占用，继续等待' : '车道已清空，等待司机确认';
    syncJob(v);
  }
  addLog(state, occupied ? 'warn' : 'info', occupied ? '车道出现人员/障碍，发车保持等待' : '车道占用已解除');
  bump(state);
  return { ok: true };
}
export function toggleRoads(state, map, roadIds, closed) {
  const next = new Set(state.closedRoadIds);
  for (const id of roadIds) {
    if (!findRoad(map, id)) return { ok: false, status: 404, reason: `道路不存在：${id}` };
    if (closed) next.add(id);
    else next.delete(id);
  }
  state.closedRoadIds = [...next];
  for (const v of state.vehicles) {
    if (v.phase === 'HAULING' || v.phase === 'WAIT_ROUTE') replanHauling(v, map, state.closedRoadIds);
  }
  addLog(state, closed ? 'warn' : 'info', `${closed ? '封闭' : '恢复'}道路 ${roadIds.join('、')}，路线已重算`);
  bump(state);
  return { ok: true, closedRoadIds: [...state.closedRoadIds] };
}
export function recordHelmetEvent(state, event = {}) {
  const verdict = VALID_VERDICTS.has(event.verdict) ? event.verdict : 'UNKNOWN';
  const source = event.source === 'test_fixture' ? 'test_fixture' : 'camera_live';
  const prev = state.helmet.verdict;
  state.helmet = {
    verdict,
    source,
    confidence: Number.isFinite(Number(event.confidence)) ? Math.max(0, Math.min(1, Number(event.confidence))) : 0,
    helmetCount: Number(event.helmetCount) || 0,
    headCount: Number(event.headCount) || 0,
    deviceId: String(event.deviceId || 'HMI'),
    receivedAt: Date.now()
  };
  if (prev !== verdict || source === 'test_fixture') {
    const tag = source === 'test_fixture' ? '[测试注入] ' : '';
    const text = verdict === 'SUSPECTED_NO_HELMET' ? `${tag}收到疑似未戴头盔提示，待安全员复核`
      : verdict === 'WORN' ? `${tag}收到已佩戴头盔回报`
        : verdict === 'NO_TARGET' ? `${tag}检查区目标已离开或遮挡` : `${tag}头盔识别结果不确定`;
    addLog(state, verdict === 'SUSPECTED_NO_HELMET' ? 'warn' : 'info', text);
  }
  bump(state);
  return { ok: true };
}
export function stepSimulation(state, map, dtSeconds) {
  let remaining = Math.max(0, Number(dtSeconds) || 0);
  if (remaining <= 0) return state;
  for (const v of state.vehicles) advanceVehicle(state, v, map, remaining);
  state.updatedAt = Date.now();
  state.revision += 1;
  return state;
}
function advanceVehicle(state, v, map, dt) {
  let budget = Math.min(dt, 600);
  let guard = 0;
  while (budget > 0.0001 && guard++ < 64) {
    if (v.phase === 'LOADING') {
      const used = Math.min(budget, Math.max(0, 4 - v.phaseElapsed));
      v.phaseElapsed += used;
      budget -= used;
      if (v.phaseElapsed >= 4 - 0.0001) {
        if (state.loadingBy === v.id) state.loadingBy = null;
        v.phase = 'WAIT_DRIVER';
        v.phaseElapsed = 0;
        v.speed = 0;
        v.reason = state.lane.occupied ? '车道被占用，继续等待' : '通道可通行，等待司机确认';
        syncJob(v);
        addLog(state, 'info', `${v.id} 装载完成，等待司机确认发车`);
      } else {
        v.speed = 0;
      }
      continue;
    }
    if (v.phase === 'UNLOADING') {
      const used = Math.min(budget, Math.max(0, 5 - v.phaseElapsed));
      v.phaseElapsed += used;
      budget -= used;
      if (v.phaseElapsed >= 5 - 0.0001) {
        if (state.unloadingBy === v.id) state.unloadingBy = null;
        v.phase = 'DONE';
        v.phaseElapsed = 0;
        v.speed = 0;
        v.reason = '本趟运石任务完成';
        syncJob(v);
        addLog(state, 'info', `${v.id} 已卸料，任务完成`);
      } else {
        v.speed = 0;
      }
      continue;
    }
    if (v.phase === 'TO_LOAD') {
      if (!v.segment) {
        if (state.loadingBy && state.loadingBy !== v.id) {
          v.reason = '装载位被占用，在装载区前等待';
          syncJob(v);
          return;
        }
        if (v.node === 'LOAD' || v.routeRoadIds.length) {
          if (!startNextSegment(v, map)) {
            beginLoading(state, v);
            continue;
          }
        } else {
          planVehicleRoute(v, map, state.closedRoadIds, 'LOAD');
          if (!startNextSegment(v, map)) {
            beginLoading(state, v);
            continue;
          }
        }
      }
      const used = advanceSegment(v, map, budget);
      budget -= used;
      if (!v.segment) {
        if (v.routeRoadIds.length) {
          planVehicleRoutePreservingNode(v, map, state.closedRoadIds, 'LOAD');
        } else if (v.node === 'LOAD') {
          beginLoading(state, v);
        } else {
          planVehicleRoute(v, map, state.closedRoadIds, 'LOAD');
        }
      }
      continue;
    }
    if (v.phase === 'HAULING' || v.phase === 'WAIT_ROUTE') {
      if (!v.segment && v.node === 'UNLOAD') {
        arriveUnload(state, v);
        if (v.phase === 'HAULING') return;
        continue;
      }
      if (!v.segment) {
        const path = shortestPath(map, v.node, 'UNLOAD', state.closedRoadIds);
        if (!path) {
          v.phase = 'WAIT_ROUTE';
          v.speed = 0;
          v.reason = '所有去卸料区道路封闭，原地等待';
          syncJob(v);
          return;
        }
        v.routeRoadIds = [...path.roadIds];
        v.phase = 'HAULING';
        syncJob(v);
        if (!path.roadIds.length || !startNextSegment(v, map)) {
          arriveUnload(state, v);
          continue;
        }
      }
      const used = advanceSegment(v, map, budget);
      budget -= used;
      if (!v.segment && v.phase === 'HAULING') {
        if (v.node === 'UNLOAD' && !v.routeRoadIds.length) {
          arriveUnload(state, v);
        } else {
          const path = shortestPath(map, v.node, 'UNLOAD', state.closedRoadIds);
          v.routeRoadIds = path ? path.roadIds.slice(1) : [];
          if (!path || !path.roadIds.length) {
            if (path) arriveUnload(state, v);
            else {
              v.phase = 'WAIT_ROUTE';
              v.reason = '下一节点无可通道路，原地等待';
              syncJob(v);
            }
          } else {
            v.routeVersion += 1;
            v.reason = state.closedRoadIds.length ? '主路封闭，按绕行路线运输' : '主路畅通，按主路运输';
            syncJob(v);
          }
        }
      }
      continue;
    }
    v.speed = 0;
    return;
  }
}
function beginLoading(state, v) {
  v.phase = 'LOADING';
  v.phaseElapsed = 0;
  v.segment = null;
  v.routeRoadIds = [];
  v.speed = 0;
  state.loadingBy = v.id;
  v.reason = '正在装载矿石';
  syncJob(v);
  addLog(state, 'info', `${v.id} 到达装载区，开始装载`);
}
function beginHauling(v, map, closedRoadIds) {
  v.phase = 'HAULING';
  v.phaseElapsed = 0;
  const path = shortestPath(map, v.node, 'UNLOAD', closedRoadIds);
  v.routeRoadIds = path ? path.roadIds : [];
  v.routeVersion += 1;
  if (!startNextSegment(v, map)) {
    v.phase = 'WAIT_ROUTE';
    v.reason = '路线不可达';
    v.speed = 0;
  } else {
    const usesBypass = v.segment.roadId.includes('bypass') || v.routeRoadIds.some((id) => id.includes('bypass'));
    v.reason = usesBypass ? '主路封闭或较远，司机沿建议绕行路行驶' : '沿主路前往卸料区';
  }
  syncJob(v);
}
function replanHauling(v, map, closedRoadIds) {
  const origin = v.segment ? v.segment.to : v.node;
  const path = shortestPath(map, origin, 'UNLOAD', closedRoadIds);
  v.routeVersion += 1;
  if (path) {
    v.routeRoadIds = path.roadIds;
    v.reason = path.roadIds.some((id) => id.includes('bypass')) ? '主路封闭，前方岔口改走绕行路' : '路线已更新';
    v.phase = 'HAULING';
  } else {
    v.routeRoadIds = [];
    if (!v.segment) {
      v.phase = 'WAIT_ROUTE';
      v.reason = '前方道路封闭，原地等待恢复';
    }
  }
  syncJob(v);
}
function planVehicleRoute(v, map, closedRoadIds, target) {
  const path = shortestPath(map, v.node, target, closedRoadIds);
  v.routeRoadIds = path ? path.roadIds : [];
  v.routeVersion += 1;
}
function planVehicleRoutePreservingNode(v, map, closedRoadIds, target) {
  planVehicleRoute(v, map, closedRoadIds, target);
}
function startNextSegment(v, map) {
  while (v.routeRoadIds.length) {
    const roadId = v.routeRoadIds.shift();
    const road = findRoad(map, roadId);
    if (!road || road.from !== v.node) return false;
    v.segment = { roadId: road.id, from: road.from, to: road.to, progress: 0, duration: road.seconds };
    v.heading = segmentHeading(road, 0);
    return true;
  }
  v.speed = 0;
  return false;
}
function advanceSegment(v, map, budget) {
  const seg = v.segment;
  if (!seg) return budget;
  const road = findRoad(map, seg.roadId);
  const remainingDuration = Math.max(0.001, (1 - seg.progress) * seg.duration);
  const used = Math.min(budget, remainingDuration);
  seg.progress = Math.min(1, seg.progress + used / seg.duration);
  const pos = samplePolyline(road.points, seg.progress);
  const ahead = samplePolyline(road.points, Math.min(1, seg.progress + 0.02));
  v.position = pos;
  v.heading = Math.atan2(ahead[0] - pos[0], ahead[1] - pos[1]);
  v.speed = used > 0 ? 24 : 0;
  v.phaseElapsed += used;
  if (seg.progress >= 1 - 0.00001) {
    v.node = seg.to;
    v.position = [...nodePosition(map, v.node)];
    v.segment = null;
  }
  return used;
}
function arriveUnload(state, v) {
  if (state.unloadingBy && state.unloadingBy !== v.id) {
    v.speed = 0;
    v.reason = '卸料位被占用，排队等待';
    syncJob(v);
    return;
  }
  state.unloadingBy = v.id;
  v.phase = 'UNLOADING';
  v.phaseElapsed = 0;
  v.segment = null;
  v.routeRoadIds = [];
  v.speed = 0;
  v.reason = '正在卸料';
  syncJob(v);
  addLog(state, 'info', `${v.id} 到达卸料区，开始卸料`);
}
export function remainingRoadIds(vehicle) {
  return [...(vehicle.segment ? [vehicle.segment.roadId] : []), ...(vehicle.routeRoadIds || [])];
}
export function remainingRoutePoints(map, vehicle) {
  const points = [];
  if (vehicle.segment) {
    const road = findRoad(map, vehicle.segment.roadId);
    const tail = slicePolyline(road.points, vehicle.segment.progress);
    points.push(...tail);
    let from = road.to;
    for (const id of vehicle.routeRoadIds || []) {
      const r = findRoad(map, id);
      if (!r || r.from !== from) break;
      points.push(...r.points.slice(1));
      from = r.to;
    }
  } else {
    points.push([...vehicle.position]);
    let from = vehicle.node;
    for (const id of vehicle.routeRoadIds || []) {
      const r = findRoad(map, id);
      if (!r || r.from !== from) break;
      points.push(...r.points.slice(1));
      from = r.to;
    }
  }
  return points;
}
function syncJob(v) {
  if (v.job) {
    v.job.status = v.phase;
    v.job.reason = v.reason;
  }
}
function findRoad(map, id) {
  return map.roads.find((r) => r.id === id);
}
function nodePosition(map, id) {
  const node = map.nodes.find((n) => n.id === id);
  return node ? node.position : [0, 0];
}
function findVehicle(state, id) {
  return state.vehicles.find((v) => v.id === id) || null;
}
function samplePolyline(points, progress) {
  if (points.length === 1) return [...points[0]];
  const lengths = [];
  let total = 0;
  for (let i = 1; i < points.length; i++) {
    const len = Math.hypot(points[i][0] - points[i - 1][0], points[i][1] - points[i - 1][1]);
    lengths.push(len);
    total += len;
  }
  let target = Math.max(0, Math.min(1, progress)) * total;
  for (let i = 0; i < lengths.length; i++) {
    if (target <= lengths[i] || i === lengths.length - 1) {
      const t = lengths[i] > 0 ? target / lengths[i] : 0;
      return [points[i][0] + (points[i + 1][0] - points[i][0]) * t, points[i][1] + (points[i + 1][1] - points[i][1]) * t];
    }
    target -= lengths[i];
  }
  return [...points[points.length - 1]];
}
function slicePolyline(points, progress) {
  const out = [];
  const steps = 16;
  for (let i = 0; i <= steps; i++) out.push(samplePolyline(points, progress + (1 - progress) * (i / steps)));
  return out;
}
function segmentHeading(road, progress) {
  const a = samplePolyline(road.points, progress);
  const b = samplePolyline(road.points, progress + 0.05);
  return Math.atan2(b[0] - a[0], b[1] - a[1]);
}
function addLog(state, level, text) {
  state.logs.unshift({ id: `${Date.now()}-${Math.random().toString(36).slice(2, 7)}`, time: Date.now(), level, text });
  if (state.logs.length > 30) state.logs.length = 30;
}
function bump(state) {
  state.revision += 1;
  state.updatedAt = Date.now();
}
export { ACTIVE_PHASES };

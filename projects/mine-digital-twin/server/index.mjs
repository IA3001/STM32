import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { fileURLToPath } from 'node:url';
import {
  confirmDriver, createSimulation, createTask, recordHelmetEvent,
  setLaneOccupied, stepSimulation, toggleRoads
} from '../src/domain/engine.js';
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rootDir = path.resolve(__dirname, '..');
const map = JSON.parse(fs.readFileSync(path.join(rootDir, 'public', 'mine-map.json'), 'utf8'));
const port = Number(process.env.PORT || 8787);
let state = createSimulation(map);
let bridgeUrl = (process.env.IOTDA_BRIDGE_URL || '').replace(/\/+$/, '');
let bridgePollInFlight = false;
state.bridge = { configured: Boolean(bridgeUrl), connected: false, lastError: '' };
function lanAddresses() {
  const preferred = [];
  const fallback = [];
  for (const [name, list] of Object.entries(os.networkInterfaces())) {
    for (const item of list || []) {
      if (item.family !== 'IPv4' || item.internal) continue;
      if (/vEthernet|VMware|VirtualBox|Hyper-V|WSL|Loopback|Meta|Tailscale/i.test(name)) fallback.push(item.address);
      else preferred.push(item.address);
    }
  }
  return [...preferred, ...fallback.filter((ip) => !preferred.includes(ip))];
}
function publicConfig() {
  return {
    bridgeUrl,
    apiPort: port,
    androidEndpoints: lanAddresses().map((ip) => `http://${ip}:${port}`)
  };
}
function pushLog(level, text) {
  state.logs.unshift({ id: `${Date.now()}-${Math.random().toString(36).slice(2, 7)}`, time: Date.now(), level, text });
  if (state.logs.length > 30) state.logs.length = 30;
}
function sendJson(res, status, data) {
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Methods': 'GET,POST,OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type'
  });
  res.end(JSON.stringify(data));
}
async function readJson(req) {
  let raw = '';
  for await (const chunk of req) {
    raw += chunk;
    if (raw.length > 1024 * 1024) throw new Error('请求体过大');
  }
  return raw.trim() ? JSON.parse(raw) : {};
}
async function handleApi(req, res, url) {
  if (req.method === 'GET' && url.pathname === '/api/health') {
    sendJson(res, 200, { ok: true, service: 'mine-dispatch', revision: state.revision });
    return true;
  }
  if (req.method === 'GET' && url.pathname === '/api/mine/state') {
    sendJson(res, 200, state);
    return true;
  }
  if (req.method === 'GET' && url.pathname === '/api/mine/config') {
    sendJson(res, 200, publicConfig());
    return true;
  }
  if (req.method !== 'POST') return false;
  const body = await readJson(req);
  let result = { ok: true };
  switch (url.pathname) {
    case '/api/mine/tasks':
      result = createTask(state, map, body);
      break;
    case '/api/mine/driver-confirm': {
      const fallback = state.vehicles.find((v) => v.phase === 'WAIT_DRIVER');
      result = confirmDriver(state, map, body.vehicleId || fallback?.id || 'TRUCK-01');
      break;
    }
    case '/api/mine/lane':
      result = setLaneOccupied(state, Boolean(body.occupied), body.kind || 'pedestrian');
      break;
    case '/api/mine/roads/toggle':
      result = toggleRoads(state, map, Array.isArray(body.roadIds) ? body.roadIds : [], Boolean(body.closed));
      break;
    case '/api/mine/helmet-events':
      result = recordHelmetEvent(state, body);
      break;
    case '/api/mine/speed':
      state.speedMultiplier = [1, 2, 4].includes(Number(body.value)) ? Number(body.value) : 1;
      break;
    case '/api/mine/advance':
      stepSimulation(state, map, Math.max(0, Math.min(300, Number(body.seconds) || 0)));
      break;
    case '/api/mine/reset': {
      state = createSimulation(map);
      state.bridge = { configured: Boolean(bridgeUrl), connected: false, lastError: '' };
      result = { ok: true, message: '演示状态已重置' };
      break;
    }
    case '/api/mine/config':
      bridgeUrl = String(body.bridgeUrl || '').trim().replace(/\/+$/, '');
      if (bridgeUrl && !/^https?:\/\//i.test(bridgeUrl)) {
        bridgeUrl = '';
        result = { ok: false, status: 400, reason: 'bridgeUrl 必须是 http:// 或 https:// 地址' };
      } else {
        state.bridge = { configured: Boolean(bridgeUrl), connected: false, lastError: '' };
        result = { ok: true, ...publicConfig() };
      }
      break;
    case '/api/mine/lamp': {
      const physical = state.vehicles.find((v) => v.id === (body.vehicleId || 'TRUCK-01')) || state.vehicles[0];
      const on = Boolean(body.on);
      if (bridgeUrl) {
        try {
          const response = await fetch(`${bridgeUrl}/command`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ serviceId: 'SmartCockpit', commandName: 'Light', paras: { Light: on ? 'ON' : 'OFF' } }),
            signal: AbortSignal.timeout(8000)
          });
          if (!response.ok) throw new Error(`桥接服务 HTTP ${response.status}`);
          physical.lampPending = true;
          state.bridge.connected = true;
          result = { ok: true, pending: true, reason: '命令已交给桥接服务，等待实体 lampSt 回报' };
        } catch (error) {
          result = { ok: false, status: 502, reason: `IoTDA 桥接不可达：${error.message}` };
        }
      } else {
        physical.lampOn = on;
        physical.lampSource = 'simulation';
        physical.lampPending = false;
        pushLog('info', `仿真车灯切换为 ${on ? 'ON' : 'OFF'}（未接实物 IoTDA）`);
        state.revision += 1;
        result = { ok: true, simulated: true, reason: '当前未配置 IoTDA 桥接，已切换仿真车灯' };
      }
      break;
    }
    default:
      return false;
  }
  const status = result.status || (result.ok ? 200 : 409);
  sendJson(res, status, result);
  return true;
}
function serveStatic(req, res, url) {
  const distDir = path.join(rootDir, 'dist');
  if (!fs.existsSync(distDir)) {
    sendJson(res, 404, { ok: false, reason: 'API 服务运行中；前端开发服务请另开 npm run dev，或先 npm run build' });
    return;
  }
  const requested = url.pathname === '/' ? '/index.html' : url.pathname;
  let filePath = path.resolve(distDir, `.${requested}`);
  if (!filePath.startsWith(distDir)) {
    res.writeHead(403).end();
    return;
  }
  if (!fs.existsSync(filePath) || fs.statSync(filePath).isDirectory()) filePath = path.join(distDir, 'index.html');
  const ext = path.extname(filePath);
  const types = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.png': 'image/png', '.svg': 'image/svg+xml', '.glb': 'model/gltf-binary' };
  res.writeHead(200, { 'Content-Type': types[ext] || 'application/octet-stream' });
  fs.createReadStream(filePath).pipe(res);
}
const server = http.createServer(async (req, res) => {
  const url = new URL(req.url || '/', `http://${req.headers.host || 'localhost'}`);
  try {
    if (req.method === 'OPTIONS') {
      res.writeHead(204, {
        'Access-Control-Allow-Origin': '*',
        'Access-Control-Allow-Methods': 'GET,POST,OPTIONS',
        'Access-Control-Allow-Headers': 'Content-Type'
      });
      res.end();
      return;
    }
    if (url.pathname.startsWith('/api/')) {
      const handled = await handleApi(req, res, url);
      if (!handled) sendJson(res, 404, { ok: false, reason: '接口不存在' });
      return;
    }
    serveStatic(req, res, url);
  } catch (error) {
    if (!res.headersSent) sendJson(res, 400, { ok: false, reason: error.message });
    else res.end();
  }
});
setInterval(() => {
  stepSimulation(state, map, 0.25 * state.speedMultiplier);
}, 250).unref();
setInterval(async () => {
  if (!bridgeUrl || bridgePollInFlight) return;
  bridgePollInFlight = true;
  try {
    const response = await fetch(`${bridgeUrl}/shadow`, { signal: AbortSignal.timeout(8000) });
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    const data = await response.json();
    const physical = state.vehicles.find((v) => v.kind === 'physical') || state.vehicles[0];
    if (data.lampSt === 'ON' || data.lampSt === 'OFF') physical.lampOn = data.lampSt === 'ON';
    physical.lampSource = 'iotda';
    physical.lampPending = false;
    physical.telemetrySource = 'iotda';
    physical.lastReportAt = Date.now();
    if (data.Temp !== undefined) physical.temp = Number(data.Temp);
    if (data.Humi !== undefined) physical.humi = Number(data.Humi);
    if (data.Lumi !== undefined) physical.lumi = Number(data.Lumi);
    if (data.carSpd !== undefined) physical.speed = Number(data.carSpd);
    if (data.btrNum !== undefined) physical.battery = Number(data.btrNum);
    state.bridge.connected = true;
    state.bridge.lastError = '';
  } catch (error) {
    state.bridge.connected = false;
    state.bridge.lastError = error.message;
  } finally {
    bridgePollInFlight = false;
  }
}, 2000).unref();
server.listen(port, '0.0.0.0', () => {
  console.log(`[mine-api] listening on http://0.0.0.0:${port}`);
  console.log(`[mine-api] Android LAN endpoints: ${publicConfig().androidEndpoints.join(', ') || 'none'}`);
});

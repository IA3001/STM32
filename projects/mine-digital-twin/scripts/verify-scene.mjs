import { chromium } from 'playwright-core';
import fs from 'node:fs';
import path from 'node:path';
const baseUrl = process.env.BASE_URL || 'http://127.0.0.1:5173';
const apiUrl = process.env.API_URL || 'http://127.0.0.1:8787';
const outDir = path.resolve('artifacts/qa');
fs.mkdirSync(outDir, { recursive: true });
async function postApi(pathname, body = {}) {
  const res = await fetch(`${apiUrl}${pathname}`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body)
  });
  const json = await res.json();
  if (!res.ok || json.ok === false) throw new Error(`${pathname}: ${json.reason || res.status}`);
  return json;
}
async function pixelStats(page) {
  return page.evaluate(() => {
    const canvas = document.querySelector('canvas.mine-webgl-canvas');
    if (!canvas) return { missing: true, buckets: 0 };
    const probe = document.createElement('canvas');
    probe.width = 180;
    probe.height = 112;
    const ctx = probe.getContext('2d');
    ctx.drawImage(canvas, 0, 0, probe.width, probe.height);
    const data = ctx.getImageData(0, 0, probe.width, probe.height).data;
    const buckets = new Set();
    let min = 255, max = 0;
    for (let i = 0; i < data.length; i += 4) {
      const lum = (data[i] * 0.299 + data[i + 1] * 0.587 + data[i + 2] * 0.114);
      min = Math.min(min, lum);
      max = Math.max(max, lum);
      buckets.add(`${data[i] >> 4},${data[i + 1] >> 4},${data[i + 2] >> 4}`);
    }
    return { width: canvas.width, height: canvas.height, buckets: buckets.size, minLum: Math.round(min), maxLum: Math.round(max) };
  });
}
const browser = await chromium.launch({
  executablePath: process.env.CHROME_PATH || 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
  headless: true,
  args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--disable-gpu-sandbox']
});
const errors = [];
try {
  await postApi('/api/mine/reset');
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 });
  const page = await context.newPage();
  page.on('pageerror', (err) => errors.push(`pageerror: ${err.message}`));
  page.on('console', (msg) => {
    if (msg.type() === 'error') errors.push(`console: ${msg.text()}`);
  });
  await page.goto(baseUrl, { waitUntil: 'networkidle' });
  await page.waitForSelector('[data-scene-ready="true"]', { timeout: 25000 });
  await page.waitForSelector('[data-site-model="blender"][data-truck-model="/models/mine-truck.glb"]');
  await page.waitForTimeout(1400);
  const overviewPixels = await pixelStats(page);
  if (overviewPixels.buckets < 20 || overviewPixels.width < 500) throw new Error(`桌面画布像素异常: ${JSON.stringify(overviewPixels)}`);
  const boxes = await page.evaluate(() => {
    const rect = (sel) => {
      const r = document.querySelector(sel)?.getBoundingClientRect();
      return r ? { left: r.left, top: r.top, right: r.right, bottom: r.bottom } : null;
    };
    return { left: rect('.hud-left'), right: rect('.hud-right'), dock: rect('.bottom-dock') };
  });
  for (const key of ['left', 'right']) {
    const a = boxes[key], b = boxes.dock;
    if (a && b && a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top) {
      throw new Error(`桌面 HUD 与底栏重叠: ${key}`);
    }
  }
  await page.screenshot({ path: path.join(outDir, 'desktop-overview.png'), fullPage: false });
  await postApi('/api/mine/reset');
  await postApi('/api/mine/tasks');
  await postApi('/api/mine/advance', { seconds: 16.2 });
  await page.waitForTimeout(1200);
  await page.getByRole('button', { name: '模拟人员占道' }).click();
  await page.waitForTimeout(1100);
  const confirmDisabled = await page.locator('.btn-confirm').isDisabled();
  if (!confirmDisabled) throw new Error('车道占道时确认发车按钮仍可用');
  await postApi('/api/mine/helmet-events', {
    deviceId: 'PAD-01', verdict: 'SUSPECTED_NO_HELMET', source: 'camera_live',
    confidence: 0.88, helmetCount: 0, headCount: 1
  });
  await page.waitForTimeout(1200);
  await page.screenshot({ path: path.join(outDir, 'desktop-lane-and-helmet.png'), fullPage: false });
  await page.getByRole('button', { name: '解除车道占道' }).click();
  await page.getByRole('button', { name: /司机确认发车/ }).click();
  await page.getByRole('button', { name: '模拟主路封闭' }).click();
  await page.getByRole('button', { name: /跟车/ }).click();
  await page.waitForTimeout(1700);
  const haulingState = await (await fetch(`${apiUrl}/api/mine/state`)).json();
  if (haulingState.vehicles[0].phase !== 'HAULING' || haulingState.helmet.source !== 'camera_live') {
    throw new Error(`联动状态异常: phase=${haulingState.vehicles[0].phase}, helmet=${haulingState.helmet.source}`);
  }
  await page.screenshot({ path: path.join(outDir, 'desktop-hauling-bypass.png'), fullPage: false });
  const mobile = await context.newPage();
  await mobile.setViewportSize({ width: 390, height: 844 });
  mobile.on('pageerror', (err) => errors.push(`mobile pageerror: ${err.message}`));
  await mobile.goto(baseUrl, { waitUntil: 'networkidle' });
  await mobile.waitForSelector('[data-scene-ready="true"]', { timeout: 25000 });
  await mobile.waitForTimeout(1200);
  const mobilePixels = await pixelStats(mobile);
  const overflow = await mobile.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  if (mobilePixels.buckets < 20 || overflow > 1) throw new Error(`移动端检查失败: pixels=${JSON.stringify(mobilePixels)}, overflow=${overflow}`);
  await mobile.screenshot({ path: path.join(outDir, 'mobile-overview.png'), fullPage: true });
  const report = { overviewPixels, mobilePixels, overflow, confirmDisabledWhenOccupied: confirmDisabled, boxes, errors };
  fs.writeFileSync(path.join(outDir, 'report.json'), JSON.stringify(report, null, 2));
  if (errors.length) throw new Error(`浏览器错误: ${errors.join(' | ')}`);
  await postApi('/api/mine/reset');
  console.log(JSON.stringify(report, null, 2));
} finally {
  try { await postApi('/api/mine/reset'); } catch { /* leave test server cleanup best-effort */ }
  await browser.close();
}

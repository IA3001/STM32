import { describe, expect, it } from 'vitest';
import mapJson from '../../public/mine-map.json';
import {
  confirmDriver, createSimulation, createTask, recordHelmetEvent,
  setLaneOccupied, shortestPath, stepSimulation, toggleRoads
} from './engine';
const map = mapJson;
function runUntil(state, predicate, maxSeconds = 120) {
  for (let t = 0; t < maxSeconds; t += 0.5) {
    if (predicate()) return true;
    stepSimulation(state, map, 0.5);
  }
  return predicate();
}
describe('mine dispatch domain engine', () => {
  it('calculates main and bypass travel times', () => {
    expect(shortestPath(map, 'FORK', 'UNLOAD', []).seconds).toBe(14);
    expect(shortestPath(map, 'FORK', 'UNLOAD', ['fork-main']).seconds).toBe(22);
  });
  it('selects vehicle with shortest arrival time', () => {
    const state = createSimulation(map);
    const result = createTask(state, map);
    expect(result.ok).toBe(true);
    expect(result.vehicleId).toBe('TRUCK-01');
    expect(result.candidates).toEqual({ 'TRUCK-01': 12, 'SIM-02': 20 });
  });
  it('waits for driver confirmation and blocks departure when lane is occupied', () => {
    const state = createSimulation(map);
    createTask(state, map);
    expect(runUntil(state, () => state.vehicles[0].phase === 'WAIT_DRIVER', 40)).toBe(true);
    setLaneOccupied(state, true);
    expect(confirmDriver(state, map, 'TRUCK-01').ok).toBe(false);
    expect(state.vehicles[0].phase).toBe('WAIT_DRIVER');
    setLaneOccupied(state, false);
    expect(confirmDriver(state, map, 'TRUCK-01').ok).toBe(true);
  });
  it('keeps helmet reminder independent from lane departure permission', () => {
    const state = createSimulation(map);
    createTask(state, map);
    runUntil(state, () => state.vehicles[0].phase === 'WAIT_DRIVER', 40);
    recordHelmetEvent(state, { verdict: 'SUSPECTED_NO_HELMET', source: 'camera_live', confidence: 0.9 });
    expect(state.helmet.verdict).toBe('SUSPECTED_NO_HELMET');
    expect(confirmDriver(state, map, 'TRUCK-01').ok).toBe(true);
  });
  it('reroutes to bypass when main road closes', () => {
    const state = createSimulation(map);
    createTask(state, map);
    runUntil(state, () => state.vehicles[0].phase === 'WAIT_DRIVER', 40);
    confirmDriver(state, map, 'TRUCK-01');
    expect(state.vehicles[0].reason).toContain('主路');
    toggleRoads(state, map, ['fork-main', 'main-unload'], true);
    expect(state.vehicles[0].reason).toContain('绕行');
    expect(runUntil(state, () => state.vehicles[0].phase === 'DONE', 120)).toBe(true);
  });
  it('waits when all roads ahead are closed and resumes after recovery', () => {
    const state = createSimulation(map);
    createTask(state, map);
    runUntil(state, () => state.vehicles[0].phase === 'WAIT_DRIVER', 40);
    toggleRoads(state, map, ['fork-main', 'main-unload', 'fork-bypass'], true);
    confirmDriver(state, map, 'TRUCK-01');
    expect(state.vehicles[0].phase).toBe('WAIT_ROUTE');
    toggleRoads(state, map, ['fork-bypass'], false);
    expect(runUntil(state, () => state.vehicles[0].phase === 'DONE', 150)).toBe(true);
  });
});

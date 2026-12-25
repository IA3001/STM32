export interface MineNode { id: string; name: string; short: string; position: [number, number]; }
export interface MineRoad { id: string; from: string; to: string; seconds: number; kind: string; points: [number, number][]; }
export interface MineMap { mapId: string; name: string; nodes: MineNode[]; roads: MineRoad[]; }
export interface VehicleSegment { roadId: string; from: string; to: string; progress: number; duration: number; }
export interface VehicleJob { id: string; fromNode: string; toNode: string; status: string; createdAt: number; reason: string; }
export interface Vehicle {
  id: string; label: string; kind: 'physical' | 'simulated'; node: string; position: [number, number]; heading: number;
  phase: string; phaseElapsed: number; reason: string; segment: VehicleSegment | null; routeRoadIds: string[];
  routeVersion: number; driverConfirmed: boolean; job: VehicleJob | null; lampOn: boolean; lampSource: string;
  lampPending: boolean; telemetrySource: string; lastReportAt: number | null; online: boolean;
  battery: number; temp: number; humi: number; lumi: number; speed: number;
}
export interface HelmetEvent {
  verdict: string; source: string; confidence: number; helmetCount: number; headCount: number;
  deviceId: string | null; receivedAt: number | null;
}
export interface MineLog { id: string; time: number; level: 'info' | 'warn'; text: string; }
export interface MineState {
  schemaVersion: number; revision: number; updatedAt: number; speedMultiplier: number; closedRoadIds: string[];
  lane: { occupied: boolean; kind: string }; loadingBy: string | null; unloadingBy: string | null;
  helmet: HelmetEvent; vehicles: Vehicle[]; logs: MineLog[]; lastSelection?: Record<string, number>;
  bridge?: { configured: boolean; connected: boolean; lastError: string };
}
export interface ActionResult { ok: boolean; status?: number; reason?: string; vehicleId?: string; [key: string]: unknown; }
export const ACTIVE_PHASES: Set<string>;
export function createSimulation(map: MineMap): MineState;
export function shortestPath(map: MineMap, fromId: string, toId: string, closedRoadIds?: string[]): { nodes: string[]; roadIds: string[]; seconds: number } | null;
export function createTask(state: MineState, map: MineMap, payload?: Record<string, unknown>): ActionResult;
export function confirmDriver(state: MineState, map: MineMap, vehicleId?: string): ActionResult;
export function setLaneOccupied(state: MineState, occupied: boolean, kind?: string): ActionResult;
export function toggleRoads(state: MineState, map: MineMap, roadIds: string[], closed: boolean): ActionResult;
export function recordHelmetEvent(state: MineState, event: Record<string, unknown>): ActionResult;
export function stepSimulation(state: MineState, map: MineMap, dtSeconds: number): MineState;
export function remainingRoadIds(vehicle: Vehicle): string[];
export function remainingRoutePoints(map: MineMap, vehicle: Vehicle): [number, number][];

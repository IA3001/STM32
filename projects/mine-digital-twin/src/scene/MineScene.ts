import * as THREE from 'three';
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js';
import { remainingRoadIds, remainingRoutePoints } from '../domain/engine';
import type { MineMap, MineRoad, MineState, Vehicle } from '../domain/engine';
export type CameraPreset = 'overview' | 'loading' | 'junction' | 'follow';
export const DEFAULT_TRUCK_MODEL = '/models/mine-truck.glb';
interface RoadVisual {
  surface: THREE.MeshStandardMaterial;
  closedGroup: THREE.Group;
  closed: boolean;
}
interface TruckParts {
  bedPivot?: THREE.Object3D;
  loadGroup?: THREE.Object3D;
  tailgate?: THREE.Object3D;
  lampMaterial: THREE.MeshStandardMaterial;
  beaconMaterial: THREE.MeshStandardMaterial;
  wheels: THREE.Object3D[];
}
interface TruckRig {
  group: THREE.Group;
  fallback: TruckParts;
  imported?: { model: THREE.Object3D; parts: TruckParts };
  lampLight: THREE.PointLight;
  ring: THREE.Mesh;
  label: THREE.Sprite;
  labelKey: string;
  routeMesh: THREE.Mesh;
  routeKey: string;
  heading: number;
}
const PHASE_SHORT: Record<string, string> = {
  IDLE: '待命', TO_LOAD: '前往装载', LOADING: '装载中', WAIT_DRIVER: '待发车确认',
  HAULING: '运输中', WAIT_ROUTE: '等待通路', UNLOADING: '卸料中', DONE: '已完成'
};
export class MineScene {
  private readonly host: HTMLElement;
  private readonly map: MineMap;
  private readonly scene = new THREE.Scene();
  private readonly camera: THREE.PerspectiveCamera;
  private readonly renderer: THREE.WebGLRenderer;
  private readonly controls: OrbitControls;
  private readonly resizeObserver: ResizeObserver;
  private readonly roadVisuals = new Map<string, RoadVisual>();
  private readonly trucks = new Map<string, TruckRig>();
  private readonly fallbackSite = new THREE.Group();
  private truckModelRequest = 0;
  private readonly worker: THREE.Group;
  private readonly workerHelmet: THREE.Object3D;
  private siteWorkerHelmet?: THREE.Object3D;
  private readonly workerRing: THREE.Mesh;
  private readonly workerLabel: THREE.Sprite;
  private workerLabelKey = '';
  private readonly pedestrian: THREE.Group;
  private readonly pedestrianRing: THREE.Mesh;
  private readonly clock = new THREE.Clock();
  private raf = 0;
  private disposed = false;
  private state: MineState | null = null;
  private selectedVehicleId = 'TRUCK-01';
  private cameraPreset: CameraPreset = 'overview';
  private cameraTransition = true;
  private desiredCameraPos = new THREE.Vector3(54, 55, 64);
  private desiredTarget = new THREE.Vector3(4, 0, -1);
  private elapsed = 0;
  constructor(host: HTMLElement, map: MineMap) {
    this.host = host;
    this.map = map;
    this.scene.background = new THREE.Color('#b7beb5');
    this.scene.fog = new THREE.Fog('#b7beb5', 92, 195);
    this.camera = new THREE.PerspectiveCamera(40, Math.max(1, host.clientWidth) / Math.max(1, host.clientHeight), 0.2, 320);
    this.camera.position.copy(this.desiredCameraPos);
    this.renderer = new THREE.WebGLRenderer({ antialias: true, preserveDrawingBuffer: true, powerPreference: 'high-performance' });
    this.renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 1.75));
    this.renderer.setSize(Math.max(1, host.clientWidth), Math.max(1, host.clientHeight));
    this.renderer.shadowMap.enabled = true;
    this.renderer.shadowMap.type = THREE.PCFSoftShadowMap;
    this.renderer.toneMapping = THREE.ACESFilmicToneMapping;
    this.renderer.toneMappingExposure = 1.08;
    this.renderer.outputColorSpace = THREE.SRGBColorSpace;
    this.renderer.domElement.className = 'mine-webgl-canvas';
    host.appendChild(this.renderer.domElement);
    this.controls = new OrbitControls(this.camera, this.renderer.domElement);
    this.controls.enableDamping = true;
    this.controls.dampingFactor = 0.08;
    this.controls.maxPolarAngle = Math.PI * 0.46;
    this.controls.minDistance = 12;
    this.controls.maxDistance = 135;
    this.controls.target.copy(this.desiredTarget);
    this.controls.addEventListener('start', () => {
      this.cameraTransition = false;
    });
    this.addLights();
    this.scene.add(this.fallbackSite);
    this.buildTerrain();
    this.buildRoads();
    this.buildZones();
    this.worker = this.buildWorker();
    this.workerHelmet = this.worker.getObjectByName('worker-helmet')!;
    this.workerRing = this.worker.getObjectByName('worker-ring') as THREE.Mesh;
    this.workerLabel = this.makeLabel('装卸检查员', '#d9e3dc', 3.5, 0.78);
    this.workerLabel.position.set(0, 3.25, 0);
    this.worker.add(this.workerLabel);
    this.worker.position.set(-17, 0.12, -12.2);
    this.scene.add(this.worker);
    const pedBuild = this.buildPedestrian();
    this.pedestrian = pedBuild.group;
    this.pedestrianRing = pedBuild.ring;
    this.pedestrian.visible = false;
    this.scene.add(this.pedestrian);
    for (const v of mapVehiclesSeed()) {
      const rig = this.createTruck(v.kind === 'physical' ? '#e0a132' : '#d4d9d2');
      this.trucks.set(v.id, rig);
      this.scene.add(rig.group);
    }
    this.resizeObserver = new ResizeObserver(() => this.resize());
    this.resizeObserver.observe(host);
    this.animate();
    void this.loadSiteModel().catch((error) => console.warn('Blender mine site could not load', error));
  }
  update(state: MineState, selectedVehicleId: string) {
    this.state = state;
    this.selectedVehicleId = selectedVehicleId;
    for (const road of this.map.roads) {
      const visual = this.roadVisuals.get(road.id);
      if (!visual) continue;
      const closed = state.closedRoadIds.includes(road.id);
      if (visual.closed !== closed) {
        visual.closed = closed;
        visual.closedGroup.visible = closed;
        visual.surface.color.set(closed ? '#4f3d38' : road.kind === 'bypass' ? '#454641' : '#343a38');
      }
    }
    const verdict = state.helmet.verdict;
    const helmetVisible = verdict !== 'SUSPECTED_NO_HELMET';
    this.workerHelmet.visible = !this.siteWorkerHelmet && helmetVisible;
    if (this.siteWorkerHelmet) this.siteWorkerHelmet.visible = helmetVisible;
    const ringMat = this.workerRing.material as THREE.MeshBasicMaterial;
    ringMat.color.set(verdict === 'SUSPECTED_NO_HELMET' ? '#ef5b4d' : verdict === 'WORN' ? '#2cc98b' : '#d5a43c');
    const workerText = verdict === 'SUSPECTED_NO_HELMET' ? '疑似无帽 · 待复核' : verdict === 'WORN' ? '已佩戴头盔' : '装卸检查员';
    if (workerText !== this.workerLabelKey) {
      this.workerLabelKey = workerText;
      this.drawLabel(this.workerLabel, workerText, verdict === 'SUSPECTED_NO_HELMET' ? '#ef6c62' : verdict === 'WORN' ? '#39c78e' : '#d9e3dc');
    }
    for (const rig of this.trucks.values()) rig.group.visible = false;
    for (const vehicle of state.vehicles) {
      const rig = this.trucks.get(vehicle.id);
      if (rig) rig.group.visible = true;
    }
  }
  setCameraPreset(preset: CameraPreset) {
    this.cameraPreset = preset;
    if (preset === 'overview') {
      this.desiredCameraPos.set(54, 55, 64);
      this.desiredTarget.set(4, 0, -1);
      this.cameraTransition = true;
    } else if (preset === 'loading') {
      this.desiredCameraPos.set(-7, 21, 17);
      this.desiredTarget.set(-19, 1, -8);
      this.cameraTransition = true;
    } else if (preset === 'junction') {
      this.desiredCameraPos.set(10, 26, 29);
      this.desiredTarget.set(2, 0, 1);
      this.cameraTransition = true;
    } else {
      this.cameraTransition = true;
    }
  }
  async loadTruckModel(url: string) {
    const request = ++this.truckModelRequest;
    const { GLTFLoader } = await import('three/examples/jsm/loaders/GLTFLoader.js');
    const gltf = await new GLTFLoader().loadAsync(url);
    if (this.disposed || request !== this.truckModelRequest) {
      this.disposeModels([gltf.scene]);
      return;
    }
    const previous: THREE.Object3D[] = [];
    for (const [id, rig] of this.trucks) {
      if (rig.imported) {
        previous.push(rig.imported.model);
        rig.group.remove(rig.imported.model);
      }
      const model = gltf.scene.clone(true);
      model.name = 'blender-truck-body';
      const lampMaterial = rig.fallback.lampMaterial.clone();
      const beaconMaterial = rig.fallback.beaconMaterial.clone();
      const wheels: THREE.Object3D[] = [];
      const variantPaint = new Map<THREE.Material, THREE.Material>();
      model.traverse((obj) => {
        if (/^wheel_\d+_(left|right)$/.test(obj.name)) wheels.push(obj);
        const mesh = obj as THREE.Mesh;
        if (!mesh.isMesh) return;
        mesh.castShadow = true;
        mesh.receiveShadow = true;
        if (obj.name === 'lamp_left' || obj.name === 'lamp_right') mesh.material = lampMaterial;
        if (obj.name === 'beacon_lens') mesh.material = beaconMaterial;
        if (id === 'SIM-02' && !Array.isArray(mesh.material) &&
            mesh.material.name.startsWith('Paint / haulage ochre')) {
          const original = mesh.material as THREE.MeshStandardMaterial;
          let variant = variantPaint.get(original);
          if (!variant) {
            const paint = original.clone();
            paint.color.set('#e0d7bb');
            variantPaint.set(original, paint);
            variant = paint;
          }
          mesh.material = variant;
        }
      });
      const loadGroup = model.getObjectByName('ore_load');
      if (loadGroup) loadGroup.visible = false;
      rig.imported = {
        model,
        parts: {
          bedPivot: model.getObjectByName('dump_bed'),
          tailgate: model.getObjectByName('tailgate'),
          loadGroup, lampMaterial, beaconMaterial, wheels,
        },
      };
      const body = rig.group.getObjectByName('procedural-truck-body');
      if (body) body.visible = false;
      rig.group.add(model);
    }
    this.disposeModels(previous);
    this.host.dataset.truckModel = url;
  }
  private async loadSiteModel() {
    const { GLTFLoader } = await import('three/examples/jsm/loaders/GLTFLoader.js');
    const { scene: site } = await new GLTFLoader().loadAsync('/models/mine-site.glb');
    if (this.disposed) {
      this.disposeModels([site]);
      return;
    }
    let groundTexture: THREE.CanvasTexture | undefined;
    site.traverse((object) => {
      const mesh = object as THREE.Mesh;
      if (mesh.isMesh) {
        mesh.castShadow = true;
        mesh.receiveShadow = true;
        const material = mesh.material;
        if (material instanceof THREE.MeshStandardMaterial &&
            material.name.startsWith('Quarry ground / warm overburden')) {
          // glTF does not carry Blender's procedural Noise shader.
          groundTexture ??= this.makeGroundTexture();
          material.map = groundTexture;
          material.needsUpdate = true;
        }
      }
    });
    this.scene.add(site);
    this.fallbackSite.visible = false;
    const authoredWorker = site.getObjectByName('inspection_worker');
    this.siteWorkerHelmet = authoredWorker?.getObjectByName('worker_helmet');
    if (authoredWorker && this.siteWorkerHelmet) {
      this.worker.position.copy(authoredWorker.getWorldPosition(new THREE.Vector3()));
      for (const part of this.worker.children) {
        if (part !== this.workerRing && part !== this.workerLabel) part.visible = false;
      }
      this.siteWorkerHelmet.visible = this.state?.helmet.verdict !== 'SUSPECTED_NO_HELMET';
    }
    this.host.dataset.siteModel = 'blender';
  }
  private addLights() {
    const hemi = new THREE.HemisphereLight('#f3f6ee', '#5c5245', 2.25);
    this.scene.add(hemi);
    const sun = new THREE.DirectionalLight('#fff1d2', 3.2);
    sun.position.set(-28, 48, -24);
    sun.castShadow = true;
    sun.shadow.mapSize.set(2048, 2048);
    sun.shadow.camera.left = -68;
    sun.shadow.camera.right = 68;
    sun.shadow.camera.top = 62;
    sun.shadow.camera.bottom = -62;
    sun.shadow.camera.near = 1;
    sun.shadow.camera.far = 150;
    sun.shadow.bias = -0.0004;
    this.scene.add(sun);
  }
  private buildTerrain() {
    const texture = this.makeGroundTexture();
    const groundMat = new THREE.MeshStandardMaterial({ map: texture, roughness: 0.96, metalness: 0.02 });
    const ground = new THREE.Mesh(new THREE.PlaneGeometry(210, 165), groundMat);
    ground.rotation.x = -Math.PI / 2;
    ground.receiveShadow = true;
    ground.position.y = -0.03;
    this.scene.add(ground);
    const wallMats = [
      new THREE.MeshStandardMaterial({ color: '#777064', roughness: 0.95, flatShading: true }),
      new THREE.MeshStandardMaterial({ color: '#8d8373', roughness: 0.95, flatShading: true }),
      new THREE.MeshStandardMaterial({ color: '#655f55', roughness: 0.98, flatShading: true })
    ];
    for (let tier = 0; tier < 3; tier++) {
      const z = -47 - tier * 8;
      for (let i = -5; i <= 5; i++) {
        const w = 15 + ((i * i + tier) % 5);
        const h = 7 + tier * 5 + ((Math.abs(i) + tier) % 4);
        const mesh = new THREE.Mesh(new THREE.BoxGeometry(w, h, 10), wallMats[(i + tier + 6) % 3]);
        mesh.position.set(i * 14 + (tier % 2) * 4, h / 2 - 0.5, z);
        mesh.castShadow = true;
        mesh.receiveShadow = true;
        this.fallbackSite.add(mesh);
      }
    }
    const rand = mulberry32(42);
    const rockGeo = new THREE.DodecahedronGeometry(1, 0);
    for (let i = 0; i < 120; i++) {
      const side = i % 4;
      let x = (rand() - 0.5) * 120;
      let z = (rand() - 0.5) * 90;
      if (side === 0) z = -35 - rand() * 14;
      if (side === 1) z = 28 + rand() * 18;
      if (side === 2) x = -43 - rand() * 20;
      if (side === 3) x = 45 + rand() * 18;
      const scale = 0.7 + rand() * 2.4;
      const rock = new THREE.Mesh(rockGeo, wallMats[i % wallMats.length]);
      rock.position.set(x, scale * 0.45, z);
      rock.scale.set(scale * (1.1 + rand() * 0.5), scale * 0.75, scale);
      rock.rotation.set(rand(), rand() * Math.PI, rand() * 0.4);
      rock.castShadow = true;
      rock.receiveShadow = true;
      this.fallbackSite.add(rock);
    }
  }
  private buildRoads() {
    const edgeMat = new THREE.MeshBasicMaterial({ color: '#d4d0c4', transparent: true, opacity: 0.68, side: THREE.DoubleSide });
    const dashMat = new THREE.MeshBasicMaterial({ color: '#e0b247', side: THREE.DoubleSide });
    for (const road of this.map.roads) {
      const curve = this.roadCurve(road);
      const width = road.kind === 'main' ? 5.6 : road.kind === 'bypass' ? 5.2 : 4.8;
      const surface = new THREE.MeshStandardMaterial({
        color: road.kind === 'bypass' ? '#454641' : '#343a38', roughness: 0.92, side: THREE.DoubleSide
      });
      const roadMesh = new THREE.Mesh(this.ribbonGeometry(curve.getSpacedPoints(44), width, 0.07), surface);
      roadMesh.receiveShadow = true;
      this.scene.add(roadMesh);
      const leftLine = new THREE.Mesh(this.offsetRibbon(curve.getSpacedPoints(44), width * 0.5 - 0.35, 0.11, 0.1), edgeMat);
      const rightLine = new THREE.Mesh(this.offsetRibbon(curve.getSpacedPoints(44), -(width * 0.5 - 0.35), 0.11, 0.1), edgeMat);
      this.scene.add(leftLine, rightLine);
      for (let t = 0.04; t < 0.97; t += 0.065) {
        const p = curve.getPointAt(t);
        const tan = curve.getTangentAt(t);
        const dash = new THREE.Mesh(new THREE.BoxGeometry(0.11, 0.025, 0.95), dashMat);
        dash.rotation.y = Math.atan2(tan.x, tan.z);
        dash.position.set(p.x, 0.13, p.z);
        this.scene.add(dash);
      }
      const closedGroup = this.buildRoadClosure(curve, road);
      closedGroup.visible = false;
      this.scene.add(closedGroup);
      this.roadVisuals.set(road.id, { surface, closedGroup, closed: false });
    }
    const labels: [string, string, number, number][] = [
      ['岔路口', 'FORK', -2, 2.8],
      ['主路 · 14s', 'FORK → UNLOAD', 15, -9],
      ['绕行路 · 22s', 'BYPASS', 12, 19],
      ['待命 B', 'STAGE B', -29, -26]
    ];
    for (const [title, sub, x, z] of labels) {
      const label = this.makeLabel(title, '#f0e6ce', 4.6, 0.95, sub);
      label.position.set(x, 3.2, z);
      this.scene.add(label);
    }
  }
  private buildZones() {
    const loadNode = this.map.nodes.find((n) => n.id === 'LOAD')!;
    const unloadNode = this.map.nodes.find((n) => n.id === 'UNLOAD')!;
    this.addBayPad(loadNode.position[0], loadNode.position[1], 13, 11);
    this.addBayPad(unloadNode.position[0], unloadNode.position[1], 14, 12);
    const loadLabel = this.makeLabel('装载区', '#e5aa3c', 6.4, 1.25, 'LOADING BAY · 容量 1');
    loadLabel.position.set(loadNode.position[0], 10.5, loadNode.position[1] - 6);
    this.scene.add(loadLabel);
    const unloadLabel = this.makeLabel('卸料区', '#39c78e', 6.4, 1.25, 'UNLOADING BAY · 容量 1');
    unloadLabel.position.set(unloadNode.position[0], 11.5, unloadNode.position[1] - 6);
    this.scene.add(unloadLabel);
    const steel = new THREE.MeshStandardMaterial({ color: '#49514e', roughness: 0.62, metalness: 0.38 });
    const amber = new THREE.MeshStandardMaterial({ color: '#d99b2b', roughness: 0.55, metalness: 0.2 });
    const hopper = new THREE.Mesh(new THREE.CylinderGeometry(3.4, 1.2, 3.0, 4), steel);
    hopper.rotation.y = Math.PI / 4;
    hopper.position.set(-20, 6.2, -15.5);
    hopper.castShadow = true;
    this.fallbackSite.add(hopper);
    for (const dx of [-2.2, 2.2]) {
      for (const dz of [-2.2, 2.2]) {
        const leg = new THREE.Mesh(new THREE.BoxGeometry(0.32, 5.2, 0.32), steel);
        leg.position.set(-20 + dx, 2.6, -15.5 + dz);
        leg.castShadow = true;
        this.fallbackSite.add(leg);
      }
    }
    const belt = new THREE.Mesh(new THREE.BoxGeometry(1.4, 0.4, 9.5), amber);
    belt.position.set(-25.5, 4.4, -13.2);
    belt.rotation.set(0.25, 0.55, 0);
    belt.castShadow = true;
    this.fallbackSite.add(belt);
    this.addOrePile(-29, -10.5, 24, 1.2);
    const unloadFrame = new THREE.Group();
    for (const dx of [-3.2, 3.2]) {
      const col = new THREE.Mesh(new THREE.BoxGeometry(0.7, 7.5, 0.7), steel);
      col.position.set(dx, 3.75, 0);
      col.castShadow = true;
      unloadFrame.add(col);
    }
    const beam = new THREE.Mesh(new THREE.BoxGeometry(7.4, 0.8, 1.2), amber);
    beam.position.set(0, 7.4, 0);
    unloadFrame.add(beam);
    const bin = new THREE.Mesh(new THREE.CylinderGeometry(3.8, 1.7, 2.6, 4), steel);
    bin.rotation.y = Math.PI / 4;
    bin.position.set(0, 9.1, 0);
    bin.castShadow = true;
    unloadFrame.add(bin);
    unloadFrame.position.set(37, 0, -5.5);
    this.fallbackSite.add(unloadFrame);
    this.addOrePile(41, 7.5, 30, 1.6);
    for (const [x, z] of [[-36, 12], [20, -28], [41, -20], [6, 26]]) this.addLightPole(x, z, steel);
  }
  private addBayPad(x: number, z: number, w: number, d: number) {
    const pad = new THREE.Mesh(new THREE.BoxGeometry(w, 0.16, d), new THREE.MeshStandardMaterial({ color: '#6c706b', roughness: 0.88 }));
    pad.position.set(x, 0.02, z);
    pad.receiveShadow = true;
    this.scene.add(pad);
    const yellow = new THREE.MeshBasicMaterial({ color: '#e5aa3c' });
    const stripeGeoH = new THREE.PlaneGeometry(1.05, 0.24);
    for (let i = 0; i < Math.floor(w / 1.6); i++) {
      for (const side of [-1, 1]) {
        const s = new THREE.Mesh(stripeGeoH, yellow);
        s.rotation.x = -Math.PI / 2;
        s.position.set(x - w / 2 + 1 + i * 1.6, 0.115, z + side * (d / 2 - 0.3));
        this.scene.add(s);
      }
    }
  }
  private buildRoadClosure(curve: THREE.Curve<THREE.Vector3>, road: MineRoad) {
    const group = new THREE.Group();
    const red = new THREE.MeshStandardMaterial({ color: '#e35849', roughness: 0.6 });
    const white = new THREE.MeshStandardMaterial({ color: '#eee9dc', roughness: 0.6 });
    for (const t of [0.16, 0.82]) {
      const p = curve.getPointAt(t);
      const tan = curve.getTangentAt(t);
      const barricade = new THREE.Group();
      for (let i = -3; i <= 3; i++) {
        const seg = new THREE.Mesh(new THREE.BoxGeometry(0.55, 0.38, 0.22), i % 2 === 0 ? red : white);
        seg.position.set(i * 0.55, 1.05, 0);
        barricade.add(seg);
      }
      for (const dx of [-1.6, 1.6]) {
        const leg = new THREE.Mesh(new THREE.BoxGeometry(0.18, 1.5, 0.18), red);
        leg.position.set(dx, 0.72, 0);
        barricade.add(leg);
      }
      barricade.position.set(p.x, 0, p.z);
      barricade.rotation.y = Math.atan2(tan.x, tan.z) + Math.PI / 2;
      group.add(barricade);
    }
    if (road.kind === 'main') {
      const rockMat = new THREE.MeshStandardMaterial({ color: '#5f564b', roughness: 0.95, flatShading: true });
      for (let i = 0; i < 7; i++) {
        const p = curve.getPointAt(0.48 + (i % 3) * 0.025);
        const rock = new THREE.Mesh(new THREE.DodecahedronGeometry(0.75 + (i % 3) * 0.22, 0), rockMat);
        rock.position.set(p.x + (i - 3) * 0.65, 0.55, p.z + ((i * 7) % 5 - 2) * 0.55);
        rock.castShadow = true;
        group.add(rock);
      }
    }
    return group;
  }
  private buildWorker() {
    const group = new THREE.Group();
    const cloth = new THREE.MeshStandardMaterial({ color: '#e47b2e', roughness: 0.75 });
    const pants = new THREE.MeshStandardMaterial({ color: '#263333', roughness: 0.85 });
    const skin = new THREE.MeshStandardMaterial({ color: '#d6a17d', roughness: 0.8 });
    for (const dx of [-0.13, 0.13]) {
      const leg = new THREE.Mesh(new THREE.BoxGeometry(0.17, 0.72, 0.2), pants);
      leg.position.set(dx, 0.36, 0);
      group.add(leg);
    }
    const torso = new THREE.Mesh(new THREE.CylinderGeometry(0.25, 0.3, 0.72, 10), cloth);
    torso.position.y = 1.05;
    group.add(torso);
    const head = new THREE.Mesh(new THREE.SphereGeometry(0.2, 16, 12), skin);
    head.position.y = 1.62;
    group.add(head);
    const helmet = new THREE.Mesh(new THREE.SphereGeometry(0.245, 18, 10, 0, Math.PI * 2, 0, Math.PI * 0.54), new THREE.MeshStandardMaterial({ color: '#f4c22d', roughness: 0.45 }));
    helmet.name = 'worker-helmet';
    helmet.position.y = 1.64;
    group.add(helmet);
    const ring = new THREE.Mesh(new THREE.RingGeometry(0.72, 0.88, 40), new THREE.MeshBasicMaterial({ color: '#39c78e', side: THREE.DoubleSide, transparent: true, opacity: 0.85 }));
    ring.name = 'worker-ring';
    ring.rotation.x = -Math.PI / 2;
    ring.position.y = 0.02;
    group.add(ring);
    group.scale.setScalar(1.35);
    return group;
  }
  private buildPedestrian() {
    const group = new THREE.Group();
    const vest = new THREE.MeshStandardMaterial({ color: '#e8b02e', roughness: 0.7 });
    const dark = new THREE.MeshStandardMaterial({ color: '#252c2b' });
    const body = new THREE.Mesh(new THREE.CylinderGeometry(0.28, 0.32, 0.85, 10), vest);
    body.position.y = 1.2;
    group.add(body);
    const head = new THREE.Mesh(new THREE.SphereGeometry(0.23, 14, 10), new THREE.MeshStandardMaterial({ color: '#cfa080' }));
    head.position.y = 1.88;
    group.add(head);
    for (const dx of [-0.15, 0.15]) {
      const leg = new THREE.Mesh(new THREE.BoxGeometry(0.18, 0.82, 0.2), dark);
      leg.position.set(dx, 0.42, 0);
      group.add(leg);
    }
    const ring = new THREE.Mesh(new THREE.RingGeometry(1.1, 1.5, 40), new THREE.MeshBasicMaterial({ color: '#ef5447', side: THREE.DoubleSide, transparent: true, opacity: 0.9 }));
    ring.rotation.x = -Math.PI / 2;
    ring.position.y = 0.18;
    group.add(ring);
    group.scale.setScalar(1.35);
    return { group, ring };
  }
  private createTruck(colorHex: string): TruckRig {
    const group = new THREE.Group();
    const body = new THREE.Group();
    body.name = 'procedural-truck-body';
    group.add(body);
    const paint = new THREE.MeshStandardMaterial({ color: colorHex, roughness: 0.52, metalness: 0.22 });
    const dark = new THREE.MeshStandardMaterial({ color: '#202625', roughness: 0.72, metalness: 0.3 });
    const windowMat = new THREE.MeshStandardMaterial({ color: '#29414a', roughness: 0.25, metalness: 0.5 });
    const addBox = (parent: THREE.Object3D, size: [number, number, number], pos: [number, number, number], mat: THREE.Material) => {
      const mesh = new THREE.Mesh(new THREE.BoxGeometry(...size), mat);
      mesh.position.set(...pos);
      mesh.castShadow = true;
      mesh.receiveShadow = true;
      parent.add(mesh);
      return mesh;
    };
    addBox(body, [2.7, 0.46, 5.5], [0, 0.95, 0], dark);
    addBox(body, [2.55, 2.05, 1.75], [0, 2.05, 1.85], paint);
    addBox(body, [2.2, 0.85, 0.06], [0, 2.42, 2.74], windowMat);
    addBox(body, [2.75, 0.22, 0.5], [0, 0.72, 2.8], dark);
    for (const sx of [-1, 1]) addBox(body, [0.05, 0.78, 1.05], [sx * 1.29, 2.42, 1.85], windowMat);
    const bedPivot = new THREE.Group();
    bedPivot.position.set(0, 1.3, -2.3);
    body.add(bedPivot);
    addBox(bedPivot, [3.0, 0.25, 3.7], [0, 0, 1.85], paint);
    addBox(bedPivot, [0.2, 1.55, 3.7], [-1.42, 0.82, 1.85], paint);
    addBox(bedPivot, [0.2, 1.55, 3.7], [1.42, 0.82, 1.85], paint);
    addBox(bedPivot, [3.0, 1.55, 0.2], [0, 0.82, 3.62], paint);
    addBox(bedPivot, [2.8, 0.9, 0.15], [0, 0.45, 0.08], paint);
    const loadGroup = new THREE.Group();
    const rockMat = new THREE.MeshStandardMaterial({ color: '#514a41', roughness: 0.95, flatShading: true });
    for (let i = 0; i < 11; i++) {
      const rock = new THREE.Mesh(new THREE.DodecahedronGeometry(0.55 + (i % 3) * 0.12, 0), rockMat);
      rock.position.set(((i * 7) % 5 - 2) * 0.5, 0.5 + (i % 2) * 0.3, 0.65 + ((i * 3) % 5) * 0.58);
      rock.castShadow = true;
      loadGroup.add(rock);
    }
    loadGroup.visible = false;
    bedPivot.add(loadGroup);
    const wheels: THREE.Object3D[] = [];
    const wheelGeo = new THREE.CylinderGeometry(0.68, 0.68, 0.58, 20);
    wheelGeo.rotateZ(Math.PI / 2);
    for (const z of [1.85, -1.25, -2.25]) {
      for (const x of [-1.48, 1.48]) {
        const wheel = new THREE.Mesh(wheelGeo, dark);
        wheel.position.set(x, 0.7, z);
        wheel.castShadow = true;
        body.add(wheel);
        wheels.push(wheel);
      }
    }
    const lampMaterial = new THREE.MeshStandardMaterial({ color: '#fff4d2', emissive: '#ffcf67', emissiveIntensity: 0.05 });
    addBox(body, [0.42, 0.3, 0.12], [-0.92, 1.42, 2.79], lampMaterial);
    addBox(body, [0.42, 0.3, 0.12], [0.92, 1.42, 2.79], lampMaterial);
    const lampLight = new THREE.PointLight('#ffd88a', 0, 16, 1.6);
    lampLight.position.set(0, 1.5, 3.4);
    group.add(lampLight);
    const beaconMaterial = new THREE.MeshStandardMaterial({ color: '#ff8a26', emissive: '#ff6b18', emissiveIntensity: 0.3 });
    const beacon = new THREE.Mesh(new THREE.CylinderGeometry(0.2, 0.24, 0.32, 12), beaconMaterial);
    beacon.position.set(0, 3.24, 1.7);
    body.add(beacon);
    const ring = new THREE.Mesh(new THREE.RingGeometry(3.2, 3.48, 56), new THREE.MeshBasicMaterial({ color: '#e5aa3c', side: THREE.DoubleSide, transparent: true, opacity: 0.9 }));
    ring.rotation.x = -Math.PI / 2;
    ring.position.y = 0.16;
    group.add(ring);
    const label = this.makeLabel('矿卡', '#e5aa3c', 4.2, 0.9);
    label.position.set(0, 4.7, 0);
    group.add(label);
    const routeMesh = new THREE.Mesh(new THREE.BufferGeometry(), new THREE.MeshBasicMaterial({ color: '#f0b33e', transparent: true, opacity: 0.85 }));
    routeMesh.frustumCulled = false;
    this.scene.add(routeMesh);
    return { group, fallback: { bedPivot, loadGroup, lampMaterial, beaconMaterial, wheels },
      lampLight, ring, label, labelKey: '', routeMesh, routeKey: '', heading: 0 };
  }
  private addOrePile(x: number, z: number, count: number, scale: number) {
    const mat = new THREE.MeshStandardMaterial({ color: '#5d554a', roughness: 0.96, flatShading: true });
    const rand = mulberry32(Math.floor(Math.abs(x * 31 + z * 17)));
    for (let i = 0; i < count; i++) {
      const r = Math.sqrt(rand()) * scale * 2.8;
      const a = rand() * Math.PI * 2;
      const s = scale * (0.35 + rand() * 0.45);
      const rock = new THREE.Mesh(new THREE.DodecahedronGeometry(s, 0), mat);
      rock.position.set(x + Math.cos(a) * r, s * 0.65 + Math.max(0, scale * 1.4 - r) * 0.55, z + Math.sin(a) * r);
      rock.rotation.set(rand() * 2, rand() * 2, rand());
      rock.castShadow = true;
      rock.receiveShadow = true;
      this.fallbackSite.add(rock);
    }
  }
  private addLightPole(x: number, z: number, mat: THREE.Material) {
    const pole = new THREE.Mesh(new THREE.CylinderGeometry(0.1, 0.16, 8, 10), mat);
    pole.position.set(x, 4, z);
    pole.castShadow = true;
    const head = new THREE.Mesh(new THREE.BoxGeometry(1.4, 0.24, 0.5), new THREE.MeshStandardMaterial({ color: '#f8e6bb', emissive: '#ffd67d', emissiveIntensity: 0.7 }));
    head.position.set(x, 8, z);
    this.fallbackSite.add(pole, head);
  }
  private updateTruck(rig: TruckRig, v: Vehicle, dt: number) {
    const targetX = v.position[0];
    const targetZ = v.position[1];
    if (!rig.group.userData.positioned) {
      rig.group.position.set(targetX, 0.12, targetZ);
      rig.heading = v.heading;
      rig.group.rotation.y = v.heading;
      rig.group.userData.positioned = true;
    }
    const prevX = rig.group.position.x;
    const prevZ = rig.group.position.z;
    const alpha = 1 - Math.exp(-dt * 6.5);
    rig.group.position.x += (targetX - prevX) * alpha;
    rig.group.position.z += (targetZ - prevZ) * alpha;
    if (rig.group.position.lengthSq() < 0.01) {
      rig.group.position.set(targetX, 0.12, targetZ);
    }
    let deltaAngle = v.heading - rig.heading;
    while (deltaAngle > Math.PI) deltaAngle -= Math.PI * 2;
    while (deltaAngle < -Math.PI) deltaAngle += Math.PI * 2;
    rig.heading += deltaAngle * alpha;
    rig.group.rotation.y = rig.heading;
    const moved = Math.hypot(rig.group.position.x - prevX, rig.group.position.z - prevZ);
    const parts = rig.imported?.parts ?? rig.fallback;
    for (const wheel of parts.wheels) wheel.rotation.x += moved * 1.4;
    const tiltTarget = v.phase === 'UNLOADING' ? -0.68 : 0;
    const pivotBlend = 1 - Math.exp(-dt * 2.8);
    if (parts.bedPivot) parts.bedPivot.rotation.x += (tiltTarget - parts.bedPivot.rotation.x) * pivotBlend;
    if (parts.tailgate) {
      const gateTarget = v.phase === 'UNLOADING' ? 0.52 : 0;
      parts.tailgate.rotation.x += (gateTarget - parts.tailgate.rotation.x) * pivotBlend;
    }
    if (parts.loadGroup) {
      parts.loadGroup.visible = v.phase === 'HAULING' || v.phase === 'WAIT_ROUTE' ||
        (v.phase === 'UNLOADING' && v.phaseElapsed < 3.2) || v.phase === 'LOADING';
    }
    parts.lampMaterial.emissiveIntensity = v.lampOn ? 2.8 : 0.05;
    rig.lampLight.intensity = v.lampOn ? (v.kind === 'physical' ? 7 : 4) : 0;
    const active = v.phase !== 'IDLE' && v.phase !== 'DONE';
    parts.beaconMaterial.emissiveIntensity = active ? 1.4 + Math.sin(this.elapsed * 9) * 1.2 : 0.15;
    rig.ring.visible = v.id === this.selectedVehicleId;
    const labelKey = `${v.id}-${v.phase}`;
    if (labelKey !== rig.labelKey) {
      rig.labelKey = labelKey;
      this.drawLabel(rig.label, `${v.id === 'TRUCK-01' ? 'TRUCK-01' : v.id} · ${PHASE_SHORT[v.phase] || v.phase}`, v.kind === 'physical' ? '#e5aa3c' : '#a8d8c5');
    }
    const routeRoads = remainingRoadIds(v);
    const progressBucket = v.segment ? Math.round(v.segment.progress * 40) : 0;
    const routeKey = `${v.id}-${v.routeVersion}-${progressBucket}-${routeRoads.join(',')}`;
    if (routeKey !== rig.routeKey) {
      rig.routeKey = routeKey;
      rig.routeMesh.geometry.dispose();
      const points2d = remainingRoutePoints(this.map, v);
      const show = routeRoads.length > 0 && points2d.length >= 2;
      rig.routeMesh.visible = show;
      if (show) {
        const pts = points2d.map(([x, z]) => new THREE.Vector3(x, 0.34, z));
        const curve = new THREE.CatmullRomCurve3(pts, false, 'centripetal');
        rig.routeMesh.geometry = new THREE.TubeGeometry(curve, Math.min(120, Math.max(24, pts.length * 14)), v.id === this.selectedVehicleId ? 0.16 : 0.1, 6, false);
      }
    }
    (rig.routeMesh.material as THREE.MeshBasicMaterial).color.set(v.id === this.selectedVehicleId ? '#e5aa3c' : '#4fc39a');
  }
  private animate = () => {
    if (this.disposed) return;
    this.raf = requestAnimationFrame(this.animate);
    const dt = Math.min(0.1, this.clock.getDelta());
    this.elapsed += dt;
    if (this.state) {
      for (const v of this.state.vehicles) {
        const rig = this.trucks.get(v.id);
        if (rig) this.updateTruck(rig, v, dt);
      }
      this.pedestrian.visible = this.state.lane.occupied;
      if (this.state.lane.occupied) {
        this.pedestrian.position.set(-11 + Math.sin(this.elapsed * 0.85) * 3.4, 0.12, -4.2);
        const s = 1 + Math.sin(this.elapsed * 5) * 0.12;
        this.pedestrianRing.scale.setScalar(s);
      }
      if (this.cameraPreset === 'follow') {
        const selected = this.state.vehicles.find((v) => v.id === this.selectedVehicleId) || this.state.vehicles[0];
        const prevTarget = this.desiredTarget.clone();
        this.desiredTarget.set(selected.position[0], 1.4, selected.position[1]);
        if (this.cameraTransition) {
          const offset = new THREE.Vector3(-12, 14, 17);
          this.desiredCameraPos.copy(this.desiredTarget).add(offset);
          this.camera.position.lerp(this.desiredCameraPos, 1 - Math.exp(-dt * 3));
          this.controls.target.lerp(this.desiredTarget, 1 - Math.exp(-dt * 4));
          if (this.camera.position.distanceTo(this.desiredCameraPos) < 0.4) this.cameraTransition = false;
        } else {
          this.camera.position.add(this.desiredTarget.clone().sub(prevTarget));
          this.controls.target.copy(this.desiredTarget);
        }
      }
    }
    if (this.cameraTransition && this.cameraPreset !== 'follow') {
      const a = 1 - Math.exp(-dt * 3.5);
      this.camera.position.lerp(this.desiredCameraPos, a);
      this.controls.target.lerp(this.desiredTarget, a);
      if (this.camera.position.distanceTo(this.desiredCameraPos) < 0.15 && this.controls.target.distanceTo(this.desiredTarget) < 0.15) {
        this.cameraTransition = false;
      }
    }
    this.controls.update();
    this.renderer.render(this.scene, this.camera);
    if (this.host.dataset.sceneReady !== 'true') this.host.dataset.sceneReady = 'true';
  };
  private resize() {
    const w = Math.max(1, this.host.clientWidth);
    const h = Math.max(1, this.host.clientHeight);
    this.camera.aspect = w / h;
    this.camera.updateProjectionMatrix();
    this.renderer.setSize(w, h, false);
  }
  private roadCurve(road: MineRoad) {
    return new THREE.CatmullRomCurve3(road.points.map(([x, z]) => new THREE.Vector3(x, 0, z)), false, 'centripetal');
  }
  private ribbonGeometry(points: THREE.Vector3[], width: number, y: number) {
    return this.offsetRibbon(points, 0, y, width);
  }
  private offsetRibbon(points: THREE.Vector3[], offset: number, y: number, stripWidth: number) {
    const positions: number[] = [];
    const indices: number[] = [];
    for (let i = 0; i < points.length; i++) {
      const prev = points[Math.max(0, i - 1)];
      const next = points[Math.min(points.length - 1, i + 1)];
      const dx = next.x - prev.x;
      const dz = next.z - prev.z;
      const len = Math.hypot(dx, dz) || 1;
      const nx = -dz / len;
      const nz = dx / len;
      const cx = points[i].x + nx * offset;
      const cz = points[i].z + nz * offset;
      positions.push(cx + nx * stripWidth * 0.5, y, cz + nz * stripWidth * 0.5, cx - nx * stripWidth * 0.5, y, cz - nz * stripWidth * 0.5);
      if (i < points.length - 1) {
        const a = i * 2;
        indices.push(a, a + 2, a + 1, a + 1, a + 2, a + 3);
      }
    }
    const geo = new THREE.BufferGeometry();
    geo.setAttribute('position', new THREE.Float32BufferAttribute(positions, 3));
    geo.setIndex(indices);
    geo.computeVertexNormals();
    return geo;
  }
  private makeGroundTexture() {
    const canvas = document.createElement('canvas');
    canvas.width = 256;
    canvas.height = 256;
    const ctx = canvas.getContext('2d')!;
    ctx.fillStyle = '#8b8373';
    ctx.fillRect(0, 0, 256, 256);
    const rand = mulberry32(7);
    for (let i = 0; i < 7000; i++) {
      const shade = 105 + Math.floor(rand() * 55);
      ctx.fillStyle = `rgba(${shade},${shade - 4},${shade - 12},${0.16 + rand() * 0.28})`;
      ctx.fillRect(rand() * 256, rand() * 256, 1 + rand() * 2, 1 + rand() * 2);
    }
    const tex = new THREE.CanvasTexture(canvas);
    tex.wrapS = tex.wrapT = THREE.RepeatWrapping;
    tex.repeat.set(28, 22);
    tex.colorSpace = THREE.SRGBColorSpace;
    return tex;
  }
  private makeLabel(text: string, accent: string, width = 4.5, height = 1, sub = '') {
    const canvas = document.createElement('canvas');
    canvas.width = 512;
    canvas.height = sub ? 160 : 128;
    const texture = new THREE.CanvasTexture(canvas);
    texture.colorSpace = THREE.SRGBColorSpace;
    const sprite = new THREE.Sprite(new THREE.SpriteMaterial({ map: texture, transparent: true, depthTest: false }));
    sprite.scale.set(width, height, 1);
    sprite.renderOrder = 10;
    this.drawLabel(sprite, text, accent, sub);
    return sprite;
  }
  private drawLabel(sprite: THREE.Sprite, text: string, accent: string, sub = '') {
    const mat = sprite.material as THREE.SpriteMaterial;
    const tex = mat.map as THREE.CanvasTexture;
    const canvas = tex.image as HTMLCanvasElement;
    const ctx = canvas.getContext('2d')!;
    ctx.clearRect(0, 0, canvas.width, canvas.height);
    const h = canvas.height;
    ctx.fillStyle = 'rgba(18, 24, 22, 0.88)';
    roundRect(ctx, 8, 8, canvas.width - 16, h - 16, 18);
    ctx.fill();
    ctx.fillStyle = accent;
    ctx.fillRect(8, 8, 10, h - 16);
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.font = sub ? 'bold 42px sans-serif' : 'bold 40px sans-serif';
    ctx.fillStyle = '#f3f4ee';
    ctx.fillText(text, canvas.width / 2 + 4, sub ? h * 0.39 : h * 0.52, canvas.width - 46);
    if (sub) {
      ctx.font = '24px sans-serif';
      ctx.fillStyle = accent;
      ctx.fillText(sub, canvas.width / 2 + 4, h * 0.76, canvas.width - 46);
    }
    tex.needsUpdate = true;
  }
  private disposeModels(models: THREE.Object3D[]) {
    const geometries = new Set<THREE.BufferGeometry>();
    const materials = new Set<THREE.Material>();
    const textures = new Set<THREE.Texture>();
    for (const model of models) model.traverse((obj) => {
      const mesh = obj as THREE.Mesh;
      if (mesh.geometry) geometries.add(mesh.geometry);
      const mats = Array.isArray(mesh.material) ? mesh.material : mesh.material ? [mesh.material] : [];
      for (const m of mats) {
        const map = (m as THREE.MeshStandardMaterial).map;
        if (map) textures.add(map);
        materials.add(m);
      }
    });
    for (const geometry of geometries) geometry.dispose();
    for (const material of materials) material.dispose();
    for (const texture of textures) texture.dispose();
  }
  dispose() {
    this.disposed = true;
    cancelAnimationFrame(this.raf);
    this.resizeObserver.disconnect();
    this.controls.dispose();
    this.disposeModels([this.scene]);
    this.renderer.dispose();
    this.renderer.domElement.remove();
  }
}
function mulberry32(seed: number) {
  return () => {
    let t = seed += 0x6d2b79f5;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
function roundRect(ctx: CanvasRenderingContext2D, x: number, y: number, w: number, h: number, r: number) {
  ctx.beginPath();
  ctx.moveTo(x + r, y);
  ctx.arcTo(x + w, y, x + w, y + h, r);
  ctx.arcTo(x + w, y + h, x, y + h, r);
  ctx.arcTo(x, y + h, x, y, r);
  ctx.arcTo(x, y, x + w, y, r);
  ctx.closePath();
}
function mapVehiclesSeed() {
  return [{ id: 'TRUCK-01', kind: 'physical' }, { id: 'SIM-02', kind: 'simulated' }];
}

from core import Mine
from iotda import load_vehicle
from http.server import ThreadingHTTPServer,SimpleHTTPRequestHandler
from pathlib import Path
from dataclasses import asdict
import time,threading,json,uuid,sys,os
WEB=Path(__file__).resolve().parents[1]/'web'
DIST=WEB.with_name('dist')
MAP=json.loads((WEB/'mine-map.json').read_text())
class Center(Mine):
    def __init__(self):
        super().__init__()
        self.run=uuid.uuid4().hex[:8]
        self.roads={(a,b):s for a,b,s,_ in MAP['roads']}
        self.vehicles['TRUCK-01'].device_id=None
        self.clock=0
        self.rate=1
        self.log=[]
        self.moves={}
        self.returns={}
        self.source='test_fixture'
        self.note('北采区就绪 · 两车待命')
    def note(self,msg):
        self.log.insert(0,[int(self.clock),msg])
        del self.log[100:]
    def dispatch(self):
        # 返场期间暂不参与派单，预留各自的停车位。
        if self.loading_owner or not self.waiting:return
        c={}
        for v in self.vehicles.values():
            if v.task_id or v.vehicle_id in self.returns or not v.online:continue
            path=self.route(v.node,'LOAD')
            if path:c[v.vehicle_id]=path[0]
        if not c:return
        vid=min(c,key=lambda x:(c[x],x))
        t=self.tasks[self.waiting.popleft()]
        t.vehicle_id=vid
        t.phase='TO_LOAD'
        self.vehicles[vid].task_id=self.loading_owner=t.task_id
        return vid,c
    def assign(self):
        choice=self.dispatch()
        if choice:
            v,c=choice
            self.note(' / '.join(k+' '+str(s)+'s' for k,s in c.items()))
            self.note(self.vehicles[v].task_id+' → '+v+' · 最早可达')
    def tick(self,dt):
        self.clock+=dt
        for v in self.vehicles.values():
            k=v.task_id
            if not k:
                r=self.returns.get(v.vehicle_id)
                if r:
                    r['p']=min(1,r['p']+dt/r['duration'])
                    if r['p']>=1-1e-8:
                        v.node=r['to']
                        del self.returns[v.vehicle_id]
                        self.note(v.vehicle_id+' 已返场')
                continue
            t=self.tasks[k]
            m=self.moves.get(k)
            if m:
                m['p']=min(1,m['p']+dt/m['duration'])
                if m['p']<1-1e-8:continue
                del self.moves[k]
                if t.phase=='LOADING':
                    self.loaded(k)
                    t.check_id=self.run+'-'+k
                    self.source='test_fixture'
                    self.note(k+' 装载完成 · 等待通道与司机确认')
                    continue
                if t.phase=='UNLOADING':
                    self.finish_unloading(k)
                    home='PARK' if v.vehicle_id=='TRUCK-01' else 'STAGING'
                    self.returns[v.vehicle_id]=dict(to=home,p=0,duration=self.roads[v.node,home])
                    self.note(k+' 卸料完成 · 空车返场')
                    continue
                v.node=m['to']
                if v.node in ['LOAD','UNLOAD']:
                    t.phase='LOADING' if v.node=='LOAD' else 'UNLOADING'
                    self.moves[k]=dict(to=v.node,p=0,duration=4)
                    self.note(k+(' 开始装载' if v.node=='LOAD' else ' 开始卸料'))
                    continue
            if t.phase=='WAIT_DRIVER':continue
            goal='LOAD' if t.phase=='TO_LOAD' else ('FORK' if v.node=='LOAD' else 'UNLOAD')
            path=self.route(v.node,goal)
            if not path:
                if t.phase!='WAIT_ROUTE':self.note(k+' 双路封闭 · 路口等待')
                t.phase='WAIT_ROUTE'
                continue
            dest=path[1][1]
            if dest=='UNLOAD':
                if self.unloading_owner:
                    t.phase='WAIT_UNLOAD'
                    continue
                self.unloading_owner=k
            if v.node=='LOAD':self.loading_owner=None
            if v.node=='FORK':self.note(k+(' 主路 14s' if dest=='MAIN' else ' 绕行 22s'))
            if t.phase!='TO_LOAD':t.phase='HAULING'
            self.moves[k]=dict(to=dest,p=0,duration=self.roads[v.node,dest])
        self.assign()
    def apply(self,op,d):
        if op=='tasks':
            k=f'H-{len(self.tasks)+1:03}'
            self.enqueue(k)
            self.assign()
            if k in self.waiting:self.note(k+' 排队 · '+self.reason())
        elif op=='rate':
            if d['value'] not in (0,1,2,4):raise ValueError('倍率无效')
            self.rate=int(d['value'])
        elif op=='road':
            dest=d['value']
            if dest not in ('MAIN','BYPASS'):raise ValueError('未知路段')
            edge=('FORK',dest)
            closed=edge not in self.closed_roads
            (self.closed_roads.add if closed else self.closed_roads.remove)(edge)
            self.note(('主路' if dest=='MAIN' else '绕行路')+('入口封闭' if closed else '恢复开放'))
        else:
            t=self.tasks[d['taskId']]
            if t.phase!='WAIT_DRIVER' or d['checkId']!=t.check_id:raise ValueError('检查已失效')
            k=t.task_id
            if op=='vision-events':
                src=d.get('source','test_fixture')
                if src not in ('test_fixture','android_camera') or type(d['sampleSeq'])!=int or not self.record_vision(k,d['vehicleId'],t.check_id,d['sampleSeq'],d['result']):raise ValueError('车号、样本或结果无效')
                self.source=src
                self.note(k+' 防护提示 · '+{'WORN':'已戴帽','SUSPECTED_NO_HELMET':'疑似未戴帽','UNKNOWN':'待复核'}[t.ppe_result])
            elif op=='lane' and type(d['value'])==bool:
                self.set_departure_area_clear(k,d['value'])
                self.note(k+(' 通道清空 · 待确认' if d['value'] else ' 行人占道'))
            elif op=='approve':
                if not self.approve_departure(k):
                    self.note(k+' 拒绝发车 · 通道未清空')
                    raise ValueError('通道未清空，发车被拦截')
                self.note(k+' 司机已确认 · 准予发车')
                self.tick(0)
            else:raise ValueError('未知指令')
    def reason(self):
        return '装载位已预留' if self.loading_owner else '无空闲车辆'
    def state(self):
        path=self.route('FORK','UNLOAD')
        return dict(runId=self.run,clock=self.clock,rate=self.rate,log=self.log,
            cars=[dict(**asdict(v),move=self.moves.get(v.task_id) or self.returns.get(v.vehicle_id)) for v in self.vehicles.values()],
            tasks={k:asdict(t) for k,t in self.tasks.items()},queue=list(self.waiting),
            load=self.loading_owner,unload=self.unloading_owner,reason=self.reason(),
            closed=[b for a,b in self.closed_roads],path=path,source=self.source)
center=Center()
lock=threading.Lock()
def loop():
    last=time.monotonic()
    while True:
        time.sleep(.025)
        with lock:
            now=time.monotonic()
            dt=(now-last)*center.rate
            last=now
            while dt>0:
                center.tick(min(.05,dt))
                dt-=.05
class API(SimpleHTTPRequestHandler):
    extensions_map={**SimpleHTTPRequestHandler.extensions_map,'.js':'application/javascript','.glb':'model/gltf-binary'}
    vehicle = None
    command_lock = threading.Lock()
    def log_message(self,*a):pass
    def reply(self,obj,status=200):
        raw=json.dumps(obj,ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header('Content-Type','application/json; charset=utf-8')
        self.send_header('Cache-Control','no-store')
        self.send_header('Content-Length',str(len(raw)))
        self.end_headers();self.wfile.write(raw)
    def do_GET(self):
        if self.path=='/api/mine/state':
            with lock:self.reply(center.state())
        elif self.path == '/api/vehicle/state':
            if self.vehicle is None:
                self.reply(dict(configured=False))
                return
            try:
                self.reply(dict(configured=True, **self.vehicle.read()))
            except Exception as error:
                self.cloud_error(error)
        else:super().do_GET()
    def cloud_error(self, error):
        status = getattr(error, 'status_code', None)
        if status in (401, 403):
            self.reply(dict(error='IoTDA 鉴权失败，请检查本机 IAM Token 和权限'), 502)
        else:
            self.reply(dict(error='IoTDA 请求失败，请检查连接后刷新车况'), 502)
    def vehicle_command(self):
        local_hosts = {f'127.0.0.1:{self.server.server_port}', f'localhost:{self.server.server_port}'}
        host = self.headers.get('Host')
        origin = self.headers.get('Origin')
        if self.client_address[0] != '127.0.0.1' or host not in local_hosts or (
                origin is not None and origin != f'http://{host}'):
            self.reply(dict(error='实车灯控请在大屏电脑本机操作'), 403)
            return
        if self.vehicle is None:
            self.reply(dict(error='请先配置本组 IoTDA 环境'), 503)
            return
        try:
            size = int(self.headers.get('Content-Length', 0))
            if self.headers.get_content_type() != 'application/json' or not 0 < size <= 128:
                raise ValueError()
            body = json.loads(self.rfile.read(size))
            if not isinstance(body, dict) or set(body) != {'Light'} or body['Light'] not in ('ON', 'OFF'):
                raise ValueError()
        except (ValueError, UnicodeError):
            self.reply(dict(error='Light 只能填写 ON 或 OFF'), 400)
            return
        if not self.command_lock.acquire(blocking=False):
            self.reply(dict(error='上一条灯控仍在等待应答'), 409)
            return
        try:
            self.reply(dict(status=self.vehicle.set_light(body['Light'])))
        except Exception as error:
            self.cloud_error(error)
        finally:
            self.command_lock.release()
    def do_POST(self):
        global center
        if self.path == '/api/vehicle/light':
            self.vehicle_command()
            return
        try:
            if not self.path.startswith('/api/mine/') or self.headers.get_content_type()!='application/json':raise ValueError('需要 JSON')
            n=int(self.headers.get('Content-Length',0))
            if not 0<n<=8192:raise ValueError('长度错误')
            d=json.loads(self.rfile.read(n))
            op=self.path.split('/')[-1]
            with lock:
                if op=='reset':center=Center()
                else:center.apply(op,d)
                self.reply(center.state())
        except (ValueError,TypeError,KeyError) as e:self.reply(dict(error=str(e)),400)
if __name__=='__main__':
    if not (DIST/'index.html').is_file():
        raise SystemExit('缺少大屏构建产物。请在项目目录运行 npm ci 和 npm run build。')
    try:
        API.vehicle = load_vehicle()
    except (ImportError, ValueError) as error:
        raise SystemExit(f'IoTDA 配置启动失败 · {error}') from None
    os.chdir(DIST)
    server=ThreadingHTTPServer(('0.0.0.0' if '--lan' in sys.argv else '127.0.0.1',8765),API)
    threading.Thread(target=loop,daemon=True).start()
    print('http://127.0.0.1:8765')
    server.serve_forever()

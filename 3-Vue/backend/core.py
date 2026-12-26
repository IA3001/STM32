from collections import deque
from dataclasses import dataclass
from heapq import heappop, heappush


@dataclass
class Vehicle:
    vehicle_id: str
    node: str
    device_id: str | None = None
    online: bool = True
    task_id: str | None = None


@dataclass
class Task:
    task_id: str
    phase: str = 'WAIT_ASSIGN'
    vehicle_id: str | None = None
    check_id: str | None = None
    last_sample: int = -1
    ppe_result: str = 'UNKNOWN'
    departure_area_clear: bool | None = None


class Mine:
    def __init__(self):
        self.vehicles = {
            'TRUCK-01': Vehicle('TRUCK-01', 'PARK', device_id='DEMO-DEVICE'),
            'SIM-02': Vehicle('SIM-02', 'STAGING'),
        }
        # 有向道路及预计用时（秒）。原型在路口节点推进，不使用实物定位。
        self.roads = {
            ('PARK', 'LOAD'): 12, ('STAGING', 'LOAD'): 20,
            ('LOAD', 'FORK'): 4, ('FORK', 'MAIN'): 6, ('MAIN', 'UNLOAD'): 8,
            ('FORK', 'BYPASS'): 10, ('BYPASS', 'UNLOAD'): 12,
            ('UNLOAD', 'STAGING'): 8,
        }
        self.closed_roads = set()
        self.tasks = {}
        self.waiting = deque()
        self.loading_owner = None
        self.unloading_owner = None

    def route(self, start, destination):
        frontier = [(0, (start,))]
        best = {start: 0}
        while frontier:
            seconds, route = heappop(frontier)
            node = route[-1]
            if seconds > best[node]:
                continue
            if node == destination:
                return seconds, route
            for (source, target), travel_time in self.roads.items():
                if source != node or (source, target) in self.closed_roads:
                    continue
                arrival = seconds + travel_time
                if target not in best or arrival < best[target]:
                    best[target] = arrival
                    heappush(frontier, (arrival, (*route, target)))
        return None

    def enqueue(self, task_id):
        if task_id in self.tasks:
            raise ValueError(f'任务已存在 {task_id}')
        self.tasks[task_id] = Task(task_id)
        self.waiting.append(task_id)

    def dispatch(self):
        if self.loading_owner or not self.waiting:
            return None
        candidates = {}
        for vehicle in self.vehicles.values():
            if vehicle.task_id or (vehicle.device_id and not vehicle.online):
                continue
            path = self.route(vehicle.node, 'LOAD')
            if path:
                candidates[vehicle.vehicle_id] = path[0]
        if not candidates:
            return None
        vehicle_id = min(candidates, key=lambda key: (candidates[key], key))
        task = self.tasks[self.waiting.popleft()]
        vehicle = self.vehicles[vehicle_id]
        vehicle.task_id = self.loading_owner = task.task_id
        task.vehicle_id = vehicle_id
        task.phase = 'TO_LOAD'
        return vehicle_id, candidates

    def advance(self, task_id):
        task = self.tasks[task_id]
        if task.vehicle_id is None:
            return task.phase, None
        vehicle = self.vehicles[task.vehicle_id]
        if task.phase == 'TO_LOAD':
            path = self.route(vehicle.node, 'LOAD')
            if path:
                vehicle.node = path[1][1] if len(path[1]) > 1 else 'LOAD'
                if vehicle.node == 'LOAD':
                    task.phase = 'LOADING'
            return task.phase, vehicle.node
        if task.phase not in {'HAULING', 'WAIT_ROUTE', 'WAIT_UNLOAD'}:
            return task.phase, vehicle.node
        path = self.route(vehicle.node, 'UNLOAD')
        if path is None:
            task.phase = 'WAIT_ROUTE'
            return task.phase, vehicle.node
        next_node = path[1][1] if len(path[1]) > 1 else 'UNLOAD'
        if next_node == 'UNLOAD' and self.unloading_owner:
            task.phase = 'WAIT_UNLOAD'
            return task.phase, vehicle.node
        if vehicle.node == 'LOAD':
            self.loading_owner = None
        vehicle.node = next_node
        task.phase = 'HAULING'
        if next_node == 'UNLOAD':
            self.unloading_owner = task_id
            task.phase = 'UNLOADING'
        return task.phase, vehicle.node

    def loaded(self, task_id):
        task = self.tasks[task_id]
        if task.phase != 'LOADING':
            return None
        task.phase = 'WAIT_DRIVER'
        task.check_id = f'{task_id}-CHECK-1'
        return task.check_id

    def record_vision(self, task_id, vehicle_id, check_id, sample, result):
        task = self.tasks.get(task_id)
        if result not in {'WORN', 'SUSPECTED_NO_HELMET', 'UNKNOWN'}:
            return False
        if not task or task.phase != 'WAIT_DRIVER':
            return False
        if (task.vehicle_id, task.check_id) != (vehicle_id, check_id) or sample <= task.last_sample:
            return False
        task.last_sample = sample
        task.ppe_result = result
        return True

    def set_departure_area_clear(self, task_id, clear: bool):
        task = self.tasks[task_id]
        if task.phase != 'WAIT_DRIVER':
            return False
        # 演示输入来自仿真车道占用，和头盔识别结果分开。
        task.departure_area_clear = clear
        return True

    def approve_departure(self, task_id):
        task = self.tasks[task_id]
        if task.phase != 'WAIT_DRIVER' or task.departure_area_clear is not True:
            return False
        task.phase = 'HAULING'
        return True

    def finish_unloading(self, task_id):
        task = self.tasks[task_id]
        if task.phase != 'UNLOADING':
            return False
        task.phase = 'DONE'
        self.vehicles[task.vehicle_id].task_id = None
        self.unloading_owner = None
        return True


def demo():
    mine = Mine()
    mine.enqueue('HAUL-01')
    mine.enqueue('HAUL-02')
    print('自动选车（车辆与候选到达时间）', mine.dispatch())
    mine.advance('HAUL-01')
    check_id = mine.loaded('HAUL-01')
    print('装载后等待司机确认', mine.tasks['HAUL-01'].phase)
    mine.set_departure_area_clear('HAUL-01', False)
    mine.record_vision('HAUL-01', 'TRUCK-01', check_id, 1, 'SUSPECTED_NO_HELMET')
    print('作业人员防护提示', mine.tasks['HAUL-01'].ppe_result)
    mine.record_vision('HAUL-01', 'TRUCK-01', check_id, 2, 'WORN')
    print('工人戴帽但仍占道，司机请求发车', mine.approve_departure('HAUL-01'))
    mine.set_departure_area_clear('HAUL-01', True)
    print('人员离开车道，仍等待司机确认', mine.tasks['HAUL-01'].phase)
    print('司机确认通道清空后发车', mine.approve_departure('HAUL-01'))
    print('驶离装载点', mine.advance('HAUL-01'))
    print('装载点释放后，分配第二趟', mine.dispatch())
    print('主路可用时从岔路口出发', mine.route('FORK', 'UNLOAD'))
    mine.closed_roads.add(('FORK', 'MAIN'))
    print('主路封闭后的路线', mine.route('FORK', 'UNLOAD'))
    print('第一趟走绕行道路', mine.advance('HAUL-01'))
    print('第一趟到卸料区', mine.advance('HAUL-01'))
    mine.finish_unloading('HAUL-01')
    print('第一趟完成', mine.tasks['HAUL-01'].phase)


if __name__ == '__main__':
    demo()

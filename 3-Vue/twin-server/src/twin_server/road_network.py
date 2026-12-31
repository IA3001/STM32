"""道路网络与目标驱动的车辆路线规划。

道路坐标和前端 ``mine.ts`` 使用同一套米制世界坐标。调度器只接收目标，
路线由道路图动态计算，车辆到达 waypoint 后才推进到下一个动作。
"""

from __future__ import annotations

import math
from dataclasses import dataclass


@dataclass(frozen=True)
class RoadPoint:
    x: float
    z: float


@dataclass(frozen=True)
class RoutePlan:
    goal: str
    points: tuple[RoadPoint, ...]

    @property
    def total_distance(self) -> float:
        return sum(
            math.hypot(b.x - a.x, b.z - a.z)
            for a, b in zip(self.points, self.points[1:])
        )


@dataclass
class RoutePose:
    x: float
    z: float
    heading: float


# 这些节点是矿区实际道路中心线的拓扑，不是车辆动作脚本。
ROAD_NODES: dict[str, RoadPoint] = {
    "WEST_NORTH": RoadPoint(0.0, 8.5),
    # The north road is split at the two semantic zones so a route can be
    # required to pass through the ramp and tunnel instead of cutting across
    # the scene as a straight line.
    "RAMP_ZONE": RoadPoint(7.25, 8.5),
    "DARK_ZONE": RoadPoint(19.5, 8.5),
    "EAST_NORTH": RoadPoint(29.8, 8.5),
    "EAST_SOUTH": RoadPoint(29.8, -11.0),
    "WEST_SOUTH": RoadPoint(0.0, -11.0),
    "DUMP_ZONE": RoadPoint(9.2, -11.0),
    "LOAD_ZONE": RoadPoint(16.8, -11.0),
}

ROAD_EDGES: tuple[tuple[str, str], ...] = (
    ("WEST_NORTH", "RAMP_ZONE"),
    ("RAMP_ZONE", "DARK_ZONE"),
    ("DARK_ZONE", "EAST_NORTH"),
    ("EAST_NORTH", "EAST_SOUTH"),
    ("EAST_SOUTH", "LOAD_ZONE"),
    ("LOAD_ZONE", "DUMP_ZONE"),
    ("DUMP_ZONE", "WEST_SOUTH"),
    ("WEST_SOUTH", "WEST_NORTH"),
)

GOAL_POINTS = {
    "LOAD_ZONE": ROAD_NODES["LOAD_ZONE"],
    "DUMP_ZONE": ROAD_NODES["DUMP_ZONE"],
    "RAMP_ZONE": ROAD_NODES["RAMP_ZONE"],
    "DARK_ZONE": ROAD_NODES["DARK_ZONE"],
}

# 与 mine.ts 中 DEMO-01 的初始 rotation.y=0 一致，车头朝局部 -Z。
START_POSE = RoutePose(1.7, 8.5, 0.0)
ROUTE_SPEED_MPS = 4.0
TURN_RATE_RAD_S = 1.2
ARRIVAL_EPSILON_M = 0.55
HEADING_EPSILON_RAD = math.radians(8)
RAMP_ZONE_BOUNDS = (4.0, 10.5, 5.4, 11.6)


def speed_limit_pct_at(point: RoadPoint) -> int:
    min_x, max_x, min_z, max_z = RAMP_ZONE_BOUNDS
    if min_x <= point.x < max_x and min_z <= point.z < max_z:
        return 40
    return 100


def _distance(a: RoadPoint, b: RoadPoint) -> float:
    return math.hypot(b.x - a.x, b.z - a.z)


def _heading_to(a: RoutePose | RoadPoint, b: RoadPoint) -> float:
    return math.atan2(-(b.x - a.x), -(b.z - a.z))


def _normalize_angle(value: float) -> float:
    return (value + math.pi) % (2 * math.pi) - math.pi


def _nearest_node(point: RoadPoint) -> str:
    return min(ROAD_NODES, key=lambda name: _distance(point, ROAD_NODES[name]))


def _shortest_nodes(start: str, goal: str) -> list[str]:
    distances = {name: math.inf for name in ROAD_NODES}
    previous: dict[str, str | None] = {name: None for name in ROAD_NODES}
    distances[start] = 0.0
    pending = set(ROAD_NODES)
    while pending:
        current = min(pending, key=lambda name: distances[name])
        pending.remove(current)
        if current == goal or distances[current] == math.inf:
            break
        for left, right in ROAD_EDGES:
            if current not in (left, right):
                continue
            neighbor = right if current == left else left
            candidate = distances[current] + _distance(ROAD_NODES[current], ROAD_NODES[neighbor])
            if candidate < distances[neighbor]:
                distances[neighbor] = candidate
                previous[neighbor] = current
    if distances[goal] == math.inf:
        raise ValueError(f"道路网络无法到达目标 {goal}")
    path: list[str] = []
    current: str | None = goal
    while current is not None:
        path.append(current)
        current = previous[current]
    return list(reversed(path))


def plan_route(pose: RoutePose, goal: str) -> RoutePlan:
    """从当前位姿到目标区域规划一条只经过道路中心线的最短路线。"""

    if goal not in GOAL_POINTS:
        raise ValueError(f"未知道路目标 {goal}")
    start_point = RoadPoint(pose.x, pose.z)
    start_node = _nearest_node(start_point)
    node_path = _shortest_nodes(start_node, goal)
    points = [start_point]
    for name in node_path:
        point = ROAD_NODES[name]
        if _distance(points[-1], point) > 0.01:
            points.append(point)
    target = GOAL_POINTS[goal]
    if _distance(points[-1], target) > 0.01:
        points.append(target)
    return RoutePlan(goal=goal, points=tuple(points))


def route_command(pose: RoutePose, target: RoadPoint, throttle: int = 30) -> tuple[int, int, bool]:
    """根据当前航向给出持续锁存的 throttle/steer 命令。

    90 度转弯会先返回零油门的差速转向命令，航向对齐后才恢复前进。
    """

    desired = _heading_to(pose, target)
    error = _normalize_angle(desired - pose.heading)
    if abs(error) > HEADING_EPSILON_RAD:
        return 0, 45 if error > 0 else -45, True
    steer = max(-18, min(18, round(error * 30)))
    return throttle, steer, False


def step_route(
    pose: RoutePose,
    route: RoutePlan,
    waypoint_index: int,
    dt: float,
    *,
    throttle: int = 30,
) -> tuple[RoutePose, int, bool, tuple[int, int]]:
    """沿路线推进一个时间步，返回新位姿、下一个 waypoint 和命令。"""

    if dt <= 0:
        if waypoint_index >= len(route.points):
            return pose, waypoint_index, True, (0, 0)
        throttle_cmd, steer_cmd, _ = route_command(pose, route.points[waypoint_index], throttle)
        return pose, waypoint_index, False, (throttle_cmd, steer_cmd)
    index = max(1, waypoint_index)
    current = RoutePose(pose.x, pose.z, pose.heading)
    remaining_dt = dt
    command = (0, 0)
    while remaining_dt > 1e-6 and index < len(route.points):
        target = route.points[index]
        distance = math.hypot(target.x - current.x, target.z - current.z)
        if distance <= ARRIVAL_EPSILON_M:
            index += 1
            # Keep the incoming heading continuous. The next segment emits
            # a zero-throttle differential-turn command instead of changing
            # the vehicle orientation instantaneously at the waypoint.
            current = RoutePose(target.x, target.z, current.heading)
            continue
        throttle_cmd, steer_cmd, turning = route_command(current, target, throttle)
        command = (throttle_cmd, steer_cmd)
        left = max(-100, min(100, throttle_cmd - steer_cmd))
        right = max(-100, min(100, throttle_cmd + steer_cmd))
        angular = (right - left) / 200 * TURN_RATE_RAD_S
        average = (left + right) / 200
        next_heading = _normalize_angle(current.heading + angular * remaining_dt)
        if turning:
            current = RoutePose(current.x, current.z, next_heading)
            remaining_dt = 0
            continue
        travel = ROUTE_SPEED_MPS * average * remaining_dt
        if travel >= distance:
            index += 1
            # Arriving at a corner changes position only. Heading is aligned
            # by the following in-place turn command.
            current = RoutePose(target.x, target.z, current.heading)
            remaining_dt -= distance / max(ROUTE_SPEED_MPS * max(average, 0.01), 0.01)
            continue
        current = RoutePose(
            current.x - math.sin(next_heading) * travel,
            current.z - math.cos(next_heading) * travel,
            next_heading,
        )
        remaining_dt = 0
    arrived = index >= len(route.points)
    if arrived:
        command = (0, 0)
    return current, index, arrived, command
